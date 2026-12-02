//! Persistent HTTP contract. Request keys identify submissions; IDs identify stored jobs.
use crate::{AppState, Response};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::StatusCode,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{path::PathBuf, sync::Arc};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Submit {
    request_id: String,
    dataset: String,
    format: String,
}

fn error(status: StatusCode, message: &str) -> Response {
    (status, Json(json!({"error":message})))
}
fn internal(error: impl std::fmt::Display) -> Response {
    tracing::error!(%error, "job storage request failed");
    self::error(
        StatusCode::INTERNAL_SERVER_ERROR,
        "storage operation failed; inspect logs",
    )
}

pub async fn submit(State(state): State<Arc<AppState>>, Json(input): Json<Submit>) -> Response {
    if !dataset_snapshot::valid_name(&input.dataset)
        || !dataset_snapshot::valid_name(&input.request_id)
        || !matches!(input.format.as_str(), "csv" | "parquet")
    {
        return error(
            StatusCode::BAD_REQUEST,
            "valid request_id, dataset and format csv/parquet required",
        );
    }
    match state.store.find_request(&input.request_id) {
        Ok(Some(job)) => {
            if job.dataset != input.dataset || job.format != input.format {
                return error(
                    StatusCode::CONFLICT,
                    "request_id already belongs to different parameters",
                );
            }
            return (StatusCode::OK, Json(json!(job)));
        }
        Ok(None) => {}
        Err(e) => return internal(e),
    }
    let Ok(permit) = state.imports.clone().try_acquire_owned() else {
        return error(
            StatusCode::TOO_MANY_REQUESTS,
            "another snapshot is being captured; retry with the same request_id",
        );
    };
    match state.store.pending() {
        Ok(n) if n >= 100 => return error(StatusCode::TOO_MANY_REQUESTS, "queue full"),
        Err(e) => return internal(e),
        _ => {}
    }
    let id = uuid::Uuid::new_v4().to_string();
    let source = PathBuf::from(&state.data_root).join(&input.dataset);
    if !source.is_dir() {
        return error(StatusCode::NOT_FOUND, "dataset not found");
    }
    let root = PathBuf::from(&state.snapshot_root);
    let copy_id = id.clone();
    let format = input.format.clone();
    let max_bytes = state.max_input_bytes;
    // Snapshot and enqueue remain alive if the HTTP caller disconnects. Retrying the key finds the job.
    let task = tokio::task::spawn_blocking(move || -> anyhow::Result<Value> {
        let _permit = permit;
        anyhow::ensure!(
            fs2::available_space(&root)? > 512 * 1024 * 1024,
            "less than 512 MiB free snapshot storage"
        );
        let snapshot = dataset_snapshot::capture(&source, &root, &copy_id, &format, max_bytes)?;
        state.store.enqueue(
            &copy_id,
            &input.request_id,
            &input.dataset,
            &format,
            &snapshot,
        )?;
        Ok(json!(state.store.get(&copy_id)?.unwrap()))
    });
    match task.await {
        Ok(Ok(job)) => (StatusCode::ACCEPTED, Json(job)),
        Ok(Err(e)) => {
            tracing::warn!(%id, error=%e, "snapshot or enqueue failed");
            error(StatusCode::UNPROCESSABLE_ENTITY, &e.to_string())
        }
        Err(e) => internal(e),
    }
}

pub async fn get(State(state): State<Arc<AppState>>, Path(id): Path<String>) -> Response {
    match state.store.get(&id) {
        Ok(Some(job)) => (StatusCode::OK, Json(json!(job))),
        Ok(None) => error(StatusCode::NOT_FOUND, "job not found"),
        Err(e) => internal(e),
    }
}
pub async fn result(State(state): State<Arc<AppState>>, Path(id): Path<String>) -> Response {
    match state.store.get(&id) {
        Ok(Some(job)) if job.status == "SUCCEEDED" => match state.store.result(&id) {
            Ok(Some(value)) => (StatusCode::OK, Json(value)),
            Ok(None) => internal("succeeded job has no result"),
            Err(e) => internal(e),
        },
        Ok(Some(job)) => (
            StatusCode::CONFLICT,
            Json(json!({"error":"result not ready", "status":job.status})),
        ),
        Ok(None) => error(StatusCode::NOT_FOUND, "job not found"),
        Err(e) => internal(e),
    }
}
#[derive(Deserialize)]
pub struct Page {
    before: Option<i64>,
    limit: Option<i64>,
}
pub async fn list(State(state): State<Arc<AppState>>, Query(page): Query<Page>) -> Response {
    let limit = page.limit.unwrap_or(20);
    if !(1..=100).contains(&limit) || page.before.is_some_and(|v| v <= 0) {
        return error(
            StatusCode::BAD_REQUEST,
            "limit must be 1..100 and before positive",
        );
    }
    match state.store.list(page.before.unwrap_or(i64::MAX), limit + 1) {
        Ok(mut jobs) => {
            let has_more = jobs.len() > limit as usize;
            jobs.truncate(limit as usize);
            let next = if has_more {
                jobs.last().map(|job| job.sequence)
            } else {
                None
            };
            (
                StatusCode::OK,
                Json(json!({"jobs":jobs,"next_before":next})),
            )
        }
        Err(e) => internal(e),
    }
}
pub async fn retry(State(state): State<Arc<AppState>>, Path(id): Path<String>) -> Response {
    match state.store.retry(&id) {
        Ok(true) => (
            StatusCode::ACCEPTED,
            Json(json!({"id":id,"status":"QUEUED"})),
        ),
        Ok(false) => error(
            StatusCode::CONFLICT,
            "only FAILED/INTERRUPTED jobs with fewer than 3 attempts can retry",
        ),
        Err(e) => internal(e),
    }
}

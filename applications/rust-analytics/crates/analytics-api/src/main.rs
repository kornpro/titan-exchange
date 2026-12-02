//! HTTP boundary: synchronous preview and persistent asynchronous jobs.
mod jobs;
mod worker;
use axum::{
    Json, Router,
    extract::State,
    http::StatusCode,
    routing::{get, post},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{net::SocketAddr, sync::Arc, time::Duration};
use tokio::sync::Semaphore;
use tracing::Instrument;

pub(crate) struct AppState {
    store: Arc<job_store::JobStore>,
    snapshot_root: String,
    imports: Arc<Semaphore>,
    max_input_bytes: u64,
    worker_enabled: bool,
    endpoint: String,
    data_root: String,
    permits: Arc<Semaphore>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ReportRequest {
    dataset: String,
}

type Response = (StatusCode, Json<Value>);

fn valid_dataset(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 64
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

async fn report(
    State(state): State<Arc<AppState>>,
    Json(request): Json<ReportRequest>,
) -> Response {
    if !valid_dataset(&request.dataset) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({"error":"dataset must contain only letters, numbers, dash or underscore"})),
        );
    }
    let Ok(permit) = state.permits.clone().try_acquire_owned() else {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({"error":"another report is running; retry later"})),
        );
    };
    let dataset = format!("{}/{}", state.data_root, request.dataset);
    if !std::path::Path::new(&dataset).is_dir() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({"error":"dataset not found"})),
        );
    }
    let uuid = uuid::Uuid::new_v4().to_string();
    let span = tracing::info_span!("market_summary", uuid = %uuid);
    // Keep the permit until computation finishes, even if the HTTP caller disconnects.
    let task = tokio::spawn(
        async move {
            let _permit = permit;
            tracing::info!(sequence = 1, "report started");
            let result = market_analysis::summarize(&state.endpoint, &dataset).await;
            match &result {
                Ok(rows) => tracing::info!(sequence = 2, markets = rows.len(), "report completed"),
                Err(error) => tracing::error!(sequence = 2, %error, "report failed"),
            }
            result
        }
        .instrument(span),
    );
    match tokio::time::timeout(Duration::from_secs(120), task).await {
        Ok(Ok(Ok(rows))) => (StatusCode::OK, Json(json!({"uuid":uuid, "markets":rows}))),
        Ok(_) => (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({"uuid":uuid,"error":"report failed; inspect application logs"})),
        ),
        // Deadline is not cancellation: permit remains held to prevent runaway parallel work.
        Err(_) => (
            StatusCode::GATEWAY_TIMEOUT,
            Json(
                json!({"uuid":uuid,"error":"response deadline exceeded; computation may still be running"}),
            ),
        ),
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt()
        .json()
        .with_env_filter("info")
        .init();
    let endpoint = std::env::var("BALLISTA_ENDPOINT")?;
    let data_root = std::env::var("DATA_ROOT")?;
    let address: SocketAddr = std::env::var("HTTP_ADDRESS")
        .unwrap_or("127.0.0.1:18080".into())
        .parse()?;
    let storage = std::env::var("STATE_ROOT")?;
    let snapshot_root = std::env::var("SNAPSHOT_ROOT")?;
    std::fs::create_dir_all(&storage)?;
    std::fs::create_dir_all(&snapshot_root)?;
    let owner = std::fs::OpenOptions::new()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .open(std::path::Path::new(&storage).join("owner.lock"))?;
    fs2::FileExt::try_lock_exclusive(&owner)?; // Hold until process exits. Second API must fail to start.
    let store = Arc::new(job_store::JobStore::open(
        &std::path::Path::new(&storage).join("jobs.db"),
    )?);
    let interrupted = store.recover_interrupted()?;
    tracing::info!(interrupted, "durable job store opened");
    let state = Arc::new(AppState {
        store,
        snapshot_root,
        imports: Arc::new(Semaphore::new(1)),
        max_input_bytes: std::env::var("MAX_INPUT_BYTES")
            .unwrap_or("10737418240".into())
            .parse()?,
        worker_enabled: std::env::var("WORKER_ENABLED")
            .unwrap_or("true".into())
            .parse()?,
        endpoint,
        data_root,
        permits: Arc::new(Semaphore::new(1)),
    });
    if state.worker_enabled {
        tokio::spawn(worker::run(state.clone()));
    }
    let app = Router::new()
        .route(
            "/health",
            get(|| async { Json(json!({"status":"UP","scope":"http-process"})) }),
        )
        .route("/v1/reports/market-summary", post(report))
        .route("/v1/jobs", post(jobs::submit).get(jobs::list))
        .route("/v1/jobs/{id}", get(jobs::get))
        .route("/v1/jobs/{id}/result", get(jobs::result))
        .route("/v1/jobs/{id}/retry", post(jobs::retry))
        .with_state(state);
    let listener = tokio::net::TcpListener::bind(address).await?;
    tracing::info!(%address, "analytics API started");
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown())
        .await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::valid_dataset;
    #[test]
    fn dataset_cannot_escape_input_directory() {
        for value in ["../secret", "/tmp", "a/b", "", "a.csv", "x' OR 1=1"] {
            assert!(!valid_dataset(value));
        }
        assert!(valid_dataset("demo-2026_12"));
    }
}

async fn shutdown() {
    #[cfg(unix)]
    {
        let mut terminate =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
                .expect("SIGTERM handler");
        tokio::select! { _ = tokio::signal::ctrl_c() => {}, _ = terminate.recv() => {} }
    }
    #[cfg(not(unix))]
    {
        let _ = tokio::signal::ctrl_c().await;
    }
}

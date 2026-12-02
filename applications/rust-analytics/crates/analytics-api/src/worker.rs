//! One durable FIFO consumer. Read-only computation can repeat; result/status commit is atomic.
use crate::AppState;
use job_store::Job;
use serde_json::{Value, json};
use std::{path::PathBuf, sync::Arc, time::Duration};
use tracing::Instrument;

pub async fn run(state: Arc<AppState>) {
    loop {
        // Both the old preview and durable jobs share this single execution slot.
        let Ok(permit) = state.permits.clone().acquire_owned().await else {
            return;
        };
        let job = match state.store.claim() {
            Ok(Some(job)) => job,
            Ok(None) => {
                drop(permit);
                tokio::time::sleep(Duration::from_secs(1)).await;
                continue;
            }
            Err(error) => {
                tracing::error!(%error, "cannot claim next job");
                drop(permit);
                tokio::time::sleep(Duration::from_secs(5)).await;
                continue;
            }
        };
        let job_id = job.id.clone();
        let execution_id = uuid::Uuid::new_v4().to_string();
        let span = tracing::info_span!("durable_report", uuid=%execution_id, parent_uuid=%job_id, attempt=job.attempts);
        let started = std::time::Instant::now();
        // A failed Rust task becomes a stored job failure instead of killing the queue worker.
        let task = execute_job(job, state.endpoint.clone()).instrument(span);
        let outcome = match tokio::spawn(task).await {
            Ok(result) => result,
            Err(error) => Err(error.into()),
        };
        let persisted = match outcome {
            Ok(mut result) => {
                result["execution_uuid"] = json!(execution_id);
                result["elapsed_ms"] = json!(started.elapsed().as_millis() as u64);
                match state.store.succeed(&job_id, &result) {
                    Ok(()) => Ok(()),
                    Err(error) => state
                        .store
                        .fail(&job_id, &format!("result commit failed: {error}")),
                }
            }
            Err(error) => state.store.fail(&job_id, &error.to_string()),
        };
        if let Err(error) = persisted {
            // Stop accepting compute work if its outcome cannot be recorded durably.
            tracing::error!(uuid=%execution_id, parent_uuid=%job_id, %error, "worker stopped; outcome could not be persisted");
            return;
        }
        tracing::info!(uuid=%execution_id, parent_uuid=%job_id, sequence=2, "job outcome persisted");
        drop(permit);
    }
}

async fn execute_job(job: Job, endpoint: String) -> anyhow::Result<Value> {
    tracing::info!(sequence = 1, "job started");
    let snapshot = PathBuf::from(&job.snapshot);
    let check_path = snapshot.clone();
    let manifest =
        tokio::task::spawn_blocking(move || dataset_snapshot::verify(&check_path)).await??;
    anyhow::ensure!(manifest.format == job.format, "snapshot format mismatch");

    let data_path = snapshot.join("data");
    let rows =
        market_analysis::summarize_format(&endpoint, &data_path.to_string_lossy(), &job.format)
            .await?;
    Ok(json!({
        "uuid": job.id,
        "markets": rows,
        "input_bytes": manifest.bytes,
        "input_files": manifest.files.len()
    }))
}

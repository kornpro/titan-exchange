//! Thin bootstrap around upstream Ballista; local CSV/Parquet only in this baseline.
use ballista_executor::{
    config::Config,
    executor_process::{ExecutorProcessConfig, start_executor_process},
};
use clap::Parser;
use std::sync::Arc;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt().with_env_filter("info").init();
    let config: ExecutorProcessConfig = Config::parse().try_into()?;
    start_executor_process(Arc::new(config)).await?;
    Ok(())
}

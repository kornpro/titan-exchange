//! Thin bootstrap around upstream Ballista; no custom scheduling algorithm.
use ballista_scheduler::{
    cluster::BallistaCluster,
    config::{Config, SchedulerConfig},
    scheduler_process::start_server,
};
use clap::Parser;
use std::sync::Arc;

fn main() -> anyhow::Result<()> {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .thread_stack_size(32 * 1024 * 1024)
        .enable_all()
        .build()?
        .block_on(run())
}

async fn run() -> anyhow::Result<()> {
    tracing_subscriber::fmt().with_env_filter("info").init();
    let options = Config::parse();
    let address = format!("{}:{}", options.bind_host, options.bind_port).parse()?;
    let config: SchedulerConfig = options.try_into()?;
    let cluster = BallistaCluster::new_from_config(&config).await?;
    start_server(cluster, address, Arc::new(config)).await?;
    Ok(())
}

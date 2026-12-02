//! Another project can depend only on compute-ballista and submit its own SQL.
use compute_ballista::ComputeSession;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let endpoint = std::env::var("BALLISTA_ENDPOINT")?;
    let session = ComputeSession::connect(&endpoint).await?;
    let result = session
        .query("SELECT SUM(value) AS total FROM (VALUES (10), (20)) AS input(value)")
        .await?;
    println!("{}", serde_json::to_string(&result)?);
    Ok(())
}

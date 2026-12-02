//! Read-only market report. This module owns trade schema and business SQL.
use anyhow::{Result, ensure};
use compute_ballista::{ComputeSession, DataType, Field, Schema};
use serde_json::Value;

/// Fixed-point decimals preserve money. HTTP results represent totals as strings.
fn trade_schema() -> Schema {
    Schema::new(vec![
        Field::new("trade_id", DataType::Utf8, false),
        Field::new("market", DataType::Utf8, false),
        Field::new("quote_amount", DataType::Decimal128(30, 8), false),
        Field::new("fee", DataType::Decimal128(30, 8), false),
    ])
}

pub async fn summarize(endpoint: &str, dataset: &str) -> Result<Vec<Value>> {
    let session = ComputeSession::connect(endpoint).await?;
    session
        .register_csv("trades", dataset, &trade_schema())
        .await?;

    // Refuse bad input instead of silently reporting incorrect financial totals.
    let validation = session.query(
        "SELECT COUNT(*) AS rows, COUNT(DISTINCT trade_id) AS unique_ids,          COUNT(DISTINCT market) AS markets,          COUNT(*) FILTER (WHERE trade_id IS NULL OR TRIM(trade_id) = ''          OR market IS NULL OR TRIM(market) = '' OR quote_amount IS NULL          OR fee IS NULL OR quote_amount < 0 OR fee < 0) AS invalid FROM trades"
    ).await?;
    let row = &validation[0];
    ensure!(row["invalid"].as_u64() == Some(0), "invalid trade values");
    ensure!(row["rows"] == row["unique_ids"], "duplicate trade_id");
    ensure!(
        row["markets"].as_u64().unwrap_or(u64::MAX) <= 1000,
        "maximum 1000 markets per report"
    );

    session.query(
        "SELECT market, COUNT(*) AS trade_count,          CAST(SUM(quote_amount) AS VARCHAR) AS quote_amount,          CAST(SUM(fee) AS VARCHAR) AS fee          FROM trades GROUP BY market ORDER BY market"
    ).await
}

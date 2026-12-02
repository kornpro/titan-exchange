//! Read-only market report. This module owns trade schema and business SQL.
use anyhow::{Result, ensure};
use compute_ballista::{ComputeSession, DataType, Field, Schema};
use serde_json::Value;

/// Fixed-point decimals preserve money. HTTP results represent totals as strings.
pub fn trade_schema() -> Schema {
    Schema::new(vec![
        Field::new("trade_id", DataType::Utf8, false),
        Field::new("market", DataType::Utf8, false),
        Field::new("quote_amount", DataType::Decimal128(30, 8), false),
        Field::new("fee", DataType::Decimal128(30, 8), false),
    ])
}

pub async fn summarize(endpoint: &str, dataset: &str) -> Result<Vec<Value>> {
    summarize_format(endpoint, dataset, "csv").await
}

pub async fn summarize_format(endpoint: &str, dataset: &str, format: &str) -> Result<Vec<Value>> {
    let session = ComputeSession::connect(endpoint).await?;
    match format {
        "csv" => {
            session
                .register_csv("trades", dataset, &trade_schema())
                .await?
        }
        "parquet" => {
            session
                .register_parquet("trades", dataset, &trade_schema())
                .await?
        }
        _ => anyhow::bail!("unsupported input format"),
    }

    let validation = session
        .query(
            r#"
        SELECT COUNT(*) FILTER (
            WHERE trade_id IS NULL OR TRIM(trade_id) = ''
               OR market IS NULL OR TRIM(market) = ''
               OR quote_amount IS NULL OR fee IS NULL
               OR quote_amount < 0 OR fee < 0
        ) AS invalid
        FROM trades
    "#,
        )
        .await?;
    ensure!(
        validation[0]["invalid"].as_u64() == Some(0),
        "invalid trade values"
    );

    // Partition by ID instead of merging every distinct ID into one final accumulator.
    let duplicates = session
        .query(
            r#"
        SELECT trade_id FROM trades
        GROUP BY trade_id HAVING COUNT(*) > 1
        LIMIT 1
    "#,
        )
        .await?;
    ensure!(duplicates.is_empty(), "duplicate trade_id");

    let rows = session
        .query(
            r#"
        SELECT market, COUNT(*) AS trade_count,
               CAST(SUM(quote_amount) AS VARCHAR) AS quote_amount,
               CAST(SUM(fee) AS VARCHAR) AS fee
        FROM trades
        GROUP BY market
        ORDER BY market
        LIMIT 1001
    "#,
        )
        .await?;
    ensure!(rows.len() <= 1000, "maximum 1000 markets per report");
    Ok(rows)
}

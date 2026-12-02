//! Reusable remote SQL execution. No exchange concepts or HTTP dependencies.
//! Call connect -> register_csv -> query. SQL must come from trusted application code.
use anyhow::Result;
use ballista::prelude::SessionContextExt;
pub use datafusion::arrow::datatypes::{DataType, Field, Schema};
use datafusion::prelude::{CsvReadOptions, ParquetReadOptions, SessionContext};
use serde_json::Value;

pub struct ComputeSession {
    context: SessionContext,
}

impl ComputeSession {
    pub async fn connect(endpoint: &str) -> Result<Self> {
        let context = SessionContext::remote(endpoint).await?;
        Ok(Self { context })
    }

    /// Every executor must see the same immutable files at this path.
    pub async fn register_csv(&self, name: &str, path: &str, schema: &Schema) -> Result<()> {
        let options = CsvReadOptions::new().schema(schema).has_header(true);
        self.context.register_csv(name, path, options).await?;
        Ok(())
    }

    /// Parquet scans read only requested columns. All workers see the same snapshot.
    pub async fn register_parquet(&self, name: &str, path: &str, schema: &Schema) -> Result<()> {
        self.context
            .register_parquet(name, path, ParquetReadOptions::default().schema(schema))
            .await?;
        Ok(())
    }

    /// Only collect bounded aggregate results. Never collect a complete large input.
    pub async fn query(&self, sql: &str) -> Result<Vec<Value>> {
        let batches = self.context.sql(sql).await?.collect().await?;
        let mut writer = arrow_json::ArrayWriter::new(Vec::new());
        let references: Vec<_> = batches.iter().collect();
        writer.write_batches(&references)?;
        writer.finish()?;
        Ok(serde_json::from_slice(&writer.into_inner())?)
    }
}

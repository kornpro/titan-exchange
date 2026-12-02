//! Bounded-memory fixture generator. Writes closed partitions before publishing a dataset.
use anyhow::{Result, ensure};
use datafusion::arrow::{
    array::{ArrayRef, Decimal128Array, StringArray},
    record_batch::RecordBatch,
};
use parquet::{arrow::ArrowWriter, basic::Compression, file::properties::WriterProperties};
use std::{
    fs::{self, File},
    io::{BufWriter, Write},
    path::Path,
    sync::Arc,
};

fn main() -> Result<()> {
    let args: Vec<String> = std::env::args().collect();
    ensure!(
        args.len() == 4,
        "usage: sample-generator OUTPUT_DIRECTORY ROWS csv|parquet"
    );
    let output = Path::new(&args[1]);
    let rows: usize = args[2].parse()?;
    let format = &args[3];
    ensure!((1..=20_000_000).contains(&rows), "rows must be 1..20000000");
    ensure!(
        matches!(format.as_str(), "csv" | "parquet"),
        "unsupported format"
    );
    ensure!(
        !output.exists(),
        "dataset already exists; choose a new name"
    );
    let staging = output.with_file_name(format!(
        ".{}.partial-{}",
        output.file_name().unwrap().to_string_lossy(),
        std::process::id()
    ));
    fs::create_dir(&staging)?;
    // Publish the dataset directory only after every partition has been closed and synced.
    for (part, start) in (0..rows).step_by(100_000).enumerate() {
        let end = (start + 100_000).min(rows);
        let path = staging.join(format!("part-{part:05}.{format}"));
        match format.as_str() {
            "csv" => {
                let mut writer = BufWriter::new(File::create(&path)?);
                writeln!(writer, "trade_id,market,quote_amount,fee")?;
                for index in start..end {
                    let market = if index % 2 == 0 { "BTC-KRW" } else { "ETH-KRW" };
                    writeln!(writer, "trade-{index},{market},100.10000000,0.10000000")?;
                }
                writer.flush()?;
                writer.get_ref().sync_all()?;
            }
            _ => {
                let schema = Arc::new(market_analysis::trade_schema());
                let properties = WriterProperties::builder()
                    .set_compression(Compression::SNAPPY)
                    .set_max_row_group_row_count(Some(50_000))
                    .build();
                let mut writer =
                    ArrowWriter::try_new(File::create(&path)?, schema.clone(), Some(properties))?;
                for first in (start..end).step_by(10_000) {
                    let last = (first + 10_000).min(end);
                    let count = last - first;
                    let ids =
                        StringArray::from_iter_values((first..last).map(|i| format!("trade-{i}")));
                    let markets = StringArray::from_iter_values(
                        (first..last).map(|i| if i % 2 == 0 { "BTC-KRW" } else { "ETH-KRW" }),
                    );
                    let amount = Decimal128Array::from(vec![10_010_000_000i128; count])
                        .with_precision_and_scale(30, 8)?;
                    let fee = Decimal128Array::from(vec![10_000_000i128; count])
                        .with_precision_and_scale(30, 8)?;
                    let columns: Vec<ArrayRef> = vec![
                        Arc::new(ids),
                        Arc::new(markets),
                        Arc::new(amount),
                        Arc::new(fee),
                    ];
                    writer.write(&RecordBatch::try_new(schema.clone(), columns)?)?;
                }
                writer.close()?;
                File::open(&path)?.sync_all()?;
            }
        }
    }
    File::open(&staging)?.sync_all()?;
    fs::rename(&staging, output)?;
    File::open(output.parent().unwrap())?.sync_all()?;
    println!(
        "generated {rows} rows in {} ({format}); submit only this completed dataset",
        output.display()
    );
    Ok(())
}

//! Durable, domain-independent job state and small JSON results in one SQLite transaction.
//! One owner process calls recover_interrupted on startup. No distributed lease claims.
use anyhow::{Result, ensure};
use rusqlite::{Connection, OptionalExtension, params};
use serde::Serialize;
use serde_json::Value;
use std::{path::Path, sync::Mutex, time::Duration};

#[derive(Debug, Serialize)]
pub struct Job {
    pub sequence: i64,
    pub id: String,
    pub request_id: String,
    pub dataset: String,
    pub format: String,
    pub snapshot: String,
    pub status: String,
    pub attempts: i64,
    pub created_at: String,
    pub updated_at: String,
    pub error: Option<String>,
}

const COLUMNS: &str =
    "sequence,id,request_id,dataset,format,snapshot,status,attempts,created_at,updated_at,error";

fn read_job(row: &rusqlite::Row<'_>) -> rusqlite::Result<Job> {
    Ok(Job {
        sequence: row.get(0)?,
        id: row.get(1)?,
        request_id: row.get(2)?,
        dataset: row.get(3)?,
        format: row.get(4)?,
        snapshot: row.get(5)?,
        status: row.get(6)?,
        attempts: row.get(7)?,
        created_at: row.get(8)?,
        updated_at: row.get(9)?,
        error: row.get(10)?,
    })
}

pub struct JobStore {
    connection: Mutex<Connection>,
}

impl JobStore {
    pub fn open(path: &Path) -> Result<Self> {
        let connection = Connection::open(path)?;
        connection.busy_timeout(Duration::from_secs(5))?;
        connection.execute_batch(include_str!("schema.sql"))?;
        Ok(Self {
            connection: Mutex::new(connection),
        })
    }

    pub fn find_request(&self, request_id: &str) -> Result<Option<Job>> {
        let db = self.connection.lock().unwrap();
        Ok(db
            .query_row(
                &format!("SELECT {COLUMNS} FROM jobs WHERE request_id=?1"),
                [request_id],
                read_job,
            )
            .optional()?)
    }

    pub fn get(&self, id: &str) -> Result<Option<Job>> {
        let db = self.connection.lock().unwrap();
        Ok(db
            .query_row(
                &format!("SELECT {COLUMNS} FROM jobs WHERE id=?1"),
                [id],
                read_job,
            )
            .optional()?)
    }

    pub fn list(&self, before: i64, limit: i64) -> Result<Vec<Job>> {
        let db = self.connection.lock().unwrap();
        let mut statement = db.prepare(&format!(
            "SELECT {COLUMNS} FROM jobs WHERE sequence < ?1 ORDER BY sequence DESC LIMIT ?2"
        ))?;
        Ok(statement
            .query_map(params![before, limit], read_job)?
            .collect::<rusqlite::Result<Vec<_>>>()?)
    }

    pub fn pending(&self) -> Result<i64> {
        Ok(self.connection.lock().unwrap().query_row(
            "SELECT COUNT(*) FROM jobs WHERE status IN ('QUEUED','RUNNING')",
            [],
            |r| r.get(0),
        )?)
    }

    pub fn enqueue(
        &self,
        id: &str,
        key: &str,
        dataset: &str,
        format: &str,
        snapshot: &str,
    ) -> Result<()> {
        let mut db = self.connection.lock().unwrap();
        let tx = db.transaction()?;
        let pending: i64 = tx.query_row(
            "SELECT COUNT(*) FROM jobs WHERE status IN ('QUEUED','RUNNING')",
            [],
            |r| r.get(0),
        )?;
        ensure!(pending < 100, "queue limit reached");
        tx.execute("INSERT INTO jobs(id,request_id,dataset,format,snapshot,status) VALUES(?1,?2,?3,?4,?5,'QUEUED')", params![id,key,dataset,format,snapshot])?;
        tx.commit()?;
        Ok(())
    }

    /// FIFO claim is atomic. The process lock held by the API enforces one owner.
    pub fn claim(&self) -> Result<Option<Job>> {
        let mut db = self.connection.lock().unwrap();
        let tx = db.transaction()?;
        let job = tx
            .query_row(
                &format!(
                    "SELECT {COLUMNS} FROM jobs WHERE status='QUEUED' ORDER BY sequence LIMIT 1"
                ),
                [],
                read_job,
            )
            .optional()?;
        let Some(job) = job else {
            return Ok(None);
        };
        tx.execute("UPDATE jobs SET status='RUNNING',attempts=attempts+1,updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now'),error=NULL WHERE id=?1 AND status='QUEUED'", [&job.id])?;
        tx.commit()?;
        drop(db);
        self.get(&job.id)
    }

    /// A single durable commit publishes both status and the result. Never write SUCCEEDED first.
    pub fn succeed(&self, id: &str, result: &Value) -> Result<()> {
        let encoded = serde_json::to_string(result)?;
        ensure!(encoded.len() <= 4 * 1024 * 1024, "result exceeds 4 MiB");
        let db = self.connection.lock().unwrap();
        let changed = db.execute("UPDATE jobs SET status='SUCCEEDED',result=?2,error=NULL,updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id=?1 AND status='RUNNING'", params![id,encoded])?;
        ensure!(changed == 1, "job was not running");
        Ok(())
    }

    pub fn fail(&self, id: &str, error: &str) -> Result<()> {
        let message: String = error.chars().take(2000).collect();
        self.connection.lock().unwrap().execute("UPDATE jobs SET status='FAILED',error=?2,updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id=?1 AND status='RUNNING'", params![id,message])?;
        Ok(())
    }

    pub fn retry(&self, id: &str) -> Result<bool> {
        let mut db = self.connection.lock().unwrap();
        let tx = db.transaction()?;
        let pending: i64 = tx.query_row(
            "SELECT COUNT(*) FROM jobs WHERE status IN ('QUEUED','RUNNING')",
            [],
            |r| r.get(0),
        )?;
        ensure!(pending < 100, "queue limit reached");
        let changed = tx.execute("UPDATE jobs SET status='QUEUED',error=NULL,updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id=?1 AND status IN ('FAILED','INTERRUPTED') AND attempts<3", [id])?;
        tx.commit()?;
        Ok(changed == 1)
    }

    pub fn result(&self, id: &str) -> Result<Option<Value>> {
        let encoded: Option<String> = self
            .connection
            .lock()
            .unwrap()
            .query_row(
                "SELECT result FROM jobs WHERE id=?1 AND status='SUCCEEDED'",
                [id],
                |r| r.get(0),
            )
            .optional()?;
        encoded
            .map(|value| serde_json::from_str(&value).map_err(Into::into))
            .transpose()
    }

    pub fn recover_interrupted(&self) -> Result<usize> {
        Ok(self.connection.lock().unwrap().execute("UPDATE jobs SET status='INTERRUPTED',error='API stopped before result commit; review then retry',updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE status='RUNNING'", [])?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn persisted_result_recovery_and_retry_are_consistent() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let path = dir.path().join("jobs.db");
        {
            let store = JobStore::open(&path)?;
            store.enqueue("done", "k1", "demo", "csv", "/s/1")?;
            assert!(
                store
                    .enqueue("duplicate", "k1", "demo", "csv", "/s/2")
                    .is_err()
            );
            store.claim()?;
            store.succeed("done", &serde_json::json!({"total":"0.30000000"}))?;
            store.enqueue("lost", "k2", "demo", "csv", "/s/2")?;
            store.claim()?;
            store.enqueue("waiting", "k3", "demo", "csv", "/s/3")?;
        }
        let store = JobStore::open(&path)?;
        assert_eq!(store.recover_interrupted()?, 1);
        assert_eq!(store.result("done")?.unwrap()["total"], "0.30000000");
        assert!(store.result("lost")?.is_none());
        assert_eq!(store.get("waiting")?.unwrap().status, "QUEUED");
        assert!(store.retry("lost")?);
        assert!(!store.retry("done")?);
        assert_eq!(store.claim()?.unwrap().id, "lost");
        let page = store.list(i64::MAX, 2)?;
        assert_eq!(page.len(), 2);
        assert_eq!(store.list(page[1].sequence, 2)?.len(), 1);
        Ok(())
    }
}

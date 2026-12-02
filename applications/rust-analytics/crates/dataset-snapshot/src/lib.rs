//! Bounded file copies with SHA-256 manifests. No trade schema or database dependency.
use anyhow::{Result, ensure};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File},
    io::{Read, Write},
    path::Path,
};

#[derive(Serialize, Deserialize)]
pub struct Entry {
    pub name: String,
    pub bytes: u64,
    pub sha256: String,
}
#[derive(Serialize, Deserialize)]
pub struct Manifest {
    pub format: String,
    pub files: Vec<Entry>,
    pub bytes: u64,
}

pub fn valid_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 64
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// Input must be a closed, immutable dataset. Metadata checks catch ordinary concurrent edits;
/// they are not a transactional snapshot of an actively-written external directory.
pub fn capture(
    source: &Path,
    root: &Path,
    id: &str,
    format: &str,
    max_bytes: u64,
) -> Result<String> {
    ensure!(valid_name(id), "invalid snapshot id");
    ensure!(matches!(format, "csv" | "parquet"), "unsupported format");
    ensure!(
        fs::symlink_metadata(source)?.is_dir(),
        "input must be a real directory, not a symlink"
    );
    let mut files = Vec::new();
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let path = entry.path();
        ensure!(
            entry.file_type()?.is_file(),
            "input may contain only regular data files"
        );
        ensure!(
            path.extension().and_then(|v| v.to_str()) == Some(format),
            "mixed or unsupported input files"
        );
        files.push(path);
        ensure!(files.len() <= 4096, "maximum 4096 files per dataset");
    }
    files.sort();
    ensure!(!files.is_empty(), "empty dataset");
    let initial: Vec<_> = files
        .iter()
        .map(fs::metadata)
        .collect::<std::io::Result<_>>()?;
    let total = initial.iter().try_fold(0u64, |sum, m| {
        sum.checked_add(m.len())
            .ok_or_else(|| anyhow::anyhow!("input size overflow"))
    })?;
    ensure!(total <= max_bytes, "input exceeds snapshot byte limit");
    ensure!(
        fs2::available_space(root)? >= total.saturating_add(512 * 1024 * 1024),
        "not enough snapshot space (512 MiB reserve)"
    );
    let temporary = root.join(format!(".{id}.partial"));
    let destination = root.join(id);
    fs::create_dir(&temporary)?;
    let result = (|| -> Result<String> {
        let mut manifest = Manifest {
            format: format.into(),
            files: Vec::new(),
            bytes: 0,
        };
        let data = temporary.join("data");
        fs::create_dir(&data)?;
        for path in &files {
            let name = path
                .file_name()
                .unwrap()
                .to_str()
                .ok_or_else(|| anyhow::anyhow!("non UTF-8 filename"))?;
            let mut input = File::open(path)?;
            let mut output = File::create(data.join(name))?;
            let mut hash = Sha256::new();
            let mut buffer = vec![0u8; 1024 * 1024];
            let mut bytes = 0u64;
            loop {
                let count = input.read(&mut buffer)?;
                if count == 0 {
                    break;
                }
                manifest.bytes += count as u64;
                ensure!(manifest.bytes <= max_bytes, "input grew beyond byte limit");
                output.write_all(&buffer[..count])?;
                hash.update(&buffer[..count]);
                bytes += count as u64;
            }
            output.sync_all()?;
            manifest.files.push(Entry {
                name: name.into(),
                bytes,
                sha256: format!("{:x}", hash.finalize()),
            });
        }
        for (path, before) in files.iter().zip(initial.iter()) {
            let after = fs::symlink_metadata(path)?;
            ensure!(
                after.is_file()
                    && before.len() == after.len()
                    && before.modified()? == after.modified()?,
                "input changed during capture"
            );
        }
        ensure!(
            fs::read_dir(source)?.count() == files.len(),
            "input file set changed during capture"
        );
        let mut output = File::create(temporary.join("manifest.json"))?;
        output.write_all(&serde_json::to_vec_pretty(&manifest)?)?;
        output.sync_all()?;
        File::open(&data)?.sync_all()?;
        File::open(&temporary)?.sync_all()?;
        fs::rename(&temporary, &destination)?;
        File::open(root)?.sync_all()?;
        Ok(destination.to_string_lossy().into_owned())
    })();
    if result.is_err() {
        let _ = fs::remove_dir_all(&temporary);
    }
    result
}

/// Recheck retained input before each attempt; reject tampering or incomplete snapshots.
pub fn verify(snapshot: &Path) -> Result<Manifest> {
    let manifest: Manifest = serde_json::from_reader(File::open(snapshot.join("manifest.json"))?)?;
    for entry in &manifest.files {
        ensure!(
            Path::new(&entry.name).components().count() == 1,
            "invalid manifest filename"
        );
        let path = snapshot.join("data").join(&entry.name);
        ensure!(
            fs::symlink_metadata(&path)?.is_file(),
            "snapshot is not a regular file"
        );
        let mut file = File::open(path)?;
        let mut hash = Sha256::new();
        let mut buffer = vec![0u8; 1024 * 1024];
        let mut bytes = 0u64;
        loop {
            let n = file.read(&mut buffer)?;
            if n == 0 {
                break;
            }
            hash.update(&buffer[..n]);
            bytes += n as u64;
        }
        ensure!(
            bytes == entry.bytes && format!("{:x}", hash.finalize()) == entry.sha256,
            "snapshot checksum mismatch"
        );
    }
    ensure!(
        fs::read_dir(snapshot.join("data"))?.count() == manifest.files.len(),
        "unexpected snapshot files"
    );
    Ok(manifest)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn snapshot_survives_original_change_and_detects_tampering() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let source = dir.path().join("source");
        fs::create_dir(&source)?;
        fs::write(source.join("a.csv"), "original")?;
        let saved = capture(&source, dir.path(), "job1", "csv", 100)?;
        fs::write(source.join("a.csv"), "changed")?;
        verify(Path::new(&saved))?;
        fs::write(Path::new(&saved).join("data/a.csv"), "tampered")?;
        assert!(verify(Path::new(&saved)).is_err());
        assert!(capture(&source, dir.path(), "job2", "csv", 1).is_err());
        assert!(!valid_name("../escape"));
        Ok(())
    }
}

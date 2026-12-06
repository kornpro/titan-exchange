"""Portable backup files and validation. No Docker or exchange-domain dependencies."""
import hashlib
from contextlib import closing
import json
from pathlib import Path, PurePosixPath
import shutil
import sqlite3
import tarfile

VERSION = 1


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(chunk)
    return value.hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def extract(archive, destination):
    """Only directories and regular files; never follow archive links or parent paths."""
    destination.mkdir()
    with tarfile.open(fileobj=archive) as source:
        for member in source:
            parts = PurePosixPath(member.name).parts
            require(not member.name.startswith('/') and '..' not in parts, 'unsafe archive path')
            require(member.isdir() or member.isfile(), 'archive links/special files are not allowed')
            target = destination.joinpath(*parts)
            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                with source.extractfile(member) as incoming, target.open('xb') as outgoing:
                    shutil.copyfileobj(incoming, outgoing, 1024 * 1024)


def inventory(root):
    files = {}
    for folder in ('state', 'snapshots', 'data'):
        base = root / folder
        require(base.is_dir() and not base.is_symlink(), f'missing directory: {folder}')
        for path in sorted(base.rglob('*')):
            require(not path.is_symlink(), f'links are not supported: {path}')
            if path.is_dir():
                continue
            require(path.is_file(), f'not a regular file: {path}')
            files[path.relative_to(root).as_posix()] = {'bytes': path.stat().st_size, 'sha256': digest(path)}
    return files


def database_rows(root):
    db = root / 'state/jobs.db'
    require(db.is_file(), 'jobs.db is missing')
    # immutable is safe here: the backup normalizes SQLite to a standalone closed DB.
    with closing(sqlite3.connect(db.resolve().as_uri() + '?immutable=1', uri=True)) as connection:
        require(connection.execute('PRAGMA integrity_check').fetchone()[0] == 'ok', 'SQLite integrity failed')
        connection.row_factory = sqlite3.Row
        for row in connection.execute('SELECT * FROM jobs ORDER BY sequence'):
            yield dict(row)


def validate_snapshots(root, rows):
    count = 0
    for job in rows:
        count += 1
        require(job['snapshot'] == '/snapshots/' + job['id'], 'unsupported snapshot path')
        require('/' not in job['id'] and job['id'] not in ('.', '..'), 'invalid job id')
        snapshot = root / 'snapshots' / job['id']
        manifest = json.loads((snapshot / 'manifest.json').read_text())
        require(manifest['format'] == job['format'], 'snapshot format mismatch')
        expected = set()
        total = 0
        for entry in manifest['files']:
            name = entry['name']
            require(name not in ('', '.', '..') and '/' not in name and '\\' not in name, 'invalid data filename')
            require(name not in expected, 'duplicate snapshot entry')
            expected.add(name)
            file = snapshot / 'data' / name
            require(file.is_file() and not file.is_symlink(), 'snapshot input missing')
            require(file.stat().st_size == entry['bytes'] and digest(file) == entry['sha256'], 'snapshot checksum mismatch')
            total += entry['bytes']
        require({p.name for p in (snapshot / 'data').iterdir()} == expected, 'snapshot file set mismatch')
        require(total == manifest['bytes'], 'snapshot total mismatch')
        if job['status'] == 'SUCCEEDED':
            require(job['result'] is not None, 'successful result missing')
            json.loads(job['result'])
    return count


def normalize_database(root):
    source_path = root / 'state/jobs.db'
    require(source_path.is_file(), 'source jobs.db missing; refusing empty backup')
    normalized = root / 'state/normalized.db'
    with closing(sqlite3.connect(source_path)) as source, closing(sqlite3.connect(normalized)) as target:
        source.backup(target)
        require(target.execute('PRAGMA integrity_check').fetchone()[0] == 'ok', 'SQLite integrity failed')
        target.execute('PRAGMA journal_mode=DELETE')
    # WAL belongs to the old copied database, not to the standalone normalized copy.
    for suffix in ('-wal', '-shm'):
        Path(str(source_path) + suffix).unlink(missing_ok=True)
    normalized.replace(source_path)
    (root / 'state/owner.lock').unlink(missing_ok=True)


def verify(root):
    require(not root.is_symlink(), 'backup root must not be a symlink')
    manifest = json.loads((root / 'backup.json').read_text())
    require(manifest['version'] == VERSION and manifest['complete'] is True, 'unsupported or incomplete backup')
    require(inventory(root) == manifest['files'], 'backup file list/size/SHA-256 mismatch')
    count = validate_snapshots(root, database_rows(root))
    require(count == manifest['jobs'], 'job count mismatch')
    return manifest, database_rows(root)

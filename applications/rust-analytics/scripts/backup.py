"""Cold backup, portable verification and non-overwriting isolated restore."""
import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import fcntl
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import uuid

from backup_files import VERSION, database_rows, extract, inventory, normalize_database, require, verify
import keep_awake

ROOT = Path(__file__).resolve().parents[1]
COMPOSE = ['docker', 'compose', '-f', str(ROOT / 'compose.yaml')]
VOLUMES = {'state': 'titan-rust-analytics_state', 'snapshots': 'titan-rust-analytics_snapshots'}


def command(args, **kwargs):
    return subprocess.check_output(args, text=True, timeout=kwargs.pop('timeout', 120), **kwargs).strip()


@contextmanager
def exclusive_operation():
    (ROOT / '.runtime').mkdir(exist_ok=True)
    with (ROOT / '.runtime/backup.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def new_target(path):
    path = path.absolute()
    require(not path.exists() and not path.is_symlink(), 'destination already exists; choose a new name')
    require(path.parent.is_dir(), 'create the parent directory first')
    # Prevent recursive copies and accidental inclusion in the tracked application tree.
    require(ROOT not in path.resolve().parents, 'destination must be outside the Rust application directory')
    return path


def copy_volume(volume, folder, image):
    command(['docker', 'volume', 'inspect', volume])
    require(not command(['docker', 'ps', '-q', '--filter', 'volume=' + volume]), 'volume still in use: ' + volume)
    with tempfile.TemporaryFile() as archive:
        subprocess.run(['docker', 'run', '--rm', '--network', 'none', '--user', '0:0',
                        '--mount', f'type=volume,src={volume},dst=/source,readonly', image,
                        'tar', '-cf', '-', '-C', '/source', '.'], stdout=archive, check=True, timeout=3600)
        archive.seek(0)
        extract(archive, folder)


def backup(destination):
    destination = new_target(destination)
    ids = command(COMPOSE + ['ps', '-a', '-q']).splitlines()
    require(ids, 'no source containers; start the app once before backing it up')
    containers = json.loads(command(['docker', 'inspect', *ids]))
    api = next((c for c in containers if c['Config']['Labels'].get('com.docker.compose.service') == 'api'), None)
    require(api is not None, 'source API container is missing')
    for folder, volume in VOLUMES.items():
        require(any(m.get('Name') == volume and m['Destination'] == '/' + folder for m in api['Mounts']),
                'unexpected API storage mounts')
    image = api['Image']
    active = [c['Config']['Labels']['com.docker.compose.service'] for c in containers if c['State']['Running']]
    require(all(not c['State']['Paused'] and not c['State']['Restarting'] for c in containers), 'source is paused/restarting; resolve its state first')
    was_awake = bool(keep_awake.request('status'))
    partial = destination.with_name(destination.name + '.partial-' + uuid.uuid4().hex[:8])
    partial.mkdir(mode=0o700)
    complete = False
    try:
        print('Stopping only Rust analytics; existing volumes will be preserved.', flush=True)
        command([os.sys.executable, str(ROOT / 'scripts/keep_awake.py'), 'stop'])
        command(COMPOSE + ['stop', '--timeout', '120'], timeout=180)
        states = json.loads(command(['docker', 'inspect', *ids]))
        require(all(not c['State']['Running'] for c in states), 'source did not stop')
        for folder, volume in VOLUMES.items():
            copy_volume(volume, partial / folder, image)
        # Refuse links before copying original inputs as well as retained snapshots.
        require(not (ROOT / 'data').is_symlink(), 'input root must not be a symlink')
        for p in (ROOT / 'data').rglob('*'):
            require(not p.is_symlink(), 'input directory contains a symlink')
        shutil.copytree(ROOT / 'data', partial / 'data')
        normalize_database(partial)
        job_count = sum(1 for _ in database_rows(partial))
        manifest = {'version': VERSION, 'complete': True, 'created_at': datetime.now(timezone.utc).isoformat(),
                    'source_commit': command(['git', '-C', str(ROOT), 'rev-parse', 'HEAD']),
                    'runtime_image_id': image, 'jobs': job_count, 'files': inventory(partial)}
        (partial / 'backup.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
        verify(partial)
        # Ensure file data is flushed before publishing the final directory name.
        for file in partial.rglob('*'):
            if file.is_file():
                with file.open('rb') as stream:
                    os.fsync(stream.fileno())
        partial.rename(destination)
        complete = True
        print(f'BACKUP VERIFIED: {destination}; jobs={job_count}', flush=True)
    finally:
        # Restart only containers that were running before this operation.
        if active:
            command(COMPOSE + ['start', '--wait', '--wait-timeout', '180', *active], timeout=240)
        if was_awake:
            command([os.sys.executable, str(ROOT / 'scripts/keep_awake.py'), 'start'])
        if not complete:
            print(f'Backup failed. Incomplete data retained for inspection: {partial}', flush=True)


def write_restore_compose(destination):
    """Provide a runnable isolated cluster without changing the original Compose project."""
    config = json.loads(command(COMPOSE + ['config', '--format', 'json']))
    config['name'] = 'titan-rust-restored-' + uuid.uuid4().hex[:8]
    config['networks'] = {'analytics': {}}
    config.pop('volumes', None)
    for service_name, service in config['services'].items():
        service['user'] = f'{os.getuid()}:{os.getgid()}'
        service['image'] = 'titan-rust-analytics:local'
        for mount in service.get('volumes', []):
            folder = mount['target'].lstrip('/')
            require(folder in ('state', 'snapshots', 'data'), 'unexpected restore mount')
            mount.clear()
            mount.update(type='bind', source=str(destination / folder), target='/' + folder,
                         read_only=folder == 'data' or (folder == 'snapshots' and service_name != 'api'))
    config['services']['storage-init']['command'] = ['sh', '-ec', 'test -f /state/jobs.db']
    config['services']['api']['environment']['WORKER_ENABLED'] = '${WORKER_ENABLED:-false}'
    config['services']['api']['ports'] = ['127.0.0.1:${ANALYTICS_RESTORE_PORT:-0}:18080']
    (destination / 'compose.json').write_text(json.dumps(config, indent=2))
    print(f'Restored cluster is stopped. Review: {destination / "compose.json"}', flush=True)


def restore(source, destination):
    manifest, expected = verify(source)
    destination = new_target(destination)
    # No Docker action before the backup has passed every checksum and DB check.
    command(['docker', 'image', 'inspect', 'titan-rust-analytics:local'])
    needed = sum(f['bytes'] for f in manifest['files'].values())
    require(shutil.disk_usage(destination.parent).free >= needed + 512 * 1024 * 1024, 'not enough restore space (512 MiB reserve)')
    destination.mkdir(mode=0o700)
    for folder in ('state', 'snapshots', 'data'):
        shutil.copytree(source / folder, destination / folder)
    shutil.copy2(source / 'backup.json', destination / 'backup.json')
    verify(destination)
    # No scheduler, ports or network: this API only reads restored jobs/results.
    name = 'titan-restore-check-' + uuid.uuid4().hex[:12]
    uid = f'{os.getuid()}:{os.getgid()}'
    args = ['docker', 'run', '-d', '--name', name, '--network', 'none', '--user', uid,
            '--cpus', '1', '--memory', '512m', '-e', 'HTTP_ADDRESS=127.0.0.1:18080',
            '-e', 'STATE_ROOT=/state', '-e', 'SNAPSHOT_ROOT=/snapshots', '-e', 'DATA_ROOT=/data',
            '-e', 'BALLISTA_ENDPOINT=df://unused:50050', '-e', 'WORKER_ENABLED=false']
    for folder in ('state', 'snapshots', 'data'):
        args += ['--mount', f'type=bind,src={destination / folder},dst=/{folder}' + (',readonly' if folder != 'state' else '')]
    args += ['titan-rust-analytics:local', 'analytics-api']
    started = False
    try:
        command(args)
        started = True
        def get(path):
            return json.loads(command(['docker', 'exec', name, 'curl', '--max-time', '5', '-fsS',
                                       'http://127.0.0.1:18080' + path], stderr=subprocess.DEVNULL))
        for _ in range(60):
            try:
                get('/health')
                break
            except subprocess.SubprocessError:
                time.sleep(.5)
        else:
            raise RuntimeError('restored API failed to start')
        results = 0
        for row in expected:
            actual = get('/v1/jobs/' + row['id'])
            for key, value in actual.items():
                if key in ('status', 'updated_at', 'error') and row['status'] == 'RUNNING':
                    continue
                require(value == row[key], f'job changed: {row["id"]} {key}')
            require(actual['status'] == ('INTERRUPTED' if row['status'] == 'RUNNING' else row['status']), 'unexpected recovered status')
            if row['status'] == 'SUCCEEDED':
                require(get('/v1/jobs/' + row['id'] + '/result') == json.loads(row['result']), 'saved result mismatch')
                results += 1
        report = {'jobs_compared': manifest['jobs'], 'results_compared': results, 'verified_at': datetime.now(timezone.utc).isoformat(),
                  'source_backup': str(source.resolve()), 'source_image_id': manifest['runtime_image_id'],
                  'restore_image_id': command(['docker', 'inspect', name, '--format', '{{.Image}}']),
                  'calculation_replayed': False}
        (destination / 'restore-report.json').write_text(json.dumps(report, indent=2))

    finally:
        if started:
            command(['docker', 'rm', '-f', name])
    write_restore_compose(destination)
    print(f"RESTORE VERIFIED: {destination}; jobs={manifest['jobs']}; saved results={results}", flush=True)
    # API may recover RUNNING jobs. Preserve the original manifest as backup.json,
    # but restored runtime files are now live state, not the immutable source backup.


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['backup', 'verify-backup', 'restore'])
    parser.add_argument('source_or_destination', type=Path)
    parser.add_argument('restore_destination', type=Path, nargs='?')
    args = parser.parse_args()
    os.umask(0o077)
    with exclusive_operation():
        if args.action == 'backup':
            require(args.restore_destination is None, 'backup takes one destination')
            backup(args.source_or_destination)
        elif args.action == 'verify-backup':
            require(args.restore_destination is None, 'verify-backup takes one path')
            manifest, _ = verify(args.source_or_destination)
            print(f'BACKUP VERIFIED: {manifest["jobs"]} jobs; all file checksums and snapshots match')
        else:
            require(args.restore_destination is not None, 'restore requires a NEW destination directory')
            restore(args.source_or_destination, args.restore_destination)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        raise SystemExit(f'FAILED: {error}')

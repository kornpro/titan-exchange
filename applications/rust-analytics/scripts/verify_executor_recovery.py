"""Opt-in isolated heartbeat loss test. Never pauses the normal analytics project."""
import json
from pathlib import Path
import subprocess
import tempfile
import time
import uuid


def run():
    project = 'titan-heartbeat-test-' + uuid.uuid4().hex[:8]
    common = {'image': 'titan-rust-analytics:local', 'init': True, 'cpus': 1, 'mem_limit': '512m'}
    scheduler = dict(common, command=['scheduler', '--external-host', 'scheduler',
                                     '--executor-timeout-seconds', '12', '--expire-dead-executor-interval-seconds', '2'])
    services = {'scheduler': scheduler}
    for host in ('executor-1', 'executor-2'):
        services[host] = dict(common, restart='unless-stopped', command=[
            'executor', '--scheduler-host', 'scheduler', '--external-host', host,
            '--scheduler-connect-timeout-seconds', '60', '--executor-heartbeat-interval-seconds', '2',
            '--concurrent-tasks', '1', '--memory-pool-size', '128MiB'])
    with tempfile.TemporaryDirectory(prefix='titan-heartbeat-') as temp:
        config = Path(temp) / 'compose.json'
        config.write_text(json.dumps({'services': services}))
        command = ['docker', 'compose', '-p', project, '-f', str(config)]

        def compose(*args):
            return subprocess.check_output(command + list(args), text=True, stderr=subprocess.STDOUT, timeout=120)

        def entries():
            return json.loads(compose('exec', '-T', 'scheduler', 'curl', '--max-time', '3', '-fsS',
                                      'http://localhost:50050/api/executors'))

        def wait_for(predicate, seconds=90):
            deadline = time.monotonic() + seconds
            while time.monotonic() < deadline:
                try:
                    rows = entries()
                    if predicate(rows):
                        return rows
                except (subprocess.SubprocessError, ValueError):
                    pass
                time.sleep(2)
            raise AssertionError('Expected executor state not reached')

        paused = False
        try:
            compose('up', '-d')
            before = wait_for(lambda rows: len(rows) == 2)
            ids = {r['host']: r['id'] for r in before}
            print('Two isolated executors registered', flush=True)
            compose('pause', 'executor-1')
            paused = True
            wait_for(lambda rows: {r['host'] for r in rows} == {'executor-2'})
            print('Paused executor expired; other executor remains', flush=True)
            compose('unpause', 'executor-1')
            paused = False
            after = wait_for(lambda rows: len(rows) == 2 and any(
                r['host'] == 'executor-1' and r['id'] != ids['executor-1'] for r in rows))
            assert next(r['id'] for r in after if r['host'] == 'executor-2') == ids['executor-2']
            result = compose('exec', '-T', '-e', 'BALLISTA_ENDPOINT=df://scheduler:50050', 'scheduler', 'reuse')
            assert json.loads(result) == [{'total': 30}], result
            print('PASS: expired executor re-registered; peer unchanged; distributed SQL total=30', flush=True)
        finally:
            if paused:
                compose('unpause', 'executor-1')
            compose('down', '--timeout', '20')


if __name__ == '__main__':
    run()

"""Opt-in disruption of this application's API only. Run with no other active analysis jobs."""
import json
import os
import shutil
import subprocess
import time
import uuid
from pathlib import Path
from verify_jobs import call, wait

ROOT = Path(__file__).resolve().parents[1]
COMPOSE = ['docker', 'compose', '-f', str(ROOT / 'compose.yaml')]

def compose(*args, enabled=True):
    env = dict(os.environ, WORKER_ENABLED=str(enabled).lower())
    subprocess.run(COMPOSE + list(args), cwd=ROOT, env=env, check=True, stdout=subprocess.DEVNULL)

def api_ready():
    for _ in range(100):
        try:
            call('/health')
            return
        except Exception:
            time.sleep(0.1)
    raise AssertionError('API did not recover')

def main():
    active = call('/v1/jobs?limit=100')['jobs']
    assert not any(j['status'] in ('RUNNING','QUEUED') for j in active), 'Finish existing jobs before this disruptive check'
    name = 'verify-' + uuid.uuid4().hex
    source = ROOT / 'data' / name
    shutil.copytree(ROOT / 'data/demo', source)
    completed = call('/v1/jobs', {'request_id':str(uuid.uuid4()),'dataset':'demo','format':'csv'}, 202)
    original = wait(completed['id'])
    try:
        compose('up','-d','--no-deps','--wait','api', enabled=False)
        pending = call('/v1/jobs', {'request_id':str(uuid.uuid4()),'dataset':name,'format':'csv'}, 202)
        assert call('/v1/jobs/'+pending['id'])['status'] == 'QUEUED'
        call('/v1/jobs/'+pending['id']+'/result', expected=409)
        # Change original only after acceptance; retained snapshot must still yield the old result.
        for file in source.glob('*.csv'):
            file.write_text('trade_id,market,quote_amount,fee\nchanged,BTC-KRW,999,1\n')
        compose('up','-d','--no-deps','--wait','api')
        retained = wait(pending['id'])
        assert retained['markets'] == original['markets'], retained
        assert call('/v1/jobs/'+completed['id']+'/result') == original

        # Real forced shutdown during a one-million-row query, not a forged SQLite state.
        target = call('/v1/jobs', {'request_id':str(uuid.uuid4()),'dataset':'generated-million','format':'parquet'},202)
        deadline = time.monotonic()+30
        while time.monotonic()<deadline:
            state = call('/v1/jobs/'+target['id'])['status']
            if state=='RUNNING':
                break
            assert state=='QUEUED', state
            time.sleep(0.02)
        else:
            raise AssertionError('job was not claimed')
        compose('kill','-s','SIGKILL','api')
        compose('up','-d','--no-deps','--wait','api')
        api_ready()
        recovered = call('/v1/jobs/'+target['id'])
        assert recovered['status']=='INTERRUPTED', recovered
        call('/v1/jobs/'+target['id']+'/result', expected=409)
        call('/v1/jobs/'+target['id']+'/retry',{},202)
        result=wait(target['id'])
        assert sum(row['trade_count'] for row in result['markets'])==1000000, result
        assert call('/v1/jobs/'+target['id'])['attempts']==2
        assert call('/v1/jobs/'+completed['id']+'/result')==original
        print('PASS: QUEUED survives restart, original changes do not affect snapshot, completed result persists, real SIGKILL -> INTERRUPTED -> retry -> SUCCEEDED')
    finally:
        compose('up','-d','--no-deps','--wait','api')
        shutil.rmtree(source)

if __name__=='__main__':
    main()

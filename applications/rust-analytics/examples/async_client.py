"""Submit once, poll by ID, then read the persisted result. Standard library only."""
import json
import time
import uuid
import urllib.request

base = 'http://127.0.0.1:18080'

def request(path, body=None):
    data = None if body is None else json.dumps(body).encode()
    call = urllib.request.Request(base + path, data=data, headers={'Content-Type': 'application/json'})
    with urllib.request.urlopen(call, timeout=180) as response:
        return json.load(response)

# Keep this request_id if the POST response is lost. Reusing it returns the same job.
key = str(uuid.uuid4())
print('request_id:', key)
job = request('/v1/jobs', {'request_id': key, 'dataset': 'demo', 'format': 'csv'})
print('job_id:', job['id'])
while job['status'] in ('QUEUED', 'RUNNING'):
    time.sleep(1)
    job = request('/v1/jobs/' + job['id'])
if job['status'] != 'SUCCEEDED':
    raise SystemExit(job)
print(json.dumps(request('/v1/jobs/' + job['id'] + '/result'), indent=2))

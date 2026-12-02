"""Real HTTP checks against the isolated sample app. Never touches exchange data."""
import json
import os
import shutil
import tempfile
import urllib.error
import urllib.request
from pathlib import Path

root = Path(__file__).resolve().parents[1]
base = 'http://127.0.0.1:' + os.environ.get('ANALYTICS_PORT', '18080')

def report(dataset, expected_status):
    request = urllib.request.Request(base + '/v1/reports/market-summary',
        data=json.dumps({'dataset': dataset}).encode(),
        headers={'Content-Type': 'application/json'})
    try:
        with urllib.request.urlopen(request, timeout=130) as response:
            status, body = response.status, json.load(response)
    except urllib.error.HTTPError as error:
        status, body = error.code, json.load(error)
    assert status == expected_status, (dataset, status, body)
    return body

report('../secrets', 400)
report('not-present-dataset', 404)
fixture = Path(tempfile.mkdtemp(prefix='verify-', dir=root / 'data'))
try:
    (fixture / 'input.csv').write_text('trade_id,market,quote_amount,fee\nsame,BTC-KRW,10.00,0.10\nsame,BTC-KRW,20.00,0.20\n')
    report(fixture.name, 422)
    # Change only after the previous request finished; input is immutable during a report.
    (fixture / 'input.csv').write_text('trade_id,market,quote_amount,fee\nnegative,BTC-KRW,-1.00,0.10\n')
    report(fixture.name, 422)
finally:
    shutil.rmtree(fixture)
report('demo', 200)
print('PASS: HTTP path rejection, missing input, duplicate ID, negative amount, recovery to valid report')

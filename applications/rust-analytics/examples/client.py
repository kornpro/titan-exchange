"""Copy this HTTP contract into any project; no exchange dependencies."""
import json
import urllib.request

request = urllib.request.Request(
    'http://127.0.0.1:18080/v1/reports/market-summary',
    data=json.dumps({'dataset': 'demo'}).encode(),
    headers={'Content-Type': 'application/json'},
)
with urllib.request.urlopen(request, timeout=130) as response:
    print(json.dumps(json.load(response), ensure_ascii=False, indent=2))

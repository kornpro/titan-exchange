"""Check actual workers, not merely the length of a registration list."""
import time

HOSTS = ('executor-1', 'executor-2')
MAX_AGE_SECONDS = 180


def check(payload, now=None):
    now = time.time() if now is None else now
    entries = payload if isinstance(payload, list) else payload.get('executors', [])
    messages = []
    healthy = True
    for host in HOSTS:
        seen = [row.get('last_seen') for row in entries if row.get('host') == host]
        seen = [value for value in seen if isinstance(value, (float, int)) and not isinstance(value, bool)]
        age = now - max(seen) / 1000 if seen else None
        valid = age is not None and -5 <= age < MAX_AGE_SECONDS
        healthy = healthy and valid
        detail = 'missing' if age is None else f'heartbeat age={age:.1f}s'
        messages.append(f'{host}: {"ready" if valid else "NOT READY"}; {detail}')
    return healthy, messages

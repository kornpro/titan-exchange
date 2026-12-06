"""Validate numeric output as Decimal, never binary floating point."""
import json
import sys
from decimal import Decimal
from pathlib import Path

if sys.argv[1] == '--executors':
    payload = json.loads(Path(sys.argv[2]).read_text())
    from executor_health import check
    healthy, messages = check(payload)
    print('\n'.join(messages))
    if not healthy:
        raise SystemExit('Waiting for fresh heartbeats from both expected executors')

else:
    payload = json.loads(Path(sys.argv[1]).read_text())
    rows = {row['market']: row for row in payload['markets']}
    expected = {'BTC-KRW': ('150.30000000', '0.15000000'), 'ETH-KRW': ('500.00000000', '0.50000000')}
    assert set(rows) == set(expected), payload
    for market, (amount, fee) in expected.items():
        assert rows[market]['trade_count'] == 2, rows
        assert Decimal(rows[market]['quote_amount']) == Decimal(amount), rows
        assert Decimal(rows[market]['fee']) == Decimal(fee), rows
    print('PASS: actual Ballista report, two markets, exact decimal totals')

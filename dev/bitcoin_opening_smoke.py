#!/usr/bin/env python3
"""격리 DB·노드에서 시작 자금 저장·권한·중복·동시성·실제 대사 반영을 확인합니다."""
from bitcoin_deposit_smoke import main

if __name__ == '__main__':
    main(['BitcoinOpeningDatabaseTest', 'BitcoinWalletCheckDatabaseTest', 'BitcoinWalletScheduleDatabaseTest'])

#!/usr/bin/env python3
"""별도 노드·지갑·DB에서 초기 자금과 내부 청산 잔고 대사를 확인합니다."""
from bitcoin_deposit_smoke import main

if __name__ == '__main__':
    main(['BitcoinWalletCheckDatabaseTest', 'BitcoinWalletScheduleDatabaseTest', 'OperationalAlertDatabaseTest'])

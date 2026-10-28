#!/usr/bin/env python3
"""격리된 실제 노드·DB에서 출금 서명 보관·재전파·정산과 SIM 회귀를 확인합니다."""
from bitcoin_deposit_smoke import main

if __name__ == '__main__':
    main(['BitcoinWithdrawalDatabaseTest', 'WithdrawalDatabaseTest', 'WithdrawalTransferDatabaseTest', 'TransferCheckDatabaseTest'])

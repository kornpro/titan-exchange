#!/usr/bin/env python3
"""전용 로컬 Bitcoin Core regtest 시작/종료. 기존 지갑·체인 디렉터리는 사용하지 않습니다."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import time

ROOT = Path(__file__).resolve().parents[1]
DOWNLOAD = ROOT / 'dev/runtime/bitcoin-download'
DATA = ROOT / 'dev/runtime/bitcoin-regtest'
BIN = DOWNLOAD / 'bitcoin-30.2/bin'


def cli(*args):
    return subprocess.run([str(BIN / 'bitcoin-cli'), '-regtest', '-datadir=' + str(DATA),
                           '-rpcport=18453', *args], text=True, capture_output=True, check=True).stdout.strip()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['start', 'stop', 'status'])
    action = parser.parse_args().action
    if action != 'start':
        print(cli('stop' if action == 'stop' else 'getblockchaininfo'))
        return
    archive = DOWNLOAD / 'bitcoin.tar.gz'
    expected = next(line.split()[0] for line in (DOWNLOAD / 'SHA256SUMS').read_text().splitlines()
                    if line.endswith(' bitcoin-30.2-arm64-apple-darwin.tar.gz'))
    if hashlib.sha256(archive.read_bytes()).hexdigest() != expected:
        raise RuntimeError('공식 배포 체크섬이 일치하지 않습니다.')
    if not BIN.exists():
        subprocess.run(['tar', '-xzf', str(archive), '-C', str(DOWNLOAD)], check=True)
    DATA.mkdir(parents=True, exist_ok=True)
    os.chmod(DATA, 0o700)
    try:
        running = json.loads(cli('getblockchaininfo'))
    except subprocess.CalledProcessError:
        running = None
    if running is None:
        subprocess.run([str(BIN / 'bitcoind'), '-regtest', '-datadir=' + str(DATA),
                        '-server', '-daemon', '-rpcport=18453', '-rpcbind=127.0.0.1',
                        '-rpcallowip=127.0.0.1', '-listen=0', '-connect=0', '-dnsseed=0',
                        '-discover=0', '-fallbackfee=0.0002'], check=True)
    for _ in range(30):
        try:
            info = json.loads(cli('getblockchaininfo'))
            if info['chain'] != 'regtest':
                raise RuntimeError('regtest가 아닙니다.')
            break
        except subprocess.CalledProcessError:
            time.sleep(1)
    else:
        raise RuntimeError('regtest 시작 시간 초과')
    loaded = json.loads(cli('listwallets'))
    if 'titan-regtest' not in loaded:
        stored = {w['name'] for w in json.loads(cli('listwalletdir'))['wallets']}
        if 'titan-regtest' in stored:
            cli('loadwallet', 'titan-regtest')
        else:
            cli('createwallet', 'titan-regtest')
    print('Bitcoin Core regtest 준비 완료. RPC 127.0.0.1:18453, wallet titan-regtest')
    print('BITCOIN_REGTEST_ENABLED=true')
    print('BITCOIN_RPC_COOKIE_FILE=' + str(DATA / 'regtest/.cookie'))


if __name__ == '__main__':
    main()

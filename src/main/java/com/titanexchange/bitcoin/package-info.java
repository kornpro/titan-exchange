/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>Bitcoin regtest 주소·입출금·지갑 점검.
 *
 * <p>고객에게 로컬 Bitcoin 입금 주소를 발급하고, 그 주소에 도착한 거래를 찾아 확인 횟수를 충족하면 잔고에 반영합니다. 출금은 서명본을 보관한 뒤 전파합니다.
 *
 * <p>읽는 순서: BitcoinRpc → BitcoinAddressService → BitcoinDepositWorker → BitcoinWallet.
 *
 * <p>BitcoinRpc는 통신 공통부입니다. 주소 발급·입금 수집·출금·대사는 서로 다른 업무로 나뉩니다. 예외적으로 주소 발급은 계정 잠금을 잡고 RPC를 수행하는 짧은
 * 경로가 있습니다. 모든 RPC가 DB 잠금 밖이라고 일반화하지 않습니다.
 *
 * <p>장애 시: 서명 후 중단되면 저장한 같은 서명본으로 이어갑니다. 입금 수집은 처리 위치와 network/txid/vout 식별을 사용합니다. 지갑 기준 금액이 없거나
 * 비교 중 값이 바뀌면 정상 일치로 꾸미지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/bitcoin.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.bitcoin;

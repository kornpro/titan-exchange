package com.titanexchange.bitcoin;

import java.util.UUID;
import org.slf4j.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

public class BitcoinAddressService {
  private static final Logger log = LoggerFactory.getLogger(BitcoinAddressService.class);
  private final BitcoinAddressMapper mapper;
  private final BitcoinRpc rpc;

  public BitcoinAddressService(BitcoinAddressMapper mapper, BitcoinRpc rpc) {
    this.mapper = mapper;
    this.rpc = rpc;
  }

  @Transactional(timeout = 25)
  public BitcoinAddressMapper.Address issue(UUID actor) {
    // 고객 계정 행 잠금은 여러 앱 인스턴스의 동시 발급도 직렬화합니다.
    // 이 짧은 발급 경로에서만 RPC 중 잠금을 유지하며 거래 엔진에서는 RPC를 호출하지 않습니다.
    String accountId = mapper.lockAccount(actor);
    if (accountId == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    UUID account = UUID.fromString(accountId);
    if (!mapper.enabled())
      throw new ResponseStatusException(HttpStatus.CONFLICT, "REGTEST_DISABLED");
    var existing = mapper.find(account);
    String label = "titan-regtest-" + account;
    try {
      if (existing != null) {
        if (!existing.enabled())
          throw new ResponseStatusException(HttpStatus.CONFLICT, "ADDRESS_DISABLED");
        rpc.status();
        rpc.verifyAddress(existing.address(), label);
        return existing;
      }
      log.info("BITCOIN_ADDRESS_ISSUE_STARTED account_id={}", account);
      // DB 커밋 전 중단되어도 다음 시도는 같은 지갑 label로 기존 주소를 찾습니다.
      String address = rpc.receiveAddress(label);
      mapper.insert(account, address);
      log.info("BITCOIN_ADDRESS_PREPARED account_id={}", account);
      return mapper.find(account);
    } catch (IllegalStateException | BitcoinRpc.RpcFailure error) {
      log.warn("BITCOIN_ADDRESS_ISSUE_FAILED type={}", error.getClass().getSimpleName());
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "BITCOIN_NODE_UNAVAILABLE");
    }
  }

  public BitcoinRpc.NodeStatus status() {
    try {
      return rpc.status();
    } catch (RuntimeException error) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "BITCOIN_NODE_UNAVAILABLE");
    }
  }
}

package com.titanexchange.withdrawal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WithdrawalMonitorMapper {
  List<Issue> issues(@Param("staleSeconds") int staleSeconds);

  record Issue(UUID id, String status, String kind, Instant since, UUID rootUuid) {
    public String explanation() {
      return switch (kind) {
        case "WITHDRAWAL_STALLED" -> "승인·전송 후 장시간 미종결";
        case "WITHDRAWAL_LEASE_EXPIRED" -> "소유권 만료 후 복구 지연";
        case "WITHDRAWAL_REPEATED_UNKNOWN" -> "최근 완료 시도 3회 연속 결과 불명확";
        default -> kind;
      };
    }
  }
}

package com.titanexchange.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** 증설 전 계산기. 입력은 가정이며 설정을 바꾸거나 운영 성능을 보증하지 않습니다. */
public final class CapacityPlanner {
  private CapacityPlanner() {}

  public record Input(
      int apps,
      int dbPoolPerApp,
      int dedicatedConnectionsPerApp,
      int dbMaxConnections,
      int dbReservedConnections,
      int externalWorkersPerApp,
      int externalConcurrencyLimit,
      long peakCommandsPerSecond,
      long measuredCommandsPerSecond,
      int headroomPercent,
      int queueCapacity,
      int maxQueueWaitMillis,
      long averageRecordsPerSecond,
      int bytesPerRecord,
      int indexPercent,
      int retentionDays,
      int storageCopies,
      long storageBudgetGiB,
      long eventIngressPerSecond,
      long eventDrainPerSecond,
      int outageSeconds,
      int eventRetentionSeconds) {}

  public record Check(
      String area, String status, String demand, String limit, String explanation) {}

  public record Report(String status, List<Check> checks) {}

  public static Report calculate(Input in) {
    validate(in);
    var checks = new ArrayList<Check>();
    long connections = (long) in.apps() * (in.dbPoolPerApp() + in.dedicatedConnectionsPerApp());
    long allowedConnections = in.dbMaxConnections() - in.dbReservedConnections();
    checks.add(
        check(
            "DB 연결",
            connections <= allowedConnections,
            connections,
            allowedConnections,
            "대기 앱도 연결을 사용합니다. 관리·복제용 여유를 제외한 전체 합계입니다."));
    long external = (long) in.apps() * in.externalWorkersPerApp();
    checks.add(
        check(
            "외부 동시 호출",
            external <= in.externalConcurrencyLimit(),
            external,
            in.externalConcurrencyLimit(),
            "한 외부 기관을 공유하는 모든 앱의 작업자 합계입니다. 서로 다른 기관은 따로 계산하세요."));

    // 앱 수를 곱하지 않습니다. 현재 금융 쓰기 소유자는 전체 시장에 한 명입니다.
    BigDecimal safeRate =
        BigDecimal.valueOf(in.measuredCommandsPerSecond())
            .multiply(BigDecimal.valueOf(100 - in.headroomPercent()))
            .divide(BigDecimal.valueOf(100));
    if (safeRate.signum() == 0) {
      checks.add(
          new Check(
              "단일 엔진 처리",
              "UNMEASURED",
              Long.toString(in.peakCommandsPerSecond()),
              "측정 필요",
              "성공·거절·누락과 지연 목표를 함께 확인한 동일 환경 측정값이 필요합니다."));
      checks.add(
          new Check(
              "큐 대기",
              "UNMEASURED",
              Integer.toString(in.queueCapacity()),
              "측정 필요",
              "큐를 키운다고 처리량이 증가하지 않습니다."));
    } else {
      checks.add(
          new Check(
              "단일 엔진 처리",
              BigDecimal.valueOf(in.peakCommandsPerSecond()).compareTo(safeRate) <= 0
                  ? "WITHIN_ASSUMPTION"
                  : "EXCEEDED",
              Long.toString(in.peakCommandsPerSecond()),
              safeRate.toPlainString(),
              "측정 처리량에서 여유율을 뺀 값입니다. 대기 앱 증설은 쓰기 처리량 증설이 아닙니다."));
      BigDecimal wait =
          BigDecimal.valueOf(in.queueCapacity())
              .multiply(BigDecimal.valueOf(1000))
              .divide(safeRate, 0, RoundingMode.CEILING);
      checks.add(
          new Check(
              "큐 대기",
              wait.compareTo(BigDecimal.valueOf(in.maxQueueWaitMillis())) <= 0
                  ? "WITHIN_ASSUMPTION"
                  : "EXCEEDED",
              wait.toPlainString() + " ms",
              in.maxQueueWaitMillis() + " ms",
              "가득 찬 큐/안전 처리율의 단순 배출 시간입니다. 실제 p99나 최대 지연 보장이 아닙니다."));
    }
    BigDecimal storage =
        BigDecimal.valueOf(in.averageRecordsPerSecond())
            .multiply(BigDecimal.valueOf(86400))
            .multiply(BigDecimal.valueOf(in.bytesPerRecord()))
            .multiply(BigDecimal.valueOf(100L + in.indexPercent()))
            .divide(BigDecimal.valueOf(100))
            .multiply(BigDecimal.valueOf(in.retentionDays()))
            .multiply(BigDecimal.valueOf(in.storageCopies()));
    BigDecimal budget =
        BigDecimal.valueOf(in.storageBudgetGiB()).multiply(BigDecimal.valueOf(1L << 30));
    checks.add(
        new Check(
            "보관 데이터",
            storage.compareTo(budget) <= 0 ? "WITHIN_ASSUMPTION" : "EXCEEDED",
            storage.divide(BigDecimal.valueOf(1L << 30), 3, RoundingMode.CEILING).toPlainString()
                + " GiB",
            in.storageBudgetGiB() + " GiB",
            "평균 기록률×크기×인덱스 배율×보관일×복사본 수. WAL·백업·임시 공간은 별도 예산입니다."));
    long backlog = Math.multiplyExact(in.eventIngressPerSecond(), in.outageSeconds());
    long spareRate = in.eventDrainPerSecond() - in.eventIngressPerSecond();
    if (backlog == 0) {
      checks.add(
          check(
              "이벤트 복구",
              in.eventDrainPerSecond() >= in.eventIngressPerSecond(),
              in.eventIngressPerSecond(),
              in.eventDrainPerSecond(),
              "예상 중단 적체는 0입니다. 평소 유입을 처리할 수 있어야 합니다."));
    } else if (spareRate <= 0) {
      checks.add(
          new Check(
              "이벤트 복구",
              "EXCEEDED",
              backlog + " 건",
              "배출 여력 없음",
              "복구 중 새 이벤트도 들어옵니다. 소비율이 유입률보다 커야 적체가 줄어듭니다."));
    } else {
      long catchup = Math.ceilDiv(backlog, spareRate);
      long horizon = Math.addExact(catchup, in.outageSeconds());
      checks.add(
          check(
              "이벤트 복구",
              horizon < in.eventRetentionSeconds(),
              horizon,
              in.eventRetentionSeconds(),
              "중단+새 유입을 고려한 따라잡기 시간(초)이 보관 시간보다 짧아야 합니다. 실제 디스크·offset도 따로 확인하세요."));
    }
    String status =
        checks.stream().anyMatch(c -> c.status().equals("EXCEEDED"))
            ? "EXCEEDED"
            : checks.stream().anyMatch(c -> c.status().equals("UNMEASURED"))
                ? "UNMEASURED"
                : "WITHIN_ASSUMPTION";
    return new Report(status, List.copyOf(checks));
  }

  private static Check check(String name, boolean within, long value, long limit, String why) {
    return new Check(
        name,
        within ? "WITHIN_ASSUMPTION" : "EXCEEDED",
        Long.toString(value),
        Long.toString(limit),
        why);
  }

  private static void validate(Input in) {
    if (in == null) throw new IllegalArgumentException("용량 가정을 입력하세요.");
    range(in.apps(), 1, 1000);
    range(in.dbPoolPerApp(), 1, 10000);
    range(in.dedicatedConnectionsPerApp(), 0, 10000);
    range(in.dbMaxConnections(), 1, 1000000);
    range(in.dbReservedConnections(), 0, in.dbMaxConnections() - 1);
    range(in.externalWorkersPerApp(), 0, 10000);
    range(in.externalConcurrencyLimit(), 1, 10000000);
    range(in.peakCommandsPerSecond(), 1, 1000000000);
    range(in.measuredCommandsPerSecond(), 0, 1000000000);
    range(in.headroomPercent(), 1, 99);
    range(in.queueCapacity(), 1, 10000000);
    range(in.maxQueueWaitMillis(), 1, 3600000);
    range(in.averageRecordsPerSecond(), 0, 1000000000);
    range(in.bytesPerRecord(), 1, 1000000000);
    range(in.indexPercent(), 0, 10000);
    range(in.retentionDays(), 1, 36500);
    range(in.storageCopies(), 1, 100);
    range(in.storageBudgetGiB(), 1, 1000000000);
    range(in.eventIngressPerSecond(), 0, 1000000000);
    range(in.eventDrainPerSecond(), 0, 1000000000);
    range(in.outageSeconds(), 0, 31536000);
    range(in.eventRetentionSeconds(), 1, 31536000);
  }

  private static void range(long value, long min, long max) {
    if (value < min || value > max)
      throw new IllegalArgumentException("용량 입력 범위를 확인하세요: " + min + "~" + max);
  }
}

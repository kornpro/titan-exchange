package com.titanexchange.common;

/** 재시도 허용 여부는 업무가 정합니다. 이 클래스는 대기 초만 계산합니다. */
public final class RetryDelay {
  private RetryDelay() {}

  public static int seconds(int attempt, int initial, int maximum) {
    if (attempt < 1 || initial < 1 || maximum < initial)
      throw new IllegalArgumentException("재시도 간격 설정 오류");
    long delay = initial;
    for (int i = 1; i < attempt && delay < maximum; i++) delay = Math.min(maximum, delay * 2);
    return (int) delay;
  }
}

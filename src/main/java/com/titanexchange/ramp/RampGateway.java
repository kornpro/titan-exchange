package com.titanexchange.ramp;

/** 단계별 같은 번호와 계약을 조회/제출합니다. FUNDING은 모의 외부 입금 확인 계약입니다. */
public interface RampGateway {
  RampReply lookup(RampRow row, String phase);

  RampReply submit(RampRow row, String phase);
}

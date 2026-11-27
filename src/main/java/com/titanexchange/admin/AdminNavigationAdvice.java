package com.titanexchange.admin;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** 선택 기능이 꺼졌을 때 사용할 수 없는 관리자 메뉴를 노출하지 않습니다. 권한 검사는 별도입니다. */
@ControllerAdvice(basePackages = "com.titanexchange")
public class AdminNavigationAdvice {
  private final Map<String, Boolean> features;

  public AdminNavigationAdvice(
      @Value("${titan.partner.enabled:false}") boolean partner,
      @Value("${titan.settlement.enabled:false}") boolean settlement,
      @Value("${titan.ramp.enabled:false}") boolean ramp,
      @Value("${titan.analytics.enabled:false}") boolean analytics) {
    features = Map.of("partner", partner, "settlement", settlement, "ramp", ramp, "analytics", analytics);
  }

  @ModelAttribute("adminFeatures")
  public Map<String, Boolean> features() {
    return features;
  }
}

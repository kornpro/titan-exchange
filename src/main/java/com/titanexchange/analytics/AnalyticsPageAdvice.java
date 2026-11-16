package com.titanexchange.analytics;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** 수집 기능이 켜진 경우에만 고객 화면에 수집 스크립트를 노출합니다. */
@ControllerAdvice(basePackages = "com.titanexchange.customer")
@ConditionalOnProperty(name = "titan.analytics.enabled", havingValue = "true")
public class AnalyticsPageAdvice {
  @ModelAttribute("analyticsEnabled")
  public boolean enabled() {
    return true;
  }
}

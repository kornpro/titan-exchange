package com.titanexchange.api;

/** 금액은 문자열로 반환합니다. total은 available + reserved입니다. */
public record BalanceSummary(String asset, String available, String reserved, String total) {}

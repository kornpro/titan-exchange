package com.titanexchange.trading;

import java.util.UUID;

/** DB 엔진 소유권의 세대 번호입니다. 재시작마다 epoch가 증가합니다. */
public record EngineToken(UUID owner, long epoch) {}

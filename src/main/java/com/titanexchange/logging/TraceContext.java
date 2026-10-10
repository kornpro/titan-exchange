package com.titanexchange.logging;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public final class TraceContext {
  private final String rootUuid;
  private final String uuid;
  private final String parentUuid;
  private final AtomicLong sequence = new AtomicLong();

  private TraceContext(String rootUuid, String uuid, String parentUuid) {
    this.rootUuid = rootUuid;
    this.uuid = uuid;
    this.parentUuid = parentUuid;
  }

  public static TraceContext root() {
    String uuid = UUID.randomUUID().toString();
    return new TraceContext(uuid, uuid, null);
  }

  /** DB에 보존된 루트·부모를 이어받되 이번 실행 UUID는 새로 만듭니다. */
  public static TraceContext childOf(UUID root, UUID parent) {
    return new TraceContext(
        java.util.Objects.requireNonNull(root).toString(),
        UUID.randomUUID().toString(),
        java.util.Objects.requireNonNull(parent).toString());
  }

  public TraceContext child() {
    return new TraceContext(rootUuid, UUID.randomUUID().toString(), uuid);
  }

  public String rootUuid() {
    return rootUuid;
  }

  public String uuid() {
    return uuid;
  }

  public String parentUuid() {
    return parentUuid;
  }

  public long nextSequence() {
    return sequence.incrementAndGet();
  }
}

package com.titanexchange.admin;

import java.util.Set;

/** 로그인 정보와 별개로, 매 요청마다 DB에서 확인하는 현재 권한입니다. */
public record AdminAccess(String id, String displayName, Set<String> permissions) {
  public boolean can(String permission) {
    return permissions.contains(permission);
  }
}

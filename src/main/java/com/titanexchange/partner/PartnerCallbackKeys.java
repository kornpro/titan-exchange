package com.titanexchange.partner;

import com.titanexchange.config.HttpsEndpoint;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PartnerCallbackKeys {
  private final Map<String, byte[]> secrets = new HashMap<>();
  private final Set<String> hosts;

  public PartnerCallbackKeys(
      @Value("${titan.partner.callback-secrets:{}}") String settings,
      @Value("${titan.partner.callback-hosts:}") String allowedHosts) {
    var tree = JsonMapper.builder().build().readTree(settings);
    if (!tree.isObject()) throw new IllegalArgumentException("콜백 키 설정은 JSON 객체여야 합니다.");
    for (var property : tree.properties()) {
      byte[] key = Base64.getDecoder().decode(property.getValue().asText());
      if (!property.getKey().matches("[a-zA-Z0-9_-]{1,64}") || key.length < 32)
        throw new IllegalArgumentException("콜백 키 ID와 32바이트 이상 키가 필요합니다.");
      secrets.put(property.getKey(), key);
    }
    hosts = new HashSet<>();
    for (String host : allowedHosts.split(","))
      if (!host.isBlank()) hosts.add(host.trim().toLowerCase(Locale.ROOT));
  }

  public byte[] key(String id) {
    byte[] key = secrets.get(id);
    if (key == null) throw new IllegalArgumentException("등록되지 않은 콜백 키 ID");
    return key.clone();
  }

  public URI endpoint(String url) {
    URI uri = HttpsEndpoint.require(url);
    if (uri.getRawQuery() != null || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT)))
      throw new IllegalArgumentException("허용된 HTTPS 콜백 호스트가 필요합니다.");
    return uri;
  }
}

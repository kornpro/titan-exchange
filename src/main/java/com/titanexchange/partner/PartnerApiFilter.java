package com.titanexchange.partner;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** 인증 키 원문과 URL을 로그에 남기지 않습니다. DB가 없으면 요청을 허용하지 않습니다. */
final class PartnerApiFilter extends OncePerRequestFilter {
  private final PartnerMapper mapper;

  PartnerApiFilter(PartnerMapper mapper) {
    this.mapper = mapper;
  }

  static String hash(String token) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException(error);
    }
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    PartnerMapper.Credential credential;
    try {
      String header = request.getHeader("Authorization");
      if (header == null
          || !header.matches(
              "Bearer"
                  + " [0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.[A-Za-z0-9_-]{43}")) {
        reject(response, 401, "PARTNER_AUTH_REQUIRED");
        return;
      }
      String token = header.substring(7);
      credential = mapper.credential(UUID.fromString(token.substring(0, 36)));
      if (credential == null
          || !MessageDigest.isEqual(
              hash(token).getBytes(StandardCharsets.US_ASCII),
              credential.hash().getBytes(StandardCharsets.US_ASCII))) {
        reject(response, 401, "PARTNER_AUTH_INVALID");
        return;
      }
      if (mapper.consume(UUID.fromString(credential.partnerId()), credential.limit()) == null) {
        response.setHeader("Retry-After", "60");
        reject(response, 429, "PARTNER_RATE_LIMIT");
        return;
      }
    } catch (RuntimeException error) {
      reject(response, 503, "PARTNER_AUTH_UNAVAILABLE");
      return;
    }
    var authorities = new ArrayList<SimpleGrantedAuthority>();
    if (credential.canRead()) authorities.add(new SimpleGrantedAuthority("PARTNER_READ"));
    if (credential.canWrite()) authorities.add(new SimpleGrantedAuthority("PARTNER_WRITE"));
    if (credential.canSettle()) authorities.add(new SimpleGrantedAuthority("PARTNER_SETTLE"));
    if (credential.canRamp()) authorities.add(new SimpleGrantedAuthority("PARTNER_RAMP"));
    var identity =
        new PartnerIdentity(
            UUID.fromString(credential.partnerId()), UUID.fromString(credential.actorId()));
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(new UsernamePasswordAuthenticationToken(identity, null, authorities));
    SecurityContextHolder.setContext(context);
    try {
      chain.doFilter(request, response);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private static void reject(HttpServletResponse response, int status, String code)
      throws IOException {
    response.setStatus(status);
    response.setContentType("application/json");
    response.getWriter().write("{\"code\":\"" + code + "\"}");
  }
}

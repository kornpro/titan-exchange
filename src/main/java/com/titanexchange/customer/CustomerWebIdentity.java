package com.titanexchange.customer;

import java.util.Arrays;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.server.ResponseStatusException;

/** 토큰은 서버 세션 측에 보관하고 기존 고객 API와 같은 검증·권한을 적용합니다. */
public record CustomerWebIdentity(
    ClientRegistrationRepository clients,
    OAuth2AuthorizedClientService authorizations,
    JwtDecoder decoder) {
  public Jwt jwt(Authentication authentication, String scope) {
    if (!(authentication
            instanceof
            org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
                token)
        || !"customer".equals(token.getAuthorizedClientRegistrationId()))
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    OAuth2AuthorizedClient client =
        authorizations.loadAuthorizedClient("customer", authentication.getName());
    if (client == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    Jwt jwt;
    try {
      jwt = decoder.decode(client.getAccessToken().getTokenValue());
    } catch (JwtException error) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
    String granted = jwt.getClaimAsString("scope");
    if (granted == null || !Arrays.asList(granted.split(" ")).contains(scope))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    return jwt;
  }
}

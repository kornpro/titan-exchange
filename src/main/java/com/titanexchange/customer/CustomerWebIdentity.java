package com.titanexchange.customer;

import java.util.Arrays;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.endpoint.*;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.server.ResponseStatusException;

/** 토큰은 서버 세션 측에 보관하고 기존 고객 API와 같은 검증·권한을 적용합니다. */
public final class CustomerWebIdentity {
  private final ClientRegistrationRepository clients;
  private final OAuth2AuthorizedClientService authorizations;
  private final JwtDecoder decoder;
  private final OAuth2AuthorizedClientManager manager;
  private final Object[] refreshLocks = new Object[64];

  public CustomerWebIdentity(
      ClientRegistrationRepository clients,
      OAuth2AuthorizedClientService authorizations,
      JwtDecoder decoder) {
    this(clients, authorizations, decoder, new RestClientRefreshTokenTokenResponseClient());
  }

  CustomerWebIdentity(
      ClientRegistrationRepository clients,
      OAuth2AuthorizedClientService authorizations,
      JwtDecoder decoder,
      OAuth2AccessTokenResponseClient<OAuth2RefreshTokenGrantRequest> refreshClient) {
    this.clients = clients;
    this.authorizations = authorizations;
    this.decoder = decoder;
    var refreshManager =
        new AuthorizedClientServiceOAuth2AuthorizedClientManager(clients, authorizations);
    refreshManager.setAuthorizedClientProvider(
        OAuth2AuthorizedClientProviderBuilder.builder()
            .refreshToken(refresh -> refresh.accessTokenResponseClient(refreshClient))
            .build());
    this.manager = refreshManager;
    for (int i = 0; i < refreshLocks.length; i++) {
      refreshLocks[i] = new Object();
    }
  }

  public ClientRegistrationRepository clients() {
    return clients;
  }

  public OAuth2AuthorizedClientService authorizations() {
    return authorizations;
  }

  public Jwt jwt(Authentication authentication, String scope) {
    if (!(authentication
            instanceof
            org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
                token)
        || !"customer".equals(token.getAuthorizedClientRegistrationId()))
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    OAuth2AuthorizedClient client = refreshedClient(authentication);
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

  private OAuth2AuthorizedClient refreshedClient(Authentication authentication) {
    // 같은 고객의 병렬 조회는 갱신 결과를 저장한 뒤 다음 토큰을 읽습니다.
    // 고정 개수 잠금을 사용하므로 고객 수가 늘어도 잠금 객체가 계속 쌓이지 않습니다.
    int index = Math.floorMod(authentication.getName().hashCode(), refreshLocks.length);
    synchronized (refreshLocks[index]) {
      OAuth2AuthorizedClient existing =
          authorizations.loadAuthorizedClient("customer", authentication.getName());
      if (existing == null) {
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
      }
      try {
        return manager.authorize(
            OAuth2AuthorizeRequest.withAuthorizedClient(existing)
                .principal(authentication)
                .build());
      } catch (org.springframework.security.oauth2.core.OAuth2AuthorizationException error) {
        if ("invalid_grant".equals(error.getError().getErrorCode())) {
          throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        // 일시적인 인증 서버 장애를 로그인 만료로 처리하지 않습니다.
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
      }
    }
  }
}

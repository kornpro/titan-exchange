package com.titanexchange.customer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.endpoint.*;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.server.ResponseStatusException;

class CustomerTokenRefreshTest {
  private final ClientRegistration registration =
      ClientRegistration.withRegistrationId("customer")
          .clientId("customer")
          .clientSecret("secret")
          .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
          .redirectUri("https://localhost/callback")
          .authorizationUri("https://localhost/authorize")
          .tokenUri("https://localhost/token")
          .build();
  private final ClientRegistrationRepository clients =
      new InMemoryClientRegistrationRepository(registration);
  private final OAuth2AuthorizedClientService store =
      new InMemoryOAuth2AuthorizedClientService(clients);
  private final OAuth2AuthenticationToken user = mock(OAuth2AuthenticationToken.class);
  private final JwtDecoder decoder = mock(JwtDecoder.class);

  private CustomerWebIdentity identity(
      OAuth2AccessTokenResponseClient<OAuth2RefreshTokenGrantRequest> refresh) {
    when(user.getName()).thenReturn("buyer");
    when(user.getAuthorizedClientRegistrationId()).thenReturn("customer");
    store.saveAuthorizedClient(
        new OAuth2AuthorizedClient(
            registration,
            "buyer",
            new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "old",
                Instant.now().minusSeconds(600),
                Instant.now().minusSeconds(1)),
            new OAuth2RefreshToken("refresh-old", Instant.now().minusSeconds(600))),
        user);
    when(decoder.decode("new"))
        .thenReturn(
            Jwt.withTokenValue("new")
                .header("alg", "RS256")
                .subject("buyer")
                .claim("scope", "orders:read")
                .build());
    return new CustomerWebIdentity(clients, store, decoder, refresh);
  }

  @Test
  void concurrentRequestsShareOneRefreshAndStoreRotatedToken() throws Exception {
    var calls = new AtomicInteger();
    var identity =
        identity(
            request -> {
              calls.incrementAndGet();
              assertThat(request.getRefreshToken().getTokenValue()).isEqualTo("refresh-old");
              return OAuth2AccessTokenResponse.withToken("new")
                  .tokenType(OAuth2AccessToken.TokenType.BEARER)
                  .expiresIn(300)
                  .refreshToken("refresh-new")
                  .scopes(Set.of("orders:read"))
                  .build();
            });
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = executor.submit(() -> identity.jwt(user, "orders:read"));
      var second = executor.submit(() -> identity.jwt(user, "orders:read"));
      assertThat(first.get().getTokenValue()).isEqualTo("new");
      assertThat(second.get().getTokenValue()).isEqualTo("new");
    }
    assertThat(calls).hasValue(1);
    OAuth2AuthorizedClient saved = store.loadAuthorizedClient("customer", "buyer");
    assertThat(saved.getRefreshToken().getTokenValue()).isEqualTo("refresh-new");
    assertThatThrownBy(() -> identity.jwt(user, "orders:write"))
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
  }

  @Test
  void revokedRefreshRequiresLoginAndRemovesAuthorization() {
    var identity =
        identity(
            request -> {
              throw new OAuth2AuthorizationException(new OAuth2Error("invalid_grant"));
            });
    assertThatThrownBy(() -> identity.jwt(user, "orders:read"))
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            e -> assertThat(e.getStatusCode().value()).isEqualTo(401));
    assertThat((OAuth2AuthorizedClient) store.loadAuthorizedClient("customer", "buyer")).isNull();
    verifyNoInteractions(decoder);
  }

  @Test
  void temporaryProviderFailureKeepsAuthorizationForRetry() {
    var identity =
        identity(
            request -> {
              throw new OAuth2AuthorizationException(new OAuth2Error("temporarily_unavailable"));
            });
    assertThatThrownBy(() -> identity.jwt(user, "orders:read"))
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
    assertThat((OAuth2AuthorizedClient) store.loadAuthorizedClient("customer", "buyer"))
        .isNotNull();
    verifyNoInteractions(decoder);
  }
}

package com.titanexchange.customer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.server.ResponseStatusException;

class CustomerWebIdentityTest {
  @Test
  void customerScopeIsCheckedOnEveryRequest() {
    var clients = mock(ClientRegistrationRepository.class);
    var service = mock(OAuth2AuthorizedClientService.class);
    var decoder = mock(JwtDecoder.class);
    var user = mock(OAuth2AuthenticationToken.class);
    when(user.getAuthorizedClientRegistrationId()).thenReturn("customer");
    when(user.getName()).thenReturn("buyer");
    var registration =
        org.springframework.security.oauth2.client.registration.ClientRegistration
            .withRegistrationId("customer")
            .clientId("customer")
            .authorizationGrantType(
                org.springframework.security.oauth2.core.AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("https://localhost/callback")
            .authorizationUri("https://localhost/authorize")
            .tokenUri("https://localhost/token")
            .build();
    var client = mock(OAuth2AuthorizedClient.class);
    when(client.getClientRegistration()).thenReturn(registration);
    when(client.getPrincipalName()).thenReturn("buyer");
    when(client.getAccessToken())
        .thenReturn(
            new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "test-token",
                Instant.now(),
                Instant.now().plusSeconds(60)));
    when(service.loadAuthorizedClient("customer", "buyer")).thenReturn(client);
    var jwt =
        Jwt.withTokenValue("test-token")
            .header("alg", "RS256")
            .subject("buyer")
            .claim("scope", "orders:read")
            .build();
    when(decoder.decode("test-token")).thenReturn(jwt);
    var identity = new CustomerWebIdentity(clients, service, decoder);
    assertThat(identity.jwt(user, "orders:read")).isSameAs(jwt);
    assertThatThrownBy(() -> identity.jwt(user, "orders:write"))
        .isInstanceOf(ResponseStatusException.class)
        .satisfies(
            e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(403));
    when(decoder.decode("test-token")).thenThrow(new JwtException("expired"));
    assertThatThrownBy(() -> identity.jwt(user, "orders:read"))
        .isInstanceOf(ResponseStatusException.class)
        .satisfies(
            e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(401));
  }

  @Test
  void adminSessionCannotActAsCustomer() {
    var user = mock(OAuth2AuthenticationToken.class);
    when(user.getAuthorizedClientRegistrationId()).thenReturn("admin");
    var identity =
        new CustomerWebIdentity(
            mock(ClientRegistrationRepository.class),
            mock(OAuth2AuthorizedClientService.class),
            mock(JwtDecoder.class));
    assertThatThrownBy(() -> identity.jwt(user, "orders:write"))
        .isInstanceOf(ResponseStatusException.class)
        .satisfies(
            e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(401));
  }
}

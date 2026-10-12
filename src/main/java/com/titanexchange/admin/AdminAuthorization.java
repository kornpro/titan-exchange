package com.titanexchange.admin;

import java.util.Set;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

@Component
public class AdminAuthorization {
  public static final String REQUEST_ATTRIBUTE = "adminAccess";
  private final AdminMapper mapper;

  public AdminAuthorization(AdminMapper mapper) {
    this.mapper = mapper;
  }

  public AuthorizationManager<RequestAuthorizationContext> require(String permission) {
    return (authentication, context) -> {
      AdminAccess admin = load(authentication.get());
      boolean allowed = admin != null && (permission == null || admin.can(permission));
      if (allowed) context.getRequest().setAttribute(REQUEST_ATTRIBUTE, admin);
      return new AuthorizationDecision(allowed);
    };
  }

  private AdminAccess load(Authentication authentication) {
    // 고객 JWT나 다른 로그인 방식은 관리자 세션으로 인정하지 않습니다.
    if (!(authentication instanceof OAuth2AuthenticationToken token)
        || !token.isAuthenticated()
        || !token.getAuthorizedClientRegistrationId().equals("admin")
        || !(token.getPrincipal() instanceof OidcUser user)) return null;
    var identity = mapper.findEnabled(user.getIssuer().toString(), user.getSubject());
    if (identity == null) return null;
    return new AdminAccess(
        identity.id(), identity.displayName(), Set.copyOf(mapper.findPermissions(identity.id())));
  }
}

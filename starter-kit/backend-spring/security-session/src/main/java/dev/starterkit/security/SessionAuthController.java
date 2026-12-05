package dev.starterkit.security;

import java.util.List;

import dev.starterkit.core.api.ApiResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class SessionAuthController {
    @GetMapping("/csrf")
    public ResponseEntity<ApiResponse<CsrfView>> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(new CsrfView(token.getHeaderName(), token.getToken())));
    }

    @GetMapping("/me")
    public ApiResponse<CurrentUser> me(Authentication authentication) {
        return ApiResponse.ok(CurrentUser.from(authentication));
    }

    public record CsrfView(String headerName, String token) {}

    public record CurrentUser(String username, List<String> authorities) {
        static CurrentUser from(Authentication authentication) {
            return new CurrentUser(authentication.getName(), authentication.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .sorted()
                    .toList());
        }
    }
}

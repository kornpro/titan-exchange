package dev.boardstudio;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class AccountController {
    private final StandaloneAccounts mapper;
    private final PasswordEncoder encoder;

    AccountController(StandaloneAccounts mapper, PasswordEncoder encoder) {
        this.mapper = mapper;
        this.encoder = encoder;
    }

    @GetMapping("/session")
    Session session(Authentication user, CsrfToken csrf) {
        String username = BoardService.username(user);
        boolean admin = username != null && user.getAuthorities().stream()
                .anyMatch(role -> role.getAuthority().equals("ROLE_ADMIN"));
        return new Session(username, admin, csrf.getHeaderName(), csrf.getToken());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@RequestBody Credentials input) {
        if (!valid(input.username(), input.password())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "아이디는 영문 소문자·숫자·밑줄 3~40자, 비밀번호는 10자 이상 72바이트 이하로 입력하세요.");
        }
        if (mapper.createAccount(input.username(), encoder.encode(input.password()), false) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.");
        }
    }

    static boolean valid(String username, String password) {
        return username != null && username.matches("[a-z0-9_]{3,40}")
                && password != null && password.length() >= 10
                && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> error(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }

    record Credentials(String username, String password) {}

    record Session(String username, boolean admin, String csrfHeader, String csrfToken) {}
}

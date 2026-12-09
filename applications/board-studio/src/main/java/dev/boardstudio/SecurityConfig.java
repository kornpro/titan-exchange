package dev.boardstudio;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import dev.boardstudio.StandaloneAccounts.Account;

@Configuration
class SecurityConfig {
    @Bean
    SecurityFilterChain webSecurity(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(rules -> rules
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().permitAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> response.sendError(401)))
                .formLogin(login -> login
                        .loginProcessingUrl("/api/login")
                        .successHandler((request, response, authentication) -> response.setStatus(204))
                        .failureHandler((request, response, error) -> response.sendError(401)))
                .logout(logout -> logout
                        .logoutUrl("/api/logout")
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)))
                .build();
    }

    @Bean
    UserDetailsService userDetailsService(StandaloneAccounts mapper) {
        return username -> {
            Account account = mapper.account(username);
            if (account == null) {
                throw new UsernameNotFoundException(username);
            }
            return User.withUsername(account.username()).password(account.passwordHash())
                    .roles(account.admin() ? "ADMIN" : "MEMBER").build();
        };
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    ApplicationRunner firstAdmin(StandaloneAccounts mapper, PasswordEncoder encoder,
                                 @Value("${BOARD_ADMIN_USER:admin}") String username,
                                 @Value("${BOARD_ADMIN_PASSWORD:}") String password) {
        return args -> {
            if (password.isEmpty()) {
                return;
            }
            if (!AccountController.valid(username, password)) {
                throw new IllegalArgumentException("관리자 아이디 또는 비밀번호 형식을 확인하세요.");
            }
            Account existing = mapper.account(username);
            if (existing == null && mapper.createAccount(username, encoder.encode(password), true) == 1) {
                return;
            }
            if (!mapper.account(username).admin()) {
                throw new IllegalStateException("초기 관리자 아이디가 이미 일반 회원에게 사용 중입니다.");
            }
        };
    }
}

package com.titanexchange.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfiguration {
  @Bean
  org.springframework.security.core.userdetails.UserDetailsService userDetailsService() {
    // 아직 로그인 기능이 없으므로 기본 사용자나 임시 비밀번호도 만들지 않습니다.
    return username -> {
      throw new org.springframework.security.core.userdetails.UsernameNotFoundException(
          "Authentication not configured");
    };
  }

  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    // 고객·관리자 인증 구현 전에는 공개 조회 외 모든 요청을 차단합니다.
    http.authorizeHttpRequests(
        authorize ->
            authorize
                .requestMatchers(HttpMethod.GET, "/v1/markets", "/actuator/health")
                .permitAll()
                .anyRequest()
                .denyAll());
    return http.build();
  }
}

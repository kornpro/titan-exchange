package dev.starterkit.security;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import dev.starterkit.core.api.ApiResponse;
import dev.starterkit.core.api.ErrorCode;
import dev.starterkit.core.runtime.RequestIds;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SessionSecurityConfiguration {
    @Bean
    public BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    CorsConfigurationSource starterCors(@Value("${starter.cors.origins:}") String configuredOrigins) {
        List<String> origins = Arrays.stream(configuredOrigins.split(","))
                .map(String::strip)
                .filter(origin -> !origin.isEmpty())
                .map(SessionSecurityConfiguration::validateOrigin)
                .toList();
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowCredentials(true);
        config.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Content-Type", "X-CSRF-TOKEN", RequestIds.HEADER));
        config.setExposedHeaders(List.of(RequestIds.HEADER));
        config.setMaxAge(600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    private static String validateOrigin(String value) {
        URI origin = URI.create(value);
        if (!Set.of("http", "https").contains(origin.getScheme() == null ? "" : origin.getScheme())
                || origin.getHost() == null || origin.getRawUserInfo() != null
                || !origin.getRawPath().isEmpty() || origin.getRawQuery() != null || origin.getRawFragment() != null) {
            throw new IllegalArgumentException("CORS must use exact HTTP(S) origins");
        }
        return value;
    }

    @Bean
    SecurityFilterChain sessionFilterChain(HttpSecurity http, JsonMapper mapper, CorsConfigurationSource starterCors,
            @Value("${spring.web.error.path:${error.path:/error}}") String errorPath)
            throws Exception {
        var errorDispatch = new AndRequestMatcher(new DispatcherTypeRequestMatcher(DispatcherType.ERROR),
                PathPatternRequestMatcher.withDefaults().matcher(errorPath));
        // To add stateless auth, register an ordered chain with its own path matcher and credentials policy.
        http
                .cors(cors -> cors.configurationSource(starterCors))
                .csrf(Customizer.withDefaults())
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(errorDispatch).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                write(response, mapper, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, exception) ->
                                write(response, mapper, ErrorCode.FORBIDDEN)))
                .formLogin(login -> login
                        .loginPage("/api/auth/login")
                        .loginProcessingUrl("/api/auth/login")
                        .successHandler((request, response, authentication) -> write(response, mapper, 200,
                                ApiResponse.ok(SessionAuthController.CurrentUser.from(authentication))))
                        .failureHandler((request, response, exception) ->
                                write(response, mapper, ErrorCode.UNAUTHORIZED)))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .deleteCookies("JSESSIONID")
                        .logoutSuccessHandler((request, response, authentication) ->
                                write(response, mapper, 200, ApiResponse.ok(null))));
        return http.build();
    }

    private static void write(HttpServletResponse response, JsonMapper mapper, ErrorCode code) throws IOException {
        write(response, mapper, code.status().value(), ApiResponse.failure(code));
    }

    private static void write(HttpServletResponse response, JsonMapper mapper, int status, ApiResponse<?> body)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        mapper.writeValue(response.getOutputStream(), body);
    }
}

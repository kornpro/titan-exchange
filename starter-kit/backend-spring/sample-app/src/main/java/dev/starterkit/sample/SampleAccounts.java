package dev.starterkit.sample;

import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

@Configuration(proxyBeanMethods = false)
public class SampleAccounts {
    @Bean
    UserDetailsService userDetailsService(Environment environment, BCryptPasswordEncoder encoder,
            @Value("${STARTER_LOCAL_USERNAME:}") String username, @Value("${STARTER_LOCAL_PASSWORD:}") String password) {
        if (!environment.acceptsProfiles(Profiles.of("local")) || username.isEmpty() && password.isEmpty()) {
            return new InMemoryUserDetailsManager();
        }
        if (username.isBlank() || password.isBlank() || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Set both local login values and use a password of at most 72 UTF-8 bytes");
        }
        return new InMemoryUserDetailsManager(User.withUsername(username)
                .password(encoder.encode(password)).roles("USER").build());
    }
}

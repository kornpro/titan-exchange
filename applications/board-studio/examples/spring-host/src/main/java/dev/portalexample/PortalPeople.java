package dev.portalexample;

import dev.boardstudio.AccountDirectory;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class PortalPeople implements AccountDirectory {
    private final JdbcClient jdbc;

    PortalPeople(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean exists(String username) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM portal_people WHERE login_name = :username)")
                .param("username", username).query(Boolean.class).single();
    }

    Person person(String username) {
        return jdbc.sql("""
                SELECT login_name, display_name, encoded_password, access_role
                FROM portal_people WHERE login_name = :username
                """)
                .param("username", username)
                .query((row, number) -> new Person(row.getString("login_name"), row.getString("display_name"),
                        row.getString("encoded_password"), row.getString("access_role")))
                .optional().orElse(null);
    }

    @Bean
    ApplicationRunner portalFixtures(PasswordEncoder encoder,
                                     @Value("${PORTAL_ADMIN_PASSWORD:}") String adminPassword,
                                     @Value("${PORTAL_MEMBER_PASSWORD:}") String memberPassword) {
        return args -> {
            addDemoAccount("portal_admin", "포털 관리자", "ADMIN", adminPassword, encoder);
            addDemoAccount("portal_member", "포털 직원", "MEMBER", memberPassword, encoder);
        };
    }

    private void addDemoAccount(String username, String displayName, String role, String password,
                                PasswordEncoder encoder) {
        if (exists(username)) {
            return;
        }
        if (password.length() < 10 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("포털 예제 계정 비밀번호를 10자 이상 72바이트 이하로 입력하세요.");
        }
        jdbc.sql("""
                INSERT INTO portal_people (login_name, display_name, encoded_password, access_role)
                VALUES (:username, :displayName, :password, :role)
                ON CONFLICT (login_name) DO NOTHING
                """)
                .param("username", username).param("displayName", displayName)
                .param("password", encoder.encode(password)).param("role", role).update();
    }

    record Person(String username, String displayName, String passwordHash, String role) {}
}

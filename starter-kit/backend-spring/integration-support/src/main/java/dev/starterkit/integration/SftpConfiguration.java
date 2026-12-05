package dev.starterkit.integration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.integration.sftp.session.DefaultSftpSessionFactory;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "starter.integrations.sftp", name = "enabled", havingValue = "true")
public class SftpConfiguration {
    @Bean
    DefaultSftpSessionFactory starterSftpSessionFactory(
            @Value("${starter.integrations.sftp.host}") String host,
            @Value("${starter.integrations.sftp.port:22}") int port,
            @Value("${starter.integrations.sftp.user}") String user,
            @Value("${starter.integrations.sftp.known-hosts}") Resource knownHosts,
            @Value("${starter.integrations.sftp.private-key}") Resource privateKey,
            @Value("${starter.integrations.sftp.passphrase:}") String passphrase) {
        if (!knownHosts.isReadable() || !privateKey.isReadable()) {
            throw new IllegalArgumentException("SFTP requires readable known-hosts and private-key files");
        }
        var sessions = new DefaultSftpSessionFactory();
        sessions.setHost(host);
        sessions.setPort(port);
        sessions.setUser(user);
        sessions.setKnownHostsResource(knownHosts);
        sessions.setAllowUnknownKeys(false);
        sessions.setPrivateKey(privateKey);
        if (!passphrase.isEmpty()) {
            sessions.setPrivateKeyPassphrase(passphrase);
        }
        sessions.setTimeout(5000);
        return sessions;
    }

    @Bean
    SftpFiles sftpFiles(DefaultSftpSessionFactory starterSftpSessionFactory) {
        return new SftpFiles(starterSftpSessionFactory);
    }
}

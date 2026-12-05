package dev.starterkit.sample;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayDataSource;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

@Configuration(proxyBeanMethods = false)
public class DataSourceConfiguration {
    @Bean
    @FlywayDataSource
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource writeDataSource(DataSourceProperties properties) {
        HikariDataSource writer = properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
        writer.setPoolName("starter-writer");
        return writer;
    }

    @Bean
    @ConditionalOnProperty(prefix = "starter.datasource.reader", name = "enabled", havingValue = "true")
    HikariDataSource readDataSource(@Value("${starter.datasource.reader.url}") String url,
            @Value("${starter.datasource.reader.username}") String username,
            @Value("${starter.datasource.reader.password:}") String password,
            @Value("${starter.datasource.reader.maximum-pool-size:5}") int poolSize) {
        if (url.isBlank() || username.isBlank()) {
            throw new IllegalArgumentException("The reader DB requires a JDBC URL and username");
        }
        HikariDataSource reader = new HikariDataSource();
        reader.setPoolName("starter-reader");
        reader.setJdbcUrl(url);
        reader.setUsername(username);
        reader.setPassword(password);
        reader.setReadOnly(true);
        reader.setMaximumPoolSize(poolSize);
        return reader;
    }

    @Bean
    @Primary
    DataSource dataSource(@Qualifier("writeDataSource") DataSource writer,
            @Qualifier("readDataSource") ObjectProvider<DataSource> reader) {
        LazyConnectionDataSourceProxy router = new LazyConnectionDataSourceProxy(writer);
        reader.ifAvailable(router::setReadOnlyDataSource);
        return router;
    }
}

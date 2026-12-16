package cc.provid.mcp.platform;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;

/** Creates the SQLite parent directory on first boot and configures a small Hikari pool. */
@Configuration
public class DataSourceConfig {

    @Bean
    DataSource dataSource(@Value("${spring.datasource.url}") String url) throws Exception {
        if (url.startsWith("jdbc:sqlite:")) {
            String path = url.substring("jdbc:sqlite:".length());
            if (!path.equals(":memory:") && !path.startsWith("file:")) {
                Path file = Path.of(path).toAbsolutePath();
                if (file.getParent() != null) Files.createDirectories(file.getParent());
            }
        }
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        if (url.startsWith("jdbc:sqlite:")) {
            cfg.addDataSourceProperty("foreign_keys", "true");
            cfg.addDataSourceProperty("busy_timeout", "10000");
        }
        cfg.setMaximumPoolSize(4);
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(10_000);
        cfg.setPoolName("provid-mcp");
        return new HikariDataSource(cfg);
    }
}

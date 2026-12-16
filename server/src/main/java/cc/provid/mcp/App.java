package cc.provid.mcp;

import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.infra.state.SqliteStore;
import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.platform.Secrets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.nio.file.Path;

@EnableScheduling
@SpringBootApplication(scanBasePackages = "cc.provid.mcp")
public class App {
    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }

    @Bean
    Crypto crypto(@Value("${provid-mcp.master-key:}") String masterKey) {
        return new Crypto(masterKey);
    }

    @Bean
    Secrets secrets(@Value("${provid-mcp.master-key:}") String masterKey) {
        return new Secrets(masterKey);
    }

    @Bean
    StateStore stateStore(
            @Value("${provid-mcp.db-path:data/provid-mcp.db}") String path, Secrets secrets)
            throws Exception {
        return new SqliteStore(Path.of(path), secrets);
    }
}

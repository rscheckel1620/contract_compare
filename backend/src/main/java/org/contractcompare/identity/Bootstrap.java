package org.contractcompare.identity;

import java.util.UUID;
import org.contractcompare.storage.ObjectStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration
@ConditionalOnProperty(name = "app.role", havingValue = "init")
public class Bootstrap {
    @Bean
    ApplicationRunner initialize(
            JdbcClient db,
            Users users,
            ObjectStore store,
            @Value("${app.bootstrap-password}") String password) {
        return args -> {
            store.initialize();
            if (db.sql("SELECT COUNT(*) FROM app_user").query(Long.class).single() == 0) {
                Users.validatePassword(password);
                db.sql(
                                "INSERT INTO app_user(id,username,display_name,password_hash,role) VALUES(?, 'admin', '系统管理员', ?, 'ADMIN')")
                        .params(UUID.randomUUID().toString(), users.encoder().encode(password))
                        .update();
            }
        };
    }
}

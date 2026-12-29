package org.contractcompare.identity;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoginThrottle {
    private final JdbcClient db;

    public LoginThrottle(JdbcClient db) {
        this.db = db;
    }

    @Transactional
    public boolean allowed(String address) {
        String subject =
                UUID.nameUUIDFromBytes(("login:" + address).getBytes(StandardCharsets.UTF_8))
                        .toString();
        long window =
                db.sql("SELECT FLOOR(UNIX_TIMESTAMP(CURRENT_TIMESTAMP)/60)")
                        .query(Long.class)
                        .single();
        db.sql(
                        "INSERT INTO rate_bucket(subject_id,window_id,category,count) VALUES(?,?,'LOGIN',1) ON DUPLICATE KEY UPDATE count=count+1")
                .params(subject, window)
                .update();
        return db.sql(
                                "SELECT count FROM rate_bucket WHERE subject_id=? AND window_id=? AND category='LOGIN'")
                        .params(subject, window)
                        .query(Integer.class)
                        .single()
                <= 30;
    }
}

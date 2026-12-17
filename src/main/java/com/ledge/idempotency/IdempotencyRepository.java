package com.ledge.idempotency;

import com.ledge.idempotency.IdempotencyService.StoredResponse;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class IdempotencyRepository {

    record KeyRow(String requestHash, String status, StoredResponse response) {
    }

    private final JdbcClient jdbc;

    IdempotencyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims the key. If another transaction has inserted the same key but not committed
     * yet, Postgres makes this statement WAIT for it; then it inserts nothing.
     *
     * @return true if this call claimed the key
     */
    boolean tryClaim(String key, String requestHash) {
        return jdbc.sql("""
                INSERT INTO idempotency_keys (idempotency_key, request_hash, status)
                VALUES (:key, :hash, 'IN_PROGRESS')
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
                .param("key", key)
                .param("hash", requestHash)
                .update() == 1;
    }

    void complete(String key, StoredResponse response) {
        jdbc.sql("""
                UPDATE idempotency_keys
                SET status = 'DONE', response_status = :status, response_body = :body, completed_at = now()
                WHERE idempotency_key = :key
                """)
                .param("status", response.status())
                .param("body", response.body())
                .param("key", key)
                .update();
    }

    Optional<KeyRow> find(String key) {
        return jdbc.sql("SELECT request_hash, status, response_status, response_body FROM idempotency_keys WHERE idempotency_key = :key")
                .param("key", key)
                .query((rs, n) -> new KeyRow(
                        rs.getString("request_hash"),
                        rs.getString("status"),
                        rs.getObject("response_status") == null ? null
                                : new StoredResponse(rs.getInt("response_status"), rs.getString("response_body"))))
                .optional();
    }
}

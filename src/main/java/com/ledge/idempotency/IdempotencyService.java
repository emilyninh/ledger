package com.ledge.idempotency;

import com.ledge.idempotency.IdempotencyRepository.KeyRow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * HTTP-level idempotency (ADR 0007): the same Idempotency-Key always gets the same response.
 *
 * <p>Single-transaction design. The key claim, the business action and the stored response
 * commit together or not at all:
 * <pre>
 *   BEGIN
 *     INSERT key (IN_PROGRESS) ON CONFLICT DO NOTHING   ← a concurrent duplicate waits here
 *       claimed  → run action → UPDATE key = DONE + response → COMMIT → return (replayed=false)
 *       existing → hash differs?  → 422 key reused with a different request
 *                  DONE           → return stored response (replayed=true)
 *   </pre>
 * Because everything commits atomically, no other transaction ever sees IN_PROGRESS:
 * it either waits for the commit, or (on rollback) gets to claim the key itself.
 *
 * <p>This only works because the action touches nothing but this database. Week 2's calls to
 * the payment processor can't be rolled back, and will need a multi-step version.
 */
@Service
public class IdempotencyService {

    public record StoredResponse(int status, String body) {
    }

    public record Outcome(StoredResponse response, boolean replayed) {
    }

    private final IdempotencyRepository repository;
    private final TransactionTemplate tx;

    public IdempotencyService(IdempotencyRepository repository, TransactionTemplate tx) {
        this.repository = repository;
        this.tx = tx;
    }

    /**
     * @param key         the client's Idempotency-Key header
     * @param fingerprint everything that identifies the request (method, path, body);
     *                    only its SHA-256 is stored
     * @param action      runs at most once per key, inside the transaction. If it throws,
     *                    the transaction rolls back and the key is free again (nothing is cached).
     */
    public Outcome execute(String key, String fingerprint, Supplier<StoredResponse> action) {
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new InvalidIdempotencyKeyException("Idempotency-Key must be 1-255 characters");
        }
        String hash = sha256(fingerprint);

        return tx.execute(status -> {
            if (repository.tryClaim(key, hash)) {
                StoredResponse response = action.get();
                repository.complete(key, response);
                return new Outcome(response, false);
            }

            KeyRow existing = repository.find(key)
                    .orElseThrow(() -> new IllegalStateException("key conflict but no row found: " + key));
            if (!existing.requestHash().equals(hash)) {
                throw new InvalidIdempotencyKeyException(
                        "Idempotency-Key was already used with a different request");
            }
            if (existing.response() == null) {
                // Unreachable in the single-transaction design (see class doc); kept as a guard.
                throw new IdempotencyKeyInProgressException(key);
            }
            return new Outcome(existing.response(), true);
        });
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

package com.ledge.transfer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ledge.idempotency.IdempotencyService;
import com.ledge.idempotency.IdempotencyService.Outcome;
import com.ledge.idempotency.IdempotencyService.StoredResponse;
import com.ledge.transfer.TransferService.Transfer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.io.UncheckedIOException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TransferController {

    static final String PATH = "/v1/transfers";

    private final TransferService transfers;
    private final IdempotencyService idempotency;
    private final ObjectMapper json;

    public TransferController(TransferService transfers, IdempotencyService idempotency, ObjectMapper json) {
        this.transfers = transfers;
        this.idempotency = idempotency;
        this.json = json;
    }

    public record CreateTransferRequest(
            @NotNull UUID fromAccountId,
            @NotNull UUID toAccountId,
            @Positive long amount,
            @NotBlank String currency,
            String description) {
    }

    public record TransferResponse(UUID id, UUID fromAccountId, UUID toAccountId, long amount,
                                   String currency, String description, UUID entryId) {
        static TransferResponse of(Transfer t) {
            return new TransferResponse(t.id(), t.fromAccountId(), t.toAccountId(), t.amount(),
                    t.currency(), t.description(), t.entryId());
        }
    }

    /**
     * The Idempotency-Key header is required: without it, a client retrying after a
     * timeout would create a second transfer. Missing header → 400.
     */
    @PostMapping(PATH)
    public ResponseEntity<String> create(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                         @Valid @RequestBody CreateTransferRequest req) {
        String fingerprint = "POST " + PATH + " " + toJson(req);

        Outcome outcome = idempotency.execute(idempotencyKey, fingerprint, () -> {
            Transfer t = transfers.transfer(req.fromAccountId(), req.toAccountId(), req.amount(),
                    req.currency(), req.description());
            return new StoredResponse(HttpStatus.CREATED.value(), toJson(TransferResponse.of(t)));
        });

        return ResponseEntity.status(outcome.response().status())
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotent-Replayed", String.valueOf(outcome.replayed()))
                .body(outcome.response().body());
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}

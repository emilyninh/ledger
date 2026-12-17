package com.ledge.ledger.api;

import com.ledge.ledger.LedgerService;
import com.ledge.ledger.LedgerService.Balance;
import com.ledge.ledger.LedgerService.PostedEntry;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.Direction;
import com.ledge.ledger.domain.JournalEntry;
import com.ledge.ledger.domain.PostingLine;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal ledger API. In later weeks the payments service calls LedgerService
 * directly; this API exists for testing, ops, and manual adjustments.
 * JSON is snake_case (application.yml).
 */
@RestController
@RequestMapping("/v1/ledger")
public class LedgerController {

    private final LedgerService ledger;

    public LedgerController(LedgerService ledger) {
        this.ledger = ledger;
    }

    // ------------------------------------------------------------------ DTOs

    public record CreateAccountRequest(
            @NotBlank String ownerType,
            @NotBlank String ownerId,
            @NotBlank String name,
            @NotNull AccountKind kind,
            @NotBlank String currency,
            Boolean overdraftAllowed) {
    }

    public record AccountResponse(UUID id, String ownerType, String ownerId, String name,
                                  AccountKind kind, String currency, boolean overdraftAllowed, Long balance) {
        static AccountResponse of(Account a, Long balance) {
            return new AccountResponse(a.id(), a.ownerType(), a.ownerId(), a.name(), a.kind(), a.currency(),
                    a.overdraftAllowed(), balance);
        }
    }

    public record PostingRequest(
            @NotNull UUID accountId,
            @NotNull Direction direction,
            long amount,
            @NotBlank String currency) {
    }

    public record PostEntryRequest(
            @NotBlank String sourceType,
            @NotBlank String sourceId,
            String description,
            @NotEmpty List<@Valid @NotNull PostingRequest> postings) {
    }

    public record PostEntryResponse(UUID entryId, boolean replayed) {
    }

    // ------------------------------------------------------------- endpoints

    @PostMapping("/accounts")
    public ResponseEntity<AccountResponse> createAccount(@Valid @RequestBody CreateAccountRequest req) {
        Account account = ledger.createAccount(req.ownerType(), req.ownerId(), req.name(), req.kind(), req.currency(),
                Boolean.TRUE.equals(req.overdraftAllowed()));
        return ResponseEntity.status(HttpStatus.CREATED).body(AccountResponse.of(account, 0L));
    }

    @GetMapping("/accounts/{id}")
    public AccountResponse getAccount(@PathVariable UUID id) {
        Balance b = ledger.getBalance(id);
        return AccountResponse.of(b.account(), b.balance());
    }

    /** 201 when a new entry is written, 200 when it was a replay of an existing one. */
    @PostMapping("/journal-entries")
    public ResponseEntity<PostEntryResponse> post(@Valid @RequestBody PostEntryRequest req) {
        List<PostingLine> lines = req.postings().stream()
                .map(p -> new PostingLine(p.accountId(), p.direction(), p.amount(), p.currency()))
                .toList();
        PostedEntry posted = ledger.post(new JournalEntry(req.sourceType(), req.sourceId(), req.description(), lines));
        return ResponseEntity.status(posted.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(new PostEntryResponse(posted.entryId(), posted.replayed()));
    }
}

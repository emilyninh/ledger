package com.ledge.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ledge.Concurrency;
import com.ledge.IntegrationTest;
import com.ledge.idempotency.IdempotencyService.Outcome;
import com.ledge.idempotency.IdempotencyService.StoredResponse;
import com.ledge.ledger.LedgerService;
import com.ledge.ledger.domain.Account;
import com.ledge.transfer.TransferService;
import com.ledge.transfer.Wallets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@IntegrationTest
@AutoConfigureMockMvc
class TransferIdempotencyIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    LedgerService ledger;

    @Autowired
    TransferService transfers;

    @Autowired
    IdempotencyService idempotency;

    Wallets wallets;

    @BeforeEach
    void setUp() {
        wallets = new Wallets(ledger);
    }

    // ---- adversarial

    @Test
    void missingIdempotencyKeyIs400() throws Exception {
        Account from = wallets.open(100);
        Account to = wallets.open(0);

        mvc.perform(post("/v1/transfers").contentType(MediaType.APPLICATION_JSON).content(body(from, to, 10)))
                .andExpect(status().isBadRequest());
        assertThat(wallets.balance(from)).isEqualTo(100);
    }

    @Test
    void sameKeyWithADifferentBodyIs422AndMovesNothing() throws Exception {
        Account from = wallets.open(100);
        Account to = wallets.open(0);
        String key = UUID.randomUUID().toString();

        transfer(key, body(from, to, 10)).andExpect(status().isCreated());
        transfer(key, body(from, to, 50))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title", is("idempotency_key_invalid")));

        assertThat(wallets.balance(from)).isEqualTo(90);
    }

    @Test
    void aFailedRequestDoesNotBurnTheKey() throws Exception {
        Account from = wallets.open(5);
        Account to = wallets.open(0);
        String key = UUID.randomUUID().toString();

        transfer(key, body(from, to, 10))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title", is("insufficient_funds")));

        // Customer tops up, client retries with the same key: it is evaluated again, and succeeds.
        Account topUpSource = wallets.open(100);
        transfers.transfer(topUpSource.id(), from.id(), 20, "USD", null);
        transfer(key, body(from, to, 10)).andExpect(status().isCreated());

        assertThat(wallets.balance(to)).isEqualTo(10);
    }

    /** 50 clients retrying the same request at the same instant: exactly one transfer happens. */
    @Test
    void concurrentRetriesWithTheSameKeyExecuteExactlyOnce() throws Exception {
        Account from = wallets.open(1_000);
        Account to = wallets.open(0);
        String key = UUID.randomUUID().toString();
        Set<String> responseBodies = ConcurrentHashMap.newKeySet();

        Concurrency.runConcurrently(50, i -> {
            Outcome outcome = idempotency.execute(key, "same request", () -> {
                var t = transfers.transfer(from.id(), to.id(), 100, "USD", null);
                return new StoredResponse(201, t.id().toString());
            });
            responseBodies.add(outcome.response().body());
        });

        assertThat(responseBodies).hasSize(1);          // everyone got the same transfer id
        assertThat(wallets.balance(from)).isEqualTo(900); // moved once, not 50 times
        assertThat(wallets.balance(to)).isEqualTo(100);
    }

    // ---- happy path

    @Test
    void replayReturnsTheSameResponseAndMovesMoneyOnce() throws Exception {
        Account from = wallets.open(100);
        Account to = wallets.open(0);
        String key = UUID.randomUUID().toString();

        String first = transfer(key, body(from, to, 30))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.amount", is(30)))
                .andReturn().getResponse().getContentAsString();

        String second = transfer(key, body(from, to, 30))
                .andExpect(status().isCreated())                         // same status as the original
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertThat(wallets.balance(from)).isEqualTo(70);
    }

    private ResultActions transfer(String key, String body) throws Exception {
        return mvc.perform(post("/v1/transfers").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(Account from, Account to, long amount) {
        return """
                {"from_account_id": "%s", "to_account_id": "%s", "amount": %d, "currency": "USD"}
                """.formatted(from.id(), to.id(), amount);
    }
}

package com.ledge.ledger.api;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ledge.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@IntegrationTest
@AutoConfigureMockMvc
class LedgerApiIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Test
    void unbalancedEntryIs422() throws Exception {
        String cash = createAccount("ASSET");
        String payable = createAccount("LIABILITY");

        mvc.perform(post("/v1/ledger/journal-entries").contentType(MediaType.APPLICATION_JSON)
                        .content(entryJson(UUID.randomUUID().toString(), cash, payable, 100, 99)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title", is("invalid_entry")));
    }

    @Test
    void unknownAccountIs404() throws Exception {
        mvc.perform(get("/v1/ledger/accounts/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }

    @Test
    void sameSourceWithDifferentAmountsIs409() throws Exception {
        String cash = createAccount("ASSET");
        String payable = createAccount("LIABILITY");
        String source = UUID.randomUUID().toString();

        postEntry(source, cash, payable, 100).andExpect(status().isCreated());
        postEntry(source, cash, payable, 200).andExpect(status().isConflict());
    }

    @Test
    void postReplayAndReadBalance() throws Exception {
        String cash = createAccount("ASSET");
        String payable = createAccount("LIABILITY");
        String source = UUID.randomUUID().toString();

        postEntry(source, cash, payable, 1_234)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.replayed", is(false)));
        postEntry(source, cash, payable, 1_234)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed", is(true)));

        mvc.perform(get("/v1/ledger/accounts/" + cash))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance", is(1_234)))
                .andExpect(jsonPath("$.owner_type", is("PLATFORM")));
        mvc.perform(get("/v1/ledger/accounts/" + payable))
                .andExpect(jsonPath("$.balance", is(1_234)));
    }

    private org.springframework.test.web.servlet.ResultActions postEntry(
            String source, String debitAccount, String creditAccount, long amount) throws Exception {
        return mvc.perform(post("/v1/ledger/journal-entries").contentType(MediaType.APPLICATION_JSON)
                .content(entryJson(source, debitAccount, creditAccount, amount, amount)));
    }

    private String createAccount(String kind) throws Exception {
        String body = """
                {"owner_type": "PLATFORM", "owner_id": "%s", "name": "acct", "kind": "%s", "currency": "USD"}
                """.formatted(UUID.randomUUID(), kind);
        String response = mvc.perform(post("/v1/ledger/accounts").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(response);
        return node.get("id").asText();
    }

    private static String entryJson(String source, String debitAccount, String creditAccount,
                                    long debit, long credit) {
        return """
                {"source_type": "api_test", "source_id": "%s",
                 "postings": [
                   {"account_id": "%s", "direction": "DEBIT",  "amount": %d, "currency": "USD"},
                   {"account_id": "%s", "direction": "CREDIT", "amount": %d, "currency": "USD"}]}
                """.formatted(source, debitAccount, debit, creditAccount, credit);
    }
}

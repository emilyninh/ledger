package com.ledge.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ledge.IntegrationTest;
import com.ledge.ledger.LedgerRepository;
import com.ledge.ledger.LedgerService;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.AccountNotFoundException;
import com.ledge.ledger.domain.Direction;
import com.ledge.ledger.domain.InsufficientFundsException;
import com.ledge.ledger.domain.InvalidEntryException;
import com.ledge.ledger.domain.PostingLine;
import com.ledge.transfer.TransferService.Transfer;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class TransferServiceIntegrationTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerRepository repository;

    @Autowired
    TransferService transfers;

    Wallets wallets;

    @BeforeEach
    void setUp() {
        wallets = new Wallets(ledger);
    }

    // ---- adversarial

    @Test
    void cannotTransferMoreThanTheBalance() {
        Account from = wallets.open(100);
        Account to = wallets.open(0);

        assertThatThrownBy(() -> transfers.transfer(from.id(), to.id(), 101, "USD", null))
                .isInstanceOf(InsufficientFundsException.class)
                .hasMessageContaining("available 100");

        assertThat(wallets.balance(from)).isEqualTo(100);
        assertThat(wallets.balance(to)).isZero();
    }

    @Test
    void canTransferExactlyTheWholeBalance() {
        Account from = wallets.open(100);
        Account to = wallets.open(0);

        transfers.transfer(from.id(), to.id(), 100, "USD", null);

        assertThat(wallets.balance(from)).isZero();
        assertThat(wallets.balance(to)).isEqualTo(100);
    }

    @Test
    void cannotTransferToSelf() {
        Account w = wallets.open(100);
        assertThatThrownBy(() -> transfers.transfer(w.id(), w.id(), 1, "USD", null))
                .isInstanceOf(InvalidEntryException.class);
    }

    @Test
    void cannotTransferBetweenAccountsOnDifferentNormalSides() {
        Account wallet = wallets.open(100);
        Account asset = ledger.createAccount("PLATFORM", UUID.randomUUID().toString(), "cash", AccountKind.ASSET, "USD");
        assertThatThrownBy(() -> transfers.transfer(wallet.id(), asset.id(), 1, "USD", null))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("normal balance");
    }

    @Test
    void unknownAccountIs404NotAPartialTransfer() {
        Account from = wallets.open(100);
        assertThatThrownBy(() -> transfers.transfer(from.id(), UUID.randomUUID(), 1, "USD", null))
                .isInstanceOf(AccountNotFoundException.class);
        assertThat(wallets.balance(from)).isEqualTo(100);
    }

    @Test
    void currencyMismatchIsRejected() {
        Account from = wallets.open(100);
        Account to = wallets.open(0);
        assertThatThrownBy(() -> transfers.transfer(from.id(), to.id(), 1, "EUR", null))
                .isInstanceOf(InvalidEntryException.class);
    }

    @Test
    void overdraftAllowedAccountsMayGoNegative() {
        String owner = UUID.randomUUID().toString();
        Account settlement = ledger.createAccount("PLATFORM", owner, "settlement", AccountKind.ASSET, "USD", true);
        Account reserve = ledger.createAccount("PLATFORM", owner, "reserve", AccountKind.ASSET, "USD", false);

        transfers.transfer(settlement.id(), reserve.id(), 500, "USD", null);

        assertThat(ledger.getBalance(settlement.id()).balance()).isEqualTo(-500);
        assertThat(ledger.getBalance(reserve.id()).balance()).isEqualTo(500);
    }

    // ---- happy path

    @Test
    void walletTransferDebitsTheSourceAndCreditsTheDestination() {
        Account from = wallets.open(1_000);
        Account to = wallets.open(0);

        Transfer t = transfers.transfer(from.id(), to.id(), 250, "USD", "rent share");

        assertThat(wallets.balance(from)).isEqualTo(750);
        assertThat(wallets.balance(to)).isEqualTo(250);
        // Wallets are liabilities: paying out of one is a DEBIT (we owe them less).
        assertThat(repository.findPostings(t.entryId())).containsExactlyInAnyOrder(
                new PostingLine(from.id(), Direction.DEBIT, 250, "USD"),
                new PostingLine(to.id(), Direction.CREDIT, 250, "USD"));
        assertThat(repository.findBalanceDrift()).isEmpty();
    }
}

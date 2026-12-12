package com.nstut.economy.core;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PaymentLedgerTest {
    private final UUID operation = UUID.randomUUID();
    private final PaymentLedger ledger = new PaymentLedger();

    @Test void commitsAfterTwoCheckpointsAndReplaysOnlyTheBarrier() {
        var saves = new AtomicInteger();
        var paid = new AtomicInteger();
        assertFalse(ledger.completed(operation, () -> fail("No receipt")));
        assertTrue(ledger.execute(operation, "pay", () -> {
            assertEquals(1, saves.get());
            paid.incrementAndGet();
            assertThrows(IllegalStateException.class, () ->
                    ledger.execute(UUID.randomUUID(), "pay", () -> true, () -> {}));
            return true;
        }, saves::incrementAndGet));
        assertEquals(2, saves.get());
        var loaded = new PaymentLedger();
        loaded.restore(ledger.snapshot());
        assertTrue(loaded.execute(operation, "pay", () -> fail("Double debit"), saves::incrementAndGet));
        assertTrue(loaded.completed(operation, saves::incrementAndGet));
        assertEquals(4, saves.get());
        assertEquals(1, paid.get());
        assertThrows(IllegalStateException.class, () -> loaded.execute(operation, "mint", () -> true, () -> {}));
    }

    @Test void failedReservationDoesNotPayAndUnknownTransferCannotReplay() {
        assertThrows(IllegalStateException.class, () ->
                ledger.execute(operation, "pay", () -> fail("Unsafe debit"), () -> { throw new IllegalStateException(); }));
        var other = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () ->
                ledger.execute(other, "pay", () -> { throw new IllegalStateException(); }, () -> {}));
        var loaded = new PaymentLedger();
        loaded.restore(ledger.snapshot());
        for (var id : new UUID[]{operation, other}) {
            assertThrows(IllegalStateException.class, () -> loaded.completed(id, () -> {}));
            assertThrows(IllegalStateException.class, () -> loaded.execute(id, "pay", () -> fail("Unsafe retry"), () -> {}));
        }
    }

    @Test void failedFinalCheckpointResumesWithoutNewDebit() {
        var attempts = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> ledger.execute(operation, "pay", () -> true, () -> {
            if (attempts.incrementAndGet() == 2) throw new IllegalStateException();
        }));
        assertTrue(ledger.execute(operation, "pay", () -> fail("Double debit"), attempts::incrementAndGet));
        assertEquals(3, attempts.get());
    }

    @Test void rejectedTransferCanBeRetried() {
        assertFalse(ledger.execute(operation, "pay", () -> false, () -> {}));
        assertFalse(ledger.completed(operation, () -> fail("No receipt")));
        assertTrue(ledger.execute(operation, "pay", () -> true, () -> {}));
    }
}

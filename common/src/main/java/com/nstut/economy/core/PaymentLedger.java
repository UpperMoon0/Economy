package com.nstut.economy.core;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** World-scoped receipts, independent of the rolling transaction and portfolio histories. */
public final class PaymentLedger {
    private static final String PENDING = "pending";
    private final Map<UUID, String> receipts = new HashMap<>();
    private boolean busy;
    private boolean invalid;

    public Map<UUID, String> snapshot() { return Map.copyOf(receipts); }

    public void restore(Map<UUID, String> saved) {
        if (!receipts.isEmpty()) throw new IllegalStateException("Payment ledger already loaded");
        receipts.putAll(saved);
    }

    public void quarantine() { invalid = true; }
    public boolean isQuarantined() { return invalid; }

    private String lookup(UUID id) {
        if (busy || invalid) throw new IllegalStateException("Payment ledger unavailable");
        String existing = receipts.get(id);
        if (PENDING.equals(existing)) throw new IllegalStateException("Payment outcome requires reconciliation: " + id);
        return existing;
    }

    public boolean completed(UUID id, Runnable checkpoint) {
        if (lookup(id) == null) return false;
        checkpoint.run();
        return true;
    }

    public boolean execute(UUID id, String identity, BooleanSupplier transfer, Runnable checkpoint) {
        String prior = lookup(id);
        if (prior != null) {
            if (!identity.equals(prior)) throw new IllegalStateException("Payment ID was reused with different terms");
            return completed(id, checkpoint);
        }
        busy = true;
        try {
            // Persist a reservation before invoking listeners or touching balances.
            // An interrupted or throwing transfer is never silently repeated.
            receipts.put(id, PENDING);
            checkpoint.run();
            boolean paid = transfer.getAsBoolean();
            if (paid) receipts.put(id, identity);
            else receipts.remove(id);
            checkpoint.run();
            return paid;
        } finally {
            busy = false;
        }
    }
}

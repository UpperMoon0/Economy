package com.nstut.economy.api;

import com.nstut.economy.core.PortfolioOperation;
import com.nstut.economy.core.TransactionContext;
import com.nstut.economy.data.EconomyAccountData;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Server-thread, operation-keyed payments for durable addon workflows.
 * A true result includes the disk barrier. False means no payment was made.
 * Exceptions indicate an invalid request or uncertain outcome. Never retry an
 * uncertain operation with a different ID. Reconcile it with completed first.
 */
public final class DurablePayments {
    private DurablePayments() {}

    public static boolean completed(UUID operation) {
        var data = data();
        return data.payments().completed(Objects.requireNonNull(operation), data::checkpointPayments);
    }

    /** A null endpoint selects Economy's server account. */
    public static boolean pay(UUID operation, UUID fromPlayer, UUID toPlayer,
                              BigDecimal amount, ITransactionContext context) {
        if (Objects.equals(fromPlayer, toPlayer)) throw new IllegalArgumentException("Identical payment endpoints");
        return execute(operation, fromPlayer, toPlayer, amount, context, false);
    }

    /** Credits the player without debiting the server account. */
    public static boolean mint(UUID operation, UUID player, BigDecimal amount, ITransactionContext context) {
        return execute(operation, null, Objects.requireNonNull(player), amount, context, true);
    }

    private static EconomyAccountData data() {
        var level = EconomyApi.serverLevel().orElseThrow(() -> new IllegalStateException("Economy not ready"));
        if (!level.getServer().isSameThread() || PortfolioOperation.isActive())
            throw new IllegalStateException("Durable payments require a top-level server thread operation");
        var data = EconomyAccountData.get(level);
        if (!(EconomyApi.accounts() instanceof com.nstut.economy.core.AccountManager accounts))
            throw new IllegalStateException("Durable payments require the built-in Economy accounts");
        accounts.requireBackingStore(data);
        return data;
    }

    private static boolean execute(UUID operation, UUID from, UUID to, BigDecimal amount,
                                   ITransactionContext context, boolean mint) {
        if (!Objects.requireNonNull(operation).equals(context.getTransactionId()))
            throw new IllegalArgumentException("Payment ID must match transaction context");
        if (amount.signum() <= 0 || amount.scale() > 8 || amount.scale() < -18 || amount.precision() > 32)
            throw new IllegalArgumentException("Unsupported payment amount");
        var tx = new TransactionContext(operation, context.getTimestamp(), context.getCauseId(),
                context.getDescription(), context.getSource(), context.getMetadata());
        String identity = (mint ? "mint:" : "pay:") + from + ":" + to + ":" +
                amount.stripTrailingZeros().toPlainString() + ":" + tx.getCauseId();
        var data = data();
        return data.payments().execute(operation, identity, () -> {
            var accounts = EconomyApi.accounts();
            IBankAccount target = to == null ? accounts.getServerAccount() : accounts.getOrCreatePlayerAccount(to);
            if (mint) return target.credit(amount, tx);
            IBankAccount source = from == null ? accounts.getServerAccount() : accounts.getOrCreatePlayerAccount(from);
            return accounts.transfer(source, target, amount, tx);
        }, data::checkpointPayments);
    }
}

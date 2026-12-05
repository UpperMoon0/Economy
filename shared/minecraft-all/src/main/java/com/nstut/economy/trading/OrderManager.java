package com.nstut.economy.trading;

import com.nstut.economy.api.CommodityKey;
import com.nstut.economy.api.MarketIdentity;
import com.nstut.economy.api.AccountKind;
import com.nstut.economy.api.EconomyApi;
import com.nstut.economy.api.EconomyEvents;
import com.nstut.economy.api.EconomyId;
import com.nstut.economy.api.ICommodity;
import com.nstut.economy.api.IOrder;
import com.nstut.economy.api.AccountRef;
import com.nstut.economy.api.IOrderManager;
import com.nstut.economy.api.MarketEvents;
import com.nstut.economy.api.StorageReservation;
import com.nstut.economy.api.internal.AtomicStorageRestore;
import com.nstut.economy.blocks.VaultInventoryOps;
import com.nstut.economy.data.EconomyOrderData;
import com.nstut.Economy;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class OrderManager implements IOrderManager {

    private static final String QUARANTINE_REASON = "economy:quarantine_reason";
    private static final String COMPENSATION_AMOUNT = "economy:compensation_amount";

    private final Map<UUID, Order> orders;
    private final Map<CommodityKey, List<Order>> commodityIndex;
    private final Map<UUID, EconomyOrderData.OrderSnapshot> quarantinedOrders;
    // Visible only to valuation, never to order matching or management APIs.
    private final Map<UUID, Order> incomingPortfolioOrders = new ConcurrentHashMap<>();
    private final Map<AccountRef, Set<UUID>> portfolioAccountIndex = new HashMap<>();
    private final Map<UUID, Set<AccountRef>> portfolioOrderAccounts = new HashMap<>();
    private EconomyOrderData backingData;

    public OrderManager() {
        this.orders = new ConcurrentHashMap<>();
        this.commodityIndex = new ConcurrentHashMap<>();
        this.quarantinedOrders = new ConcurrentHashMap<>();
    }

    public void setOrderData(EconomyOrderData data) {
        this.backingData = data;
        portfolioAccountIndex.clear(); portfolioOrderAccounts.clear();
        if (data != null) data.getOrders().values().forEach(this::indexPortfolioOrder);
        quarantinedOrders.values().forEach(this::indexPortfolioOrder);
        orders.values().forEach(this::indexPortfolioOrder);
        incomingPortfolioOrders.values().forEach(this::indexPortfolioOrder);
    }

    /** Serialize only this typed owner's live orders; unrelated order books are never visited. */
    public List<EconomyOrderData.OrderSnapshot> getPortfolioOrders(AccountRef account) {
        List<EconomyOrderData.OrderSnapshot> result = new ArrayList<>();
        for (UUID id : Set.copyOf(portfolioAccountIndex.getOrDefault(account, Set.of()))) {
            Order live = incomingPortfolioOrders.get(id);
            if (live == null) live = orders.get(id);
            EconomyOrderData.OrderSnapshot snapshot = live == null ? quarantinedOrders.get(id) : live.toSnapshot();
            if (snapshot == null && backingData != null) snapshot = backingData.getOrders().get(id);
            if (snapshot != null) result.add(snapshot);
        }
        return List.copyOf(result);
    }

    private void indexPortfolioOrder(Order order) {
        indexPortfolioOrder(order.getOrderId(), order.getIdentity(), order.getAddonMetadata());
    }
    private void indexPortfolioOrder(EconomyOrderData.OrderSnapshot snapshot) {
        indexPortfolioOrder(snapshot.orderId, snapshot.identity, snapshot.addonMetadata);
    }
    private void indexPortfolioOrder(UUID id, MarketIdentity identity, Map<String, String> metadata) {
        removePortfolioIndex(id);
        Set<AccountRef> accounts = new HashSet<>();
        accounts.add(identity.principal()); accounts.add(identity.storageAccount());
        for (String key : List.of("recovery_storage_account", "economy:compensation_debtor", "economy:compensation_creditor")) {
            String encoded = metadata.get(key);
            if (encoded != null) try {
                accounts.add(encoded.indexOf(':') < 0 ? AccountRef.player(UUID.fromString(encoded)) : AccountRef.parse(encoded));
            } catch (IllegalArgumentException ignored) { }
        }
        portfolioOrderAccounts.put(id, Set.copyOf(accounts));
        for (AccountRef account : accounts) portfolioAccountIndex.computeIfAbsent(account, ignored -> new HashSet<>()).add(id);
    }
    private void removePortfolioIndex(UUID id) {
        for (AccountRef account : portfolioOrderAccounts.getOrDefault(id, Set.of())) {
            Set<UUID> ids = portfolioAccountIndex.get(account);
            if (ids != null && ids.remove(id) && ids.isEmpty()) portfolioAccountIndex.remove(account);
        }
        portfolioOrderAccounts.remove(id);
    }
    private void refreshPortfolioIndex(UUID id) {
        Order live = incomingPortfolioOrders.get(id);
        if (live == null) live = orders.get(id);
        if (live != null) { indexPortfolioOrder(live); return; }
        EconomyOrderData.OrderSnapshot snapshot = quarantinedOrders.get(id);
        if (snapshot == null && backingData != null) snapshot = backingData.getOrders().get(id);
        if (snapshot != null) indexPortfolioOrder(snapshot); else removePortfolioIndex(id);
    }

    /** Valuation view, including expired and recovery escrow until it is actually returned. */
    public List<EconomyOrderData.OrderSnapshot> getPortfolioOrders() {
        Map<UUID, EconomyOrderData.OrderSnapshot> snapshots = new HashMap<>();
        if (backingData != null) snapshots.putAll(backingData.getOrders());
        snapshots.putAll(quarantinedOrders);
        // Live state wins over a stale persisted/quarantined copy of the same order.
        orders.forEach((id, order) -> snapshots.put(id, order.toSnapshot()));
        incomingPortfolioOrders.forEach((id, order) -> snapshots.put(id, order.toSnapshot()));
        return List.copyOf(snapshots.values());
    }

    public void loadFrom(EconomyOrderData data) {
        orders.clear(); commodityIndex.clear(); quarantinedOrders.clear(); this.backingData = data;
        incomingPortfolioOrders.clear(); portfolioAccountIndex.clear(); portfolioOrderAccounts.clear();
        for (EconomyOrderData.OrderSnapshot snap : data.getOrders().values()) {
            indexPortfolioOrder(snap);
            try {
                Order order = Order.fromSnapshot(snap);
                if (order.isValid()) {
                    orders.put(order.getOrderId(), order);
                    commodityIndex.computeIfAbsent(CommodityKey.of(order.getCommodity()), k -> new ArrayList<>()).add(order);
                } else if (hasRecoveryState(snap)) {
                    quarantineOrder(snap, "invalid or quarantined persisted order");
                }
            } catch (Exception e) {
                Economy.LOGGER.error("Failed to load persisted order {} for item {}; preserving unreadable snapshot for addon recovery",
                        snap.orderId, snap.itemId, e);
                quarantineOrder(snap, "order failed to deserialize", true);
            }
        }
    }

    private static boolean hasRecoveryState(EconomyOrderData.OrderSnapshot snap) {
        if (snap == null) return false;
        return snap.hasEscrow()
                || snap.addonMetadata.containsKey(QUARANTINE_REASON)
                || snap.addonMetadata.containsKey(COMPENSATION_AMOUNT);
    }

    private void quarantineOrder(EconomyOrderData.OrderSnapshot snap, String reason) {
        quarantineOrder(snap, reason, false);
    }

    private void quarantineOrder(EconomyOrderData.OrderSnapshot snap, String reason, boolean preserveWithoutRecoveryState) {
        if (snap == null || (!preserveWithoutRecoveryState && !hasRecoveryState(snap))) return;
        indexPortfolioOrder(snap);
        if (quarantinedOrders.put(snap.orderId, snap) == null) {
            Economy.LOGGER.error("Quarantined {} ({}): {}. Recovery preserved - {} item stack(s), {} mB, providerEscrow={}, compensation={}",
                    reason, snap.orderId, snap.itemId, snap.reservedItems.size(),
                    snap.reservedFluids.stream().mapToInt(EconomyFluidStack::getAmount).sum(),
                    snap.externalReservation != null,
                    snap.addonMetadata.getOrDefault(COMPENSATION_AMOUNT, "none"));
        }
        if (backingData != null) backingData.putOrder(snap);
    }

    /** Persist an invalid order whose metadata records manual financial recovery work. */
    void preserveRecoveryOrder(Order order, String reason) {
        if (order == null) return;
        quarantineOrder(order.toSnapshot(), reason);
    }

    /** Return already-owned items without purchase restrictions, retaining exact escrow if storage is unavailable. */
    public boolean restoreOrPreserveItemEscrow(MarketIdentity escrowOwner, ICommodity commodity,
                                               List<ItemStack> items, java.math.BigDecimal pricePerUnit,
                                               net.minecraft.server.level.ServerLevel level, String reason) {
        NonNullList<ItemStack> retained = copyStacks(items);
        if (retained.isEmpty()) return true;
        if (level != null && AtomicStorageRestore.restoreEscrow(level, escrowOwner.storageAccount(), retained, List.of()))
            return true;
        int amount = VaultInventoryOps.total(retained);
        java.math.BigDecimal safePrice = pricePerUnit != null && pricePerUnit.signum() > 0
                ? pricePerUnit : java.math.BigDecimal.ONE;
        Order preserved = new Order(escrowOwner.storageOwner(), commodity, amount, amount, safePrice,
                IOrder.OrderType.SELL, null, retained, new ArrayList<>(), false);
        preserved.setIdentity(escrowOwner);
        preserved.markQuarantined(reason);
        quarantineOrder(preserved.toSnapshot(), reason);
        snapshotPortfolio(level, escrowOwner);
        return false;
    }

    /** Preserve provider-owned escrow that could not be safely released or completed. */
    public void preserveProviderReservation(UUID escrowOwner, ICommodity commodity, StorageReservation reservation,
                                            java.math.BigDecimal pricePerUnit, String reason) {
        if (escrowOwner != null) preserveProviderReservation(MarketIdentity.personal(escrowOwner), commodity, reservation, pricePerUnit, reason);
    }

    public void preserveProviderReservation(MarketIdentity escrowOwner, ICommodity commodity, StorageReservation reservation,
                                            java.math.BigDecimal pricePerUnit, String reason) {
        if (escrowOwner == null || commodity == null || reservation == null || reservation.amount() <= 0) return;
        java.math.BigDecimal safePrice = pricePerUnit != null && pricePerUnit.signum() > 0
                ? pricePerUnit : java.math.BigDecimal.ONE;
        Order preserved = new Order(escrowOwner.storageOwner(), commodity, reservation.amount(), reservation.amount(), safePrice,
                IOrder.OrderType.SELL, null, NonNullList.create(), new ArrayList<>(), false);
        preserved.setIdentity(escrowOwner);
        preserved.setExternalReservation(reservation);
        preserved.markQuarantined(reason);
        quarantineOrder(preserved.toSnapshot(), reason);
        snapshotPortfolio(EconomyApi.serverLevel().orElse(null), escrowOwner);
    }

    public void saveAll() {
        if (backingData == null) return;
        backingData.clearAll();
        for (Order order : orders.values()) {
            if (order.isValid()) backingData.putOrder(order.toSnapshot());
            else quarantineOrder(order.toSnapshot(), "order no longer valid at save time");
        }
        for (EconomyOrderData.OrderSnapshot snap : quarantinedOrders.values()) backingData.putOrder(snap);
    }

    private static CreateOrderResult rejection(ICommodity commodity, int quantity, java.math.BigDecimal pricePerUnit) {
        com.nstut.economy.util.OrderInputValidator.Rejection invalid =
                com.nstut.economy.util.OrderInputValidator.validateNewOrder(
                        quantity, pricePerUnit, commodity instanceof FluidCommodity);
        return invalid == null ? null : CreateOrderResult.rejected(quantity, invalid.key(), invalid.args());
    }

    public CreateOrderResult createSellOrder(UUID owner, ICommodity commodity, int quantity,
                                             java.math.BigDecimal pricePerUnit) {
        return createSellOrder(owner, commodity, quantity, pricePerUnit, NonNullList.create(), EconomyApi.serverLevel().orElse(null));
    }

    public CreateOrderResult createSellOrder(UUID owner, ICommodity commodity, int quantity,
                                             java.math.BigDecimal pricePerUnit, NonNullList<ItemStack> reservedItems) {
        return createSellOrder(owner, commodity, quantity, pricePerUnit, reservedItems, null);
    }

    public CreateOrderResult createSellOrder(UUID owner, ICommodity commodity, int quantity,
                                             java.math.BigDecimal pricePerUnit, NonNullList<ItemStack> reservedItems,
                                             net.minecraft.server.level.ServerLevel level) {
        return createSellOrder(owner, commodity, quantity, pricePerUnit, reservedItems, new ArrayList<>(), level);
    }

    public CreateOrderResult createSellOrder(UUID owner, ICommodity commodity, int quantity,
                                             java.math.BigDecimal pricePerUnit, NonNullList<ItemStack> reservedItems,
                                             List<EconomyFluidStack> reservedFluids,
                                             net.minecraft.server.level.ServerLevel level) {
        return createSellOrder(MarketIdentity.personal(owner), commodity, quantity, pricePerUnit, reservedItems, reservedFluids, level);
    }

    public CreateOrderResult createSellOrder(MarketIdentity identity, ICommodity commodity, int quantity,
                                             java.math.BigDecimal pricePerUnit, NonNullList<ItemStack> reservedItems,
                                             List<EconomyFluidStack> reservedFluids,
                                             net.minecraft.server.level.ServerLevel level) {
        UUID owner = identity.storageOwner();
        AccountRef storageAccount = identity.storageAccount();
        if (!validNewIdentity(identity))
            return rejectCancelledSell(identity, commodity, quantity, pricePerUnit, reservedItems, reservedFluids, level);

        CreateOrderResult invalid = rejection(commodity, quantity, pricePerUnit);
        if (invalid != null) return invalid;
        MarketEvents.OrderCreatePre pre = EconomyEvents.post(
                new MarketEvents.OrderCreatePre(identity, commodity, IOrder.OrderType.SELL, quantity, pricePerUnit));
        if (pre.isCancelled()) {
            return rejectCancelledSell(identity, commodity, quantity, pricePerUnit, reservedItems, reservedFluids, level);
        }

        StorageReservation external = null;
        if (level != null && (reservedItems == null || reservedItems.isEmpty())
                && (reservedFluids == null || reservedFluids.isEmpty())) {
            external = EconomyApi.storage().reserve(level, storageAccount, commodity, quantity).orElse(null);
            if (external == null) return CreateOrderResult.rejected(quantity, "ui.economy.error.insufficient_storage", List.of());
        }

        Order order = new Order(owner, commodity, quantity, quantity, pricePerUnit, IOrder.OrderType.SELL, null,
                copyStacks(reservedItems), copyFluidStacks(reservedFluids), false);
        order.setIdentity(identity);
        if (external != null) order.setExternalReservation(external);

        incomingPortfolioOrders.put(order.getOrderId(), order);
        indexPortfolioOrder(order);
        try {
        List<Order> matchingBuyOrders = getBuyOrders(commodity).stream()
                .filter(b -> b.getPricePerUnit().compareTo(pricePerUnit) >= 0 && !b.getPrincipal().equals(identity.principal()))
                .sorted(Comparator.comparing(Order::getPricePerUnit).reversed().thenComparing(Order::getCreatedAt))
                .collect(Collectors.toList());

        int filled = 0;
        for (Order buyOrder : matchingBuyOrders) {
            if (order.getQuantity() <= 0) break;
            int matchQty = Math.min(order.getQuantity(), buyOrder.getQuantity());
            IOrder.TransactionResult result = executeMatch(order, buyOrder, matchQty, level);
            if (result.success) {
                filled += result.quantityTransferred;
                if (backingData != null) {
                    if (buyOrder.getQuantity() == 0) backingData.removeOrder(buyOrder.getOrderId());
                    else backingData.putOrder(buyOrder.toSnapshot());
                }
            }
        }
        cleanupOrders();

        if (order.getQuantity() > 0 && order.isValid()) {
            registerOrder(order);
            EconomyEvents.post(new MarketEvents.OrderCreated(order, quantity, filled));
            return CreateOrderResult.posted(order, quantity, filled);
        } else if (filled > 0) {
            if (order.getExternalReservation() != null) quarantineOrder(order.toSnapshot(), "filled order retained provider escrow");
            EconomyEvents.post(new MarketEvents.OrderCreated(order, quantity, filled));
            return CreateOrderResult.filled(quantity, filled);
        } else if (order.getExternalReservation() != null) {
            quarantineOrder(order.toSnapshot(), "SELL creation failed with provider escrow still attached");
        } else if (backingData != null) {
            backingData.removeOrder(order.getOrderId());
        }
        return CreateOrderResult.rejected(quantity, "ui.economy.error.order_rejected", List.of());
        } finally {
            incomingPortfolioOrders.remove(order.getOrderId());
            refreshPortfolioIndex(order.getOrderId());
            snapshotPortfolio(level, identity);
        }
    }

    private CreateOrderResult rejectCancelledSell(MarketIdentity identity, ICommodity commodity, int quantity,
                                                  java.math.BigDecimal pricePerUnit,
                                                  NonNullList<ItemStack> reservedItems,
                                                  List<EconomyFluidStack> reservedFluids,
                                                  net.minecraft.server.level.ServerLevel level) {
        UUID owner = identity.actor();
        AccountRef storageAccount = identity.storageAccount();
        NonNullList<ItemStack> itemRemainder = copyStacks(reservedItems);
        List<EconomyFluidStack> fluidRemainder = copyFluidStacks(reservedFluids);

        if (level != null && (!itemRemainder.isEmpty() || !fluidRemainder.isEmpty())
                && AtomicStorageRestore.restoreEscrow(level, storageAccount, itemRemainder, fluidRemainder)) {
            itemRemainder.clear();
            fluidRemainder.clear();
        }

        int retainedItems = VaultInventoryOps.total(itemRemainder);
        int retainedFluid = fluidRemainder.stream().mapToInt(EconomyFluidStack::getAmount).sum();
        int retained = retainedItems + retainedFluid;
        if (retained > 0) {
            Order preserved = new Order(owner, commodity, retained, retained, pricePerUnit,
                    IOrder.OrderType.SELL, null, itemRemainder, fluidRemainder, false);
            preserved.setIdentity(identity);
            preserved.markQuarantined("order_create_pre_cancelled");
            quarantineOrder(preserved.toSnapshot(), "OrderCreatePre cancellation could not fully restore pre-extracted escrow");
            Economy.LOGGER.error("Preserved {} unreturned escrow unit(s) for cancelled SELL creation by {}",
                    retained, owner);
            snapshotPortfolio(level, identity);
        }
        return CreateOrderResult.rejected(quantity, "ui.economy.error.order_cancelled", List.of());
    }

    private static List<EconomyFluidStack> dropFluidPrefix(List<EconomyFluidStack> stacks, int amount) {
        List<EconomyFluidStack> result = new ArrayList<>();
        int drop = Math.max(0, amount);
        for (EconomyFluidStack stack : stacks) {
            if (stack == null || stack.isEmpty()) continue;
            if (drop >= stack.getAmount()) {
                drop -= stack.getAmount();
                continue;
            }
            EconomyFluidStack copy = stack.copy();
            if (drop > 0) {
                copy.shrink(drop);
                drop = 0;
            }
            if (!copy.isEmpty()) result.add(copy);
        }
        return result;
    }

    private static List<EconomyFluidStack> copyFluidStacks(List<EconomyFluidStack> stacks) {
        List<EconomyFluidStack> copy = new ArrayList<>();
        if (stacks != null) for (EconomyFluidStack stack : stacks) if (stack != null && !stack.isEmpty()) copy.add(stack.copy());
        return copy;
    }

    public CreateOrderResult createBuyOrder(UUID owner, ICommodity commodity, int quantity,
                                            java.math.BigDecimal pricePerUnit) {
        return createBuyOrder(owner, commodity, quantity, pricePerUnit, false, EconomyApi.serverLevel().orElse(null));
    }

    public CreateOrderResult createBuyOrder(UUID owner, ICommodity commodity, int quantity,
                                            java.math.BigDecimal pricePerUnit, net.minecraft.server.level.ServerLevel level) {
        return createBuyOrder(owner, commodity, quantity, pricePerUnit, false, level);
    }

    public CreateOrderResult createBuyOrder(UUID owner, ICommodity commodity, int quantity,
                                            java.math.BigDecimal pricePerUnit, boolean isInfinite,
                                            net.minecraft.server.level.ServerLevel level) {
        return createBuyOrder(MarketIdentity.personal(owner), commodity, quantity, pricePerUnit, isInfinite, level);
    }

    public CreateOrderResult createBuyOrder(MarketIdentity identity, ICommodity commodity, int quantity,
                                            java.math.BigDecimal pricePerUnit, boolean isInfinite,
                                            net.minecraft.server.level.ServerLevel level) {
        UUID owner = identity.storageOwner();
        AccountRef storageAccount = identity.storageAccount();
        if (!validNewIdentity(identity)) return CreateOrderResult.rejected(quantity, "ui.economy.error.team_permission", List.of(EconomyApi.teamEconomy().spendRole().name()));
        CreateOrderResult invalid = rejection(commodity, quantity, pricePerUnit);
        if (invalid != null) return invalid;
        MarketEvents.OrderCreatePre pre = EconomyEvents.post(
                new MarketEvents.OrderCreatePre(identity, commodity, IOrder.OrderType.BUY, quantity, pricePerUnit));
        if (pre.isCancelled()) return CreateOrderResult.rejected(quantity, "ui.economy.error.order_cancelled", List.of());
        Order order = new Order(owner, commodity, quantity, quantity, pricePerUnit,
                IOrder.OrderType.BUY, null, NonNullList.create(), isInfinite);
        order.setIdentity(identity);

        List<Order> matchingSellOrders = getSellOrders(commodity).stream()
                .filter(s -> s.getPricePerUnit().compareTo(pricePerUnit) <= 0 && !s.getPrincipal().equals(identity.principal()))
                .sorted(Comparator.comparing(Order::getPricePerUnit).thenComparing(Order::getCreatedAt))
                .collect(Collectors.toList());

        int filled = 0;
        for (Order sellOrder : matchingSellOrders) {
            if (!order.isInfinite() && order.getQuantity() <= 0) break;
            int matchQty = order.isInfinite() ? sellOrder.getQuantity() : Math.min(order.getQuantity(), sellOrder.getQuantity());
            IOrder.TransactionResult result = executeMatch(sellOrder, order, matchQty, level);
            if (result.success) {
                filled += result.quantityTransferred;
                if (backingData != null) {
                    if (sellOrder.getQuantity() == 0) backingData.removeOrder(sellOrder.getOrderId());
                    else backingData.putOrder(sellOrder.toSnapshot());
                }
            }
        }
        cleanupOrders();

        if (order.isValid()) {
            registerOrder(order);
            EconomyEvents.post(new MarketEvents.OrderCreated(order, quantity, filled));
            return CreateOrderResult.posted(order, quantity, filled);
        } else if (filled > 0) {
            EconomyEvents.post(new MarketEvents.OrderCreated(order, quantity, filled));
            return CreateOrderResult.filled(quantity, filled);
        } else if (backingData != null) {
            backingData.removeOrder(order.getOrderId());
        }
        return CreateOrderResult.rejected(quantity, "ui.economy.error.order_rejected", List.of());
    }

    /** Guard both book entries through payment, delivery, callbacks and quantity accounting. */
    private IOrder.TransactionResult executeMatch(Order sell, Order buy, int quantity,
                                                  net.minecraft.server.level.ServerLevel level) {
        if (!buy.beginExecution()) return IOrder.TransactionResult.failure("Buy order execution is already in progress");
        try {
            if (!buy.isValid() || !buy.isAuthorized()) return IOrder.TransactionResult.failure("Invalid buy order");
            IOrder.TransactionResult result = sell.executePartial(buy.getIdentity(), quantity, level);
            if (result.success) buy.reduceQuantity(result.quantityTransferred);
            return result;
        } finally {
            buy.endExecution();
        }
    }

    @Override
    public boolean editOrder(UUID orderId, UUID requester, int newQuantity, java.math.BigDecimal newPrice, boolean isInfinite) {
        return editOrder(orderId, requester, newQuantity, newPrice, isInfinite, EconomyApi.serverLevel().orElse(null));
    }

    public boolean editOrder(UUID orderId, UUID requester, int newQuantity, java.math.BigDecimal newPrice,
                             boolean isInfinite, net.minecraft.server.level.ServerLevel level) {
        Order order = orders.get(orderId);
        if (order == null || order.isExecutionInProgress() || !order.getIdentity().canManage(requester, EconomyApi.teamEconomy()) || !order.isAuthorized() || !order.isValid()) return false;
        if (!com.nstut.economy.util.OrderInputValidator.isValidNewOrder(
                Math.max(1, newQuantity), newPrice, order.getCommodity() instanceof FluidCommodity)) return false;
        boolean requiresQuantity = order.getType() == IOrder.OrderType.SELL || !isInfinite;
        if (requiresQuantity) {
            if (newQuantity <= 0 || newQuantity > com.nstut.economy.config.EconomyConfig.getInstance().getMaxOrderQuantity()) return false;
        } else if (newQuantity < 0 || newQuantity > com.nstut.economy.config.EconomyConfig.getInstance().getMaxOrderQuantity()) return false;

        if (order.getType() == IOrder.OrderType.SELL) {
            // Provider reservations are opaque/provider-owned. Without an atomic provider resize contract,
            // changing quantity would desynchronize the live order from its exact escrow.
            if (order.getExternalReservation() != null && newQuantity != order.getQuantity()) return false;

            if (order.getExternalReservation() == null && order.getCommodity() instanceof ItemCommodity ic && level != null) {
                int currentQty = order.getQuantity();
                if (newQuantity > currentQty) {
                    int needed = newQuantity - currentQty;
                    if (needed > com.nstut.economy.config.EconomyConfig.getInstance().getMaxOrderQuantity()) return false;
                    int available = com.nstut.economy.blocks.VaultManager.countItemInVaults(level, order.getStorageAccount(), ic);
                    if (available < needed) return false;
                    NonNullList<ItemStack> extracted = NonNullList.create();
                    if (!com.nstut.economy.blocks.VaultManager.extractItemFromVaults(level, order.getStorageAccount(), ic, needed, extracted)) {
                        if (!extracted.isEmpty() && !AtomicStorageRestore.restoreEscrow(level, order.getStorageAccount(), extracted, List.of())) {
                            Economy.LOGGER.error("Could not atomically restore partial Vault extraction while editing order {}", orderId);
                        }
                        return false;
                    }
                    order.getReservedItems().addAll(extracted);
                } else if (newQuantity < currentQty) {
                    int excess = currentQty - newQuantity;
                    if (order.getEscrowedItemCount() < excess || !returnItemsToVaults(level, order.getStorageAccount(), order, excess)) return false;
                }
            } else if (order.getExternalReservation() == null && order.getCommodity() instanceof FluidCommodity fc && level != null) {
                net.minecraft.world.level.material.Fluid fluid = fc.getFluid();
                int currentQty = order.getQuantity();
                if (newQuantity > currentQty) {
                    int needed = newQuantity - currentQty;
                    if (needed > com.nstut.economy.config.EconomyConfig.getInstance().getMaxOrderQuantity()) return false;
                    int available = com.nstut.economy.blocks.TankManager.countFluidInTanks(level, order.getStorageAccount(), fluid);
                    if (available < needed) return false;
                    List<EconomyFluidStack> drained = new ArrayList<>();
                    int drainedAmount = com.nstut.economy.blocks.TankManager.extractFluidFromTanks(level, order.getStorageAccount(), fluid, needed, drained);
                    if (drainedAmount < needed) {
                        if (!drained.isEmpty() && !AtomicStorageRestore.restoreEscrow(level, order.getStorageAccount(), List.of(), drained)) {
                            Economy.LOGGER.error("Could not atomically restore partial Tank extraction while editing order {}", orderId);
                        }
                        return false;
                    }
                    order.getReservedFluids().addAll(drained);
                } else if (newQuantity < currentQty) {
                    int excess = currentQty - newQuantity;
                    if (!returnFluidToTanks(level, order.getStorageAccount(), order, excess)) return false;
                }
            }
            order.setQuantity(newQuantity); order.setPricePerUnit(newPrice); order.setInfinite(false);
        } else {
            order.setPricePerUnit(newPrice); order.setInfinite(isInfinite);
            if (!isInfinite) {
                order.setQuantity(newQuantity);
                order.setInitialQuantity(Math.max(newQuantity, order.getInitialQuantity()));
            } else order.setQuantity(newQuantity > 0 ? newQuantity : 1);
        }
        if (backingData != null) backingData.putOrder(order.toSnapshot());
        EconomyEvents.post(new MarketEvents.OrderEdited(order));
        matchAllPendingOrders(level);
        snapshotPortfolio(level, order.getIdentity());
        return true;
    }

    private static boolean returnItemsToVaults(net.minecraft.server.level.ServerLevel level, AccountRef requester,
                                               Order order, int qty) {
        NonNullList<ItemStack> returnItems = NonNullList.create();
        int countToReturn = qty;
        for (ItemStack stack : order.getReservedItems()) {
            if (countToReturn <= 0) break;
            if (stack == null || stack.isEmpty()) continue;
            int take = Math.min(countToReturn, stack.getCount());
            ItemStack part = stack.copy(); part.setCount(take); returnItems.add(part); countToReturn -= take;
        }
        if (countToReturn > 0 || returnItems.isEmpty()) return false;
        if (!AtomicStorageRestore.restoreEscrow(level, requester, returnItems, List.of())) {
            Economy.LOGGER.error("Vault restoration failed atomically while editing order {}; escrow left untouched", orderIdSafe(order));
            return false;
        }
        order.consumeEscrow(qty);
        return true;
    }

    private static boolean returnFluidToTanks(net.minecraft.server.level.ServerLevel level, AccountRef requester,
                                              Order order, int qty) {
        List<EconomyFluidStack> parts = new ArrayList<>();
        int toTake = qty;
        for (EconomyFluidStack fs : order.getReservedFluids()) {
            if (toTake <= 0) break;
            if (fs == null || fs.isEmpty()) continue;
            EconomyFluidStack part = fs.copy(); part.setAmount(Math.min(toTake, fs.getAmount())); parts.add(part); toTake -= part.getAmount();
        }
        if (toTake > 0 || parts.isEmpty()) return false;
        if (!AtomicStorageRestore.restoreEscrow(level, requester, List.of(), parts)) {
            Economy.LOGGER.error("Tank restoration failed atomically while editing order {}; escrow left untouched", orderIdSafe(order));
            return false;
        }
        order.consumeEscrow(qty);
        return true;
    }

    private static UUID orderIdSafe(Order order) { return order.getOrderId(); }

    private static NonNullList<ItemStack> copyStacks(List<ItemStack> original) {
        NonNullList<ItemStack> copy = NonNullList.create();
        if (original != null) for (ItemStack stack : original) if (stack != null && !stack.isEmpty()) copy.add(stack.copy());
        return copy;
    }

    public static final UUID SERVER_ID = new UUID(0, 0);

    public Order createServerBuyOrder(ICommodity commodity, int quantity, java.math.BigDecimal pricePerUnit) {
        if (!com.nstut.economy.util.OrderInputValidator.isValidNewOrder(quantity, pricePerUnit, commodity instanceof FluidCommodity)) return null;
        if (EconomyEvents.post(new MarketEvents.OrderCreatePre(SERVER_ID, commodity, IOrder.OrderType.BUY, quantity, pricePerUnit)).isCancelled()) return null;
        Order order = new Order(SERVER_ID, commodity, quantity, pricePerUnit, IOrder.OrderType.BUY, null);
        order.setServerOrder(true); registerOrder(order); EconomyEvents.post(new MarketEvents.OrderCreated(order, quantity, 0)); return order;
    }

    public Order createServerSellOrder(ICommodity commodity, int quantity, java.math.BigDecimal pricePerUnit) {
        if (!com.nstut.economy.util.OrderInputValidator.isValidNewOrder(quantity, pricePerUnit, commodity instanceof FluidCommodity)) return null;
        if (EconomyEvents.post(new MarketEvents.OrderCreatePre(SERVER_ID, commodity, IOrder.OrderType.SELL, quantity, pricePerUnit)).isCancelled()) return null;
        Order order = new Order(SERVER_ID, commodity, quantity, pricePerUnit, IOrder.OrderType.SELL, null);
        order.setServerOrder(true); registerOrder(order); EconomyEvents.post(new MarketEvents.OrderCreated(order, quantity, 0)); return order;
    }

    private void registerOrder(Order order) {
        orders.put(order.getOrderId(), order);
        indexPortfolioOrder(order);
        commodityIndex.computeIfAbsent(CommodityKey.of(order.getCommodity()), k -> new ArrayList<>()).add(order);
        if (backingData != null) backingData.putOrder(order.toSnapshot());
    }

    public Optional<Order> getOrder(UUID orderId) { return Optional.ofNullable(orders.get(orderId)); }
    public boolean cancelOrder(UUID orderId, UUID requester) {
        return cancelOrder(orderId, requester, EconomyApi.serverLevel().orElse(null));
    }

    public boolean cancelOrder(UUID orderId, UUID requester, net.minecraft.server.level.ServerLevel level) {
        Order order = orders.get(orderId);
        if (order == null || order.isExecutionInProgress() || !order.getIdentity().canManage(requester, EconomyApi.teamEconomy())) return false;
        return cancelForRecovery(order, level);
    }

    private boolean cancelForRecovery(Order order, net.minecraft.server.level.ServerLevel level) {
        UUID orderId = order.getOrderId();
        AccountRef requester = order.getStorageAccount();
        if (!order.canCancel() || order.hasCompensationDue()) return false;

        if (order.getType() == IOrder.OrderType.SELL && !order.isServerOrder() && order.getExternalReservation() != null) {
            if (level == null) return false;
            var provider = EconomyApi.storage().provider(order.getExternalReservation().providerId()).orElse(null);
            if (provider == null) return false;
            try {
                if (!provider.release(level, order.getExternalReservation())) return false;
            } catch (RuntimeException failure) {
                Economy.LOGGER.error("Storage provider {} threw while cancelling order {}; order and escrow kept intact",
                        provider.id(), orderId, failure);
                return false;
            }
            order.setExternalReservation(null);
        }

        if (order.getType() == IOrder.OrderType.SELL && !order.isServerOrder()
                && (!order.getReservedItems().isEmpty() || !order.getReservedFluids().isEmpty())) {
            if (level == null) {
                Economy.LOGGER.warn("Refusing to cancel order {} without a world to restore escrow into", orderId);
                return false;
            }
            if (!AtomicStorageRestore.restoreEscrow(level, requester,
                    order.getReservedItems(), order.getReservedFluids())) {
                Economy.LOGGER.error("Storage restoration failed atomically while cancelling order {}; order kept intact", orderId);
                return false;
            }
        }

        if (order.cancelInternal()) {
            removeOrder(order); EconomyEvents.post(new MarketEvents.OrderCancelled(orderId, order.getIdentity()));
            snapshotPortfolio(level, order.getIdentity());
            return true;
        }
        Economy.LOGGER.error("Order {} passed cancellability check but internal cancel failed; keeping order intact", orderId);
        return false;
    }

    private void removeOrder(Order order) {
        orders.remove(order.getOrderId());
        List<Order> commodityOrders = commodityIndex.get(CommodityKey.of(order.getCommodity()));
        if (commodityOrders != null) commodityOrders.remove(order);
        if (backingData != null) backingData.removeOrder(order.getOrderId());
        refreshPortfolioIndex(order.getOrderId());
    }

    private static void snapshotPortfolio(net.minecraft.server.level.ServerLevel level, MarketIdentity identity) {
        if (level == null) return;
        for (AccountRef account : Order.affectedPortfolioAccounts(identity))
            com.nstut.economy.data.PortfolioValuation.invalidate(level, account);
        if (!com.nstut.economy.core.PortfolioOperation.isActive()) Order.recordPortfolioSnapshots(level, identity);
    }

    public List<Order> getSellOrders(ICommodity commodity) {
        return getOrdersByType(commodity, IOrder.OrderType.SELL).stream().sorted(Comparator.comparing(Order::getPricePerUnit)).collect(Collectors.toList());
    }
    public List<Order> getBuyOrders(ICommodity commodity) {
        return getOrdersByType(commodity, IOrder.OrderType.BUY).stream().sorted(Comparator.comparing(Order::getPricePerUnit).reversed()).collect(Collectors.toList());
    }
    @Override public List<Order> getOrders(ICommodity commodity) { return getAllOrders(commodity); }
    public List<Order> getAllOrders(ICommodity commodity) {
        return getAllOrders(CommodityKey.of(commodity));
    }
    public List<Order> getAllOrders(CommodityKey key) {
        return commodityIndex.getOrDefault(key, Collections.emptyList()).stream().filter(Order::isValid).collect(Collectors.toList());
    }
    public List<Order> getAllOrders() {
        return orders.values().stream().filter(Order::isValid).sorted(Comparator.comparing(Order::getCreatedAt).reversed()).collect(Collectors.toList());
    }
    private List<Order> getOrdersByType(ICommodity commodity, IOrder.OrderType type) {
        return commodityIndex.getOrDefault(CommodityKey.of(commodity), Collections.emptyList()).stream().filter(o -> o.isValid() && o.getType() == type).collect(Collectors.toList());
    }
    public List<Order> getPlayerOrders(UUID player) {
        return orders.values().stream().filter(o -> o.getIdentity().canManage(player, EconomyApi.teamEconomy()) && o.isValid()).sorted(Comparator.comparing(Order::getCreatedAt).reversed()).collect(Collectors.toList());
    }
    public Optional<Order> getPlayerOrderByIndex(UUID player, int index) {
        List<Order> playerOrders = getPlayerOrders(player); return index < 0 || index >= playerOrders.size() ? Optional.empty() : Optional.of(playerOrders.get(index));
    }
    public Optional<Order> getGlobalOrderByIndex(int index) {
        List<Order> all = getAllOrders(); return index < 0 || index >= all.size() ? Optional.empty() : Optional.of(all.get(index));
    }
    public Optional<Order> getGlobalOrderByIndex(ICommodity commodity, int index) {
        List<Order> all = getAllOrders(commodity).stream().sorted(Comparator.comparing(Order::getCreatedAt).reversed()).collect(Collectors.toList());
        return index < 0 || index >= all.size() ? Optional.empty() : Optional.of(all.get(index));
    }

    public void cleanupOrders() {
        List<Order> toRemove = orders.values().stream().filter(o -> !o.isExecutionInProgress() && !o.isValid()).collect(Collectors.toList());
        for (Order order : toRemove) {
            boolean holdsRecovery = !order.getReservedItems().isEmpty() || !order.getReservedFluids().isEmpty()
                    || order.getExternalReservation() != null || order.hasCompensationDue();
            EconomyOrderData.OrderSnapshot recovery = holdsRecovery ? order.toSnapshot() : null;
            removeOrder(order);
            if (recovery != null) quarantineOrder(recovery, "invalid order retained recovery state");
        }
    }

    public Optional<java.math.BigDecimal> getBestSellPrice(ICommodity commodity) { return getSellOrders(commodity).stream().findFirst().map(Order::getPricePerUnit); }
    public Optional<java.math.BigDecimal> getBestBuyPrice(ICommodity commodity) { return getBuyOrders(commodity).stream().findFirst().map(Order::getPricePerUnit); }

    public boolean hasTeamRecoveryReferences(UUID teamId) {
        var principal = com.nstut.economy.api.AccountRef.team(teamId);
        if (orders.values().stream().anyMatch(order -> order.getPrincipal().equals(principal))) return true;
        if (quarantinedOrders.values().stream().anyMatch(order -> order.identity.principal().equals(principal)
                || order.addonMetadata.containsValue(principal.toString()))) return true;
        // Unknown raw data may hold an obligation; do not pay out until it has been recovered.
        return backingData != null && !backingData.getQuarantinedOrders().isEmpty();
    }

    public void revalidateTeamOrders(net.minecraft.server.level.ServerLevel level) {
        var teams = EconomyApi.teamEconomy();
        if (!teams.isProviderAvailable()) return;
        var provider = teams.provider().orElse(null);
        if (provider == null) return;
        EconomyId providerId = provider.providerId();
        for (Order order : List.copyOf(orders.values())) {
            if (order.getPrincipal().kind() != AccountKind.TEAM) continue;
            // Provider disappearance/switching must not mutate another Team domain's durable orders.
            // Unknown pre-provenance orders are preserved until a provider positively resolves and claims the wallet.
            if (!com.nstut.economy.api.internal.TeamEconomyLifecycleBridge.ownsProvider(
                    providerId, order.getPrincipal().id())) continue;
            if (!order.isAuthorized()) {
                // If storage cannot accept escrow, keep the order and retry on the next tick.
                // Execution always checks fresh authorization independently of this sweep.
                cancelForRecovery(order, level);
            }
        }
    }

    private static boolean validNewIdentity(MarketIdentity identity) {
        return identity != null
                && (identity.principal().kind() == AccountKind.PLAYER || identity.principal().kind() == AccountKind.TEAM)
                && identity.storageAccount().equals(identity.principal())
                && identity.authorized(EconomyApi.teamEconomy());
    }

    @Override
    public CreateOrderResult createBuyOrder(MarketIdentity identity, ICommodity commodity, int quantity, java.math.BigDecimal price) {
        return createBuyOrder(identity, commodity, quantity, price, false, EconomyApi.serverLevel().orElse(null));
    }

    @Override
    public CreateOrderResult createSellOrder(MarketIdentity identity, ICommodity commodity, int quantity, java.math.BigDecimal price) {
        return createSellOrder(identity, commodity, quantity, price, NonNullList.create(), new ArrayList<>(), EconomyApi.serverLevel().orElse(null));
    }

    public void matchAllPendingOrders(net.minecraft.server.level.ServerLevel level) {
        revalidateTeamOrders(level);
        if (orders.isEmpty()) return;
        List<Order> allSell = orders.values().stream()
                .filter(o -> o.isValid() && o.getType() == IOrder.OrderType.SELL)
                .sorted(Comparator.comparing(Order::getPricePerUnit).thenComparing(Order::getCreatedAt)).collect(Collectors.toList());
        for (Order sellOrder : allSell) {
            if (!sellOrder.isValid()) continue;
            List<Order> matchingBuyOrders = getBuyOrders(sellOrder.getCommodity()).stream()
                    .filter(b -> b.isValid() && b.getPricePerUnit().compareTo(sellOrder.getPricePerUnit()) >= 0 && !b.getPrincipal().equals(sellOrder.getPrincipal()))
                    .sorted(Comparator.comparing(Order::getPricePerUnit).reversed().thenComparing(Order::getCreatedAt)).collect(Collectors.toList());
            for (Order buyOrder : matchingBuyOrders) {
                if (!sellOrder.isValid()) break;
                int matchQty = buyOrder.isInfinite() ? sellOrder.getQuantity() : Math.min(sellOrder.getQuantity(), buyOrder.getQuantity());
                if (matchQty <= 0) continue;
                IOrder.TransactionResult result = executeMatch(sellOrder, buyOrder, matchQty, level);
                if (result.success) {
                    if (backingData != null) {
                        if (!buyOrder.isInfinite() && buyOrder.getQuantity() == 0) backingData.removeOrder(buyOrder.getOrderId());
                        else backingData.putOrder(buyOrder.toSnapshot());
                        if (sellOrder.getQuantity() == 0) backingData.removeOrder(sellOrder.getOrderId());
                        else backingData.putOrder(sellOrder.toSnapshot());
                    }
                }
            }
        }
        cleanupOrders();
    }

    public Map<CommodityKey, List<Order>> getCommodityIndex() { return Collections.unmodifiableMap(commodityIndex); }
}

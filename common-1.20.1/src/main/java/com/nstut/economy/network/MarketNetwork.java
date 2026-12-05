package com.nstut.economy.network;

import com.nstut.Economy;
import com.nstut.economy.api.IAccountManager;
import com.nstut.economy.api.MarketPriceQuotes;
import com.nstut.economy.api.IOrder;
import com.nstut.economy.blocks.TankBlockEntity;
import com.nstut.economy.blocks.TankManager;
import com.nstut.economy.blocks.TankMenu;
import com.nstut.economy.blocks.VaultBlockEntity;
import com.nstut.economy.blocks.VaultManager;
import com.nstut.economy.config.EconomyConfig;
import com.nstut.economy.data.EconomyTradeData;
import com.nstut.economy.data.TradeLedger;
import com.nstut.economy.trading.FluidCommodity;
import com.nstut.economy.trading.ItemCommodity;
import com.nstut.economy.trading.Order;
import com.nstut.economy.trading.OrderManager;
import com.nstut.economy.util.CommodityUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import dev.architectury.networking.NetworkChannel;
import dev.architectury.networking.NetworkManager;
import com.nstut.economy.platform.Services;
import java.util.function.Supplier;

public class MarketNetwork {
    public static final NetworkChannel CHANNEL = NetworkChannel.create(
            new ResourceLocation(Economy.MOD_ID, "market_v4"));

    private static boolean initialized = false;

    public static synchronized void init() {
        if (initialized) return;
        initialized = true;
        // Expose the existing Market quotation logic to addons without leaking
        // OrderManager/TradeLedger implementation types into the public API.
        MarketPriceQuotes.install(itemId -> {
            try {
                var manager = Economy.getOrderManager();
                return manager == null || com.nstut.economy.api.EconomyApi.serverLevel().isEmpty() ? java.util.Optional.empty()
                        : com.nstut.economy.trading.ItemPriceQuotation.quote(manager, itemId);
            } catch (RuntimeException notReady) {
                return java.util.Optional.empty();
            }
        });
        CHANNEL.register(SyncItemListPacket.class, SyncItemListPacket::encode, SyncItemListPacket::decode, SyncItemListPacket::handle);
        CHANNEL.register(SyncItemVariantDataPacket.class, SyncItemVariantDataPacket::encode, SyncItemVariantDataPacket::decode, SyncItemVariantDataPacket::handle);
        CHANNEL.register(RequestItemDetailPacket.class, RequestItemDetailPacket::encode, RequestItemDetailPacket::decode, RequestItemDetailPacket::handle);
        CHANNEL.register(SyncItemDetailPacket.class, SyncItemDetailPacket::encode, SyncItemDetailPacket::decode, SyncItemDetailPacket::handle);
        CHANNEL.register(CreateOrderPacket.class, CreateOrderPacket::encode, CreateOrderPacket::decode, CreateOrderPacket::handle);
        CHANNEL.register(AcceptOrderPacket.class, AcceptOrderPacket::encode, AcceptOrderPacket::decode, AcceptOrderPacket::handle);
        CHANNEL.register(CancelOrderPacket.class, CancelOrderPacket::encode, CancelOrderPacket::decode, CancelOrderPacket::handle);
        CHANNEL.register(RequestRefreshPacket.class, RequestRefreshPacket::encode, RequestRefreshPacket::decode, RequestRefreshPacket::handle);
        CHANNEL.register(RequestOrderHistoryPacket.class, RequestOrderHistoryPacket::encode, RequestOrderHistoryPacket::decode, RequestOrderHistoryPacket::handle);
        CHANNEL.register(SyncOrderHistoryPacket.class, SyncOrderHistoryPacket::encode, SyncOrderHistoryPacket::decode, SyncOrderHistoryPacket::handle);
        CHANNEL.register(RequestVaultInfoPacket.class, RequestVaultInfoPacket::encode, RequestVaultInfoPacket::decode, RequestVaultInfoPacket::handle);
        CHANNEL.register(SyncVaultInfoPacket.class, SyncVaultInfoPacket::encode, SyncVaultInfoPacket::decode, SyncVaultInfoPacket::handle);
        CHANNEL.register(ToggleVaultModePacket.class, ToggleVaultModePacket::encode, ToggleVaultModePacket::decode, ToggleVaultModePacket::handle);
        CHANNEL.register(ToggleTankModePacket.class, ToggleTankModePacket::encode, ToggleTankModePacket::decode, ToggleTankModePacket::handle);
        CHANNEL.register(RequestPortfolioPacket.class, RequestPortfolioPacket::encode, RequestPortfolioPacket::decode, RequestPortfolioPacket::handle);
        CHANNEL.register(SyncPortfolioPacket.class, SyncPortfolioPacket::encode, SyncPortfolioPacket::decode, SyncPortfolioPacket::handle);
        CHANNEL.register(EditOrderPacket.class, EditOrderPacket::encode, EditOrderPacket::decode, EditOrderPacket::handle);
        CHANNEL.register(RequestActiveOrdersPacket.class, RequestActiveOrdersPacket::encode, RequestActiveOrdersPacket::decode, RequestActiveOrdersPacket::handle);
        CHANNEL.register(SyncActiveOrdersPacket.class, SyncActiveOrdersPacket::encode, SyncActiveOrdersPacket::decode, SyncActiveOrdersPacket::handle);
        CHANNEL.register(MarketActionResultPacket.class, MarketActionResultPacket::encode, MarketActionResultPacket::decode, MarketActionResultPacket::handle);
        CHANNEL.register(SelectMarketWalletPacket.class, SelectMarketWalletPacket::encode, SelectMarketWalletPacket::decode, SelectMarketWalletPacket::handle);
        CHANNEL.register(TeamTreasuryPacket.class, TeamTreasuryPacket::encode, TeamTreasuryPacket::decode, TeamTreasuryPacket::handle);
        CHANNEL.register(SetStorageOwnerPacket.class, SetStorageOwnerPacket::encode, SetStorageOwnerPacket::decode, SetStorageOwnerPacket::handle);
        CHANNEL.register(RequestPlayerListPacket.class, RequestPlayerListPacket::encode, RequestPlayerListPacket::decode, RequestPlayerListPacket::handle);
        CHANNEL.register(SyncPlayerListPacket.class, SyncPlayerListPacket::encode, SyncPlayerListPacket::decode, SyncPlayerListPacket::handle);
        CHANNEL.register(PlayerPaymentPacket.class, PlayerPaymentPacket::encode, PlayerPaymentPacket::decode, PlayerPaymentPacket::handle);
        CHANNEL.register(SetStorageRoutingPacket.class, SetStorageRoutingPacket::encode, SetStorageRoutingPacket::decode, SetStorageRoutingPacket::handle);
    }

    public enum Action { CREATE_ORDER, ACCEPT_ORDER, CANCEL_ORDER, EDIT_ORDER, WALLET, TREASURY, STORAGE, PAYMENT }
    public enum Result { SUCCESS, WARNING, ERROR }

    // Enum identity is serialized by ordinal; never reorder or insert constants.
    public static final int MAX_RESULT_ARGS = 8;

    public static final class MarketActionResultPacket {
        public final Action action;
        public final Result result;
        public final String messageKey;
        public final List<String> args;

        public MarketActionResultPacket(Action action, Result result, String messageKey, List<String> args) {
            this.action = action; this.result = result; this.messageKey = messageKey; this.args = List.copyOf(args);
        }
        public static void encode(MarketActionResultPacket pkt, FriendlyByteBuf buf) {
            buf.writeEnum(pkt.action); buf.writeEnum(pkt.result); buf.writeUtf(pkt.messageKey);
            buf.writeInt(Math.min(pkt.args.size(), MAX_RESULT_ARGS));
            for (int i = 0; i < Math.min(pkt.args.size(), MAX_RESULT_ARGS); i++) buf.writeUtf(pkt.args.get(i));
        }
        public static MarketActionResultPacket decode(FriendlyByteBuf buf) {
            Action action = buf.readEnum(Action.class); Result result = buf.readEnum(Result.class);
            String key = buf.readUtf();
            int count = buf.readInt();
            if (count < 0 || count > MAX_RESULT_ARGS) {
                throw new io.netty.handler.codec.DecoderException("Invalid action result argument count: " + count);
            }
            List<String> args = new ArrayList<>();
            for (int i = 0; i < count; i++) args.add(buf.readUtf());
            return new MarketActionResultPacket(action, result, key, args);
        }
        public static void handle(MarketActionResultPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleActionResult(pkt));
        }
    }

    private static void sendActionResult(ServerPlayer player, Action action, Result result, String key, String... args) {
        CHANNEL.sendToPlayer(player, new MarketActionResultPacket(action, result, key, List.of(args)));
    }

    private static com.nstut.economy.api.AccountRef selectedMarketAccount(ServerPlayer player) {
        UUID actor = player.getUUID();
        com.nstut.economy.api.AccountRef selected = com.nstut.economy.server.MarketWalletSelection.selected(actor);
        if (selected.kind() == com.nstut.economy.api.AccountKind.TEAM
                && !com.nstut.economy.api.EconomyApi.teamEconomy().canSpend(actor, selected.id())) {
            com.nstut.economy.server.MarketWalletSelection.selectPersonal(actor);
            return com.nstut.economy.api.AccountRef.player(actor);
        }
        return selected;
    }

    private static void sendStorageModeDenied(ServerPlayer player, com.nstut.economy.api.AccountRef owner) {
        if (owner != null && owner.kind() == com.nstut.economy.api.AccountKind.TEAM) {
            sendActionResult(player, Action.STORAGE, Result.WARNING,
                    "ui.economy.toast.storage_mode_team_permission",
                    com.nstut.economy.api.EconomyApi.teamEconomy().adminRole().name());
        } else {
            sendActionResult(player, Action.STORAGE, Result.WARNING,
                    "ui.economy.toast.storage_mode_personal_owner");
        }
    }

    private static boolean tradeMatchesPrincipal(com.nstut.economy.api.AccountRef selected,
                                                 com.nstut.economy.api.MarketIdentity identity,
                                                 UUID legacyPlayer) {
        if (identity != null) return selected.equals(identity.principal());
        return selected.kind() == com.nstut.economy.api.AccountKind.PLAYER
                && selected.id().equals(legacyPlayer);
    }

    private static void sendCreateResult(ServerPlayer player, com.nstut.economy.trading.CreateOrderResult creation) {
        switch (creation.status()) {
            case POSTED -> sendActionResult(player, Action.CREATE_ORDER, Result.SUCCESS, "ui.economy.toast.order_placed");
            case PARTIALLY_FILLED -> {
                if (creation.remainingOrder() != null && creation.remainingOrder().isInfinite()) {
                    sendActionResult(player, Action.CREATE_ORDER, Result.SUCCESS, "ui.economy.toast.infinite_order_matched", String.valueOf(creation.filledQuantity()));
                } else {
                    sendActionResult(player, Action.CREATE_ORDER, Result.SUCCESS, "ui.economy.toast.order_partially_filled", String.valueOf(creation.filledQuantity()));
                }
            }
            case FILLED -> sendActionResult(player, Action.CREATE_ORDER, Result.SUCCESS, "ui.economy.toast.order_filled");
            case REJECTED -> sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, creation.errorKey(), creation.errorArgs().toArray(String[]::new));
        }
    }

    public static class ItemCardData {
        public final String itemId;
        public final String displayName;
        public final String globalPrice;
        public final int offerCount;
        public final double priceChangePercent;
        public final String commodityType;

        public ItemCardData(String itemId, String displayName, String globalPrice, int offerCount, double priceChangePercent, String commodityType) {
            this.itemId = itemId; this.displayName = displayName; this.globalPrice = globalPrice; this.offerCount = offerCount;
            this.priceChangePercent = priceChangePercent; this.commodityType = commodityType;
        }

        public ItemCardData(String itemId, String displayName, String globalPrice, int offerCount, double priceChangePercent) {
            this(itemId, displayName, globalPrice, offerCount, priceChangePercent, "ITEM");
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(itemId);
            buf.writeUtf(displayName);
            buf.writeUtf(globalPrice);
            buf.writeInt(offerCount);
            buf.writeDouble(priceChangePercent);
            buf.writeUtf(commodityType);
        }

        public static ItemCardData read(FriendlyByteBuf buf) {
            return new ItemCardData(buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readInt(), buf.readDouble(), buf.readUtf());
        }
    }

    // ── Server-side input validation ─────────────────────────────────────────

    public static ResourceLocation parseCommodityId(String raw) {
        return com.nstut.economy.util.OrderInputValidator.parseCommodityId(raw);
    }

    public static BigDecimal parsePrice(String raw) {
        return com.nstut.economy.util.OrderInputValidator.parsePrice(raw);
    }

    private static String priceForClient(BigDecimal pricePerUnit, boolean fluid) {
        BigDecimal quoted = fluid
                ? FluidCommodity.pricePerBucket(pricePerUnit)
                : pricePerUnit;
        return quoted.stripTrailingZeros().toPlainString();
    }

    private static String exactDecimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static boolean canViewTrade(UUID player, com.nstut.economy.api.MarketIdentity identity) {
        return identity.actor().equals(player) || (identity.principal().kind() == com.nstut.economy.api.AccountKind.TEAM
                && com.nstut.economy.api.EconomyApi.teamEconomy().canView(player, identity.principal().id()));
    }

    private static String describePrincipal(com.nstut.economy.api.MarketIdentity identity, String actorName) {
        if (identity.principal().kind() != com.nstut.economy.api.AccountKind.TEAM) return actorName;
        String name = identity.principal().id().toString();
        var provider = com.nstut.economy.api.EconomyApi.teamEconomy().provider().orElse(null);
        if (provider != null) {
            try { name = provider.getTeam(identity.principal().id()).map(com.nstut.economy.api.TeamRef::displayName).orElse(name); }
            catch (RuntimeException unavailable) { /* Retain the durable team ID. */ }
        }
        return "Team " + name + " (placed by " + actorName + ")";
    }

    public static boolean isValidQuantity(int quantity) {
        return com.nstut.economy.util.OrderInputValidator.isValidQuantity(quantity);
    }

    public static class OrderEntry {
        public final com.nstut.economy.api.MarketIdentity identity;
        public final UUID orderId;
        public final UUID ownerId;
        public final String sellerName;
        public final String price;
        public final int quantity;
        public final int initialQuantity;
        public final boolean isPlayerOwned;
        public final boolean isServerOrder;
        public final boolean isInfinite;

        public OrderEntry(UUID orderId, UUID ownerId, String sellerName, String price, int quantity, int initialQuantity, boolean isPlayerOwned, boolean isServerOrder, boolean isInfinite) {
            this(orderId, ownerId, sellerName, price, quantity, initialQuantity, isPlayerOwned, isServerOrder, isInfinite, com.nstut.economy.api.MarketIdentity.personal(ownerId));
        }
        public OrderEntry(UUID orderId, UUID ownerId, String sellerName, String price, int quantity, int initialQuantity, boolean isPlayerOwned, boolean isServerOrder, boolean isInfinite, com.nstut.economy.api.MarketIdentity identity) {
            this.identity = identity;
            this.orderId = orderId; this.ownerId = ownerId; this.sellerName = sellerName; this.price = price;
            this.quantity = quantity; this.initialQuantity = initialQuantity > 0 ? initialQuantity : quantity;
            this.isPlayerOwned = isPlayerOwned; this.isServerOrder = isServerOrder; this.isInfinite = isInfinite;
        }

        public OrderEntry(UUID orderId, UUID ownerId, String sellerName, String price, int quantity, int initialQuantity, boolean isPlayerOwned, boolean isServerOrder) {
            this(orderId, ownerId, sellerName, price, quantity, initialQuantity, isPlayerOwned, isServerOrder, false);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(orderId);
            buf.writeUUID(ownerId);
            buf.writeUtf(sellerName);
            buf.writeUtf(price);
            buf.writeInt(quantity);
            buf.writeInt(initialQuantity);
            buf.writeBoolean(isPlayerOwned);
            buf.writeBoolean(isServerOrder);
            buf.writeBoolean(isInfinite);
            MarketIdentityCodec.write(buf, identity);
        }

        public static OrderEntry read(FriendlyByteBuf buf) {
            return new OrderEntry(buf.readUUID(), buf.readUUID(), buf.readUtf(), buf.readUtf(), buf.readInt(), buf.readInt(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), MarketIdentityCodec.read(buf));
        }
    }

    public static class ChartPoint {
        public final double price;
        public final int quantity;
        public final long timestamp;

        public ChartPoint(double price, int quantity, long timestamp) {
            this.price = price; this.quantity = quantity; this.timestamp = timestamp;
        }

        public ChartPoint(double price, int quantity) {
            this(price, quantity, System.currentTimeMillis());
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeDouble(price);
            buf.writeInt(quantity);
            buf.writeLong(timestamp);
        }

        public static ChartPoint read(FriendlyByteBuf buf) {
            return new ChartPoint(buf.readDouble(), buf.readInt(), buf.readLong());
        }
    }

    public static class SyncItemListPacket {
        public final String balance;
        public final int vaultCount;
        public final List<ItemCardData> cards;
        public final String teamMode;
        public final boolean teamWalletVisible;
        public final String teamName;
        public final String teamBalance;
        public final String teamRole;
        public final boolean teamCanDeposit;
        public final boolean teamCanSpend;
        public final boolean teamCanPayout;
        public final String teamSpendRole;
        public final String teamPayoutRole;
        public final String marketPrincipal;
        public final String marketAccount;

        public SyncItemListPacket(String balance, int vaultCount, List<ItemCardData> cards,
                                  String teamMode, boolean teamWalletVisible, String teamName,
                                  String teamBalance, String teamRole, boolean teamCanDeposit,
                                  boolean teamCanSpend, boolean teamCanPayout, String teamSpendRole,
                                  String teamPayoutRole, String marketPrincipal) {
            this(balance, vaultCount, cards, teamMode, teamWalletVisible, teamName, teamBalance, teamRole,
                    teamCanDeposit, teamCanSpend, teamCanPayout, teamSpendRole, teamPayoutRole, marketPrincipal, "");
        }

        public SyncItemListPacket(String balance, int vaultCount, List<ItemCardData> cards,
                                  String teamMode, boolean teamWalletVisible, String teamName,
                                  String teamBalance, String teamRole, boolean teamCanDeposit,
                                  boolean teamCanSpend, boolean teamCanPayout, String teamSpendRole,
                                  String teamPayoutRole, String marketPrincipal, String marketAccount) {
            this.marketAccount = marketAccount;
            this.balance = balance;
            this.vaultCount = vaultCount;
            this.cards = cards;
            this.teamMode = teamMode;
            this.teamWalletVisible = teamWalletVisible;
            this.teamName = teamName;
            this.teamBalance = teamBalance;
            this.teamRole = teamRole;
            this.teamCanDeposit = teamCanDeposit;
            this.teamCanSpend = teamCanSpend;
            this.teamCanPayout = teamCanPayout;
            this.teamSpendRole = teamSpendRole;
            this.teamPayoutRole = teamPayoutRole;
            this.marketPrincipal = marketPrincipal;
        }

        public static void encode(SyncItemListPacket pkt, FriendlyByteBuf buf) {
            // Preserve the legacy list payload as a prefix, then append wallet metadata.
            buf.writeUtf(pkt.balance);
            buf.writeInt(pkt.vaultCount);
            buf.writeInt(pkt.cards.size());
            for (ItemCardData c : pkt.cards) c.write(buf);
            buf.writeUtf(pkt.teamMode);
            buf.writeBoolean(pkt.teamWalletVisible);
            buf.writeUtf(pkt.teamName);
            buf.writeUtf(pkt.teamBalance);
            buf.writeUtf(pkt.teamRole);
            buf.writeBoolean(pkt.teamCanDeposit);
            buf.writeBoolean(pkt.teamCanSpend);
            buf.writeBoolean(pkt.teamCanPayout);
            buf.writeUtf(pkt.teamSpendRole);
            buf.writeUtf(pkt.teamPayoutRole);
            buf.writeUtf(pkt.marketPrincipal);
            buf.writeUtf(pkt.marketAccount);
        }

        public static SyncItemListPacket decode(FriendlyByteBuf buf) {
            String balance = buf.readUtf();
            int vaultCount = buf.readInt();
            int count = buf.readInt();
            List<ItemCardData> cards = new ArrayList<>();
            for (int i = 0; i < count; i++) cards.add(ItemCardData.read(buf));
            String teamMode = buf.readUtf();
            boolean teamWalletVisible = buf.readBoolean();
            String teamName = buf.readUtf();
            String teamBalance = buf.readUtf();
            String teamRole = buf.readUtf();
            boolean teamCanDeposit = buf.readBoolean();
            boolean teamCanSpend = buf.readBoolean();
            boolean teamCanPayout = buf.readBoolean();
            String teamSpendRole = buf.readUtf();
            String teamPayoutRole = buf.readUtf();
            String marketPrincipal = buf.readUtf();
            String marketAccount = checkedMarketAccount(marketPrincipal, buf.readUtf());
            return new SyncItemListPacket(balance, vaultCount, cards, teamMode, teamWalletVisible,
                    teamName, teamBalance, teamRole, teamCanDeposit, teamCanSpend, teamCanPayout,
                    teamSpendRole, teamPayoutRole, marketPrincipal, marketAccount);
        }

        public static void handle(SyncItemListPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncItemList(pkt));
        }
    }

    /** Server-authoritative wallet switch used by the Market account badge. */
    public static class SelectMarketWalletPacket {
        public final boolean team;
        public SelectMarketWalletPacket(boolean team) { this.team = team; }
        public static void encode(SelectMarketWalletPacket pkt, FriendlyByteBuf buf) { buf.writeBoolean(pkt.team); }
        public static SelectMarketWalletPacket decode(FriendlyByteBuf buf) { return new SelectMarketWalletPacket(buf.readBoolean()); }
        public static void handle(SelectMarketWalletPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                if (pkt.team) {
                    UUID actor = player.getUUID();
                    var teams = com.nstut.economy.api.EconomyApi.teamEconomy();
                    var team = teams.resolveTeam(actor);
                    if (team.isEmpty()) {
                        sendActionResult(player, Action.WALLET, Result.WARNING, "ui.economy.toast.team_wallet_no_team");
                    } else if (!teams.canSpend(actor, team.get().id())) {
                        sendActionResult(player, Action.WALLET, Result.WARNING,
                                "ui.economy.toast.team_wallet_permission", teams.spendRole().name());
                    } else {
                        com.nstut.economy.server.MarketWalletSelection.selectTeam(actor);
                    }
                } else {
                    com.nstut.economy.server.MarketWalletSelection.selectPersonal(player.getUUID());
                }
                sendItemList(player);
            });
        }
    }

    /** Team treasury deposit. Ordinary Team -> Personal withdrawal does not exist. */
    public static class TeamTreasuryPacket {
        public final String amount;
        public TeamTreasuryPacket(String amount) {
            this.amount = amount == null ? "" : amount;
        }
        public static void encode(TeamTreasuryPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.amount, 32);
        }
        public static TeamTreasuryPacket decode(FriendlyByteBuf buf) {
            return new TeamTreasuryPacket(buf.readUtf(32));
        }
        public static void handle(TeamTreasuryPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                BigDecimal amount;
                try {
                    amount = new BigDecimal(pkt.amount);
                    if (amount.signum() <= 0 || amount.scale() > 4 || amount.scale() < 0 || amount.precision() > 18)
                        throw new IllegalArgumentException();
                } catch (RuntimeException invalid) {
                    sendActionResult(player, Action.TREASURY, Result.WARNING, "ui.economy.error.invalid_amount");
                    return;
                }

                try {
                    var teams = com.nstut.economy.api.EconomyApi.teamEconomy();
                    var accounts = com.nstut.economy.api.EconomyApi.accounts();
                    UUID actor = player.getUUID();
                    var team = teams.resolveTeam(actor);
                    if (team.isEmpty()) {
                        sendActionResult(player, Action.TREASURY, Result.WARNING, "ui.economy.toast.treasury_unavailable");
                        return;
                    }
                    if (!teams.canDeposit(actor, team.get().id())) {
                        sendActionResult(player, Action.TREASURY, Result.WARNING,
                                "ui.economy.toast.treasury_deposit_permission", teams.depositRole().name());
                        return;
                    }
                    BigDecimal personalBalance = accounts.getOrCreatePlayerAccount(actor).getBalance();
                    if (personalBalance.compareTo(amount) < 0) {
                        sendActionResult(player, Action.TREASURY, Result.WARNING,
                                "ui.economy.toast.treasury_deposit_insufficient",
                                exactDecimal(personalBalance), exactDecimal(amount));
                        return;
                    }

                    boolean success = teams.depositFromPlayer(accounts, actor, amount,
                            com.nstut.economy.core.TransactionContext.transfer("Team deposit from Market UI", actor));
                    if (success) {
                        com.nstut.economy.data.EconomyAccountData.recordSnapshot(
                                com.nstut.economy.api.AccountRef.player(actor), player.serverLevel());
                        com.nstut.economy.data.EconomyAccountData.recordSnapshot(
                                com.nstut.economy.api.AccountRef.team(team.get().id()), player.serverLevel());
                    }
                    sendActionResult(player, Action.TREASURY, success ? Result.SUCCESS : Result.WARNING,
                            success ? "ui.economy.toast.treasury_updated" : "ui.economy.toast.treasury_blocked");
                    sendItemList(player);
                } catch (Exception failure) {
                    com.nstut.Economy.LOGGER.warn("Error handling team treasury deposit from {}", player.getGameProfile().getName(), failure);
                    sendActionResult(player, Action.TREASURY, Result.ERROR, "ui.economy.toast.treasury_unexpected");
                }
            });
        }
    }


    public static class PlayerTargetData {
        public final UUID playerId;
        public final String name;
        public PlayerTargetData(UUID playerId, String name) {
            this.playerId = playerId;
            this.name = name == null ? "" : name;
        }
        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(playerId);
            buf.writeUtf(name, 64);
        }
        public static PlayerTargetData read(FriendlyByteBuf buf) {
            return new PlayerTargetData(buf.readUUID(), buf.readUtf(64));
        }
    }

    public static class RequestPlayerListPacket {
        public RequestPlayerListPacket() {}
        public static void encode(RequestPlayerListPacket pkt, FriendlyByteBuf buf) {}
        public static RequestPlayerListPacket decode(FriendlyByteBuf buf) { return new RequestPlayerListPacket(); }
        public static void handle(RequestPlayerListPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null || player.getServer() == null) return;
                List<PlayerTargetData> entries = player.getServer().getPlayerList().getPlayers().stream()
                        .filter(target -> !target.getUUID().equals(player.getUUID()))
                        .sorted(java.util.Comparator.comparing(target -> target.getGameProfile().getName(), String.CASE_INSENSITIVE_ORDER))
                        .map(target -> new PlayerTargetData(target.getUUID(), target.getGameProfile().getName()))
                        .toList();
                CHANNEL.sendToPlayer(player, new SyncPlayerListPacket(entries));
            });
        }
    }

    public static class SyncPlayerListPacket {
        public final List<PlayerTargetData> entries;
        public SyncPlayerListPacket(List<PlayerTargetData> entries) { this.entries = List.copyOf(entries); }
        public static void encode(SyncPlayerListPacket pkt, FriendlyByteBuf buf) {
            buf.writeInt(pkt.entries.size());
            for (PlayerTargetData entry : pkt.entries) entry.write(buf);
        }
        public static SyncPlayerListPacket decode(FriendlyByteBuf buf) {
            int count = buf.readInt();
            if (count < 0 || count > 4096) throw new io.netty.handler.codec.DecoderException("Invalid player list size: " + count);
            List<PlayerTargetData> entries = new ArrayList<>();
            for (int i = 0; i < count; i++) entries.add(PlayerTargetData.read(buf));
            return new SyncPlayerListPacket(entries);
        }
        public static void handle(SyncPlayerListPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncPlayerList(pkt));
        }
    }

    public static class PlayerPaymentPacket {
        public final UUID target;
        public final String amount;
        public PlayerPaymentPacket(UUID target, String amount) {
            this.target = target;
            this.amount = amount == null ? "" : amount;
        }
        public static void encode(PlayerPaymentPacket pkt, FriendlyByteBuf buf) {
            buf.writeUUID(pkt.target);
            buf.writeUtf(pkt.amount, 32);
        }
        public static PlayerPaymentPacket decode(FriendlyByteBuf buf) {
            return new PlayerPaymentPacket(buf.readUUID(), buf.readUtf(32));
        }
        public static void handle(PlayerPaymentPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null || player.getServer() == null) return;
                BigDecimal amount;
                try {
                    amount = new BigDecimal(pkt.amount);
                    if (amount.signum() <= 0 || amount.scale() > 4 || amount.scale() < 0 || amount.precision() > 18)
                        throw new IllegalArgumentException();
                } catch (RuntimeException invalid) {
                    sendActionResult(player, Action.PAYMENT, Result.WARNING, "ui.economy.error.invalid_amount");
                    return;
                }

                ServerPlayer target = player.getServer().getPlayerList().getPlayer(pkt.target);
                if (target == null) {
                    sendActionResult(player, Action.PAYMENT, Result.WARNING, "ui.economy.toast.payment_target_unavailable");
                    return;
                }
                if (target.getUUID().equals(player.getUUID())) {
                    sendActionResult(player, Action.PAYMENT, Result.WARNING, "ui.economy.toast.payment_self");
                    return;
                }

                try {
                    UUID actor = player.getUUID();
                    var accounts = com.nstut.economy.api.EconomyApi.accounts();
                    var source = com.nstut.economy.server.MarketWalletSelection.selected(actor);
                    boolean success;
                    if (source.kind() == com.nstut.economy.api.AccountKind.TEAM) {
                        var teams = com.nstut.economy.api.EconomyApi.teamEconomy();
                        var currentTeam = teams.resolveTeam(actor);
                        if (currentTeam.isEmpty() || !currentTeam.get().id().equals(source.id())) {
                            com.nstut.economy.server.MarketWalletSelection.selectPersonal(actor);
                            sendActionResult(player, Action.PAYMENT, Result.WARNING, "ui.economy.toast.payment_team_unavailable");
                            sendItemList(player);
                            return;
                        }
                        if (!teams.canPayout(actor, source.id())) {
                            sendActionResult(player, Action.PAYMENT, Result.WARNING,
                                    "ui.economy.toast.payment_team_permission", teams.payoutRole().name());
                            return;
                        }
                        BigDecimal balance = accounts.getOrCreateTeamAccount(source.id()).getBalance();
                        if (balance.compareTo(amount) < 0) {
                            sendActionResult(player, Action.PAYMENT, Result.WARNING,
                                    "ui.economy.toast.payment_team_insufficient",
                                    exactDecimal(balance), exactDecimal(amount));
                            return;
                        }
                        success = teams.spendFromTeam(accounts, actor,
                                com.nstut.economy.api.AccountRef.player(target.getUUID()), amount,
                                com.nstut.economy.core.TransactionContext.transfer("Player payment from Market UI", actor));
                    } else if (source.kind() == com.nstut.economy.api.AccountKind.PLAYER && source.id().equals(actor)) {
                        BigDecimal balance = accounts.getOrCreatePlayerAccount(actor).getBalance();
                        if (balance.compareTo(amount) < 0) {
                            sendActionResult(player, Action.PAYMENT, Result.WARNING,
                                    "ui.economy.toast.payment_personal_insufficient",
                                    exactDecimal(balance), exactDecimal(amount));
                            return;
                        }
                        success = accounts.transfer(source,
                                com.nstut.economy.api.AccountRef.player(target.getUUID()), amount,
                                com.nstut.economy.core.TransactionContext.transfer("Player payment from Market UI", actor));
                    } else {
                        com.nstut.economy.server.MarketWalletSelection.selectPersonal(actor);
                        sendActionResult(player, Action.PAYMENT, Result.ERROR, "ui.economy.toast.payment_source_invalid");
                        sendItemList(player);
                        return;
                    }

                    if (success) {
                        com.nstut.economy.data.EconomyAccountData.recordSnapshot(source, player.serverLevel());
                        com.nstut.economy.data.EconomyAccountData.recordSnapshot(
                                com.nstut.economy.api.AccountRef.player(target.getUUID()), target.serverLevel());
                        sendActionResult(player, Action.PAYMENT, Result.SUCCESS, "ui.economy.toast.payment_sent",
                                target.getGameProfile().getName(), exactDecimal(amount));
                        target.sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                                "ui.economy.payment.received", exactDecimal(amount), player.getGameProfile().getName()));
                    } else {
                        sendActionResult(player, Action.PAYMENT, Result.WARNING, "ui.economy.toast.payment_blocked");
                    }
                    sendItemList(player);
                } catch (Exception failure) {
                    com.nstut.Economy.LOGGER.warn("Error handling player payment from {} to {}", player.getName().getString(),
                            pkt.target, failure);
                    sendActionResult(player, Action.PAYMENT, Result.ERROR, "ui.economy.toast.payment_unexpected");
                }
            });
        }
    }

        /** Admin-authorized conversion between personal and current-team Vault/Tank ownership. */
    public static class SetStorageOwnerPacket {
        public final String dimension;
        public final net.minecraft.core.BlockPos pos;
        public final boolean tank;
        public final boolean team;
        public SetStorageOwnerPacket(String dimension, net.minecraft.core.BlockPos pos, boolean tank, boolean team) {
            this.dimension = dimension == null ? "" : dimension; this.pos = pos; this.tank = tank; this.team = team;
        }
        public static void encode(SetStorageOwnerPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.dimension, 256); buf.writeBlockPos(pkt.pos); buf.writeBoolean(pkt.tank); buf.writeBoolean(pkt.team);
        }
        public static SetStorageOwnerPacket decode(FriendlyByteBuf buf) {
            return new SetStorageOwnerPacket(buf.readUtf(256), buf.readBlockPos(), buf.readBoolean(), buf.readBoolean());
        }
        public static void handle(SetStorageOwnerPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                ServerLevel level = resolveRecordLevel(player, pkt.dimension);
                if (level == null) {
                    sendActionResult(player, Action.STORAGE, Result.WARNING, "ui.economy.toast.storage_unavailable");
                    return;
                }
                net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(pkt.pos);
                com.nstut.economy.api.AccountRef from;
                if (pkt.tank && be instanceof TankBlockEntity value) from = value.getOwnerRef();
                else if (!pkt.tank && be instanceof com.nstut.economy.blocks.VaultBlockEntity value) from = value.getOwnerRef();
                else {
                    sendActionResult(player, Action.STORAGE, Result.WARNING, "ui.economy.toast.storage_unavailable");
                    return;
                }
                com.nstut.economy.api.AccountRef to = pkt.team
                        ? com.nstut.economy.server.TeamStorageAccess.currentTeamAdminTarget(player.getUUID()).orElse(null)
                        : com.nstut.economy.api.AccountRef.player(player.getUUID());
                boolean allowed = com.nstut.economy.server.TeamStorageAccess.canReassign(player.getUUID(), from, to);
                if (allowed) {
                    if (pkt.tank) ((TankBlockEntity) be).setOwner(to);
                    else ((com.nstut.economy.blocks.VaultBlockEntity) be).setOwner(to);
                } else {
                    sendActionResult(player, Action.STORAGE, Result.WARNING, "ui.economy.toast.storage_owner_rejected");
                }
                sendVaultInfo(player);
                sendItemList(player);
            });
        }
    }

    public static class SyncItemVariantDataPacket {
        public static final int MAX_VARIANTS = 4096;
        public static final int MAX_PAYLOAD_BYTES = 768 * 1024;
        public static final int MAX_SYNC_BYTES = 1024 * 1024;
        private static final int MAX_UTF_CHARS = 32767;
        private static final int HEADER_BYTES = 5;

        public final Map<String, String> variants;
        public final boolean reset;

        public SyncItemVariantDataPacket(Map<String, String> variants) {
            this(variants, true);
        }

        public SyncItemVariantDataPacket(Map<String, String> variants, boolean reset) {
            this.variants = Map.copyOf(variants);
            this.reset = reset;
        }

        public static void encode(SyncItemVariantDataPacket pkt, FriendlyByteBuf buf) {
            if (pkt.variants.size() > MAX_VARIANTS) throw new IllegalArgumentException("Too many item variants");
            int encodedSize = encodedSize(pkt.variants);
            if (encodedSize > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("Item variant payload exceeds byte budget: " + encodedSize);
            }
            buf.writeBoolean(pkt.reset);
            buf.writeInt(pkt.variants.size());
            for (var entry : pkt.variants.entrySet()) {
                buf.writeUtf(entry.getKey());
                buf.writeUtf(entry.getValue());
            }
        }

        public static SyncItemVariantDataPacket decode(FriendlyByteBuf buf) {
            boolean reset = buf.readBoolean();
            int count = buf.readInt();
            if (count < 0 || count > MAX_VARIANTS) throw new io.netty.handler.codec.DecoderException("Invalid item variant count: " + count);
            Map<String, String> variants = new HashMap<>();
            for (int i = 0; i < count; i++) variants.put(buf.readUtf(), buf.readUtf());
            int encodedSize;
            try {
                encodedSize = encodedSize(variants);
            } catch (IllegalArgumentException ex) {
                throw new io.netty.handler.codec.DecoderException("Invalid item variant payload", ex);
            }
            if (encodedSize > MAX_PAYLOAD_BYTES) {
                throw new io.netty.handler.codec.DecoderException("Item variant payload exceeds byte budget: " + encodedSize);
            }
            return new SyncItemVariantDataPacket(variants, reset);
        }

        public static List<SyncItemVariantDataPacket> chunked(Map<String, String> variants) {
            List<SyncItemVariantDataPacket> packets = new ArrayList<>();
            Map<String, String> current = new LinkedHashMap<>();
            int currentBytes = HEADER_BYTES;
            int totalBytes = HEADER_BYTES;
            boolean reset = true;

            if (variants != null) {
                for (var entry : variants.entrySet()) {
                    int entryBytes = entryBytes(entry.getKey(), entry.getValue());
                    if (entryBytes < 0 || HEADER_BYTES + entryBytes > MAX_PAYLOAD_BYTES) continue;

                    boolean startsNewPacket = !current.isEmpty()
                            && (current.size() >= MAX_VARIANTS || currentBytes + entryBytes > MAX_PAYLOAD_BYTES);
                    int aggregateCost = entryBytes + (startsNewPacket ? HEADER_BYTES : 0);
                    if (totalBytes + aggregateCost > MAX_SYNC_BYTES) break;

                    if (startsNewPacket) {
                        packets.add(new SyncItemVariantDataPacket(current, reset));
                        reset = false;
                        current = new LinkedHashMap<>();
                        currentBytes = HEADER_BYTES;
                        totalBytes += HEADER_BYTES;
                    }
                    current.put(entry.getKey(), entry.getValue());
                    currentBytes += entryBytes;
                    totalBytes += entryBytes;
                }
            }

            if (!current.isEmpty() || packets.isEmpty()) {
                packets.add(new SyncItemVariantDataPacket(current, reset));
            }
            return List.copyOf(packets);
        }

        private static int encodedSize(Map<String, String> variants) {
            long size = HEADER_BYTES;
            for (var entry : variants.entrySet()) {
                int entryBytes = entryBytes(entry.getKey(), entry.getValue());
                if (entryBytes < 0) throw new IllegalArgumentException("Variant descriptor exceeds UTF limit");
                size += entryBytes;
                if (size > Integer.MAX_VALUE) return Integer.MAX_VALUE;
            }
            return (int) size;
        }

        private static int entryBytes(String key, String value) {
            if (key == null || value == null || key.length() > MAX_UTF_CHARS || value.length() > MAX_UTF_CHARS) {
                return -1;
            }
            int keyBytes = key.getBytes(StandardCharsets.UTF_8).length;
            int valueBytes = value.getBytes(StandardCharsets.UTF_8).length;
            return varIntBytes(keyBytes) + keyBytes + varIntBytes(valueBytes) + valueBytes;
        }

        private static int varIntBytes(int value) {
            int bytes = 1;
            while ((value & ~0x7F) != 0) {
                bytes++;
                value >>>= 7;
            }
            return bytes;
        }

        public static void handle(SyncItemVariantDataPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.CommodityIconComponent.applyVariantData(pkt.variants, pkt.reset));
        }
    }

    public static class RequestItemDetailPacket {
        public final String itemId;
        public final String commodityType;

        public RequestItemDetailPacket(String itemId) { this(itemId, null); }

        public RequestItemDetailPacket(String itemId, String commodityType) {
            this.itemId = itemId;
            this.commodityType = commodityType;
        }

        public static void encode(RequestItemDetailPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.itemId);
            buf.writeUtf(pkt.commodityType == null ? "" : pkt.commodityType);
        }
        public static RequestItemDetailPacket decode(FriendlyByteBuf buf) {
            String itemId = buf.readUtf();
            String type = buf.readUtf();
            return new RequestItemDetailPacket(itemId, type.isEmpty() ? null : type);
        }

        public static void handle(RequestItemDetailPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                sendItemDetail(player, pkt.itemId, pkt.commodityType);
            });
        }
    }

    public static class SyncItemDetailPacket {
        public final String itemId;
        public final String displayName;
        public final int vaultCount;
        public final List<OrderEntry> asks;
        public final List<OrderEntry> bids;
        public final List<ChartPoint> chart;

        public SyncItemDetailPacket(String itemId, String displayName, int vaultCount, List<OrderEntry> asks, List<OrderEntry> bids, List<ChartPoint> chart) {
            this.itemId = itemId; this.displayName = displayName; this.vaultCount = vaultCount; this.asks = asks; this.bids = bids; this.chart = chart;
        }

        public static void encode(SyncItemDetailPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.itemId);
            buf.writeUtf(pkt.displayName);
            buf.writeInt(pkt.vaultCount);
            buf.writeInt(pkt.asks.size());
            for (OrderEntry e : pkt.asks) e.write(buf);
            buf.writeInt(pkt.bids.size());
            for (OrderEntry e : pkt.bids) e.write(buf);
            buf.writeInt(pkt.chart.size());
            for (ChartPoint p : pkt.chart) p.write(buf);
        }

        public static SyncItemDetailPacket decode(FriendlyByteBuf buf) {
            String itemId = buf.readUtf();
            String displayName = buf.readUtf();
            int vaultCount = buf.readInt();
            int askCount = buf.readInt();
            List<OrderEntry> asks = new ArrayList<>();
            for (int i = 0; i < askCount; i++) asks.add(OrderEntry.read(buf));
            int bidCount = buf.readInt();
            List<OrderEntry> bids = new ArrayList<>();
            for (int i = 0; i < bidCount; i++) bids.add(OrderEntry.read(buf));
            int chartCount = buf.readInt();
            List<ChartPoint> chart = new ArrayList<>();
            for (int i = 0; i < chartCount; i++) chart.add(ChartPoint.read(buf));
            return new SyncItemDetailPacket(itemId, displayName, vaultCount, asks, bids, chart);
        }

        public static void handle(SyncItemDetailPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncItemDetail(pkt));
        }
    }

    public static class CreateOrderPacket {
        public final String itemId;
        public final int quantity;
        public final String pricePerUnit;
        public final boolean isSell;
        public final boolean isInfinite;
        public final String commodityType;

        public CreateOrderPacket(String itemId, int quantity, String pricePerUnit, boolean isSell, boolean isInfinite, String commodityType) {
            this.itemId = itemId; this.quantity = quantity; this.pricePerUnit = pricePerUnit; this.isSell = isSell; this.isInfinite = isInfinite; this.commodityType = commodityType;
        }

        public CreateOrderPacket(String itemId, int quantity, String pricePerUnit, boolean isSell, boolean isInfinite) {
            this(itemId, quantity, pricePerUnit, isSell, isInfinite, "ITEM");
        }

        public CreateOrderPacket(String itemId, int quantity, String pricePerUnit, boolean isSell) {
            this(itemId, quantity, pricePerUnit, isSell, false, "ITEM");
        }

        public static void encode(CreateOrderPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.itemId); buf.writeInt(pkt.quantity); buf.writeUtf(pkt.pricePerUnit); buf.writeBoolean(pkt.isSell); buf.writeBoolean(pkt.isInfinite); buf.writeUtf(pkt.commodityType);
        }

        public static CreateOrderPacket decode(FriendlyByteBuf buf) {
            return new CreateOrderPacket(buf.readUtf(), buf.readInt(), buf.readUtf(), buf.readBoolean(), buf.readBoolean(), buf.readUtf());
        }

        public static void handle(CreateOrderPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                try {
                    if (!"ITEM".equals(pkt.commodityType) && !"FLUID".equals(pkt.commodityType)) {
                        com.nstut.Economy.LOGGER.warn("Rejected order packet with unknown commodity type {} from {}", pkt.commodityType, player.getName().getString());
                        sendActionResult(player, Action.CREATE_ORDER, Result.ERROR, "ui.economy.error.commodity_invalid");
                        return;
                    }
                    if (!isValidQuantity(pkt.quantity)) {
                        com.nstut.Economy.LOGGER.warn("Rejected order packet with out-of-range quantity {} from {}", pkt.quantity, player.getName().getString());
                        var qtyError = com.nstut.economy.util.OrderInputValidator.validateQuantity(pkt.quantity);
                        sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, qtyError.key(), qtyError.args().toArray(String[]::new));
                        sendItemDetail(player, pkt.itemId, pkt.commodityType);
                        return;
                    }
                    var priceCheck = com.nstut.economy.util.OrderInputValidator.validatePrice(pkt.pricePerUnit);
                    if (!priceCheck.valid()) {
                        com.nstut.Economy.LOGGER.warn("Rejected order packet with invalid price from {}", player.getName().getString());
                        sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, priceCheck.error().messageKey, priceCheck.error().args().toArray(String[]::new));
                        sendItemDetail(player, pkt.itemId, pkt.commodityType);
                        return;
                    }
                    BigDecimal quotedPrice = priceCheck.value();
                    BigDecimal price = "FLUID".equals(pkt.commodityType)
                            ? FluidCommodity.pricePerMb(quotedPrice)
                            : quotedPrice;
                    ResourceLocation commodityId = parseCommodityId(pkt.itemId);
                    if (commodityId == null) {
                        sendActionResult(player, Action.CREATE_ORDER, Result.ERROR, "ui.economy.error.commodity_invalid");
                        sendItemList(player);
                        return;
                    }

                    ServerLevel level = player.serverLevel();
                    OrderManager orderManager = Economy.getOrderManager();
                    com.nstut.economy.api.MarketIdentity identity;
                    try { identity = com.nstut.economy.server.MarketWalletSelection.identity(player.getUUID()); }
                    catch (IllegalStateException denied) {
                        sendActionResult(player, Action.CREATE_ORDER, Result.ERROR, "ui.economy.error.team_permission",
                                com.nstut.economy.api.EconomyApi.teamEconomy().spendRole().name());
                        return;
                    }
                    com.nstut.economy.api.AccountRef storageAccount = identity.storageAccount();
                    com.nstut.economy.trading.CreateOrderResult creation;

                    if ("FLUID".equals(pkt.commodityType)) {
                        Fluid fluid = BuiltInRegistries.FLUID.get(commodityId);
                        if (!CommodityUtil.isCanonicalFluid(fluid)) {
                            sendActionResult(player, Action.CREATE_ORDER, Result.ERROR, "ui.economy.error.commodity_invalid");
                            sendItemList(player);
                            return;
                        }
                        FluidCommodity commodity = new FluidCommodity(commodityId, fluid, BigDecimal.ZERO);

                        if (pkt.isSell) {
                            if (TankManager.countFluidInTanks(level, storageAccount, fluid) < pkt.quantity) {
                                sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, "ui.economy.error.insufficient_stock");
                                sendItemDetail(player, pkt.itemId, pkt.commodityType);
                                return;
                            }
                            List<com.nstut.economy.trading.EconomyFluidStack> reservedFluids = new ArrayList<>();
                            int drained = TankManager.extractFluidFromTanks(level, storageAccount, fluid, pkt.quantity, reservedFluids);
                            if (drained < pkt.quantity) {
                                for (var reservedFluid : reservedFluids) {
                                    TankManager.restoreFluidToTanks(level, storageAccount, reservedFluid);
                                }
                                sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, "ui.economy.error.insufficient_stock");
                                sendItemDetail(player, pkt.itemId, pkt.commodityType);
                                return;
                            }
                            creation = orderManager.createSellOrder(identity, commodity, pkt.quantity, price,
                                    net.minecraft.core.NonNullList.create(), reservedFluids, level);
                        } else {
                            creation = orderManager.createBuyOrder(identity, commodity, pkt.quantity, price, pkt.isInfinite, level);
                        }
                    } else {
                        ItemCommodity commodity = resolveItemCommodityForOrder(orderManager, level, storageAccount, pkt.itemId);
                        if (commodity == null) {
                            sendActionResult(player, Action.CREATE_ORDER, Result.ERROR, "ui.economy.error.commodity_invalid");
                            sendItemList(player);
                            return;
                        }
                        Item item = commodity.getItem();

                        if (pkt.isSell) {
                            if (VaultManager.countItemInVaults(level, storageAccount, commodity) < pkt.quantity) {
                                sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, "ui.economy.error.insufficient_stock");
                                sendItemDetail(player, pkt.itemId, pkt.commodityType);
                                return;
                            }
                            net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> reserved = net.minecraft.core.NonNullList.create();
                            if (!VaultManager.extractItemFromVaults(level, storageAccount, commodity, pkt.quantity, reserved)) {
                                orderManager.restoreOrPreserveItemEscrow(identity, commodity, reserved, price, level,
                                        "partial SELL extraction could not restore seller items");
                                sendActionResult(player, Action.CREATE_ORDER, Result.WARNING, "ui.economy.error.insufficient_stock");
                                sendItemDetail(player, pkt.itemId, pkt.commodityType);
                                return;
                            }
                            creation = orderManager.createSellOrder(identity, commodity, pkt.quantity, price, reserved, new ArrayList<>(), level);
                        } else {
                            creation = orderManager.createBuyOrder(identity, commodity, pkt.quantity, price, pkt.isInfinite, level);
                        }
                    }
                    sendCreateResult(player, creation);
                    orderManager.matchAllPendingOrders(level);
                    sendItemDetail(player, pkt.itemId, pkt.commodityType);
                    sendItemList(player);
                } catch (Exception e) {
                    com.nstut.Economy.LOGGER.warn("Error handling order packet from {}", player.getName().getString(), e);
                    sendActionResult(player, Action.CREATE_ORDER, Result.ERROR, "ui.economy.error.create_unexpected");
                    sendItemList(player);
                }
            });
        }
    }

    public static class AcceptOrderPacket {
        public final UUID orderId;

        public AcceptOrderPacket(UUID orderId) { this.orderId = orderId; }

        public static void encode(AcceptOrderPacket pkt, FriendlyByteBuf buf) { buf.writeUUID(pkt.orderId); }
        public static AcceptOrderPacket decode(FriendlyByteBuf buf) { return new AcceptOrderPacket(buf.readUUID()); }

        public static void handle(AcceptOrderPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                try {
                    OrderManager orderManager = Economy.getOrderManager();
                    var opt = orderManager.getOrder(pkt.orderId);
                    if (opt.isEmpty()) {
                        sendActionResult(player, Action.ACCEPT_ORDER, Result.WARNING, "ui.economy.error.order_stale");
                        sendItemList(player);
                        return;
                    }
                    Order order = opt.get();
                    com.nstut.economy.api.MarketIdentity identity;
                    try { identity = com.nstut.economy.server.MarketWalletSelection.identity(player.getUUID()); }
                    catch (IllegalStateException denied) {
                        sendActionResult(player, Action.ACCEPT_ORDER, Result.ERROR, "ui.economy.error.team_permission",
                                com.nstut.economy.api.EconomyApi.teamEconomy().spendRole().name());
                        return;
                    }
                    IOrder.TransactionResult result = order.execute(identity, player.serverLevel());
                    sendActionResult(player, Action.ACCEPT_ORDER, result.success ? Result.SUCCESS : Result.ERROR,
                            result.success ? "ui.economy.toast.order_completed" : "ui.economy.error.transaction_failed");
                    orderManager.cleanupOrders();
                    if (order.getCommodity() instanceof ItemCommodity ic) {
                        sendItemDetail(player, ic.getId().toString(), "ITEM");
                    } else if (order.getCommodity() instanceof FluidCommodity fc) {
                        sendItemDetail(player, fc.getId().toString(), "FLUID");
                    } else {
                        sendItemList(player);
                    }
                } catch (Exception e) {
                    com.nstut.Economy.LOGGER.warn("Error handling accept packet from {}", player.getName().getString(), e);
                    sendActionResult(player, Action.ACCEPT_ORDER, Result.ERROR, "ui.economy.error.accept_unexpected");
                    sendItemList(player);
                }
            });
        }
    }

    public static class CancelOrderPacket {
        public final UUID orderId;

        public CancelOrderPacket(UUID orderId) { this.orderId = orderId; }

        public static void encode(CancelOrderPacket pkt, FriendlyByteBuf buf) { buf.writeUUID(pkt.orderId); }
        public static CancelOrderPacket decode(FriendlyByteBuf buf) { return new CancelOrderPacket(buf.readUUID()); }

        public static void handle(CancelOrderPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                try {
                    OrderManager orderManager = Economy.getOrderManager();
                    var opt = orderManager.getOrder(pkt.orderId);
                    if (opt.isEmpty()) {
                        sendActionResult(player, Action.CANCEL_ORDER, Result.WARNING, "ui.economy.error.order_stale");
                        sendActiveOrders(player);
                        sendItemList(player);
                        return;
                    }
                    Order order = opt.get();
                    if (!order.getIdentity().canManage(player.getUUID(), com.nstut.economy.api.EconomyApi.teamEconomy())) {
                        sendActionResult(player, Action.CANCEL_ORDER, Result.WARNING, "ui.economy.error.order_permission");
                        sendActiveOrders(player);
                        return;
                    }
                    boolean cancelled = orderManager.cancelOrder(pkt.orderId, player.getUUID(), player.serverLevel());
                    if (!cancelled) sendActionResult(player, Action.CANCEL_ORDER, Result.WARNING,
                            "ui.economy.error.cancel_storage_full");
                    else sendActionResult(player, Action.CANCEL_ORDER, Result.SUCCESS,
                            "ui.economy.toast.order_cancelled");
                    sendActiveOrders(player);
                    if (order.getCommodity() instanceof ItemCommodity ic) {
                        sendItemDetail(player, ic.getId().toString(), "ITEM");
                    } else if (order.getCommodity() instanceof FluidCommodity fc) {
                        sendItemDetail(player, fc.getId().toString(), "FLUID");
                    } else {
                        sendItemList(player);
                    }
                } catch (Exception e) {
                    com.nstut.Economy.LOGGER.warn("Error handling cancel packet from {}", player.getName().getString(), e);
                    sendActionResult(player, Action.CANCEL_ORDER, Result.ERROR, "ui.economy.error.cancel_unexpected");
                    sendActiveOrders(player);
                }
            });
        }
    }

    public static class EditOrderPacket {
        public final UUID orderId;
        public final int quantity;
        public final String pricePerUnit;
        public final boolean isInfinite;

        public EditOrderPacket(UUID orderId, int quantity, String pricePerUnit, boolean isInfinite) {
            this.orderId = orderId; this.quantity = quantity; this.pricePerUnit = pricePerUnit; this.isInfinite = isInfinite;
        }

        public static void encode(EditOrderPacket pkt, FriendlyByteBuf buf) {
            buf.writeUUID(pkt.orderId); buf.writeInt(pkt.quantity); buf.writeUtf(pkt.pricePerUnit); buf.writeBoolean(pkt.isInfinite);
        }

        public static EditOrderPacket decode(FriendlyByteBuf buf) {
            return new EditOrderPacket(buf.readUUID(), buf.readInt(), buf.readUtf(), buf.readBoolean());
        }

        public static void handle(EditOrderPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                try {
                    ServerLevel level = player.serverLevel();
                    OrderManager orderManager = Economy.getOrderManager();
                    var opt = orderManager.getOrder(pkt.orderId);
                    if (opt.isEmpty()) {
                        sendActionResult(player, Action.EDIT_ORDER, Result.WARNING, "ui.economy.error.order_stale");
                        sendActiveOrders(player);
                        return;
                    }
                    Order order = opt.get();
                    if (!order.getIdentity().canManage(player.getUUID(), com.nstut.economy.api.EconomyApi.teamEconomy())) {
                        sendActionResult(player, Action.EDIT_ORDER, Result.WARNING, "ui.economy.error.order_permission");
                        sendActiveOrders(player);
                        return;
                    }
                    boolean fluidOrder = order.getCommodity() instanceof FluidCommodity;
                    BigDecimal quotedPrice = parsePrice(pkt.pricePerUnit);
                    BigDecimal price = quotedPrice == null ? null
                            : fluidOrder ? FluidCommodity.pricePerMb(quotedPrice) : quotedPrice;
                    boolean isInfiniteBuyEdit = pkt.quantity == 0
                            && order.isInfinite()
                            && order.getType() == com.nstut.economy.api.IOrder.OrderType.BUY;
                    boolean valid = price != null && (isValidQuantity(pkt.quantity) || isInfiniteBuyEdit);
                    if (!valid) {
                        com.nstut.Economy.LOGGER.warn("Rejected edit packet with invalid quantity/price from {}", player.getName().getString());
                        sendActionResult(player, Action.EDIT_ORDER, Result.WARNING, "ui.economy.error.edit_invalid_input");
                    } else {
                        boolean edited = orderManager.editOrder(pkt.orderId, player.getUUID(), pkt.quantity, price, pkt.isInfinite, level);
                        sendActionResult(player, Action.EDIT_ORDER, edited ? Result.SUCCESS : Result.ERROR,
                                edited ? "ui.economy.toast.order_edited" : "ui.economy.error.transaction_failed");
                    }
                    sendActiveOrders(player);
                    sendItemList(player);
                    if (order.getCommodity() instanceof ItemCommodity ic) {
                        sendItemDetail(player, ic.getId().toString(), "ITEM");
                    } else if (order.getCommodity() instanceof FluidCommodity fc) {
                        sendItemDetail(player, fc.getId().toString(), "FLUID");
                    }
                } catch (Exception e) {
                    com.nstut.Economy.LOGGER.warn("Error handling edit packet from {}", player.getName().getString(), e);
                    sendActionResult(player, Action.EDIT_ORDER, Result.ERROR, "ui.economy.error.edit_unexpected");
                    sendActiveOrders(player);
                }
            });
        }
    }

    public static class ActiveOrderEntry {
        public final com.nstut.economy.api.MarketIdentity identity;
        public final UUID orderId;
        public final String itemId;
        public final String displayName;
        public final String price;
        public final int quantity;
        public final int initialQuantity;
        public final boolean isSell;
        public final boolean isInfinite;
        public final long createdAt;

        public ActiveOrderEntry(UUID orderId, String itemId, String displayName, String price, int quantity, int initialQuantity, boolean isSell, boolean isInfinite, long createdAt) {
            this(orderId, itemId, displayName, price, quantity, initialQuantity, isSell, isInfinite, createdAt, null);
        }
        public ActiveOrderEntry(UUID orderId, String itemId, String displayName, String price, int quantity, int initialQuantity, boolean isSell, boolean isInfinite, long createdAt, com.nstut.economy.api.MarketIdentity identity) {
            this.identity = identity;
            this.orderId = orderId; this.itemId = itemId; this.displayName = displayName; this.price = price;
            this.quantity = quantity; this.initialQuantity = initialQuantity > 0 ? initialQuantity : quantity;
            this.isSell = isSell; this.isInfinite = isInfinite; this.createdAt = createdAt;
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(orderId);
            buf.writeUtf(itemId);
            buf.writeUtf(displayName);
            buf.writeUtf(price);
            buf.writeInt(quantity);
            buf.writeInt(initialQuantity);
            buf.writeBoolean(isSell);
            buf.writeBoolean(isInfinite);
            buf.writeLong(createdAt);
            MarketIdentityCodec.write(buf, identity);
        }

        public static ActiveOrderEntry read(FriendlyByteBuf buf) {
            return new ActiveOrderEntry(buf.readUUID(), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readInt(), buf.readInt(), buf.readBoolean(), buf.readBoolean(), buf.readLong(), MarketIdentityCodec.read(buf));
        }
    }

    public static class RequestActiveOrdersPacket {
        public RequestActiveOrdersPacket() {}
        public static void encode(RequestActiveOrdersPacket pkt, FriendlyByteBuf buf) {}
        public static RequestActiveOrdersPacket decode(FriendlyByteBuf buf) { return new RequestActiveOrdersPacket(); }

        public static void handle(RequestActiveOrdersPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player != null) sendActiveOrders(player);
            });
        }
    }

    public static class SyncActiveOrdersPacket {
        public final List<ActiveOrderEntry> entries;

        public SyncActiveOrdersPacket(List<ActiveOrderEntry> entries) { this.entries = entries; }

        public static void encode(SyncActiveOrdersPacket pkt, FriendlyByteBuf buf) {
            buf.writeInt(pkt.entries.size());
            for (ActiveOrderEntry e : pkt.entries) e.write(buf);
        }

        public static SyncActiveOrdersPacket decode(FriendlyByteBuf buf) {
            int count = buf.readInt();
            List<ActiveOrderEntry> entries = new ArrayList<>();
            for (int i = 0; i < count; i++) entries.add(ActiveOrderEntry.read(buf));
            return new SyncActiveOrdersPacket(entries);
        }

        public static void handle(SyncActiveOrdersPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncActiveOrders(pkt));
        }
    }

    public static void sendActiveOrders(ServerPlayer player) {
        OrderManager orderManager = Economy.getOrderManager();
        UUID playerId = player.getUUID();
        com.nstut.economy.api.AccountRef selected = selectedMarketAccount(player);
        List<Order> playerOrders = orderManager.getAllOrders().stream()
                .filter(o -> o.isValid() && selected.equals(o.getPrincipal()))
                .sorted(java.util.Comparator.comparing(Order::getCreatedAt).reversed())
                .toList();

        List<ActiveOrderEntry> entries = new ArrayList<>();
        for (Order o : playerOrders) {
            String itemId;
            String displayName;
            if (o.getCommodity() instanceof ItemCommodity ic) {
                itemId = ic.getId().toString();
                displayName = ic.getDisplayName(player.serverLevel().registryAccess()).getString();
            } else if (o.getCommodity() instanceof FluidCommodity fc) {
                itemId = fc.getId().toString();
                displayName = com.nstut.economy.platform.Services.FLUID.displayName(fc.getFluid()).getString();
            } else {
                continue;
            }
            String priceStr = priceForClient(o.getPricePerUnit(), o.getCommodity() instanceof FluidCommodity);
            boolean isSell = o.getType() == IOrder.OrderType.SELL;

            entries.add(new ActiveOrderEntry(
                o.getOrderId(), itemId, displayName, priceStr, o.getQuantity(), o.getInitialQuantity(),
                isSell, o.isInfinite(), o.getCreatedAt().toEpochMilli(), o.getIdentity()
            ));
        }

        CHANNEL.sendToPlayer(player, new SyncActiveOrdersPacket(entries));
    }

    public static class RequestRefreshPacket {
        public RequestRefreshPacket() {}
        public static void encode(RequestRefreshPacket pkt, FriendlyByteBuf buf) {}
        public static RequestRefreshPacket decode(FriendlyByteBuf buf) { return new RequestRefreshPacket(); }

        public static void handle(RequestRefreshPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player != null) sendItemList(player);
            });
        }
    }

    private static String baseItemId(String commodityId) {
        return com.nstut.economy.trading.ItemVariant.baseItemId(
                com.nstut.economy.api.EconomyId.parse(commodityId)).toString();
    }

    private static Item resolveItem(String commodityId) {
        return BuiltInRegistries.ITEM.get(new ResourceLocation(baseItemId(commodityId)));
    }

    private static ItemCommodity findItemCommodity(OrderManager orderManager, String commodityId) {
        for (Order order : orderManager.getAllOrders()) {
            if (order.getCommodity() instanceof ItemCommodity item
                    && item.getId().toString().equals(commodityId)) return item;
        }
        return null;
    }

    public static ItemCommodity resolveItemCommodityForOrder(OrderManager orderManager, ServerLevel level,
                                                              UUID ownerId, String commodityId) {
        return resolveItemCommodityForOrder(orderManager, level,
                ownerId == null ? null : com.nstut.economy.api.AccountRef.player(ownerId), commodityId);
    }

    public static ItemCommodity resolveItemCommodityForOrder(OrderManager orderManager, ServerLevel level,
                                                              com.nstut.economy.api.AccountRef ownerId, String commodityId) {
        ItemCommodity existing = findItemCommodity(orderManager, commodityId);
        if (existing != null) return existing;
        Item item = resolveItem(commodityId);
        if (item == net.minecraft.world.item.Items.AIR) return null;
        String baseId = baseItemId(commodityId);
        if (baseId.equals(commodityId)) {
            return new ItemCommodity(new ResourceLocation(baseId), item, BigDecimal.ZERO);
        }
        if (level != null && ownerId != null) {
            for (var vault : VaultManager.getVaults(level, ownerId)) {
                for (int slot = 0; slot < vault.getContainerSize(); slot++) {
                    ItemStack stack = vault.getItem(slot);
                    if (stack.isEmpty() || !stack.is(item)) continue;
                    ItemCommodity candidate = ItemCommodity.exactFromItemStack(level.registryAccess(), stack, BigDecimal.ZERO);
                    if (candidate.getId().toString().equals(commodityId)) return candidate;
                }
            }
        }
        if (level != null) {
            for (var trade : TradeLedger.getRecentTrades(commodityId, 1000)) {
                if (trade.variantData == null || trade.variantData.isBlank()) continue;
                try {
                    ItemStack stack = com.nstut.economy.compat.Compat.deserializeCanonicalItemStack(
                            level.registryAccess(), trade.variantData);
                    if (stack == null || stack.isEmpty() || !stack.is(item)) continue;
                    ItemCommodity candidate = ItemCommodity.exactFromItemStack(
                            level.registryAccess(), stack, BigDecimal.ZERO);
                    if (candidate.getId().toString().equals(commodityId)) return candidate;
                } catch (RuntimeException ignored) {
                    // Ignore corrupt/stale ledger descriptors; the commodity id remains authoritative.
                }
            }
        }
        return null;
    }

    private static ItemCommodity commodityForStack(ServerLevel level, ItemStack stack) {
        return ItemCommodity.identityFromItemStack(level.registryAccess(), stack, BigDecimal.ZERO);
    }

    private static String variantData(ItemCommodity commodity) {
        return commodity != null && commodity.getMatchPolicy() != com.nstut.economy.trading.ItemMatchPolicy.ITEM_ONLY
                ? commodity.getCanonicalVariantData() : "";
    }

    private static void sendItemVariantData(ServerPlayer player) {
        Map<String, String> variants = new LinkedHashMap<>();
        OrderManager orderManager = Economy.getOrderManager();
        for (Order order : orderManager.getAllOrders()) {
            if (order.getCommodity() instanceof ItemCommodity item) {
                String data = variantData(item);
                if (!data.isEmpty()) variants.put(item.getId().toString(), data);
            }
        }
        ServerLevel level = player.serverLevel();
        com.nstut.economy.api.AccountRef selected = selectedMarketAccount(player);
        for (var vault : VaultManager.getVaults(level, selected)) {
            for (int slot = 0; slot < vault.getContainerSize(); slot++) {
                ItemStack stack = vault.getItem(slot);
                if (stack.isEmpty()) continue;
                ItemCommodity item = commodityForStack(level, stack);
                if (item == null) continue;
                String data = variantData(item);
                if (!data.isEmpty()) variants.put(item.getId().toString(), data);
            }
        }
        for (var trade : TradeLedger.getAllTrades()) {
            if (trade.variantData != null && !trade.variantData.isBlank()) variants.put(trade.itemId, trade.variantData);
        }
        for (SyncItemVariantDataPacket packet : SyncItemVariantDataPacket.chunked(variants)) {
            CHANNEL.sendToPlayer(player, packet);
        }
    }

    public static BigDecimal getGlobalPrice(OrderManager orderManager, String itemId) {
        BigDecimal cheapestAsk = null;
        BigDecimal highestBid = null;

        for (Order order : orderManager.getAllOrders()) {
            String id;
            if (order.getCommodity() instanceof ItemCommodity ic) {
                id = ic.getId().toString();
            } else if (order.getCommodity() instanceof FluidCommodity fc) {
                id = fc.getId().toString();
            } else {
                continue;
            }
            if (!id.equals(itemId)) continue;

            BigDecimal price = order.getPricePerUnit();
            if (order.getType() == IOrder.OrderType.SELL) {
                if (cheapestAsk == null || price.compareTo(cheapestAsk) < 0) {
                    cheapestAsk = price;
                }
            } else {
                if (highestBid == null || price.compareTo(highestBid) > 0) {
                    highestBid = price;
                }
            }
        }

        if (cheapestAsk != null) {
            return cheapestAsk;
        }
        if (highestBid != null) {
            return highestBid;
        }

        var trades = TradeLedger.getRecentTrades(itemId, 1);
        if (!trades.isEmpty()) {
            try {
                return new BigDecimal(trades.get(0).price);
            } catch (Exception ignored) {}
        }

        return null;
    }

    public static void sendItemList(ServerPlayer player) {
        OrderManager orderManager = Economy.getOrderManager();
        var wallet = com.nstut.economy.api.EconomyApi.teamEconomy()
                .walletSnapshot(IAccountManager.getInstance(), player.getUUID());
        String balance = exactDecimal(wallet.personalBalance());
        boolean teamWalletVisible = wallet.teamVisible();
        String teamMode = wallet.mode().name();
        String teamName = wallet.team().map(com.nstut.economy.api.TeamRef::displayName).orElse("");
        String teamBalance = exactDecimal(wallet.teamBalance());
        String teamRole = wallet.role().name();
        boolean teamCanDeposit = wallet.canDeposit();
        boolean teamCanSpend = wallet.canSpend();
        boolean teamCanPayout = wallet.canPayout();
        String teamSpendRole = wallet.spendRole().name();
        String teamPayoutRole = wallet.payoutRole().name();
        // Sync a stable account kind; display text is composed client-side from the wallet snapshot.
        com.nstut.economy.api.AccountRef selectedStorage = selectedMarketAccount(player);
        String marketPrincipal = selectedStorage.kind().name();
        int vaultCount = VaultManager.getVaultRecords(selectedStorage).size();

        java.util.Set<String> itemIds = new java.util.LinkedHashSet<>();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();

        // 1. Items with active orders
        for (Order order : orderManager.getAllOrders()) {
            String itemId;
            if (order.getCommodity() instanceof ItemCommodity ic) {
                itemId = ic.getId().toString();
            } else if (order.getCommodity() instanceof FluidCommodity fc) {
                itemId = fc.getId().toString();
            } else {
                continue;
            }
            itemIds.add(itemId);
            counts.merge(itemId, 1, Integer::sum);
        }

        // 2. Items in trade ledger history
        for (var trade : TradeLedger.getAllTrades()) {
            if (trade.itemId != null && !trade.itemId.isEmpty()) {
                itemIds.add(trade.itemId);
            }
        }

        List<ItemCardData> cards = new ArrayList<>();
        for (String commodityId : itemIds) {
            ResourceLocation rl = new ResourceLocation(commodityId);

            Fluid fluid = BuiltInRegistries.FLUID.get(rl);
            ItemCommodity resolvedCommodity = findItemCommodity(orderManager, commodityId);
            Item item = resolveItem(commodityId);
            String displayName;
            boolean isFluid = false;

            if (fluid != net.minecraft.world.level.material.Fluids.EMPTY && !com.nstut.economy.platform.Services.FLUID.isAir(fluid)) {
                isFluid = true;
                displayName = com.nstut.economy.platform.Services.FLUID.displayName(fluid).getString();
                com.nstut.Economy.LOGGER.debug("[sendItemList] Detected FLUID: id={}, name={}", commodityId, displayName);
            } else if (item != net.minecraft.world.item.Items.AIR) {
                displayName = resolvedCommodity != null
                        ? resolvedCommodity.getDisplayName(player.serverLevel().registryAccess()).getString()
                        : new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
            } else {
                continue;
            }

            BigDecimal effectivePrice = getGlobalPrice(orderManager, commodityId);
            if (effectivePrice == null) {
                effectivePrice = BigDecimal.ZERO;
            }

            double priceChange = Double.NaN;
            var trades = TradeLedger.getRecentTrades(commodityId, 50);
            if (!trades.isEmpty()) {
                try {
                    double curP = effectivePrice.doubleValue();
                    double prevP = curP;
                    boolean foundDiff = false;
                    for (int t = 0; t < trades.size(); t++) {
                        double p = Double.parseDouble(trades.get(t).price);
                        if (p != curP) {
                            prevP = p;
                            foundDiff = true;
                            break;
                        }
                    }
                    if (foundDiff && prevP > 0) {
                        priceChange = ((curP - prevP) / prevP) * 100.0;
                    }
                } catch (Exception ignored) {}
            }

            String priceStr = priceForClient(effectivePrice, isFluid);
            String typeStr = isFluid ? "FLUID" : "ITEM";
            cards.add(new ItemCardData(commodityId, displayName, priceStr, counts.getOrDefault(commodityId, 0), priceChange, typeStr));
        }

        sendItemVariantData(player);
        CHANNEL.sendToPlayer(player, new SyncItemListPacket(
                balance, vaultCount, cards,
                teamMode, teamWalletVisible, teamName, teamBalance, teamRole,
                teamCanDeposit, teamCanSpend, teamCanPayout, teamSpendRole, teamPayoutRole, marketPrincipal, selectedStorage.toString()));
    }

    private static void sendItemDetail(ServerPlayer player, String itemId) {
        sendItemDetail(player, itemId, null);
    }

    private static void sendItemDetail(ServerPlayer player, String itemId, String commodityType) {
        OrderManager orderManager = Economy.getOrderManager();
        UUID playerId = player.getUUID();
        com.nstut.economy.api.AccountRef selectedPrincipal = selectedMarketAccount(player);
        com.nstut.economy.api.AccountRef selectedStorage;
        try {
            selectedStorage = com.nstut.economy.server.MarketWalletSelection.identity(playerId).storageAccount();
        } catch (IllegalStateException staleTeamSelection) {
            selectedStorage = null;
        }

        ResourceLocation rl = new ResourceLocation(itemId);
        String displayName;
        int vaultCount;

        Fluid fluid = BuiltInRegistries.FLUID.get(rl);
        ItemCommodity resolvedCommodity = resolveItemCommodityForOrder(orderManager, player.serverLevel(), selectedStorage, itemId);
        Item item = resolveItem(itemId);

        // Prefer the explicit commodity type when the client knows it; a mod can
        // register an item and a fluid under the same id, so id-only inference
        // is ambiguous.
        boolean inferredFluid = fluid != net.minecraft.world.level.material.Fluids.EMPTY && !com.nstut.economy.platform.Services.FLUID.isAir(fluid);
        boolean isFluid = commodityType != null && !commodityType.isEmpty()
                ? ("FLUID".equalsIgnoreCase(commodityType) && inferredFluid)
                : inferredFluid;
        if (isFluid) {
            displayName = com.nstut.economy.platform.Services.FLUID.displayName(fluid).getString();
            vaultCount = selectedStorage == null ? 0 : TankManager.countFluidInTanks(player.serverLevel(), selectedStorage, fluid);
        } else if (item != net.minecraft.world.item.Items.AIR) {
            displayName = resolvedCommodity != null
                        ? resolvedCommodity.getDisplayName(player.serverLevel().registryAccess()).getString()
                        : new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
            vaultCount = resolvedCommodity != null
                    ? selectedStorage == null ? 0 : VaultManager.countItemInVaults(player.serverLevel(), selectedStorage, resolvedCommodity)
                    : selectedStorage == null ? 0 : VaultManager.countItemInVaults(player.serverLevel(), selectedStorage, item);
        } else {
            sendItemList(player);
            return;
        }

        List<OrderEntry> asks = new ArrayList<>();
        List<OrderEntry> bids = new ArrayList<>();

        for (Order order : orderManager.getAllOrders()) {
            String orderItemId;
            if (order.getCommodity() instanceof ItemCommodity ic) {
                orderItemId = ic.getId().toString();
            } else if (order.getCommodity() instanceof FluidCommodity fc) {
                orderItemId = fc.getId().toString();
            } else {
                continue;
            }
            if (!orderItemId.equals(itemId)) continue;

            String sellerName = "?";
            if (order.isServerOrder()) {
                sellerName = "SERVER";
            } else {
                var profile = player.server.getProfileCache().get(order.getActor());
                if (profile.isPresent()) sellerName = profile.get().getName();
            }

            sellerName = describePrincipal(order.getIdentity(), sellerName);
            OrderEntry entry = new OrderEntry(
                order.getOrderId(), order.getOwner(), sellerName,
                priceForClient(order.getPricePerUnit(), order.getCommodity() instanceof FluidCommodity),
                order.getQuantity(), order.getInitialQuantity(), selectedPrincipal.equals(order.getPrincipal()), order.isServerOrder(), order.isInfinite(), order.getIdentity());

            if (order.getType() == IOrder.OrderType.SELL) {
                asks.add(entry);
            } else {
                bids.add(entry);
            }
        }

        asks.sort((a, b) -> {
            BigDecimal pa = new BigDecimal(a.price);
            BigDecimal pb = new BigDecimal(b.price);
            return pa.compareTo(pb);
        });
        bids.sort((a, b) -> {
            BigDecimal pa = new BigDecimal(a.price);
            BigDecimal pb = new BigDecimal(b.price);
            return pb.compareTo(pa);
        });

        List<ChartPoint> chart = new ArrayList<>();
        List<EconomyTradeData.TradeSnapshot> trades = TradeLedger.getRecentTrades(itemId, 50);
        for (int i = trades.size() - 1; i >= 0; i--) {
            EconomyTradeData.TradeSnapshot t = trades.get(i);
            BigDecimal tradePrice = new BigDecimal(t.price);
            boolean tradeFluid = t.commodityType != null ? "FLUID".equalsIgnoreCase(t.commodityType) : isFluid;
            chart.add(new ChartPoint((tradeFluid ? FluidCommodity.pricePerBucket(tradePrice) : tradePrice).doubleValue(), t.quantity, t.timestamp));
        }
        BigDecimal globalPrice = getGlobalPrice(orderManager, itemId);
        if (globalPrice != null) {
            chart.add(new ChartPoint((isFluid ? FluidCommodity.pricePerBucket(globalPrice) : globalPrice).doubleValue(), 1, System.currentTimeMillis()));
        }

        CHANNEL.sendToPlayer(player, new SyncItemDetailPacket(itemId, displayName, vaultCount, asks, bids, chart));
    }

    // ── Order History ────────────────────────────────────────────────────────

    public static class RequestOrderHistoryPacket {
        public RequestOrderHistoryPacket() {}
        public static void encode(RequestOrderHistoryPacket pkt, FriendlyByteBuf buf) {}
        public static RequestOrderHistoryPacket decode(FriendlyByteBuf buf) { return new RequestOrderHistoryPacket(); }

        public static void handle(RequestOrderHistoryPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player != null) sendOrderHistory(player);
            });
        }
    }

    public static class SyncOrderHistoryPacket {
        public final List<HistoryEntry> entries;

        public SyncOrderHistoryPacket(List<HistoryEntry> entries) { this.entries = entries; }

        public static void encode(SyncOrderHistoryPacket pkt, FriendlyByteBuf buf) {
            buf.writeInt(pkt.entries.size());
            for (HistoryEntry e : pkt.entries) e.write(buf);
        }

        public static SyncOrderHistoryPacket decode(FriendlyByteBuf buf) {
            int count = buf.readInt();
            List<HistoryEntry> entries = new ArrayList<>();
            for (int i = 0; i < count; i++) entries.add(HistoryEntry.read(buf));
            return new SyncOrderHistoryPacket(entries);
        }

        public static void handle(SyncOrderHistoryPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncOrderHistory(pkt));
        }
    }

    private static void sendOrderHistory(ServerPlayer player) {
        UUID playerId = player.getUUID();
        List<com.nstut.economy.data.EconomyTradeData.TradeSnapshot> all =
                com.nstut.economy.data.TradeLedger.getAllTrades();

        List<HistoryEntry> entries = new ArrayList<>();
        com.nstut.economy.api.AccountRef selected = selectedMarketAccount(player);
        // Iterate newest-first against one authoritative principal snapshot.
        for (int i = all.size() - 1; i >= 0; i--) {
            com.nstut.economy.data.EconomyTradeData.TradeSnapshot t = all.get(i);
            boolean isBuyer  = tradeMatchesPrincipal(selected, t.buyerIdentity, t.buyer);
            boolean isSeller = tradeMatchesPrincipal(selected, t.sellerIdentity, t.seller);
            if (!isBuyer && !isSeller) continue;

            // Resolve item display name
            net.minecraft.resources.ResourceLocation rl = new ResourceLocation(baseItemId(t.itemId));
            ItemCommodity resolvedCommodity = findItemCommodity(Economy.getOrderManager(), t.itemId);
            net.minecraft.world.item.Item item = resolveItem(t.itemId);
            String displayName;
            boolean fluidCommodity = false;
            if (item != net.minecraft.world.item.Items.AIR) {
                displayName = resolvedCommodity != null
                        ? resolvedCommodity.getDisplayName(player.serverLevel().registryAccess()).getString()
                        : new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
            } else {
                net.minecraft.world.level.material.Fluid fluid = net.minecraft.core.registries.BuiltInRegistries.FLUID.get(rl);
                if (fluid != net.minecraft.world.level.material.Fluids.EMPTY) {
                    fluidCommodity = true;
                    displayName = com.nstut.economy.platform.Services.FLUID.displayName(fluid).getString();
                } else {
                    displayName = t.itemId;
                }
            }
            // Persisted type wins over registry inference for ambiguous ids.
            if (t.commodityType != null) fluidCommodity = "FLUID".equalsIgnoreCase(t.commodityType);

            // Resolve counterparty name
            UUID counterUUID = isSeller ? t.buyer : t.seller;
            String counterName = "?";
            if (com.nstut.economy.trading.OrderManager.SERVER_ID.equals(counterUUID)) {
                counterName = "SERVER";
            } else {
                var profile = player.server.getProfileCache().get(counterUUID);
                if (profile.isPresent()) counterName = profile.get().getName();
            }

            entries.add(new HistoryEntry(t.itemId, displayName,
                    priceForClient(new java.math.BigDecimal(t.price), fluidCommodity),
                    t.quantity, isSeller, t.timestamp, describePrincipal(isSeller ? t.buyerIdentity : t.sellerIdentity, counterName), t.buyerIdentity, t.sellerIdentity));
        }

        CHANNEL.sendToPlayer(player, new SyncOrderHistoryPacket(entries));
    }

    // ── Vault Details ──────────────────────────────────────────────────────────

    public static class VaultDetailEntry {
        public final int x, y, z;
        public final String dimension;
        public final int usedSlots;
        public final int totalSlots;
        public final int totalItems;
        public final int mode;
        public final boolean tank;
        public final String contentId;
        public final boolean teamOwned;
        public final String ownerLabel;
        public final boolean canReassign;

        public VaultDetailEntry(int x, int y, int z, String dimension, int usedSlots, int totalSlots,
                                int totalItems, int mode, boolean tank, String contentId) {
            this(x, y, z, dimension, usedSlots, totalSlots, totalItems, mode, tank, contentId,
                    false, "Personal", false);
        }

        public VaultDetailEntry(int x, int y, int z, String dimension, int usedSlots, int totalSlots,
                                int totalItems, int mode, boolean tank, String contentId,
                                boolean teamOwned, String ownerLabel, boolean canReassign) {
            this.x=x; this.y=y; this.z=z; this.dimension=dimension;
            this.usedSlots=usedSlots; this.totalSlots=totalSlots; this.totalItems=totalItems;
            this.mode=mode; this.tank=tank; this.contentId=contentId != null ? contentId : "";
            this.teamOwned=teamOwned; this.ownerLabel=ownerLabel == null ? "" : ownerLabel;
            this.canReassign=canReassign;
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeInt(x); buf.writeInt(y); buf.writeInt(z); buf.writeUtf(dimension);
            buf.writeInt(usedSlots); buf.writeInt(totalSlots); buf.writeInt(totalItems); buf.writeInt(mode);
            buf.writeBoolean(tank); buf.writeUtf(contentId);
            buf.writeBoolean(teamOwned); buf.writeUtf(ownerLabel, 128); buf.writeBoolean(canReassign);
        }

        public static VaultDetailEntry read(FriendlyByteBuf buf) {
            return new VaultDetailEntry(buf.readInt(), buf.readInt(), buf.readInt(),
                    buf.readUtf(), buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(),
                    buf.readBoolean(), buf.readUtf(), buf.readBoolean(), buf.readUtf(128), buf.readBoolean());
        }
    }

    public static class RequestVaultInfoPacket {
        public RequestVaultInfoPacket() {}
        public static void encode(RequestVaultInfoPacket pkt, FriendlyByteBuf buf) {}
        public static RequestVaultInfoPacket decode(FriendlyByteBuf buf) { return new RequestVaultInfoPacket(); }
        public static void handle(RequestVaultInfoPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player != null) sendVaultInfo(player);
            });
        }
    }

    public static class SyncVaultInfoPacket {
        public final List<VaultDetailEntry> entries;
        public SyncVaultInfoPacket(List<VaultDetailEntry> entries) { this.entries=entries; }
        public static void encode(SyncVaultInfoPacket pkt, FriendlyByteBuf buf) {
            buf.writeInt(pkt.entries.size()); for (VaultDetailEntry e:pkt.entries) e.write(buf);
        }
        public static SyncVaultInfoPacket decode(FriendlyByteBuf buf) {
            int count=buf.readInt(); List<VaultDetailEntry> entries=new ArrayList<>();
            for(int i=0;i<count;i++) entries.add(VaultDetailEntry.read(buf));
            return new SyncVaultInfoPacket(entries);
        }
        public static void handle(SyncVaultInfoPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncVaultInfo(pkt));
        }
    }

    public static void sendVaultInfo(ServerPlayer player) {
        UUID playerId=player.getUUID();
        List<VaultDetailEntry> entries=new ArrayList<>();
        com.nstut.economy.api.AccountRef selected=selectedMarketAccount(player);
        if (selected.kind()==com.nstut.economy.api.AccountKind.TEAM) {
            var team=com.nstut.economy.api.EconomyApi.teamEconomy().resolveTeam(playerId)
                    .filter(value -> value.id().equals(selected.id()));
            String label=team.map(value -> "Team / " + value.displayName()).orElse("Team");
            boolean canAdmin=com.nstut.economy.api.EconomyApi.teamEconomy().canAdmin(playerId, selected.id());
            appendStorageEntries(player, entries, selected, label, canAdmin);
        } else {
            boolean canDonate=com.nstut.economy.server.TeamStorageAccess.currentTeamAdminTarget(playerId).isPresent();
            appendStorageEntries(player, entries, selected, "Personal", canDonate);
        }
        CHANNEL.sendToPlayer(player,new SyncVaultInfoPacket(entries));
    }

    private static void appendStorageEntries(ServerPlayer player, List<VaultDetailEntry> entries,
                                             com.nstut.economy.api.AccountRef owner, String ownerLabel,
                                             boolean canReassign) {
        boolean teamOwned=owner.kind()==com.nstut.economy.api.AccountKind.TEAM;
        for(var r:com.nstut.economy.blocks.VaultManager.getVaultRecords(owner)) {
            int used=0,total=54,items=0,mode=0;
            ServerLevel recordLevel=resolveRecordLevel(player,r.dimension);
            var be=recordLevel!=null ? recordLevel.getBlockEntity(r.pos) : null;
            if(be instanceof com.nstut.economy.blocks.VaultBlockEntity vault) {
                total=vault.getContainerSize(); mode=vault.getMode().id;
                for(int slot=0;slot<total;slot++) {
                    var stack=vault.getItem(slot);
                    if(!stack.isEmpty()){used++;items+=stack.getCount();}
                }
            }
            entries.add(new VaultDetailEntry(r.pos.getX(),r.pos.getY(),r.pos.getZ(),r.dimension,
                    used,total,items,mode,false,"",teamOwned,ownerLabel,canReassign));
        }
        for(var r:com.nstut.economy.blocks.TankManager.getTankRecords(owner)) {
            int amount=0,capacity=TankBlockEntity.DEFAULT_CAPACITY,mode=0; String contentId="";
            ServerLevel recordLevel=resolveRecordLevel(player,r.dimension);
            var be=recordLevel!=null ? recordLevel.getBlockEntity(r.pos) : null;
            if(be instanceof TankBlockEntity tank) {
                amount=tank.getFluidAmount(); capacity=tank.getCapacity(); mode=tank.getMode().id;
                if(!tank.getFluid().isEmpty()) contentId=BuiltInRegistries.FLUID.getKey(tank.getFluid().getFluid()).toString();
            }
            entries.add(new VaultDetailEntry(r.pos.getX(),r.pos.getY(),r.pos.getZ(),r.dimension,
                    amount,capacity,amount,mode,true,contentId,teamOwned,ownerLabel,canReassign));
        }
    }

    static ResourceLocation tryParseDimensionId(String dimension) {
        return dimension == null ? null : ResourceLocation.tryParse(dimension);
    }

    private static ServerLevel resolveRecordLevel(ServerPlayer player, String dimension) {
        if (player.getServer() == null || dimension == null || dimension.isEmpty()) {
            return player.serverLevel();
        }
        ResourceLocation dimensionId = tryParseDimensionId(dimension);
        if (dimensionId == null) return null;
        net.minecraft.resources.ResourceKey<Level> key =
                net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, dimensionId);
        return player.getServer().getLevel(key);
    }

    /** Changes only the storage the player is currently viewing; revalidates team admin access. */
    public static class SetStorageRoutingPacket {
        public final String dimension;
        public final net.minecraft.core.BlockPos pos;
        public final boolean tank;
        public final String filter;
        public final int priority;
        public final boolean blacklist;

        public SetStorageRoutingPacket(String dimension, net.minecraft.core.BlockPos pos, boolean tank, String filter, int priority) {
            this(dimension, pos, tank, filter, priority, false);
        }
        public SetStorageRoutingPacket(String dimension, net.minecraft.core.BlockPos pos, boolean tank, String filter, int priority, boolean blacklist) {
            this.dimension = dimension; this.pos = pos; this.tank = tank; this.filter = filter; this.priority = priority; this.blacklist = blacklist;
        }
        public static void encode(SetStorageRoutingPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.dimension, 128); buf.writeBlockPos(pkt.pos); buf.writeBoolean(pkt.tank);
            buf.writeUtf(pkt.filter, 4096); buf.writeInt(pkt.priority); buf.writeBoolean(pkt.blacklist);
        }
        public static SetStorageRoutingPacket decode(FriendlyByteBuf buf) {
            return new SetStorageRoutingPacket(buf.readUtf(128), buf.readBlockPos(), buf.readBoolean(), buf.readUtf(4096), buf.readInt(), buf.readBoolean());
        }
        public static void handle(SetStorageRoutingPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                if (!(ctx.get().getPlayer() instanceof ServerPlayer player)) return;
                // Never load arbitrary chunks/dimensions from a settings packet.
                if (!player.serverLevel().dimension().location().toString().equals(pkt.dimension)
                        || !player.serverLevel().hasChunkAt(pkt.pos)) return;
                var block = player.serverLevel().getBlockEntity(pkt.pos);
                com.nstut.economy.api.AccountRef owner;
                if (pkt.tank && block instanceof TankBlockEntity storage
                        && player.containerMenu instanceof com.nstut.economy.blocks.TankMenu menu
                        && menu.getTankBlockEntity() == storage && menu.stillValid(player)) {
                    owner = storage.getOwnerRef();
                } else if (!pkt.tank && block instanceof VaultBlockEntity storage
                        && player.containerMenu instanceof com.nstut.economy.blocks.VaultMenu menu
                        && menu.getVaultBlockEntity() == storage && menu.stillValid(player)) {
                    owner = storage.getOwnerRef();
                } else return;
                if (!com.nstut.economy.server.TeamStorageAccess.canAdmin(player.getUUID(), owner)) {
                    sendStorageModeDenied(player, owner); return;
                }
                com.nstut.economy.config.StorageRoutingSettings settings;
                try {
                    settings = com.nstut.economy.config.StorageRoutingSettings.parse(pkt.filter, pkt.priority, pkt.blacklist);
                    for (String id : settings.allowedIds()) {
                        var key = com.nstut.economy.compat.Compat.rl(id);
                        if (!(pkt.tank ? BuiltInRegistries.FLUID.containsKey(key) : BuiltInRegistries.ITEM.containsKey(key))
                                || id.equals(pkt.tank ? "minecraft:empty" : "minecraft:air"))
                            throw new IllegalArgumentException("Unknown item/fluid");
                    }
                } catch (IllegalArgumentException invalid) {
                    sendActionResult(player, Action.STORAGE, Result.WARNING, "ui.economy.routing.invalid"); return;
                }
                if (block instanceof TankBlockEntity storage) storage.setRoutingSettings(settings);
                else if (block instanceof VaultBlockEntity storage) storage.setRoutingSettings(settings);
                sendActionResult(player, Action.STORAGE, Result.SUCCESS, "ui.economy.routing.saved");
            });
        }
    }

    public static class ToggleVaultModePacket {
        public final String dimension;
        public final net.minecraft.core.BlockPos pos;

        public ToggleVaultModePacket(net.minecraft.core.BlockPos pos) { this("", pos); }
        public ToggleVaultModePacket(String dimension, net.minecraft.core.BlockPos pos) {
            this.dimension = dimension == null ? "" : dimension;
            this.pos = pos;
        }

        public static void encode(ToggleVaultModePacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.dimension, 128); buf.writeBlockPos(pkt.pos);
        }
        public static ToggleVaultModePacket decode(FriendlyByteBuf buf) {
            return new ToggleVaultModePacket(buf.readUtf(128), buf.readBlockPos());
        }

        public static void handle(ToggleVaultModePacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                ServerLevel level = resolveRecordLevel(player, pkt.dimension);
                if (level != null && level.getBlockEntity(pkt.pos) instanceof com.nstut.economy.blocks.VaultBlockEntity vault) {
                    boolean allowed = com.nstut.economy.server.TeamStorageAccess.canAdmin(player.getUUID(), vault.getOwnerRef());
                    if (allowed) {
                        vault.cycleMode();
                        if (player.containerMenu instanceof com.nstut.economy.blocks.VaultMenu vm) {
                            vm.setData(0, vault.getMode().id);
                        }
                        sendVaultInfo(player);
                    } else {
                        sendStorageModeDenied(player, vault.getOwnerRef());
                    }
                } else {
                    sendActionResult(player, Action.STORAGE, Result.WARNING, "ui.economy.toast.storage_unavailable");
                }
            });
        }
    }

    public static class ToggleTankModePacket {
        public final String dimension;
        public final net.minecraft.core.BlockPos pos;

        public ToggleTankModePacket(net.minecraft.core.BlockPos pos) { this("", pos); }
        public ToggleTankModePacket(String dimension, net.minecraft.core.BlockPos pos) {
            this.dimension = dimension == null ? "" : dimension;
            this.pos = pos;
        }

        public static void encode(ToggleTankModePacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.dimension, 128); buf.writeBlockPos(pkt.pos);
        }
        public static ToggleTankModePacket decode(FriendlyByteBuf buf) {
            return new ToggleTankModePacket(buf.readUtf(128), buf.readBlockPos());
        }

        public static void handle(ToggleTankModePacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player == null) return;
                ServerLevel level = resolveRecordLevel(player, pkt.dimension);
                if (level != null && level.getBlockEntity(pkt.pos) instanceof TankBlockEntity tank) {
                    boolean allowed = com.nstut.economy.server.TeamStorageAccess.canAdmin(player.getUUID(), tank.getOwnerRef());
                    if (allowed) {
                        tank.cycleMode();
                        if (player.containerMenu instanceof TankMenu tm) {
                            tm.setMode(tank.getMode().id);
                        }
                        sendVaultInfo(player);
                    } else {
                        sendStorageModeDenied(player, tank.getOwnerRef());
                    }
                } else {
                    sendActionResult(player, Action.STORAGE, Result.WARNING, "ui.economy.toast.storage_unavailable");
                }
            });
        }
    }

    // ── Portfolio Details ──────────────────────────────────────────────────────

    public static class PortfolioPointData {
        public final long timestamp;
        public final String netWorth, balance, assets;
        public final String source, reason, cashDelta, externalFlow;
        public final boolean attributed;

        public PortfolioPointData(long timestamp, String netWorth, String balance, String assets) {
            this(timestamp, netWorth, balance, assets, "legacy", "", "0", "0", false);
        }

        public PortfolioPointData(long timestamp, String netWorth, String balance, String assets,
                                  String source, String reason, String cashDelta, String externalFlow,
                                  boolean attributed) {
            this.timestamp = timestamp; this.netWorth = netWorth; this.balance = balance; this.assets = assets;
            this.source = source; this.reason = reason; this.cashDelta = cashDelta;
            this.externalFlow = externalFlow; this.attributed = attributed;
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeLong(timestamp);
            buf.writeUtf(netWorth); buf.writeUtf(balance); buf.writeUtf(assets);
            buf.writeUtf(source); buf.writeUtf(reason); buf.writeUtf(cashDelta); buf.writeUtf(externalFlow);
            buf.writeBoolean(attributed);
        }

        public static PortfolioPointData read(FriendlyByteBuf buf) {
            return new PortfolioPointData(buf.readLong(), buf.readUtf(), buf.readUtf(), buf.readUtf(),
                    buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readUtf(), buf.readBoolean());
        }
    }

    public static class AssetHoldingData {
        public final String itemId;
        public final String displayName;
        /** Total owned quantity, including reserved escrow. */
        public final long quantity;
        /** Quantity in provider stores, excluding reserved escrow; used by New Order hints. */
        public final long storedQuantity;
        public final String totalValue;

        public AssetHoldingData(String itemId, String displayName, long quantity, String totalValue) {
            this(itemId, displayName, quantity, quantity, totalValue);
        }

        public AssetHoldingData(String itemId, String displayName, long quantity, long storedQuantity, String totalValue) {
            this.itemId = itemId; this.displayName = displayName; this.quantity = quantity;
            this.storedQuantity = storedQuantity; this.totalValue = totalValue;
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(itemId); buf.writeUtf(displayName);
            buf.writeLong(quantity); buf.writeLong(storedQuantity); buf.writeUtf(totalValue);
        }

        public static AssetHoldingData read(FriendlyByteBuf buf) {
            return new AssetHoldingData(buf.readUtf(), buf.readUtf(), buf.readLong(), buf.readLong(), buf.readUtf());
        }
    }

    public static class RequestPortfolioPacket {
        public RequestPortfolioPacket() {}
        public static void encode(RequestPortfolioPacket pkt, FriendlyByteBuf buf) {}
        public static RequestPortfolioPacket decode(FriendlyByteBuf buf) { return new RequestPortfolioPacket(); }

        public static void handle(RequestPortfolioPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> {
                ServerPlayer player = ctx.get().getPlayer() instanceof ServerPlayer sp ? sp : null;
                if (player != null) sendPortfolioInfo(player);
            });
        }
    }

    public static class SyncPortfolioPacket {
        public final List<PortfolioPointData> points;
        public final List<AssetHoldingData> holdings;
        public final String marketPrincipal;
        public final String marketAccount;
        public final String valuationStatus;

        public SyncPortfolioPacket(List<PortfolioPointData> points, List<AssetHoldingData> holdings) {
            this(points, holdings, "");
        }

        public SyncPortfolioPacket(List<PortfolioPointData> points, List<AssetHoldingData> holdings, String marketPrincipal) {
            this(points, holdings, marketPrincipal, "Unknown");
        }

        public SyncPortfolioPacket(List<PortfolioPointData> points, List<AssetHoldingData> holdings,
                                   String marketPrincipal, String valuationStatus) {
            this(points, holdings, marketPrincipal, valuationStatus, "");
        }

        public SyncPortfolioPacket(List<PortfolioPointData> points, List<AssetHoldingData> holdings,
                                   String marketPrincipal, String valuationStatus, String marketAccount) {
            this.marketAccount = marketAccount;
            this.valuationStatus = valuationStatus;
            this.points = List.copyOf(points); this.holdings = List.copyOf(holdings);
            this.marketPrincipal = marketPrincipal;
        }

        public static void encode(SyncPortfolioPacket pkt, FriendlyByteBuf buf) {
            buf.writeUtf(pkt.marketPrincipal);
            buf.writeUtf(pkt.valuationStatus);
            buf.writeInt(pkt.points.size());
            for (PortfolioPointData p : pkt.points) p.write(buf);
            buf.writeInt(pkt.holdings.size());
            for (AssetHoldingData h : pkt.holdings) h.write(buf);
            buf.writeUtf(pkt.marketAccount);
        }

        public static SyncPortfolioPacket decode(FriendlyByteBuf buf) {
            String principal = buf.readUtf();
            String valuationStatus = buf.readUtf();
            if (!principal.isEmpty() && !principal.equals("PLAYER") && !principal.equals("TEAM"))
                throw new io.netty.handler.codec.DecoderException("Invalid portfolio principal");
            int pCount = buf.readInt();
            if (pCount < 0 || pCount > 1024) throw new io.netty.handler.codec.DecoderException("Invalid portfolio point count");
            List<PortfolioPointData> points = new ArrayList<>();
            for (int i = 0; i < pCount; i++) points.add(PortfolioPointData.read(buf));
            int hCount = buf.readInt();
            if (hCount < 0 || hCount > MAX_DISPLAYED_HOLDINGS) throw new io.netty.handler.codec.DecoderException("Invalid portfolio holding count");
            List<AssetHoldingData> holdings = new ArrayList<>();
            for (int i = 0; i < hCount; i++) holdings.add(AssetHoldingData.read(buf));
            String account = checkedMarketAccount(principal, buf.readUtf());
            return new SyncPortfolioPacket(points, holdings, principal, valuationStatus, account);
        }

        public static void handle(SyncPortfolioPacket pkt, Supplier<NetworkManager.PacketContext> ctx) {
            ctx.get().queue(() -> com.nstut.economy.client.MarketScreen.handleSyncPortfolio(pkt));
        }
    }

    private static String checkedMarketAccount(String principal, String account) {
        if (account.isEmpty()) return account; // Source-compatible legacy constructors omit this identity.
        try {
            var parsed = com.nstut.economy.api.AccountRef.parse(account);
            if (!parsed.kind().name().equals(principal)) throw new IllegalArgumentException("Principal mismatch");
            return parsed.toString();
        } catch (IllegalArgumentException invalid) {
            throw new io.netty.handler.codec.DecoderException("Invalid market account", invalid);
        }
    }

    static final int MAX_DISPLAYED_HOLDINGS = 512;

    /** Only the presentation list is bounded; net-worth valuation always includes every holding. */
    static List<AssetHoldingData> topPortfolioHoldings(List<AssetHoldingData> holdings) {
        return holdings.stream()
                .sorted((a, b) -> {
                    int valueOrder = new BigDecimal(b.totalValue).compareTo(new BigDecimal(a.totalValue));
                    return valueOrder != 0 ? valueOrder : a.itemId.compareTo(b.itemId);
                })
                .limit(MAX_DISPLAYED_HOLDINGS).toList();
    }

    // Leave room for channel framing below the oldest supported client's 1 MiB payload cap.
    static final int MAX_PORTFOLIO_BYTES = 768 * 1024;

    private static int wireTextBytes(String value) {
        if (value.length() > 32767) return MAX_PORTFOLIO_BYTES + 1;
        return 5 + value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static int pointBytes(PortfolioPointData point) {
        return 9 + wireTextBytes(point.netWorth) + wireTextBytes(point.balance) + wireTextBytes(point.assets)
                + wireTextBytes(point.source) + wireTextBytes(point.reason)
                + wireTextBytes(point.cashDelta) + wireTextBytes(point.externalFlow);
    }

    /** Bound encoded bytes as well as row counts; saved history and valuation stay complete. */
    static SyncPortfolioPacket boundedPortfolioPacket(List<PortfolioPointData> points,
                                                       List<AssetHoldingData> holdings,
                                                       String principal, String status) {
        return boundedPortfolioPacket(points, holdings, principal, status, "");
    }

    static SyncPortfolioPacket boundedPortfolioPacket(List<PortfolioPointData> points,
                                                       List<AssetHoldingData> holdings,
                                                       String principal, String status, String account) {
        int remaining = MAX_PORTFOLIO_BYTES / 2;
        int first = points.size();
        while (first > 0 && points.size() - first < 1024) {
            int size = pointBytes(points.get(first - 1));
            if (size > remaining) break;
            remaining -= size;
            first--;
        }
        List<PortfolioPointData> recent = points.subList(first, points.size());
        // Reserve 4 KiB for status, principal and collection/channel framing.
        remaining += MAX_PORTFOLIO_BYTES / 2 - 4096;
        List<AssetHoldingData> displayed = new ArrayList<>();
        for (AssetHoldingData holding : topPortfolioHoldings(holdings)) {
            int size = 16 + wireTextBytes(holding.itemId) + wireTextBytes(holding.displayName)
                    + wireTextBytes(holding.totalValue);
            if (size > remaining) continue;
            displayed.add(holding);
            remaining -= size;
        }
        if (recent.size() < points.size()) status += "; showing latest " + recent.size() + " of "
                + points.size() + " history points (saved history retained; packet byte limit)";
        if (displayed.size() < holdings.size()) status += "; showing " + displayed.size() + " of "
                + holdings.size() + " holdings (totals include all; row/packet limits)";
        return new SyncPortfolioPacket(recent, displayed, principal, status, account);
    }

    /** Presentation uses only the bounded trade ledger and registries, never world storage or the order book. */
    public static List<AssetHoldingData> portfolioHoldingRows(Map<String, Long> owned,
                                                             Map<String, Long> stored,
                                                             List<com.nstut.economy.data.EconomyTradeData.TradeSnapshot> trades) {
        Map<String, BigDecimal> latestPrices = new HashMap<>();
        Map<String, String> latestNames = new HashMap<>();
        for (var trade : trades) {
            String key = trade.itemId.toLowerCase(java.util.Locale.ROOT);
            try { latestPrices.put(key, new BigDecimal(trade.price)); }
            catch (NumberFormatException invalid) { /* Preserve the latest valid mark, like shared valuation. */ }
            if (trade.displayName != null && !trade.displayName.isBlank()) latestNames.put(key, trade.displayName);
        }
        List<AssetHoldingData> rows = new ArrayList<>();
        for (var entry : owned.entrySet()) {
            String id = entry.getKey();
            String key = id.toLowerCase(java.util.Locale.ROOT);
            long quantity = entry.getValue();
            String name = latestNames.get(key);
            if (name == null) {
                Fluid fluid = BuiltInRegistries.FLUID.get(new ResourceLocation(id));
                if (fluid != net.minecraft.world.level.material.Fluids.EMPTY
                        && !com.nstut.economy.platform.Services.FLUID.isAir(fluid)) {
                    name = com.nstut.economy.platform.Services.FLUID.displayName(fluid).getString();
                } else {
                    Item item = resolveItem(id);
                    name = item == net.minecraft.world.item.Items.AIR ? id : new ItemStack(item).getHoverName().getString();
                }
            }
            BigDecimal value = latestPrices.getOrDefault(key, BigDecimal.ZERO).multiply(BigDecimal.valueOf(quantity));
            rows.add(new AssetHoldingData(id, name, quantity, stored.getOrDefault(id, 0L), exactDecimal(value)));
        }
        return List.copyOf(rows);
    }

    private static final Map<ServerPlayer, com.nstut.economy.core.PortfolioRefreshGate> PORTFOLIO_REFRESH =
            new java.util.WeakHashMap<>();

    @SuppressWarnings("removal")
    public static void sendPortfolioInfo(ServerPlayer player) {
        if (!PORTFOLIO_REFRESH.computeIfAbsent(player, p -> new com.nstut.economy.core.PortfolioRefreshGate())
                .tryAcquire(System.nanoTime() / 1_000_000L)) return;
        com.nstut.economy.api.AccountRef selected = selectedMarketAccount(player);
        com.nstut.economy.data.EconomyAccountData.recordSnapshot(selected, player.serverLevel());

        com.nstut.economy.data.EconomyAccountData accountData = com.nstut.economy.data.EconomyAccountData.get(player.serverLevel());
        List<com.nstut.economy.data.EconomyAccountData.PortfolioPoint> rawPoints = accountData.getPortfolioHistory(selected);

        List<PortfolioPointData> points = new ArrayList<>();
        for (var pt : rawPoints) {
            points.add(new PortfolioPointData(pt.timestamp,
                exactDecimal(pt.netWorth),
                exactDecimal(pt.balance),
                exactDecimal(pt.assets), pt.source, pt.reason,
                exactDecimal(pt.cashDelta), exactDecimal(pt.externalFlow), pt.attributed));
        }

        Map<String, Long> itemCounts = com.nstut.economy.data.PortfolioValuation.holdings(player.serverLevel(), selected);
        Map<String, Long> storedCounts = com.nstut.economy.data.PortfolioValuation.storedHoldings(player.serverLevel(), selected);

        List<AssetHoldingData> holdings = portfolioHoldingRows(itemCounts, storedCounts,
                com.nstut.economy.data.EconomyTradeData.get(player.serverLevel()).getTrades());

        String status = com.nstut.economy.data.PortfolioValuation.status(player.serverLevel(), selected);
        CHANNEL.sendToPlayer(player, boundedPortfolioPacket(points, holdings, selected.kind().name(), status, selected.toString()));
    }
}







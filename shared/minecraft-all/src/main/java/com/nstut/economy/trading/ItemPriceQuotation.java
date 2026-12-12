package com.nstut.economy.trading;

import com.nstut.economy.api.CommodityKey;
import com.nstut.economy.api.EconomyId;
import com.nstut.economy.api.ICommodity;
import com.nstut.economy.api.IOrder;
import com.nstut.economy.data.TradeLedger;
import com.nstut.economy.data.EconomyTradeData;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.List;
import java.util.function.Function;

/** Shared item-only quote implementation used by every supported market adapter. */
public final class ItemPriceQuotation {
    private ItemPriceQuotation() {}

    public static Optional<BigDecimal> quote(OrderManager manager, String itemId) {
        return quote(manager, itemId, key -> TradeLedger.getRecentTrades(key, 1));
    }

    static Optional<BigDecimal> quote(OrderManager manager, String itemId,
            Function<CommodityKey, List<EconomyTradeData.TradeSnapshot>> history) {
        if (manager == null) return Optional.empty();
        var key = new CommodityKey(ICommodity.ITEM_TYPE, EconomyId.parse(itemId));
        BigDecimal ask = null, bid = null;
        for (Order order : manager.getAllOrders(key)) {
            BigDecimal price = order.getPricePerUnit();
            if (order.getType() == IOrder.OrderType.SELL) {
                if (ask == null || price.compareTo(ask) < 0) ask = price;
            } else if (order.getType() == IOrder.OrderType.BUY) {
                if (bid == null || price.compareTo(bid) > 0) bid = price;
            }
        }
        if (ask != null) return Optional.of(ask);
        if (bid != null) return Optional.of(bid);
        var trades = history.apply(key);
        if (trades.isEmpty()) return Optional.empty();
        try {
            return Optional.of(new BigDecimal(trades.get(0).price));
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }
}

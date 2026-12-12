package com.nstut.economy.api;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MarketPriceQuotesTest {
    @AfterEach void resetProvider() {
        MarketPriceQuotes.install(id -> Optional.empty());
    }

    @Test void invalidItemIdsNeverReachProvider() {
        AtomicInteger calls = new AtomicInteger();
        MarketPriceQuotes.install(id -> {
            calls.incrementAndGet();
            return Optional.of(BigDecimal.ONE);
        });
        for (String id : new String[] {null, "", "iron_ingot", "Minecraft:iron", "minecraft:", "minecraft:a b",
                "minecraft:" + "a".repeat(128)}) {
            assertTrue(MarketPriceQuotes.quoteItem(id).isEmpty());
        }
        assertEquals(0, calls.get());
        assertEquals(BigDecimal.ONE, MarketPriceQuotes.quoteItem("minecraft:iron_ingot").orElseThrow());
        assertEquals(1, calls.get());
    }

    @Test void rejectsUnavailableAndUnboundedPrices() {
        String id = "minecraft:iron_ingot";
        for (BigDecimal value : new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ONE.negate(),
                new BigDecimal("1000000000.01"), new BigDecimal("0.000000001")}) {
            MarketPriceQuotes.install(ignored -> Optional.of(value));
            assertTrue(MarketPriceQuotes.quoteItem(id).isEmpty());
        }
        MarketPriceQuotes.install(ignored -> Optional.of(new BigDecimal("1000000000")));
        assertEquals(new BigDecimal("1000000000"), MarketPriceQuotes.quoteItem(id).orElseThrow());
        MarketPriceQuotes.install(ignored -> null);
        assertTrue(MarketPriceQuotes.quoteItem(id).isEmpty());
        MarketPriceQuotes.install(ignored -> { throw new IllegalStateException("server stopped"); });
        assertTrue(MarketPriceQuotes.quoteItem(id).isEmpty());
        MarketPriceQuotes.install(ignored -> Optional.empty());
        assertTrue(MarketPriceQuotes.quoteItem(id).isEmpty());
    }
}

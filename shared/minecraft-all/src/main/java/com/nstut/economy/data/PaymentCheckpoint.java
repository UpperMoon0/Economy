package com.nstut.economy.data;

import com.nstut.economy.core.PaymentLedger;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/** Write balances and payment outcomes together, including the vanilla data-version wrapper. */
final class PaymentCheckpoint {
    static final String KEY = "DurablePayments";
    private PaymentCheckpoint() {}

    static void writeReceipts(CompoundTag tag, PaymentLedger ledger) {
        CompoundTag receipts = new CompoundTag();
        var snapshot = ledger.snapshot();
        snapshot.forEach((id, identity) -> receipts.putString(id.toString(), identity));
        tag.put(KEY, receipts);
        tag.putInt("PaymentReceiptCount", ledger.isQuarantined() ? -1 : snapshot.size());
    }

    static void readReceipts(PaymentLedger ledger, Iterable<String> keys,
                             Function<String, String> read, int expected) {
        var saved = new HashMap<UUID, String>();
        try {
            for (var key : keys) {
                String value = read.apply(key);
                if (value == null || value.isBlank() || saved.put(UUID.fromString(key), value) != null)
                    throw new IllegalStateException("Invalid receipt");
            }
            if (saved.size() != expected) throw new IllegalStateException("Missing receipts");
            ledger.restore(saved);
        } catch (RuntimeException malformed) {
            ledger.quarantine();
        }
    }

    // A vanilla read failure can create a fresh, empty SavedData object. Keep
    // an independent witness so loss/rollback cannot silently enable replay.
    private static String digest(PaymentLedger ledger) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            new TreeMap<>(ledger.snapshot()).forEach((id, terms) ->
                    digest.update((id + ":" + terms.length() + ":" + terms).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static Path witness(Path file) {
        return file.resolveSibling(file.getFileName() + ".payments");
    }

    static void verify(Path file, PaymentLedger ledger) {
        Path marker = witness(file);
        if (Files.notExists(marker) && ledger.snapshot().isEmpty()) return;
        try {
            if (!Files.isRegularFile(file) || !Files.readString(marker).equals(digest(ledger))) ledger.quarantine();
        } catch (IOException failure) {
            throw new IllegalStateException("Could not verify Economy payment receipts", failure);
        }
    }

    static void save(Path file, CompoundTag account, PaymentLedger ledger) {
        CompoundTag root = new CompoundTag();
        root.put("data", account);
        NbtUtils.addCurrentDataVersion(root);
        try {
            // Advance the witness before replacing the account file. A crash
            // between writes requires reconciliation, never a blind retry.
            write(witness(file), tmp -> Files.writeString(tmp, digest(ledger)));
            write(file, tmp -> {
                try (var out = Files.newOutputStream(tmp)) { NbtIo.writeCompressed(root, out); }
            });
        } catch (IOException failure) {
            throw new IllegalStateException("Economy payment checkpoint failed", failure);
        }
    }

    @FunctionalInterface
    private interface Writer { void write(Path tmp) throws IOException; }

    private static void write(Path file, Writer writer) throws IOException {
        Path directory = Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(directory, "economy-payment-", ".tmp");
        try {
            writer.write(tmp);
            try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!System.getProperty("os.name").startsWith("Windows")) {
                try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) { parent.force(true); }
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}

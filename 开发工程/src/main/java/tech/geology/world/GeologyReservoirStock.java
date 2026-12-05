package tech.geology.world;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import tech.geology.world.GeologyHydrocarbons.Marker;
import tech.geology.world.GeologyHydrocarbons.Phase;

public final class GeologyReservoirStock extends SavedData {
    public static final String FILE_ID = "tech_geology_reservoir_stock";
    public static final Factory<GeologyReservoirStock> FACTORY = new Factory<>(
        GeologyReservoirStock::new, GeologyReservoirStock::load);
    private static final int FORMAT = 1;

    public enum Result { APPLIED, REPLAY, CONFLICT, STALE }
    public record Snapshot(long initial, long remaining, int rules) {}
    public record Withdrawal(Result result, long extracted, Snapshot stock) {}

    private record Receipt(long sequence, long requested, long extracted) {}

    private static final class Pool {
        private final long initial;
        private final int rules;
        private long remaining;
        private final Map<UUID, Receipt> receipts = new HashMap<>();

        private Pool(long initial, long remaining, int rules) {
            this.initial = initial;
            this.remaining = remaining;
            this.rules = rules;
        }

        private Snapshot snapshot() {
            return new Snapshot(initial, remaining, rules);
        }
    }

    private final Map<Marker, Pool> pools = new HashMap<>();

    public synchronized Snapshot stock(Marker marker, long initial, int rules) {
        Pool pool = pools.get(marker);
        return pool == null ? new Snapshot(initial, initial, rules) : pool.snapshot();
    }

    /** The caller supplies a verified natural marker and advances its sequence within that pool. */
    public synchronized Withdrawal draw(Marker marker, long initial, int rules, UUID caller, long amount, long sequence) {
        if (initial <= 0 || amount <= 0 || sequence <= 0) throw new IllegalArgumentException("Expected positive stock and request");
        Pool pool = pools.computeIfAbsent(marker, key -> new Pool(initial, initial, rules));
        Receipt previous = pool.receipts.get(caller);
        if (previous != null) {
            if (sequence < previous.sequence) return new Withdrawal(Result.STALE, 0, pool.snapshot());
            if (sequence == previous.sequence) {
                if (amount != previous.requested) return new Withdrawal(Result.CONFLICT, 0, pool.snapshot());
                return new Withdrawal(Result.REPLAY, previous.extracted, pool.snapshot());
            }
        }
        long extracted = Math.min(amount, pool.remaining);
        pool.remaining -= extracted;
        pool.receipts.put(caller, new Receipt(sequence, amount, extracted));
        setDirty();
        return new Withdrawal(Result.APPLIED, extracted, pool.snapshot());
    }

    private static GeologyReservoirStock load(CompoundTag tag, HolderLookup.Provider registries) {
        var stock = new GeologyReservoirStock();
        for (Tag entry : tag.getList("pools", Tag.TAG_COMPOUND)) {
            CompoundTag stored = (CompoundTag) entry;
            Phase phase = Phase.valueOf(stored.getString("phase"));
            Pool pool = new Pool(stored.getLong("initial"), stored.getLong("remaining"), stored.getInt("rules"));
            for (Tag element : stored.getList("receipts", Tag.TAG_COMPOUND)) {
                CompoundTag receipt = (CompoundTag) element;
                pool.receipts.put(receipt.getUUID("caller"), new Receipt(receipt.getLong("sequence"),
                    receipt.getLong("requested"), receipt.getLong("extracted")));
            }
            stock.pools.put(new Marker(stored.getString("body"), phase), pool);
        }
        return stock;
    }

    @Override
    public synchronized CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("format", FORMAT);
        var entries = new ListTag();
        pools.forEach((marker, pool) -> {
            var stored = new CompoundTag();
            stored.putString("body", marker.body());
            stored.putString("phase", marker.phase().name());
            stored.putLong("initial", pool.initial);
            stored.putLong("remaining", pool.remaining);
            stored.putInt("rules", pool.rules);
            var receipts = new ListTag();
            pool.receipts.forEach((caller, receipt) -> {
                var data = new CompoundTag();
                data.putUUID("caller", caller);
                data.putLong("sequence", receipt.sequence);
                data.putLong("requested", receipt.requested);
                data.putLong("extracted", receipt.extracted);
                receipts.add(data);
            });
            stored.put("receipts", receipts);
            entries.add(stored);
        });
        tag.put("pools", entries);
        return tag;
    }
}

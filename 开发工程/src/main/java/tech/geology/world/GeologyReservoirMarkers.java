package tech.geology.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import tech.geology.GeologyMod;
import tech.geology.world.GeologyHydrocarbons.Marker;
import tech.geology.world.GeologyHydrocarbons.Phase;

/** Provenance for natural marker blocks. Color and predicted coordinates alone carry no identity. */
public final class GeologyReservoirMarkers {
    private static final Codec<Phase> PHASE = Codec.STRING.comapFlatMap(id -> {
        try {
            return DataResult.success(Phase.valueOf(id.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
            return DataResult.error(() -> "Unknown petroleum phase " + id);
        }
    }, Phase::id);

    private record Entry(BlockPos pos, String body, Phase phase) {
        static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            BlockPos.CODEC.fieldOf("pos").forGetter(Entry::pos),
            Codec.STRING.fieldOf("body").forGetter(Entry::body),
            PHASE.fieldOf("phase").forGetter(Entry::phase)
        ).apply(instance, Entry::new));
    }

    private static final Codec<Map<BlockPos, Marker>> CODEC = Entry.CODEC.listOf().xmap(entries -> {
        var map = new HashMap<BlockPos, Marker>();
        for (Entry entry : entries) map.put(entry.pos, new Marker(entry.body, entry.phase));
        return Map.copyOf(map);
    }, map -> map.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .map(entry -> new Entry(entry.getKey(), entry.getValue().body(), entry.getValue().phase()))
        .toList());

    private static final DeferredRegister<AttachmentType<?>> TYPES =
        DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, GeologyMod.MOD_ID);
    private static final java.util.function.Supplier<AttachmentType<Map<BlockPos, Marker>>> MARKERS =
        TYPES.register("reservoir_markers", () -> AttachmentType.<Map<BlockPos, Marker>>builder(Map::of)
            .serialize(CODEC, map -> !map.isEmpty()).build());

    private GeologyReservoirMarkers() {}

    public static void register(IEventBus bus) {
        TYPES.register(bus);
    }

    static void record(ChunkAccess chunk, Map<BlockPos, Marker> generated) {
        if (generated.isEmpty()) return;
        var existing = chunk.getExistingDataOrNull(MARKERS);
        var combined = existing == null ? new HashMap<BlockPos, Marker>() : new HashMap<>(existing);
        combined.putAll(generated);
        chunk.setData(MARKERS, Map.copyOf(combined));
    }

    public static Marker actual(ChunkAccess chunk, BlockPos pos) {
        if (!chunk.hasAttachments()) return null;
        var markers = chunk.getExistingDataOrNull(MARKERS);
        if (markers == null) return null;
        var marker = markers.get(pos);
        return marker != null && chunk.getBlockState(pos).is(block(marker.phase())) ? marker : null;
    }

    public static void remove(ChunkAccess chunk, BlockPos pos) {
        if (!chunk.hasAttachments()) return;
        var existing = chunk.getExistingDataOrNull(MARKERS);
        if (existing == null || !existing.containsKey(pos)) return;
        if (existing.size() == 1) {
            chunk.removeData(MARKERS);
        } else {
            var changed = new HashMap<>(existing);
            changed.remove(pos);
            chunk.setData(MARKERS, Map.copyOf(changed));
        }
        chunk.setUnsaved(true);
    }

    public static void clear(ChunkAccess chunk) {
        if (chunk.hasAttachments()) chunk.removeData(MARKERS);
    }

    public static Block block(Phase phase) {
        return phase == Phase.GAS ? Blocks.LIME_GLAZED_TERRACOTTA : Blocks.YELLOW_GLAZED_TERRACOTTA;
    }
}

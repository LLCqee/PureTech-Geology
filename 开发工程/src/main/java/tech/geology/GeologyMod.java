package tech.geology;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredRegister;
import tech.geology.content.GeologyContent;
import tech.geology.debug.GeologyCommands;
import tech.geology.world.GeologyChunkGenerator;
import tech.geology.world.GeologyReservoirMarkers;

@Mod(GeologyMod.MOD_ID)
public final class GeologyMod {
    public static final String MOD_ID = "tech_geology";
    public static final GameRules.Key<GameRules.BooleanValue> ALLOW_CHUNK_SLICER =
        GameRules.register("techGeologyAllowChunkSlicer", GameRules.Category.MISC, GameRules.BooleanValue.create(true));
    private static final DeferredRegister<MapCodec<? extends ChunkGenerator>> GENERATORS =
        DeferredRegister.create(Registries.CHUNK_GENERATOR, MOD_ID);

    static {
        GENERATORS.register("geology", () -> GeologyChunkGenerator.CODEC);
    }

    public GeologyMod(IEventBus modBus) {
        GENERATORS.register(modBus);
        GeologyContent.register(modBus);
        GeologyReservoirMarkers.register(modBus);
        NeoForge.EVENT_BUS.addListener(GeologyCommands::register);
    }
}

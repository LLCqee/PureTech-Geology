package tech.geology.content;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import tech.geology.GeologyMod;
import tech.geology.world.GeologyChunkGenerator;
import tech.geology.world.GeologyReservoirMarkers;

public final class ChunkSlicerItem extends Item {
    public ChunkSlicerItem() {
        super(new Properties().stacksTo(1));
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        if (context.getPlayer() == null || !context.getPlayer().isCreative()) return InteractionResult.FAIL;
        if (!(context.getLevel() instanceof ServerLevel level)) return InteractionResult.SUCCESS;
        if (!(context.getPlayer() instanceof ServerPlayer player) || !player.hasPermissions(2)) return InteractionResult.FAIL;
        if (!level.getGameRules().getBoolean(GeologyMod.ALLOW_CHUNK_SLICER)
            || !level.dimension().equals(ServerLevel.OVERWORLD)
            || !(level.getChunkSource().getGenerator() instanceof GeologyChunkGenerator geology)
            || geology.geologyVersion() < 2) {
            player.sendSystemMessage(Component.translatable("message.tech_geology.slicer.disabled"));
            return InteractionResult.FAIL;
        }
        ChunkPos target = new ChunkPos(context.getClickedPos());
        LevelChunk chunk = level.getChunkSource().getChunkNow(target.x, target.z);
        if (chunk == null) return InteractionResult.FAIL;

        clear(level, chunk);
        player.sendSystemMessage(Component.translatable("message.tech_geology.slicer.cleared", target.x, target.z));
        return InteractionResult.CONSUME;
    }

    private static void clear(ServerLevel level, LevelChunk chunk) {
        ChunkPos pos = chunk.getPos();
        GeologyReservoirMarkers.clear(chunk);
        for (BlockPos blockEntity : List.copyOf(chunk.getBlockEntitiesPos())) {
            chunk.getBlockEntity(blockEntity);
            chunk.removeBlockEntity(blockEntity);
        }
        BoundingBox volume = new BoundingBox(pos.getMinBlockX(), level.getMinBuildHeight(), pos.getMinBlockZ(),
            pos.getMaxBlockX(), level.getMaxBuildHeight() - 1, pos.getMaxBlockZ());
        level.getBlockTicks().clearArea(volume);
        level.getFluidTicks().clearArea(volume);

        // Writing only the target section palettes avoids block removal callbacks and inventory drops.
        var light = level.getChunkSource().getLightEngine();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection section = sections[i];
            if (section.hasOnlyAir()) continue;
            int sectionY = chunk.getSectionYFromSectionIndex(i);
            int baseY = SectionPos.sectionToBlockCoord(sectionY);
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (!section.getBlockState(x, y, z).isAir()) {
                            section.setBlockState(x, y, z, air);
                            block.set(pos.getMinBlockX() + x, baseY + y, pos.getMinBlockZ() + z);
                            light.checkBlock(block);
                        }
                    }
                }
            }
            light.updateSectionStatus(SectionPos.of(pos, sectionY), true);
        }
        for (var entry : chunk.getHeightmaps()) {
            entry.getValue().setRawData(chunk, entry.getKey(), new long[entry.getValue().getRawData().length]);
        }
        chunk.initializeLightSources();
        light.propagateLightSources(pos);
        chunk.setUnsaved(true);

        light.waitForPendingTasks(pos.x, pos.z).thenRunAsync(() -> {
            if (level.getChunkSource().getChunkNow(pos.x, pos.z) != chunk) return;
            var packet = new ClientboundLevelChunkWithLightPacket(chunk, light, null, null);
            for (ServerPlayer watcher : level.getChunkSource().chunkMap.getPlayers(pos, false)) {
                watcher.connection.send(packet);
            }
        }, level.getServer());
    }
}

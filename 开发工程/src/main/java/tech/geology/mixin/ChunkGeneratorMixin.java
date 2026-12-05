package tech.geology.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import tech.geology.world.GeologyChunkGenerator;
import tech.geology.world.GeologyFeatureFilter;

@Mixin(ChunkGenerator.class)
abstract class ChunkGeneratorMixin {
    @Redirect(method = "applyBiomeDecoration", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"),
        require = 1)
    private boolean geology$placeFeature(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator,
                                         RandomSource random, BlockPos origin) {
        if (generator instanceof GeologyChunkGenerator geology && !geology.keepsVanillaOreFeatures()
            && level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE).getResourceKey(feature)
                .map(key -> GeologyFeatureFilter.suppresses(key.location(), geology.geologyVersion())).orElse(false)) {
            return false;
        }
        return feature.placeWithBiomeCheck(level, generator, random, origin);
    }
}

package tech.geology.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DripstoneThickness;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import tech.geology.content.GeologyContent;

public final class GeologyChunkGenerator extends NoiseBasedChunkGenerator {
    private static final ResourceLocation SHALE_ID = ResourceLocation.fromNamespaceAndPath("tech_geology", "shale");
    private static final ResourceLocation SANDSTONE_ID = ResourceLocation.fromNamespaceAndPath("tech_geology", "strata_sandstone");
    public static final MapCodec<GeologyChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        BiomeSource.CODEC.fieldOf("biome_source").forGetter(generator -> generator.biomeSource),
        NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(generator -> generator.settings),
        Codec.intRange(1, 8).optionalFieldOf("geology_version", 1).forGetter(generator -> generator.geologyVersion),
        Codec.BOOL.optionalFieldOf("vanilla_carvers", false).forGetter(generator -> generator.vanillaCarvers),
        Codec.BOOL.optionalFieldOf("vanilla_ore_features", false).forGetter(generator -> generator.vanillaOreFeatures),
        Codec.BOOL.optionalFieldOf("generate_redstone", true).forGetter(generator -> generator.generateRedstone),
        Codec.BOOL.optionalFieldOf("generate_uranium", true).forGetter(generator -> generator.generateUranium)
    ).apply(instance, GeologyChunkGenerator::new));

    private final Holder<NoiseGeneratorSettings> settings;
    private final int geologyVersion;
    private final boolean vanillaCarvers;
    private final boolean vanillaOreFeatures;
    private final boolean generateRedstone;
    private final boolean generateUranium;
    private final LinkedHashMap<CaveCell, FutureTask<GeologyCaves.Network>> caveCache = new LinkedHashMap<>(32, .75f, true);
    private final LinkedHashMap<HydroCell, FutureTask<GeologyHydrocarbons.Cell>> hydroCache = new LinkedHashMap<>(32, .75f, true);

    private record CaveCell(RandomState random, int bottom, int height, GeologyCaves.Type type, int x, int z) {}
    private record HydroCell(RandomState random, int bottom, int height, int x, int z) {}

    private GeologyChunkGenerator(BiomeSource biomeSource, Holder<NoiseGeneratorSettings> settings,
                                  int geologyVersion, boolean vanillaCarvers, boolean vanillaOreFeatures,
                                  boolean generateRedstone, boolean generateUranium) {
        super(biomeSource, settings);
        this.settings = settings;
        this.geologyVersion = geologyVersion;
        this.vanillaCarvers = vanillaCarvers;
        this.vanillaOreFeatures = vanillaOreFeatures;
        this.generateRedstone = generateRedstone;
        this.generateUranium = generateUranium;
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    public boolean keepsVanillaOreFeatures() {
        return vanillaOreFeatures;
    }

    public int geologyVersion() {
        return geologyVersion;
    }

    public GeologyField field(RandomState random) {
        long seed = random.getOrCreateRandomFactory(ResourceLocation.fromNamespaceAndPath("tech_geology", "strata"))
            .at(0, 0, 0).nextLong();
        return new GeologyField(seed, geologyVersion);
    }

    public GeologyDeposits deposits(RandomState random) {
        long seed = random.getOrCreateRandomFactory(ResourceLocation.fromNamespaceAndPath("tech_geology", "deposits"))
            .at(0, 0, 0).nextLong();
        return new GeologyDeposits(seed, geologyVersion >= 7);
    }

    public GeologyDeposits.Placement depositAt(GeologyDeposits deposits, List<GeologyDeposits.Target> targets,
                                                GeologyField.Column column, int y, GeologyField.Sample host) {
        return geologyVersion < 6 ? null : deposits.at(targets, column, y, host, generateRedstone, generateUranium);
    }

    public GeologyField.Column predict(int x, int z, LevelHeightAccessor level, RandomState random, GeologyField field) {
        int top = getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, random) - 1;
        int bottom = level.getMinBuildHeight();
        return column(x, z, top, bottom, random, field, field.candidates(x, bottom, z, x, top, z));
    }

    public GeologyCaves.Network caveAt(int x, int z, LevelHeightAccessor level, RandomState random, GeologyField field) {
        GeologyCaves.Type type = GeologyCaves.typeAt(z);
        return type == null ? null : caveCell(type, Math.floorDiv(x, GeologyCaves.CELL_SIZE),
            Math.floorDiv(z, GeologyCaves.CELL_SIZE), level, random, field);
    }

    public int caveCellSize() {
        return geologyVersion >= 5 ? GeologyCaveNetworks.CELL_SIZE : GeologyCaves.CELL_SIZE;
    }

    public GeologyCaves.Sample caveSample(int x, int y, int z, LevelHeightAccessor level, RandomState random,
                                          GeologyField field) {
        if (geologyVersion < 5) {
            var cave = caveAt(x, z, level, random, field);
            return cave == null ? null : cave.sample(x, y, z);
        }
        int cellX = Math.floorDiv(x, caveCellSize());
        int cellZ = Math.floorDiv(z, caveCellSize());
        var karst = caveCell(GeologyCaves.Type.KARST, cellX, cellZ, level, random, field);
        var sample = karst == null ? null : karst.sample(x, y, z);
        if (sample != null) return sample;
        var deep = caveCell(GeologyCaves.Type.FISSURE, cellX, cellZ, level, random, field);
        return deep == null ? null : deep.sample(x, y, z);
    }

    public GeologyCaves.Network caveCell(GeologyCaves.Type type, int x, int z, LevelHeightAccessor level,
                                        RandomState random, GeologyField field) {
        if (geologyVersion < 4 || vanillaCarvers) return null;
        CaveCell key = new CaveCell(random, level.getMinBuildHeight(), level.getHeight(), type, x, z);
        return planned(caveCache, key, () -> planCave(key, field));
    }

    public GeologyHydrocarbons.Cell hydrocarbonCell(int x, int z, LevelHeightAccessor level, RandomState random,
                                                    GeologyField field) {
        if (geologyVersion < 8) return GeologyHydrocarbons.Cell.EMPTY;
        int size = GeologyHydrocarbons.CELL_SIZE;
        HydroCell key = new HydroCell(random, level.getMinBuildHeight(), level.getHeight(),
            Math.floorDiv(x, size), Math.floorDiv(z, size));
        return planned(hydroCache, key, () -> planHydrocarbons(key, field));
    }

    private static <K, V> V planned(LinkedHashMap<K, FutureTask<V>> cache, K key, Supplier<V> plan) {
        FutureTask<V> task;
        synchronized (cache) {
            task = cache.computeIfAbsent(key, unused -> new FutureTask<>(plan::get));
            if (cache.size() > 128) cache.pollFirstEntry();
        }
        task.run();
        try {
            return task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted planning geology", e);
        } catch (ExecutionException e) {
            synchronized (cache) { cache.remove(key, task); }
            throw new IllegalStateException("Could not plan geology", e.getCause());
        }
    }

    private GeologyHydrocarbons.Cell planHydrocarbons(HydroCell cell, GeologyField field) {
        LevelHeightAccessor height = LevelHeightAccessor.create(cell.bottom, cell.height);
        RandomState random = cell.random;
        int size = GeologyHydrocarbons.CELL_SIZE;
        int minX = cell.x * size;
        int minZ = cell.z * size;
        List<GeologyField.Body> structures = field.candidates(minX, cell.bottom, minZ, minX + size - 1,
            height.getMaxBuildHeight() - 1, minZ + size - 1);
        long seed = random.getOrCreateRandomFactory(ResourceLocation.fromNamespaceAndPath("tech_geology", "hydrocarbons"))
            .at(0, 0, 0).nextLong();
        GeologyDeposits deposits = deposits(random);
        List<GeologyDeposits.Target> targets = deposits.candidates(field, minX, minZ, minX + size - 1, minZ + size - 1);
        var terrain = new GeologyHydrocarbons.Terrain() {
            private final Map<Long, GeologyField.Column> columns = new HashMap<>();

            @Override
            public GeologyField.Column column(int x, int z) {
                long key = ((long) x << 32) ^ (z & 0xffffffffL);
                return columns.computeIfAbsent(key, unused -> {
                    int top = getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, height, random) - 1;
                    return GeologyChunkGenerator.this.column(x, z, top, cell.bottom, random, field, structures);
                });
            }

            @Override
            public boolean cave(int x, int y, int z) {
                return caveSample(x, y, z, height, random, field) != null;
            }

            @Override
            public GeologyDeposits.Placement deposit(int x, int y, int z) {
                var column = column(x, z);
                return deposits.at(targets, column, y, column.sample(y), true, true);
            }
        };
        return GeologyHydrocarbons.plan(seed, cell.x, cell.z, getSeaLevel(), terrain);
    }

    private GeologyCaves.Network planCave(CaveCell cell, GeologyField field) {
        LevelHeightAccessor height = LevelHeightAccessor.create(cell.bottom, cell.height);
        RandomState random = cell.random;
        long seed = random.getOrCreateRandomFactory(ResourceLocation.fromNamespaceAndPath("tech_geology", "caves"))
            .at(0, 0, 0).nextLong();
        int x = cell.x * caveCellSize();
        int z = cell.z * caveCellSize();
        int end = caveCellSize() - 1;
        List<GeologyField.Body> bodies = field.candidates(x, cell.bottom, z,
            x + end, height.getMaxBuildHeight() - 1, z + end);
        var cheese = geologyVersion >= 5 ? random.getOrCreateNoise(Noises.CAVE_CHEESE) : null;
        var rough = geologyVersion >= 5 ? random.getOrCreateNoise(Noises.SPAGHETTI_ROUGHNESS) : null;
        var spaghetti = geologyVersion >= 5 ? random.getOrCreateNoise(Noises.SPAGHETTI_3D_1) : null;
        var terrain = new GeologyCaves.Terrain() {
            private final Map<Long, GeologyField.Column> columns = new HashMap<>();

            @Override
            public List<GeologyField.Body> nearbyIntrusions() {
                return bodies.stream().filter(body -> body.kind() == GeologyField.Kind.INTRUSION).toList();
            }

            @Override
            public double caveNoise(int x, int y, int z) {
                if (cheese == null) return 0;
                return Math.clamp(.46 * cheese.getValue(x * 5.5, y * 8, z * 5.5)
                    + .30 * rough.getValue(x * 1.6, y * 2, z * 1.6)
                    + .21 * spaghetti.getValue(x * 2, y * 3, z * 2), -.24, .24);
            }

            @Override
            public GeologyField.Column column(int x, int z) {
                long key = ((long) x << 32) ^ (z & 0xffffffffL);
                return columns.computeIfAbsent(key, unused -> {
                    int top = getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, height, random) - 1;
                    return GeologyChunkGenerator.this.column(x, z, top, cell.bottom, random, field, bodies);
                });
            }

            @Override
            public GeologyCaves.Mouth mouth(int x, int z, int surface) {
                if (surface >= getSeaLevel() - 1) return GeologyCaves.Mouth.DRY;
                var column = getBaseColumn(x, z, height, random);
                if (!column.getBlock(surface + 1).is(Blocks.WATER)) return GeologyCaves.Mouth.DRY;
                for (int y = surface + 2; y < getSeaLevel(); y++) {
                    if (!column.getBlock(y).is(Blocks.WATER)) return GeologyCaves.Mouth.INLAND_WATER;
                }
                Holder<Biome> biome = getBiomeSource().getNoiseBiome(QuartPos.fromBlock(x),
                    QuartPos.fromBlock(getSeaLevel()), QuartPos.fromBlock(z), random.sampler());
                return biome.is(BiomeTags.IS_OCEAN) || cover(biome) == GeologyField.Cover.MARINE
                    ? GeologyCaves.Mouth.OCEAN : GeologyCaves.Mouth.INLAND_WATER;
            }

            @Override
            public double faultSlope(int x, int z) {
                GeologyField.Body nearest = null;
                double distance = Double.POSITIVE_INFINITY;
                for (GeologyField.Body body : bodies) {
                    if (body.kind() != GeologyField.Kind.FAULT) continue;
                    double next = Math.hypot(body.along(x, z), body.across(x, z));
                    if (next < distance) {
                        distance = next;
                        nearest = body;
                    }
                }
                return nearest == null ? 0 : nearest.slope();
            }
        };
        return geologyVersion >= 5 ? GeologyCaveNetworks.plan(seed, cell.type, cell.x, cell.z, getSeaLevel(), terrain, geologyVersion)
            : GeologyCaves.plan(seed, cell.type, cell.x, cell.z, getSeaLevel(), terrain);
    }

    private GeologyField.Column column(int x, int z, int top, int bottom, RandomState random,
                                      GeologyField field, List<GeologyField.Body> candidates) {
        int qx = QuartPos.fromBlock(x);
        int qz = QuartPos.fromBlock(z);
        Climate.Sampler sampler = random.sampler();
        double continentalness = geologyVersion >= 3
            ? sampler.continentalness().compute(new DensityFunction.SinglePointContext(x, 0, z))
            : Climate.unquantizeCoord(sampler.sample(qx, 0, qz).continentalness());
        Holder<Biome> biome = getBiomeSource().getNoiseBiome(qx, QuartPos.fromBlock(top), qz, sampler);
        return field.column(x, z, top, bottom, getSeaLevel(), continentalness, cover(biome), candidates);
    }

    private static GeologyField.Cover cover(Holder<Biome> biome) {
        return biome.unwrapKey().filter(key -> key.location().getNamespace().equals("minecraft")).map(key ->
            switch (key.location().getPath()) {
                case "swamp", "mangrove_swamp" -> GeologyField.Cover.WETLAND;
                case "jungle", "sparse_jungle", "bamboo_jungle" -> GeologyField.Cover.WARM_WET;
                case "desert", "badlands", "eroded_badlands", "wooded_badlands" -> GeologyField.Cover.ARID;
                case "jagged_peaks", "frozen_peaks", "stony_peaks", "windswept_hills", "windswept_gravelly_hills",
                     "stony_shore", "snowy_slopes" -> GeologyField.Cover.MOUNTAIN;
                case "ocean", "deep_ocean", "cold_ocean", "deep_cold_ocean", "lukewarm_ocean",
                     "deep_lukewarm_ocean", "warm_ocean", "frozen_ocean", "deep_frozen_ocean" -> GeologyField.Cover.MARINE;
                default -> GeologyField.Cover.DEFAULT;
            }).orElse(GeologyField.Cover.DEFAULT);
    }

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structures, RandomState random, ChunkAccess chunk) {
        super.buildSurface(region, structures, random, chunk);
        if (geologyVersion < 2 || SharedConstants.debugVoidTerrain(chunk.getPos())) return;
        GeologyField field = field(random);
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        int minY = chunk.getMinBuildHeight();
        List<GeologyField.Body> bodies = field.candidates(minX, minY, minZ,
            minX + 15, chunk.getMaxBuildHeight() - 1, minZ + 15);
        Block limestone = BuiltInRegistries.BLOCK
            .getOptional(ResourceLocation.fromNamespaceAndPath("create", "limestone")).orElse(Blocks.CALCITE);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = minZ; z < minZ + 16; z++) {
            for (int x = minX; x < minX + 16; x++) {
                int top = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15);
                GeologyField.Column column = column(x, z, top, minY, random, field, bodies);
                for (int y = Math.max(top, column.bedrockTopY()); y >= minY; y--) {
                    pos.set(x, y, z);
                    BlockState current = chunk.getBlockState(pos);
                    if (y <= column.bedrockTopY()) {
                        if (!current.is(Blocks.BEDROCK)) chunk.setBlockState(pos, Blocks.BEDROCK.defaultBlockState(), false);
                    } else if (current.is(Blocks.BEDROCK) && y < minY + 5) {
                        BlockState state = hostBlock(column.sample(y).rock(), limestone).defaultBlockState();
                        chunk.setBlockState(pos, state, false);
                    } else if (current.is(Blocks.STONE) || current.is(Blocks.DEEPSLATE)
                            || (column.peat() > 0 && y < top && y >= top - 1 - column.peat()
                                && (current.is(Blocks.DIRT) || current.is(Blocks.MUD) || current.is(Blocks.CLAY)))) {
                        BlockState state = hostBlock(column.sample(y).rock(), limestone).defaultBlockState();
                        if (state != current) chunk.setBlockState(pos, state, false);
                    }
                }
            }
        }
    }

    private Block hostBlock(GeologyField.Rock rock, Block limestone) {
        return switch (rock) {
            case AIR -> Blocks.AIR;
            case BEDROCK -> Blocks.BEDROCK;
            case PEAT -> GeologyContent.PEAT.get();
            case SEDIMENT -> geologyVersion >= 7 ? Blocks.MUD : Blocks.CLAY;
            case SANDSTONE -> geologyVersion >= 3 ? GeologyContent.STRATA_SANDSTONE.get() : Blocks.SANDSTONE;
            case SILTSTONE -> GeologyContent.SILTSTONE.get();
            case SHALE -> GeologyContent.SHALE.get();
            case LIMESTONE -> limestone;
            case CONGLOMERATE -> GeologyContent.CONGLOMERATE.get();
            case GRANITE -> Blocks.GRANITE;
            case GNEISS -> GeologyContent.GNEISS.get();
            case GABBRO -> GeologyContent.GABBRO.get();
            case BASALT -> Blocks.BASALT;
            case WEATHERED -> Blocks.TUFF;
        };
    }

    @Override
    public void applyCarvers(WorldGenRegion region, long seed, RandomState randomState, BiomeManager biomeManager,
                             StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step) {
        boolean mineralize = geologyVersion >= 6 && step == GenerationStep.Carving.AIR
            && !SharedConstants.debugVoidTerrain(chunk.getPos());
        int[] originalSurface = mineralize ? surfaceHeights(chunk) : null;
        GeologyField field = mineralize ? field(randomState) : null;
        if (vanillaCarvers) {
            super.applyCarvers(region, seed, randomState, biomeManager, structures, chunk, step);
        } else if (geologyVersion >= 4 && step == GenerationStep.Carving.AIR && !SharedConstants.debugVoidTerrain(chunk.getPos())) {
            carveGeology(chunk, randomState, field != null ? field : field(randomState));
        }
        if (mineralize) {
            placeDeposits(chunk, randomState, field, originalSurface);
            if (geologyVersion >= 8) placeHydrocarbons(chunk, randomState, field);
        }
    }

    private void carveGeology(ChunkAccess chunk, RandomState randomState, GeologyField field) {
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        Block limestone = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("create", "limestone"))
            .orElse(Blocks.CALCITE);
        if (geologyVersion >= 5) {
            int cellX = Math.floorDiv(minX, caveCellSize());
            int cellZ = Math.floorDiv(minZ, caveCellSize());
            for (var type : GeologyCaves.Type.values()) {
                var network = caveCell(type, cellX, cellZ, chunk, randomState, field);
                if (network == null) continue;
                for (int z = minZ; z < minZ + 16; z++) carveRow(chunk, limestone, network, minX, z);
                if (type == GeologyCaves.Type.KARST) decorateKarst(chunk, limestone, network, randomState, minX, minZ);
            }
            return;
        }
        for (int z = minZ; z < minZ + 16; z++) {
            var network = caveAt(minX, z, chunk, randomState, field);
            if (network != null) carveRow(chunk, limestone, network, minX, z);
        }
    }

    private void carveRow(ChunkAccess chunk, Block limestone, GeologyCaves.Network network, int minX, int z) {
        var pos = new BlockPos.MutableBlockPos();
        for (int x = minX; x < minX + 16; x++) {
            var spans = network.spans(x, z);
            if (spans.isEmpty()) continue;
            int surface = geologyVersion >= 6 && network.exposed() && network.type() == GeologyCaves.Type.KARST
                ? chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15) : Integer.MAX_VALUE;
            for (var span : spans) {
                for (int y = Math.max(chunk.getMinBuildHeight(), span.minY());
                     y <= Math.min(chunk.getMaxBuildHeight() - 1, span.maxY()); y++) {
                    pos.set(x, y, z);
                    BlockState current = chunk.getBlockState(pos);
                    if ((span.part() == GeologyCaves.Part.CHAMBER || geologyVersion >= 5 && network.type() == GeologyCaves.Type.KARST)
                            && !karstHost(current, limestone) && !(y >= surface - 1 && naturalCover(current))) continue;
                    if (!canCarve(current, limestone)) continue;
                    boolean water = y <= network.waterTop();
                    chunk.setBlockState(pos, (water ? Blocks.WATER : Blocks.CAVE_AIR).defaultBlockState(), false);
                    if (water && (y == network.waterTop() || (x & 15) == 0 || (x & 15) == 15
                            || (z & 15) == 0 || (z & 15) == 15)) chunk.markPosForPostprocessing(pos);
                }
            }
        }
    }

    private boolean karstHost(BlockState state, Block limestone) {
        if (state.is(limestone)) return true;
        if (geologyVersion < 6 || state.isAir()) return false;
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return state.is(Blocks.SANDSTONE) || SHALE_ID.equals(id) || SANDSTONE_ID.equals(id);
    }

    private static boolean naturalCover(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
            || state.is(Blocks.PODZOL) || state.is(Blocks.MUD) || state.is(Blocks.CLAY)
            || state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.SNOW_BLOCK);
    }

    private void decorateKarst(ChunkAccess chunk, Block limestone, GeologyCaves.Network network,
                                RandomState random, int minX, int minZ) {
        var factory = random.getOrCreateRandomFactory(ResourceLocation.fromNamespaceAndPath("tech_geology", "karst_dripstone"));
        var pos = new BlockPos.MutableBlockPos();
        for (int x = minX; x < minX + 16; x++) {
            for (int z = minZ; z < minZ + 16; z++) {
                if (Math.abs(x - network.target().x()) <= 2 && Math.abs(z - network.target().z()) <= 2) continue;
                if (Math.abs(x - network.mouth().x()) <= 2 && Math.abs(z - network.mouth().z()) <= 2) continue;
                for (var span : network.spans(x, z)) {
                    int clearance = span.maxY() - span.minY() + 1;
                    if (span.part() != GeologyCaves.Part.CHAMBER || clearance < 4 || span.minY() <= network.waterTop()) continue;
                    var rng = factory.at(x, span.minY(), z);
                    if (rng.nextFloat() >= .16f) continue;
                    Direction direction = rng.nextFloat() < .75f ? Direction.DOWN : Direction.UP;
                    int edge = direction == Direction.DOWN ? span.maxY() : span.minY();
                    int dy = direction.getStepY();
                    BlockState base = chunk.getBlockState(pos.set(x, edge - dy, z));
                    if (!base.is(Blocks.DRIPSTONE_BLOCK) && !karstHost(base, limestone)) continue;
                    int length = Math.min(clearance - 3, 1 + rng.nextInt(3));
                    boolean clear = true;
                    for (int i = 0; i < length; i++) {
                        if (!chunk.getBlockState(pos.set(x, edge + dy * i, z)).is(Blocks.CAVE_AIR)) clear = false;
                    }
                    if (!clear) continue;
                    if (geologyVersion >= 6) {
                        chunk.setBlockState(pos.set(x, edge - dy, z), Blocks.DRIPSTONE_BLOCK.defaultBlockState(), false);
                    }
                    for (int i = 0; i < length; i++) {
                        DripstoneThickness shape = i == length - 1 ? DripstoneThickness.TIP
                            : i == length - 2 ? DripstoneThickness.FRUSTUM : DripstoneThickness.BASE;
                        var state = Blocks.POINTED_DRIPSTONE.defaultBlockState()
                            .setValue(PointedDripstoneBlock.TIP_DIRECTION, direction)
                            .setValue(PointedDripstoneBlock.THICKNESS, shape);
                        chunk.setBlockState(pos.set(x, edge + dy * i, z), state, false);
                    }
                }
                if (geologyVersion >= 6) dripstonePatch(chunk, network, limestone, factory, x, z);
            }
        }
    }

    private void dripstonePatch(ChunkAccess chunk, GeologyCaves.Network network, Block limestone,
                                 net.minecraft.world.level.levelgen.PositionalRandomFactory factory, int x, int z) {
        if (factory.at(Math.floorDiv(x, 3), 1, Math.floorDiv(z, 3)).nextFloat() >= .23f) return;
        var pos = new BlockPos.MutableBlockPos();
        for (var span : network.spans(x, z)) {
            if (span.part() != GeologyCaves.Part.CHAMBER || span.maxY() <= network.waterTop()
                    || span.maxY() - span.minY() < 2) continue;
            for (int dy = -1; dy <= 1; dy += 2) {
                int edge = dy < 0 ? span.minY() : span.maxY();
                BlockState inside = chunk.getBlockState(pos.set(x, edge, z));
                if (!inside.isAir() && !inside.is(Blocks.POINTED_DRIPSTONE)) continue;
                if (karstHost(chunk.getBlockState(pos.set(x, edge + dy, z)), limestone)) {
                    chunk.setBlockState(pos, Blocks.DRIPSTONE_BLOCK.defaultBlockState(), false);
                }
            }
        }
    }

    private static int[] surfaceHeights(ChunkAccess chunk) {
        int[] heights = new int[256];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) heights[x * 16 + z] = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
        }
        return heights;
    }

    private void placeDeposits(ChunkAccess chunk, RandomState random, GeologyField field, int[] surfaceHeights) {
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        int bottom = chunk.getMinBuildHeight();
        List<GeologyField.Body> structures = field.candidates(minX, bottom, minZ,
            minX + 15, chunk.getMaxBuildHeight() - 1, minZ + 15);
        GeologyDeposits deposits = deposits(random);
        List<GeologyDeposits.Target> targets = deposits.candidates(field, minX, minZ, minX + 15, minZ + 15);
        if (targets.isEmpty()) return;
        Block limestone = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("create", "limestone"))
            .orElse(Blocks.CALCITE);
        var pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                int x = minX + dx;
                int z = minZ + dz;
                int surface = surfaceHeights[dx * 16 + dz];
                var column = column(x, z, surface, bottom, random, field, structures);
                for (int y = Math.min(75, surface); y > column.bedrockTopY(); y--) {
                    BlockState current = chunk.getBlockState(pos.set(x, y, z));
                    if (current.isAir() || !current.getFluidState().isEmpty() || current.is(Blocks.BEDROCK)
                            || current.is(Blocks.DRIPSTONE_BLOCK) || current.is(Blocks.POINTED_DRIPSTONE)) continue;
                    var host = column.sample(y);
                    var placement = depositAt(deposits, targets, column, y, host);
                    if (placement == null || !current.is(hostBlock(host.rock(), limestone))) continue;
                    Block ore = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(placement.mineral().blockId())).orElseThrow();
                    chunk.setBlockState(pos, ore.defaultBlockState(), false);
                }
            }
        }
    }

    private boolean canCarve(BlockState state, Block limestone) {
        if (state.isAir() || !state.getFluidState().isEmpty() || state.is(Blocks.BEDROCK)) return false;
        Block block = state.getBlock();
        return block == Blocks.STONE || block == Blocks.DEEPSLATE || block == limestone
            || block == Blocks.DIRT || block == Blocks.GRASS_BLOCK || block == Blocks.PODZOL || block == Blocks.COARSE_DIRT
            || block == Blocks.MUD || block == Blocks.SAND || block == Blocks.RED_SAND || block == Blocks.GRAVEL
            || block == Blocks.TERRACOTTA || block == Blocks.SNOW_BLOCK || block == Blocks.PACKED_ICE
            || block == Blocks.SANDSTONE || block == Blocks.RED_SANDSTONE
            || block == Blocks.CLAY || block == Blocks.GRANITE || block == Blocks.TUFF || block == Blocks.BASALT
            || block == GeologyContent.STRATA_SANDSTONE.get() || block == GeologyContent.SILTSTONE.get()
            || block == GeologyContent.SHALE.get() || block == GeologyContent.CONGLOMERATE.get()
            || block == GeologyContent.GNEISS.get() || block == GeologyContent.GABBRO.get()
            || block == GeologyContent.PEAT.get();
    }

    private void placeHydrocarbons(ChunkAccess chunk, RandomState random, GeologyField field) {
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        var cell = hydrocarbonCell(minX, minZ, chunk, random, field);
        if (cell.markers().isEmpty()) return;
        var written = new HashMap<BlockPos, GeologyHydrocarbons.Marker>();
        for (var entry : cell.markers().entrySet()) {
            var pos = entry.getKey();
            if (pos.x() < minX || pos.x() >= minX + 16 || pos.z() < minZ || pos.z() >= minZ + 16) continue;
            var point = new BlockPos(pos.x(), pos.y(), pos.z());
            var marker = entry.getValue();
            var expected = marker.body().startsWith("coal-fracture/")
                ? GeologyContent.BITUMINOUS_COAL.get() : GeologyContent.STRATA_SANDSTONE.get();
            if (!chunk.getBlockState(point).is(expected)) continue;
            written.put(point, marker);
        }
        GeologyReservoirMarkers.record(chunk, written);
        for (var marker : written.entrySet()) {
            chunk.setBlockState(marker.getKey(), GeologyReservoirMarkers.block(marker.getValue().phase()).defaultBlockState(), false);
        }
    }
}

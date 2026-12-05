import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.neoforged.bus.api.BusBuilder;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.neoforge.common.IOUtilities;
import net.neoforged.neoforge.registries.GameData;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.neoforged.neoforge.registries.RegisterEvent;
import tech.geology.content.GeologyContent;
import tech.geology.world.GeologyCaves;
import tech.geology.world.GeologyChunkGenerator;
import tech.geology.world.GeologyDeposits;
import tech.geology.world.GeologyField;
import tech.geology.world.GeologyFeatureFilter;
import tech.geology.world.GeologyHydrocarbons;
import tech.geology.world.GeologyReservoirMarkers;
import tech.geology.world.GeologyReservoirStock;

class GeologyWorldgenProbe {
    private static final long SEED = 4217601204L;
    private static final LevelHeightAccessor HEIGHT = LevelHeightAccessor.create(-64, 384);
    private final GeologyChunkGenerator generator;
    private final GeologyChunkGenerator previous;
    private final RandomState random;
    private final RandomState replay;
    private final Registry<Biome> biomes;
    private final GeologyField field;
    private final GeologyDeposits deposits;
    private final Map<Long, GeologyField.Column> columns = new HashMap<>();
    private final Map<ChunkPos, List<GeologyDeposits.Target>> targetsByChunk = new HashMap<>();

    private record Example(BlockPos pos, GeologyDeposits.Placement ore, GeologyField.Sample host, int offset) {}
    private static final int[][] FACES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    GeologyWorldgenProbe(GeologyChunkGenerator generator, GeologyChunkGenerator previous, RandomState random,
                         RandomState replay, Registry<Biome> biomes) {
        this.generator = generator;
        this.previous = previous;
        this.random = random;
        this.replay = replay;
        this.biomes = biomes;
        this.field = generator.field(random);
        this.deposits = generator.deposits(random);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
        registerGeologyBlocks();
        var lookup = VanillaRegistries.createLookup();
        var ops = RegistryOps.create(JsonOps.INSTANCE, lookup);
        var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        Registry.register(biomes, Biomes.PLAINS, lookup.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value());
        biomes.freeze();
        Path worldgen = Path.of("src/main/resources/data/tech_geology/worldgen");
        var settings = JsonParser.parseString(Files.readString(worldgen.resolve("noise_settings/overworld.json")));
        var preset = JsonParser.parseString(Files.readString(worldgen.resolve("world_preset/geology.json"))).getAsJsonObject()
            .getAsJsonObject("dimensions").getAsJsonObject("minecraft:overworld").getAsJsonObject("generator");
        preset.add("settings", settings);
        List<String> options = List.of(args);
        if (options.contains("legacy6")) preset.addProperty("geology_version", 6);
        else if (!options.contains("hydro")) preset.addProperty("geology_version", 7);
        var generator = GeologyChunkGenerator.CODEC.codec().parse(ops, preset).getOrThrow();
        require(generator.geologyVersion() >= 6 && generator.geologyVersion() <= 8, "Expected a world generation preset");
        var oldPreset = preset.deepCopy();
        oldPreset.addProperty("geology_version", generator.geologyVersion() - 1);
        var old = GeologyChunkGenerator.CODEC.codec().parse(ops, oldPreset).getOrThrow();
        var params = NoiseGeneratorSettings.DIRECT_CODEC.parse(ops, settings).getOrThrow();
        var noise = lookup.lookupOrThrow(Registries.NOISE);
        var probe = new GeologyWorldgenProbe(generator, old, RandomState.create(params, noise, SEED),
            RandomState.create(params, noise, SEED), biomes);
        if (options.contains("hydro")) {
            require(generator.geologyVersion() == 8, "Expected rule 8 for oil and gas");
            probe.verifyHydrocarbons(lookup);
        } else {
            if (!options.contains("ores")) probe.verifyCaves();
            if (!options.contains("caves")) probe.verifyDeposits();
            if (generator.geologyVersion() >= 7) probe.verifyNaturalMaterials();
        }
        System.out.println("PASS rule " + generator.geologyVersion() + " seed=" + SEED);
    }

    private static void registerGeologyBlocks() throws Exception {
        GameData.unfreezeData();
        registerAttachmentRegistry();
        var bus = BusBuilder.builder().build();
        GeologyContent.register(bus);
        GeologyReservoirMarkers.register(bus);
        var event = RegisterEvent.class.getDeclaredConstructor(net.minecraft.resources.ResourceKey.class, Registry.class);
        event.setAccessible(true);
        bus.post(event.newInstance(Registries.BLOCK, BuiltInRegistries.BLOCK));
        bus.post(event.newInstance(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, NeoForgeRegistries.ATTACHMENT_TYPES));
        BuiltInRegistries.BLOCK.freeze();
        for (var entry : BuiltInRegistries.BLOCK.entrySet()) {
            if (!entry.getKey().location().getNamespace().equals("tech_geology")) continue;
            for (var state : entry.getValue().getStateDefinition().getPossibleStates()) state.initCache();
        }
        require(BuiltInRegistries.BLOCK.containsKey(ResourceLocation.parse("tech_geology:hematite")), "No mod block registration");
    }

    @SuppressWarnings("unchecked")
    private static void registerAttachmentRegistry() {
        var root = (MappedRegistry<Registry<?>>) (MappedRegistry<?>) BuiltInRegistries.REGISTRY;
        var key = NeoForgeRegistries.Keys.ATTACHMENT_TYPES.location();
        if (root.containsKey(key)) return;
        root.unfreeze();
        Registry.register(root, key, NeoForgeRegistries.ATTACHMENT_TYPES);
        root.freeze();
    }

    private void verifyHydrocarbons(HolderLookup.Provider registries) throws Exception {
        var mixed = prospect(-3, 3, "shelf-trap/-3/3");
        var coal = prospect(-2, -2, "coal-fracture/-2/-2");
        var dry = prospect(1, -1, "shelf-trap/1/-1");
        require(mixed.status() == GeologyHydrocarbons.Status.CHARGED
            && mixed.count(GeologyHydrocarbons.Phase.OIL) > 0 && mixed.count(GeologyHydrocarbons.Phase.GAS) > 0,
            "Missing a charged shelf trap with both phases");
        require(coal.status() == GeologyHydrocarbons.Status.CHARGED
            && coal.count(GeologyHydrocarbons.Phase.OIL) == 0 && coal.count(GeologyHydrocarbons.Phase.GAS) > 0,
            "Missing gas in a coal fracture");
        require((dry.status() == GeologyHydrocarbons.Status.IMMATURE_SOURCE || dry.status() == GeologyHydrocarbons.Status.NO_MIGRATION)
            && dry.markers().isEmpty() && dry.oilCapacity() == 0 && dry.gasCapacity() == 0,
            "A dry shelf prospect received a marker or stock");
        verifyProspect(mixed, registries);
        verifyProspect(coal, registries);
        verifyReservoirStock(mixed, registries);
        System.out.printf("DRY %s %s crest=%s source=%s%n", dry.id(), dry.status(), dry.crest(), dry.source());
        verifySealBreak(mixed);
    }

    private void verifyReservoirStock(GeologyHydrocarbons.Prospect prospect, HolderLookup.Provider registries) throws Exception {
        BlockPos first = new BlockPos(-336, 39, 430);
        BlockPos other = prospect.markers().entrySet().stream()
            .filter(entry -> entry.getValue().phase() == GeologyHydrocarbons.Phase.OIL)
            .map(entry -> new BlockPos(entry.getKey().x(), entry.getKey().y(), entry.getKey().z()))
            .filter(pos -> !new ChunkPos(pos).equals(new ChunkPos(first)))
            .min(Comparator.<BlockPos>comparingInt(BlockPos::getX).thenComparingInt(BlockPos::getY).thenComparingInt(BlockPos::getZ))
            .orElseThrow();
        var oil = GeologyReservoirMarkers.actual(generate(new ChunkPos(first)), first);
        var across = GeologyReservoirMarkers.actual(generate(new ChunkPos(other)), other);
        require(oil != null && oil.equals(across) && oil.phase() == GeologyHydrocarbons.Phase.OIL,
            "Natural oil access points did not share identity across chunks");
        var gas = new GeologyHydrocarbons.Marker(prospect.id(), GeologyHydrocarbons.Phase.GAS);
        long initial = prospect.oilCapacity();
        var caller = new UUID(1, 2);
        var secondCaller = new UUID(1, 3);
        String name = GeologyReservoirStock.FILE_ID;
        Path directory = Files.createTempDirectory("geology-stock-");
        try {
            var storage = new DimensionDataStorage(directory.toFile(), DataFixers.getDataFixer(), registries);
            var stock = storage.computeIfAbsent(GeologyReservoirStock.FACTORY, name);
            require(initial > 1000 && stock.stock(oil, initial, 8).remaining() == initial && !stock.isDirty(),
                "Reading planned stock modified the save");
            var result = stock.draw(oil, initial, 8, caller, 1000, 1);
            require(result.result() == GeologyReservoirStock.Result.APPLIED && result.extracted() == 1000
                && stock.stock(across, initial, 8).remaining() == initial - 1000, "Cross-chunk deduction failed");
            require(stock.stock(gas, prospect.gasCapacity(), 8).remaining() == prospect.gasCapacity(),
                "Oil extraction reduced gas");
            storage.save();
            IOUtilities.waitUntilIOWorkerComplete();

            var restarted = new DimensionDataStorage(directory.toFile(), DataFixers.getDataFixer(), registries);
            var loaded = restarted.computeIfAbsent(GeologyReservoirStock.FACTORY, name);
            require(loaded.stock(across, initial + 10, 9).equals(new GeologyReservoirStock.Snapshot(initial, initial - 1000, 8)),
                "Saved stock or source rule changed on reload");
            var repeated = loaded.draw(across, initial, 8, caller, 1000, 1);
            require(repeated.result() == GeologyReservoirStock.Result.REPLAY && repeated.extracted() == 1000
                && repeated.stock().remaining() == initial - 1000 && !loaded.isDirty(), "Reloaded replay deducted twice");
            require(loaded.draw(across, initial, 8, caller, 1, 1).result() == GeologyReservoirStock.Result.CONFLICT,
                "Changed amount with the same sequence was accepted");
            try (var requests = Executors.newFixedThreadPool(2)) {
                var a = requests.submit(() -> loaded.draw(oil, initial, 8, secondCaller, 1, 1));
                var b = requests.submit(() -> loaded.draw(across, initial, 8, secondCaller, 1, 1));
                require(Set.of(a.get().result(), b.get().result()).equals(
                    Set.of(GeologyReservoirStock.Result.APPLIED, GeologyReservoirStock.Result.REPLAY)),
                    "Concurrent repeats did not result in one debit");
            }
            var drained = loaded.draw(across, initial, 8, caller, initial, 2);
            require(drained.extracted() == initial - 1001 && drained.stock().remaining() == 0,
                "Depletion did not limit the received amount");
            require(loaded.draw(oil, initial, 8, caller, 1000, 1).result() == GeologyReservoirStock.Result.STALE,
                "An older request was processed again");
            require(loaded.draw(oil, initial, 8, caller, 1000, 3).extracted() == 0, "Depleted stock kept producing");
        } finally {
            IOUtilities.waitUntilIOWorkerComplete();
            Files.deleteIfExists(directory.resolve(name + ".dat"));
            Files.delete(directory);
        }
        System.out.printf("STOCK initial-oil=%d initial-gas=%d oil-points=%s / %s persisted cross-chunk replay depletion%n",
            initial, prospect.gasCapacity(), first, other);
    }

    private GeologyHydrocarbons.Prospect prospect(int cx, int cz, String id) {
        int size = GeologyHydrocarbons.CELL_SIZE;
        return generator.hydrocarbonCell(cx * size, cz * size, HEIGHT, random, field).prospects().stream()
            .filter(prospect -> prospect.id().equals(id)).findFirst().orElseThrow();
    }

    private void verifyProspect(GeologyHydrocarbons.Prospect prospect, HolderLookup.Provider registries) {
        var crest = prospect.crest();
        var first = generator.hydrocarbonCell(crest.x(), crest.z(), HEIGHT, random, field);
        var repeat = generator.hydrocarbonCell(crest.x(), crest.z(), HEIGHT, replay, generator.field(replay));
        require(first.equals(repeat), "Petroleum replay changed");
        require(previous.hydrocarbonCell(crest.x(), crest.z(), HEIGHT, random, previous.field(random)).markers().isEmpty(),
            "Rule 7 unexpectedly wrote petroleum");
        System.out.printf("PETROLEUM %s source=%s crest=%s spill=%d gas-base=%d oil=%d gas=%d%n", prospect.id(),
            prospect.source(), crest, prospect.spillY(), prospect.gasBaseY(),
            prospect.count(GeologyHydrocarbons.Phase.OIL), prospect.count(GeologyHydrocarbons.Phase.GAS));
        var chunks = new HashMap<ChunkPos, ProtoChunk>();
        var positions = new ArrayList<>(prospect.markers().keySet());
        positions.sort(Comparator.comparingInt(GeologyCaves.Point::x)
            .thenComparingInt(GeologyCaves.Point::z).thenComparingInt(GeologyCaves.Point::y));
        var examples = EnumSet.noneOf(GeologyHydrocarbons.Phase.class);
        for (var point : positions) {
            var marker = prospect.markers().get(point);
            if (!prospect.id().startsWith("coal-fracture/")) {
                require(point.y() > prospect.spillY(), "Marker below spill plane");
                require((point.y() >= prospect.gasBaseY()) == (marker.phase() == GeologyHydrocarbons.Phase.GAS), "Oil and gas stratification differed");
            }
            var pos = new BlockPos(point.x(), point.y(), point.z());
            var chunk = chunks.computeIfAbsent(new ChunkPos(pos), this::generate);
            require(marker.equals(GeologyReservoirMarkers.actual(chunk, pos)), "Natural marker not written at " + point);
            if (!examples.add(marker.phase())) continue;
            var saved = chunk.writeAttachmentsToNBT(registries);
            var loaded = new ProtoChunk(chunk.getPos(), UpgradeData.EMPTY, HEIGHT, biomes, null);
            loaded.setBlockState(pos, GeologyReservoirMarkers.block(marker.phase()).defaultBlockState(), false);
            require(GeologyReservoirMarkers.actual(loaded, pos) == null, "Player marker has petroleum identity");
            loaded.readAttachmentsFromNBT(registries, saved);
            require(marker.equals(GeologyReservoirMarkers.actual(loaded, pos)), "Petroleum identity lost after reloading");
            GeologyReservoirMarkers.remove(loaded, pos);
            loaded.setBlockState(pos, Blocks.AIR.defaultBlockState(), false);
            loaded.setBlockState(pos, GeologyReservoirMarkers.block(marker.phase()).defaultBlockState(), false);
            require(GeologyReservoirMarkers.actual(loaded, pos) == null, "Replacing a natural mark recreated its identity");
            System.out.printf("MARKER %s phase=%s pos=%s persisted-and-fake-checked%n", marker.body(), marker.phase(), point);
        }
        require(chunks.size() > 1, "Reservoir did not cross a chunk boundary");
        System.out.println("MARKER verified writes=" + positions.size() + " chunks=" + chunks.size());
    }

    private void verifySealBreak(GeologyHydrocarbons.Prospect mixed) {
        long seed = random.getOrCreateRandomFactory(ResourceLocation.parse("tech_geology:hydrocarbons")).at(0, 0, 0).nextLong();
        int cx = Math.floorDiv(mixed.crest().x(), GeologyHydrocarbons.CELL_SIZE);
        int cz = Math.floorDiv(mixed.crest().z(), GeologyHydrocarbons.CELL_SIZE);
        var terrain = new GeologyHydrocarbons.Terrain() {
            @Override public GeologyField.Column column(int x, int z) { return GeologyWorldgenProbe.this.column(x, z); }
            @Override public boolean cave(int x, int y, int z) {
                var column = column(x, z);
                return column.sample(y - 1).layer().equals("lower-sandstone") && !column.sample(y).layer().equals("lower-sandstone");
            }
            @Override public GeologyDeposits.Placement deposit(int x, int y, int z) {
                var c = column(x, z);
                return deposits.at(candidates(x, z), c, y, c.sample(y), true, true);
            }
        };
        var broken = GeologyHydrocarbons.plan(seed, cx, cz, generator.getSeaLevel(), terrain);
        var prospect = broken.prospects().stream().filter(p -> p.id().equals(mixed.id())).findFirst().orElseThrow();
        require(prospect.status() == GeologyHydrocarbons.Status.CAVE_BREACH && prospect.markers().isEmpty(),
            "Breaking a cap did not drain the prospect: " + prospect);
        System.out.println("SEAL generated markers discarded after simulated cap cut for " + prospect.id());
    }

    private GeologyField.Column column(int x, int z) {
        long key = ((long) x << 32) ^ (z & 0xffffffffL);
        return columns.computeIfAbsent(key, unused -> generator.predict(x, z, HEIGHT, random, field));
    }

    private List<GeologyDeposits.Target> candidates(int x, int z) {
        var chunk = new ChunkPos(x >> 4, z >> 4);
        return targetsByChunk.computeIfAbsent(chunk, p -> deposits.candidates(field, p.getMinBlockX(), p.getMinBlockZ(),
            p.getMaxBlockX(), p.getMaxBlockZ()));
    }

    private void verifyCaves() {
        compareCaves(GeologyCaves.Type.KARST, -2, -2);
        compareCaves(GeologyCaves.Type.FISSURE, -3, -3);
        compareCaves(GeologyCaves.Type.FISSURE, 2, 0);
        compareCaves(GeologyCaves.Type.FISSURE, 5, -1);
    }

    private void compareCaves(GeologyCaves.Type type, int cellX, int cellZ) {
        var old = previous.caveCell(type, cellX, cellZ, HEIGHT, random, previous.field(random));
        var cave = generator.caveCell(type, cellX, cellZ, HEIGHT, random, field);
        require(old != null && cave != null, "Missing matched cave " + type + " " + cellX + " " + cellZ);
        int before = volume(old);
        int after = volume(cave);
        int limestone = 0;
        int adjoining = 0;
        int maxClearance = 0;
        int maxLocalWidth = 0;
        Set<ChunkPos> chunks = new HashSet<>();
        for (var entry : cave.columns().entrySet()) {
            int x = (int) (entry.getKey() >> 32);
            int z = entry.getKey().intValue();
            chunks.add(new ChunkPos(x >> 4, z >> 4));
            for (var span : entry.getValue()) {
                maxClearance = Math.max(maxClearance, span.maxY() - span.minY() + 1);
                for (int y = span.minY(); y <= span.maxY(); y++) {
                    maxLocalWidth = Math.max(maxLocalWidth, Math.min(width(cave, x, y, z, 1, 0), width(cave, x, y, z, 0, 1)));
                    if (type != GeologyCaves.Type.KARST) continue;
                    var rock = column(x, z).sample(y).rock();
                    if (rock == GeologyField.Rock.LIMESTONE) limestone++;
                    else if (rock == GeologyField.Rock.SHALE || rock == GeologyField.Rock.SANDSTONE) adjoining++;
                    else throw new AssertionError("Unsupported karst host " + rock);
                }
            }
        }
        System.out.printf("CAVE %s before=%d after=%d start=%s focus=%s farSide=%s exposed=%s water=%d clearance=%d local-width=%d limestone=%d spill=%d%n",
            cave.id(), before, after, cave.mouth(), cave.target(), cave.returnPoint(), cave.exposed(), cave.waterTop(),
            maxClearance, maxLocalWidth, limestone, adjoining);
        if (type == GeologyCaves.Type.KARST && generator.geologyVersion() >= 7) {
            require(after >= before * 1.55 && maxClearance >= 17 && maxLocalWidth >= 37, "Karst chamber did not expand substantially");
            require(generator.caveCellSize() == previous.caveCellSize(), "Karst candidate spacing changed");
        } else if (generator.geologyVersion() == 6) {
            require(after >= before * 1.12, "Cave volume did not increase substantially");
        }
        require(type == GeologyCaves.Type.KARST ? limestone > adjoining && adjoining > 0 : maxLocalWidth <= 14,
            "Cave crossed the regional width or host threshold");
        require(cave.equals(generator.caveCell(type, cellX, cellZ, HEIGHT, replay, generator.field(replay))), "Cave replay changed");
        if (type == GeologyCaves.Type.KARST) {
            int blocks = 0;
            int points = 0;
            for (ChunkPos pos : chunks) {
                ProtoChunk chunk = generate(pos);
                for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
                    for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                        for (int y = 0; y <= 75; y++) {
                            var state = chunk.getBlockState(new BlockPos(x, y, z));
                            if (state.is(Blocks.DRIPSTONE_BLOCK)) blocks++;
                            if (state.is(Blocks.POINTED_DRIPSTONE)) points++;
                        }
                    }
                }
            }
            System.out.printf("CARVED KARST dripstone-blocks=%d pointed-dripstone=%d%n", blocks, points);
            require(blocks > 20 && points > 10, "Dripstone absent in real chunk writes");
        }
    }

    private static int width(GeologyCaves.Network cave, int x, int y, int z, int dx, int dz) {
        int result = 1;
        for (int dir = -1; dir <= 1; dir += 2) {
            for (int n = dir; cave.sample(x + n * dx, y, z + n * dz) != null; n += dir) result++;
        }
        return result;
    }

    private static int volume(GeologyCaves.Network cave) {
        int result = 0;
        for (var spans : cave.columns().values()) for (var span : spans) result += span.maxY() - span.minY() + 1;
        return result;
    }

    private void verifyDeposits() {
        var examples = new EnumMap<GeologyDeposits.Mineral, Example>(GeologyDeposits.Mineral.class);
        var area = new ArrayList<>(deposits.candidates(field, -700, -700, 700, 700));
        area.sort(Comparator.comparingInt(t -> t.x() * t.x() + t.z() * t.z()));
        Set<GeologyDeposits.Mineral> expected = EnumSet.allOf(GeologyDeposits.Mineral.class);
        expected.remove(generator.geologyVersion() >= 7 ? GeologyDeposits.Mineral.QUARTZ_BLOCK : GeologyDeposits.Mineral.VEIN_QUARTZ);
        for (var t : area) {
            if (examples.keySet().containsAll(expected)) break;
            for (int dx = -30; dx <= 30; dx += 6) {
                for (int dz = -30; dz <= 30; dz += 6) {
                    int x = t.x() + dx;
                    int z = t.z() + dz;
                    var column = column(x, z);
                    var targets = candidates(x, z);
                    for (int y = Math.min(72, column.surfaceY()); y > column.bedrockTopY(); y--) {
                        var host = column.sample(y);
                        var all = generator.depositAt(deposits, targets, column, y, host);
                        if (all == null || examples.containsKey(all.mineral())) continue;
                        require(expected.contains(all.mineral()), "Unexpected natural mineral " + all.mineral());
                        if (generator.caveSample(x, y, z, HEIGHT, random, field) != null) continue;
                        var example = new Example(new BlockPos(x, y, z), all, host, column.offset());
                        examples.put(all.mineral(), example);
                        System.out.printf("DEPOSIT %s pos=%d %d %d host=%s layer=%s body=%s fault=%d%n",
                            all.mineral(), x, y, z, host.rock(), host.layer(), all.bodyId(), column.offset());
                    }
                }
            }
        }
        require(examples.keySet().containsAll(expected), "Missing ore minerals " + examples.keySet());
        var chunks = new HashMap<ChunkPos, ProtoChunk>();
        for (Example sample : examples.values()) {
            var pos = sample.pos;
            var actual = chunks.computeIfAbsent(new ChunkPos(pos), this::generate).getBlockState(pos);
            require(actual.is(block(sample.ore.mineral().blockId())), "Ore not written to real chunk " + sample + " actual=" + actual);
            var host = column(pos.getX(), pos.getZ());
            if (generator.geologyVersion() == 6) {
                require(previous.depositAt(deposits, candidates(pos.getX(), pos.getZ()), host, pos.getY(), sample.host) == null,
                    "Rule 5 unexpectedly enabled deposits");
            }
        }
        verifySnapshots(examples.get(GeologyDeposits.Mineral.REDSTONE_SANDSTONE), examples.get(GeologyDeposits.Mineral.URANINITE));
        verifyCoalBed(examples.get(GeologyDeposits.Mineral.BITUMINOUS_COAL));
        verifyBasalExposure(examples.get(GeologyDeposits.Mineral.PENTLANDITE));
        System.out.println("WRITES checked all " + examples.size() + " selected minerals and protected voids and bedrock in " + chunks.size() + " chunks");
    }

    private void verifyCoalBed(Example coal) {
        for (int x = coal.pos.getX() - 16; x <= coal.pos.getX() + 16; x += 2) {
            for (int z = coal.pos.getZ() - 16; z <= coal.pos.getZ() + 16; z += 2) {
                var c = column(x, z);
                var targets = candidates(x, z);
                for (int y = 4; y < 55; y++) {
                    var lower = generator.depositAt(deposits, targets, c, y, c.sample(y));
                    if (lower == null || !lower.bodyId().equals(coal.ore.bodyId())) continue;
                    if (c.sample(y + 1).rock() != GeologyField.Rock.SHALE
                            || generator.depositAt(deposits, targets, c, y + 1, c.sample(y + 1)) != null) continue;
                    var upper = generator.depositAt(deposits, targets, c, y + 2, c.sample(y + 2));
                    if (upper == null || !upper.bodyId().equals(lower.bodyId())) continue;
                    var displaced = new GeologyField.Column(c.x(), c.z(), c.surfaceY(), c.bottomY(), c.bedrockTopY(),
                        c.province(), c.oceanWeight(), c.weathering(), c.peat(), c.basementY() + 8, c.offset() + 8,
                        c.basaltBaseY(), c.basaltTopY(), c.basaltic(), c.basement(), c.beds(), c.intrusions(), c.contacts(),
                        c.consolidatedMarine());
                    var moved = generator.depositAt(deposits, targets, displaced, y + 8, displaced.sample(y + 8));
                    if (moved == null || !moved.bodyId().equals(lower.bodyId())) continue;
                    System.out.printf("COAL parting=%d %d %d body=%s paired-shift=8 preserved%n", x, y + 1, z, lower.bodyId());
                    return;
                }
            }
        }
        throw new AssertionError("Could not find shale parting and matching displaced coal layer");
    }

    private void verifyBasalExposure(Example nickel) {
        int cellSize = generator.caveCellSize();
        int cellX = Math.floorDiv(nickel.pos.getX(), cellSize);
        int cellZ = Math.floorDiv(nickel.pos.getZ(), cellSize);
        for (int cx = cellX - 1; cx <= cellX + 1; cx++) {
            for (int cz = cellZ - 1; cz <= cellZ + 1; cz++) {
                var cave = generator.caveCell(GeologyCaves.Type.FISSURE, cx, cz, HEIGHT, random, field);
                if (cave == null) continue;
                for (var entry : cave.columns().entrySet()) {
                    int x = (int) (entry.getKey() >> 32);
                    int z = entry.getKey().intValue();
                    for (var span : entry.getValue()) {
                        for (int y = span.minY(); y <= Math.min(-29, span.maxY()); y++) {
                            for (int[] face : FACES) {
                                int px = x + face[0], py = y + face[1], pz = z + face[2];
                                if (cave.sample(px, py, pz) != null) continue;
                                var c = column(px, pz);
                                var ore = generator.depositAt(deposits, candidates(px, pz), c, py, c.sample(py));
                                if (ore == null || ore.family() != GeologyDeposits.Family.NICKEL) continue;
                                if (generator.caveSample(px, py, pz, HEIGHT, random, field) != null) continue;
                                var measured = generate(new ChunkPos(px >> 4, pz >> 4)).getBlockState(new BlockPos(px, py, pz));
                                if (!measured.is(block(ore.mineral().blockId()))) continue;
                                System.out.printf("NICKEL exposure=%d %d %d adjacent-cave=%d %d %d body=%s%n",
                                    px, py, pz, x, y, z, ore.bodyId());
                                return;
                            }
                        }
                    }
                }
            }
        }
        throw new AssertionError("No fissure exposed a deep intrusion ore face");
    }

    private void verifySnapshots(Example redstone, Example uranium) {
        int checked = 0;
        for (Example example : List.of(redstone, uranium)) {
            for (int x = example.pos.getX() - 18; x <= example.pos.getX() + 18; x += 2) {
                for (int z = example.pos.getZ() - 18; z <= example.pos.getZ() + 18; z += 2) {
                    var column = column(x, z);
                    var candidates = candidates(x, z);
                    var exact = deposits.candidates(field, x, z, x, z);
                    for (int y = 7; y <= 64; y++) {
                        var host = column.sample(y);
                        var both = deposits.at(candidates, column, y, host, true, true);
                        var withoutRedstone = deposits.at(candidates, column, y, host, false, true);
                        var withoutUranium = deposits.at(candidates, column, y, host, true, false);
                        if (both != null && both.family() == GeologyDeposits.Family.REDSTONE) {
                            require(withoutRedstone == null && both.equals(withoutUranium), "Uranium toggle moved redstone");
                        } else if (both != null && both.family() == GeologyDeposits.Family.URANIUM) {
                            require(withoutUranium == null && both.equals(withoutRedstone), "Redstone toggle moved uranium");
                        } else {
                            require(java.util.Objects.equals(both, withoutUranium) && java.util.Objects.equals(both, withoutRedstone),
                                "A toggle altered another deposit");
                        }
                        require(java.util.Objects.equals(both, deposits.at(exact, column, y, host, true, true)),
                            "Chunk border changed candidate ownership");
                        checked++;
                    }
                }
            }
        }
        System.out.println("TOGGLES and chunk ownership checked points=" + checked);
    }

    private void verifyNaturalMaterials() {
        for (String path : List.of("ore_diamond", "ore_diamond_buried", "ore_diamond_large", "ore_diamond_medium",
                "ore_lapis", "ore_lapis_buried", "ore_emerald", "ore_clay", "lush_caves_clay", "fossil_lower", "fossil_upper")) {
            require(GeologyFeatureFilter.suppresses(ResourceLocation.withDefaultNamespace(path), 7), "Native feature still allowed " + path);
        }
        require(!GeologyFeatureFilter.suppresses(ResourceLocation.withDefaultNamespace("disk_clay"), 7), "Shallow clay disk removed");
        require(!GeologyFeatureFilter.suppresses(ResourceLocation.withDefaultNamespace("ore_gravel"), 7), "Gravel feature removed");
        int consolidated = 0;
        int marine = 0;
        for (int x = 480; x < 760; x += 12) {
            for (int z = 18; z < 115; z += 12) {
                var c = column(x, z);
                for (int y = -63; y <= c.surfaceY(); y++) {
                    var host = c.sample(y);
                    if (host.rock() == GeologyField.Rock.SEDIMENT) {
                        require(y >= c.surfaceY() - 2, "Buried loose marine sediment");
                        marine++;
                    }
                    if (host.layer().equals("marine-siltstone")) consolidated++;
                }
            }
        }
        require(consolidated > 0 && marine > 0, "No marine mud and consolidated sediment examples");
        System.out.printf("MATERIAL shallow-mud=%d consolidated-marine=%d vanilla-mineral-and-deep-clay-features=blocked%n", marine, consolidated);
        verifyRicherDeposits();
    }

    private void verifyRicherDeposits() {
        var oldField = previous.field(random);
        var oldDeposits = previous.deposits(random);
        var oldByChunk = new HashMap<ChunkPos, List<GeologyDeposits.Target>>();
        var before = new EnumMap<GeologyDeposits.Family, Integer>(GeologyDeposits.Family.class);
        var after = new EnumMap<GeologyDeposits.Family, Integer>(GeologyDeposits.Family.class);
        for (var center : List.of(new BlockPos(-10, 0, 42), new BlockPos(35, 0, -35), new BlockPos(0, 0, 94),
                new BlockPos(66, 0, -157), new BlockPos(-149, 0, 11), new BlockPos(30, 0, 341),
                new BlockPos(-47, 0, -48), new BlockPos(-9, 0, 378))) {
            for (int x = center.getX() - 24; x <= center.getX() + 24; x += 4) {
                for (int z = center.getZ() - 24; z <= center.getZ() + 24; z += 4) {
                    var chunk = new ChunkPos(x >> 4, z >> 4);
                    var oldTargets = oldByChunk.computeIfAbsent(chunk, p -> oldDeposits.candidates(oldField,
                        p.getMinBlockX(), p.getMinBlockZ(), p.getMaxBlockX(), p.getMaxBlockZ()));
                    var old = previous.predict(x, z, HEIGHT, random, oldField);
                    var now = column(x, z);
                    var newTargets = candidates(x, z);
                    for (int y = -56; y <= Math.min(75, Math.max(old.surfaceY(), now.surfaceY())); y++) {
                        var earlier = previous.depositAt(oldDeposits, oldTargets, old, y, old.sample(y));
                        var latest = generator.depositAt(deposits, newTargets, now, y, now.sample(y));
                        if (earlier != null) before.merge(earlier.family(), 1, Integer::sum);
                        if (latest != null) after.merge(latest.family(), 1, Integer::sum);
                    }
                }
            }
        }
        for (var family : GeologyDeposits.Family.values()) {
            int oldCount = before.getOrDefault(family, 0);
            int newCount = after.getOrDefault(family, 0);
            System.out.println("ABUNDANCE " + family + " " + oldCount + " -> " + newCount);
            require(oldCount > 0 && newCount > oldCount, "Ore family did not expand in the sample windows: " + family);
        }
    }

    private ProtoChunk generate(ChunkPos coordinates) {
        var chunk = new ProtoChunk(coordinates, UpgradeData.EMPTY, HEIGHT, biomes, null);
        var pos = new BlockPos.MutableBlockPos();
        for (int x = coordinates.getMinBlockX(); x <= coordinates.getMaxBlockX(); x++) {
            for (int z = coordinates.getMinBlockZ(); z <= coordinates.getMaxBlockZ(); z++) {
                var column = column(x, z);
                for (int y = column.bottomY(); y <= column.surfaceY(); y++) {
                    var host = column.sample(y);
                    var block = host.rock() == GeologyField.Rock.SEDIMENT && generator.geologyVersion() >= 7
                        ? Blocks.MUD : rock(host.rock());
                    chunk.setBlockState(pos.set(x, y, z), block.defaultBlockState(), false);
                }
            }
        }
        Heightmap.primeHeightmaps(chunk, Set.of(Heightmap.Types.OCEAN_FLOOR_WG));
        for (int x = coordinates.getMinBlockX(); x <= coordinates.getMaxBlockX(); x++) {
            for (int z = coordinates.getMinBlockZ(); z <= coordinates.getMaxBlockZ(); z++) {
                require(chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15) == column(x, z).surfaceY(),
                    "Incorrect heightmap in test chunk at " + x + "," + z);
            }
        }
        var protectedWater = new BlockPos(coordinates.getMinBlockX(), -49, coordinates.getMinBlockZ());
        chunk.setBlockState(protectedWater, Blocks.WATER.defaultBlockState(), false);
        generator.applyCarvers(null, SEED, random, null, null, chunk, GenerationStep.Carving.AIR);
        require(chunk.getBlockState(protectedWater).is(Blocks.WATER), "Mineral generation removed a water block");
        require(chunk.getBlockState(protectedWater.atY(-64)).is(Blocks.BEDROCK), "Mineral generation removed bedrock");
        return chunk;
    }

    private static Block rock(GeologyField.Rock host) {
        return switch (host) {
            case AIR -> Blocks.AIR;
            case BEDROCK -> Blocks.BEDROCK;
            case PEAT -> GeologyContent.PEAT.get();
            case SEDIMENT -> Blocks.CLAY;
            case SANDSTONE -> GeologyContent.STRATA_SANDSTONE.get();
            case SILTSTONE -> GeologyContent.SILTSTONE.get();
            case SHALE -> GeologyContent.SHALE.get();
            case LIMESTONE -> Blocks.CALCITE;
            case CONGLOMERATE -> GeologyContent.CONGLOMERATE.get();
            case GRANITE -> Blocks.GRANITE;
            case GNEISS -> GeologyContent.GNEISS.get();
            case GABBRO -> GeologyContent.GABBRO.get();
            case BASALT -> Blocks.BASALT;
            case WEATHERED -> Blocks.TUFF;
        };
    }

    private static Block block(String id) {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id)).orElseThrow();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}


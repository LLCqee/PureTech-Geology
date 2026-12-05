import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.neoforged.fml.loading.LoadingModList;
import tech.geology.world.GeologyCaves;
import tech.geology.world.GeologyCaves.Network;
import tech.geology.world.GeologyCaves.Point;
import tech.geology.world.GeologyChunkGenerator;
import tech.geology.world.GeologyField;
import tech.geology.world.GeologyField.Column;
import tech.geology.world.GeologyField.Rock;

/** Runs the real preset and Minecraft noise in-process, without a client or world save. */
class GeologyCaveProbe {
    private static final LevelHeightAccessor HEIGHT = LevelHeightAccessor.create(-64, 384);
    private static final long SEED = 4217601204L;
    private static final int[][] NEIGHBORS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
        var lookup = VanillaRegistries.createLookup();
        var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
        Registry.register(biomes, Biomes.PLAINS, lookup.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value());
        biomes.freeze();
        var ops = RegistryOps.create(JsonOps.INSTANCE, lookup);
        Path worldgen = Path.of("src/main/resources/data/tech_geology/worldgen");
        var settings = read(worldgen.resolve("noise_settings/overworld.json"));
        var preset = read(worldgen.resolve("world_preset/geology.json")).getAsJsonObject()
            .getAsJsonObject("dimensions").getAsJsonObject("minecraft:overworld").getAsJsonObject("generator");
        preset.add("settings", settings);
        boolean legacy = args.length != 0 && args[0].equals("legacy");
        preset.addProperty("geology_version", legacy ? 4 : 5);
        var generator = GeologyChunkGenerator.CODEC.codec().parse(ops, preset).getOrThrow();
        var oldPreset = preset.deepCopy();
        oldPreset.addProperty("geology_version", legacy ? 3 : 4);
        var old = GeologyChunkGenerator.CODEC.codec().parse(ops, oldPreset).getOrThrow();
        var noise = NoiseGeneratorSettings.DIRECT_CODEC.parse(ops, settings).getOrThrow();
        var random = RandomState.create(noise, lookup.lookupOrThrow(Registries.NOISE), SEED);
        GeologyField field = generator.field(random);
        if (!legacy) {
            Path output = args.length == 0 ? null : Path.of(args[0]);
            var replayRandom = RandomState.create(noise, lookup.lookupOrThrow(Registries.NOISE), SEED);
            verifyNatural(generator, old, random, replayRandom, field, biomes, output);
            return;
        }
        List<Network> examples = List.of(
            expected(generator, random, field, GeologyCaves.Type.KARST, -1, -1, false),
            expected(generator, random, field, GeologyCaves.Type.FISSURE, -1, -1, false),
            expected(generator, random, field, GeologyCaves.Type.FISSURE, 0, 0, true));
        for (Network network : examples) {
            verify(network, generator, old, random, field);
            verifyCarving(network, generator, old, random, biomes);
        }

        Point control = new Point(-384, 44, -578);
        Column granite = generator.predict(control.x(), control.z(), HEIGHT, random, field);
        require(granite.sample(control.y()).rock() == Rock.GRANITE, "Granite control changed");
        require(generator.caveAt(control.x(), control.z(), HEIGHT, random, field) == null, "Unexpected carbonate cave");
        System.out.println("granite control=" + control + " province=" + granite.province() + " no-karst-cell=-2,-3");

        var oppositeOrder = RandomState.create(noise, lookup.lookupOrThrow(Registries.NOISE), SEED);
        for (Network sample : examples.reversed()) {
            Network replay = generator.caveAt(sample.target().x(), sample.target().z(), HEIGHT, oppositeOrder,
                generator.field(oppositeOrder));
            require(sample.equals(replay), "Replaying with another query order changed " + sample.id());
        }
        System.out.println("PASS seed=" + SEED + " three networks + granite control + independent random-state replay");
    }

    private record Cell(int x, int z) {}

    private static void verifyNatural(GeologyChunkGenerator generator, GeologyChunkGenerator old, RandomState random,
                                      RandomState replayRandom,
                                      GeologyField field, Registry<Biome> biomes, Path output) throws Exception {
        Map<String, Network> found = new TreeMap<>();
        List<Cell> cells = new ArrayList<>(List.of(new Cell(-2, -2), new Cell(-2, -1), new Cell(0, 0),
            new Cell(1, 0), new Cell(2, 0), new Cell(4, 0), new Cell(5, 0), new Cell(6, 0)));
        for (int x = -3; x <= 4; x++) for (int z = -3; z <= 2; z++) {
            Cell cell = new Cell(x, z);
            if (!cells.contains(cell)) cells.add(cell);
        }
        for (Cell cell : cells) {
            for (var type : GeologyCaves.Type.values()) {
                var cave = generator.caveCell(type, cell.x, cell.z, HEIGHT, random, field);
                if (cave == null) continue;
                Column target = generator.predict(cave.target().x(), cave.target().z(), HEIGHT, random, field);
                String category;
                if (type == GeologyCaves.Type.KARST && !cave.wet() && !cave.exposed()) category = "karst";
                else if (type == GeologyCaves.Type.FISSURE && cave.exposed() && cave.waterTop() == 62) category = "ocean-mouth";
                else if (type == GeologyCaves.Type.FISSURE && !cave.wet() && !cave.exposed()
                        && target.province() == GeologyField.Province.UPLIFT) category = "dry-basement";
                else if (type == GeologyCaves.Type.FISSURE && cave.wet() && !cave.exposed()
                        && target.province() == GeologyField.Province.DEEP_OCEAN) category = "deep-ocean";
                else continue;
                if (found.putIfAbsent(category, cave) != null) continue;
                verifyNaturalNetwork(category, cave, generator, random, field, biomes);
                if (output != null) writeShape(output, category, cave);
            }
            if (found.size() == 4) break;
        }
        for (int x = 5; x <= 16 && !found.containsKey("deep-ocean"); x++) {
            for (int z = -6; z <= 6; z++) {
                int cx = x * generator.caveCellSize() + 64;
                int cz = z * generator.caveCellSize() + 64;
                if (generator.predict(cx, cz, HEIGHT, random, field).province() != GeologyField.Province.DEEP_OCEAN) continue;
                var cave = generator.caveCell(GeologyCaves.Type.FISSURE, x, z, HEIGHT, random, field);
                if (cave == null || !cave.wet() || cave.exposed()) continue;
                if (generator.predict(cave.target().x(), cave.target().z(), HEIGHT, random, field).province()
                        != GeologyField.Province.DEEP_OCEAN) continue;
                found.put("deep-ocean", cave);
                verifyNaturalNetwork("deep-ocean", cave, generator, random, field, biomes);
                if (output != null) writeShape(output, "deep-ocean", cave);
                break;
            }
        }
        require(found.keySet().containsAll(List.of("karst", "dry-basement", "deep-ocean", "ocean-mouth")),
            "Missing rule 5 control types " + found.keySet());
        var original = old.caveCell(GeologyCaves.Type.FISSURE, -1, -1, HEIGHT, random, old.field(random));
        require(original != null && original.exposed() && original.mouth().y() == 63, "Rule 4 layout changed");
        for (Network cave : found.values()) {
            int x = Math.floorDiv(cave.target().x(), generator.caveCellSize());
            int z = Math.floorDiv(cave.target().z(), generator.caveCellSize());
            require(cave.equals(generator.caveCell(cave.type(), x, z, HEIGHT, replayRandom, generator.field(replayRandom))),
                "Unexpected cave replay " + cave.id());
        }
        if (output != null) writeShape(output, "rule4-basement", original);
        System.out.println("PASS rule 5 seed=" + SEED + " regional samples, host masks, layouts and rule 4 replay");
    }

    private static void verifyNaturalNetwork(String category, Network cave, GeologyChunkGenerator generator,
                                             RandomState random, GeologyField field, Registry<Biome> biomes) {
        int width = 0;
        int width2 = 0;
        int volume = 0;
        int pocket = 0;
        var chunks = new HashSet<ChunkPos>();
        for (var entry : cave.columns().entrySet()) {
            int x = (int) (entry.getKey() >> 32);
            int z = (int) (long) entry.getKey();
            var col = generator.predict(x, z, HEIGHT, random, field);
            chunks.add(new ChunkPos(x >> 4, z >> 4));
            for (var span : entry.getValue()) {
                for (int y = span.minY(); y <= span.maxY(); y++) {
                    volume++;
                    if (span.part() == GeologyCaves.Part.POCKET) pocket++;
                    require(y > col.bedrockTopY() + 2, "Rule 5 cave cut the bottom rock cap");
                    require(cave.sample(x, y, z).equals(generator.caveSample(x, y, z, HEIGHT, random, field)),
                        "Rule 5 cave overlaps another geology feature");
                    int xx = width(cave, x, y, z, 1, 0);
                    int zz = width(cave, x, y, z, 0, 1);
                    width = Math.max(width, Math.max(xx, zz));
                    width2 = Math.max(width2, Math.min(xx, zz));
                    if (cave.type() == GeologyCaves.Type.KARST) {
                        require(col.sample(y).rock() == Rock.LIMESTONE, "Karst left the soluble bed");
                    }
                }
            }
        }
        require(chunks.size() > 1, "Rule 5 cave did not cross a chunk boundary");
        if (cave.type() == GeologyCaves.Type.KARST) {
            require(width2 > 12 && traverse(cave, p -> footAt(cave, p), false).contains(cave.target()),
                "Karst needs a walkable room and a passage");
        } else {
            require(width2 <= 12 && cave.target().y() < -32 && pocket > 300,
                "Fissure geometry spilled or lacked deep pockets");
            if (!cave.wet()) {
                var accessible = traverse(cave, p -> footAt(cave, p), false);
                require(accessible.contains(cave.target()) && accessible.contains(cave.returnPoint()),
                    "Dry fissure route stopped: target=" + accessible.contains(cave.target())
                        + " branch=" + accessible.contains(cave.returnPoint()));
            }
        }
        int decorations = verifyNaturalCarving(cave, generator, random, biomes, chunks);
        if (cave.type() == GeologyCaves.Type.KARST) require(decorations > 0, "Missing natural pointed dripstone");
        var province = generator.predict(cave.target().x(), cave.target().z(), HEIGHT, random, field).province();
        System.out.printf("%s %s region=%s exposed=%s water=%d start=%s target=%s return=%s chunks=%d volume=%d width=%d width2=%d pockets=%d dripstone=%d%n",
            category, cave.id(), province, cave.exposed(), cave.waterTop(), cave.mouth(), cave.target(), cave.returnPoint(),
            chunks.size(), volume, width, width2, pocket, decorations);
    }

    private static int verifyNaturalCarving(Network cave, GeologyChunkGenerator generator, RandomState random,
                                            Registry<Biome> biomes, HashSet<ChunkPos> coordinates) {
        int decorations = 0;
        var rock = (cave.type() == GeologyCaves.Type.KARST ? Blocks.CALCITE : Blocks.STONE).defaultBlockState();
        var pos = new BlockPos.MutableBlockPos();
        for (ChunkPos chunkPos : coordinates) {
            var chunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, HEIGHT, biomes, null);
            var cap = new BlockPos(chunkPos.getMinBlockX(), -64, chunkPos.getMinBlockZ());
            chunk.setBlockState(cap, Blocks.BEDROCK.defaultBlockState(), false);
            for (int x = chunkPos.getMinBlockX(); x <= chunkPos.getMaxBlockX(); x++) {
                for (int z = chunkPos.getMinBlockZ(); z <= chunkPos.getMaxBlockZ(); z++) {
                    for (var span : cave.spans(x, z)) {
                        for (int y = span.minY() - 1; y <= span.maxY() + 1; y++)
                            chunk.setBlockState(pos.set(x, y, z), rock, false);
                    }
                }
            }
            generator.applyCarvers(null, SEED, random, null, null, chunk, GenerationStep.Carving.AIR);
            require(chunk.getBlockState(cap).is(Blocks.BEDROCK), "Actual bottom write damaged bedrock");
            for (int x = chunkPos.getMinBlockX(); x <= chunkPos.getMaxBlockX(); x++) {
                for (int z = chunkPos.getMinBlockZ(); z <= chunkPos.getMaxBlockZ(); z++) {
                    for (var span : cave.spans(x, z)) {
                        for (int y = span.minY(); y <= span.maxY(); y++) {
                            var state = chunk.getSection(chunk.getSectionIndex(y)).getBlockState(x & 15, y & 15, z & 15);
                            if (state.is(Blocks.POINTED_DRIPSTONE)) {
                                var facing = state.getValue(PointedDripstoneBlock.TIP_DIRECTION);
                                var support = chunk.getBlockState(pos.set(x, y - facing.getStepY(), z));
                                require(support.is(Blocks.CALCITE) || support.is(Blocks.POINTED_DRIPSTONE), "Unsupported dripstone");
                                decorations++;
                            } else {
                                require(state.is(y <= cave.waterTop() ? Blocks.WATER : Blocks.CAVE_AIR),
                                    "Rule 5 carve mismatch " + pos.set(x, y, z) + " " + state);
                            }
                        }
                    }
                }
            }
        }
        return decorations;
    }

    private static void writeShape(Path output, String name, Network cave) throws Exception {
        Files.createDirectories(output);
        try (var file = Files.newBufferedWriter(output.resolve(name + ".csv"))) {
            file.write("x,y,z,part,water\n");
            for (var entry : cave.columns().entrySet()) {
                int x = (int) (entry.getKey() >> 32);
                int z = (int) (long) entry.getKey();
                for (var span : entry.getValue()) {
                    for (int y = span.minY(); y <= span.maxY(); y++) {
                        file.write(x + "," + y + "," + z + "," + span.part().id + "," + (y <= cave.waterTop()) + "\n");
                    }
                }
            }
        }
    }

    private static Network expected(GeologyChunkGenerator generator, RandomState random, GeologyField field,
                                    GeologyCaves.Type type, int x, int z, boolean wet) {
        Network network = generator.caveCell(type, x, z, HEIGHT, random, field);
        require(network != null && network.wet() == wet, "Missing " + type + " with wet=" + wet + " at " + x + "," + z);
        return network;
    }

    private static com.google.gson.JsonElement read(Path path) throws Exception {
        try (var file = Files.newBufferedReader(path)) { return JsonParser.parseReader(file); }
    }

    private static void verify(Network network, GeologyChunkGenerator generator, GeologyChunkGenerator old,
                               RandomState random, GeologyField field) {
        var chunks = new HashSet<Long>();
        var columns = new HashMap<Long, Column>();
        int maximumCrossSection = 0;
        int wideVoxels = 0;
        int carved = 0;
        for (var entry : network.columns().entrySet()) {
            long key = entry.getKey();
            int x = (int) (key >> 32);
            int z = (int) key;
            Column terrain = columns.computeIfAbsent(key, unused -> generator.predict(x, z, HEIGHT, random, field));
            require(generator.caveAt(x, z, HEIGHT, random, field) == network, "Cave cell clipping changed at " + x + " " + z);
            require(old.caveAt(x, z, HEIGHT, random, old.field(random)) == null, "Rule 3 unexpectedly has a cave");
            chunks.add(((long) Math.floorDiv(x, 16) << 32) ^ (Math.floorDiv(z, 16) & 0xffffffffL));
            for (var span : entry.getValue()) {
                for (int y = span.minY(); y <= span.maxY(); y++) {
                    require(y > terrain.bedrockTopY() + 2, "Cave reached the bottom cap");
                    var sample = network.sample(x, y, z);
                    if (sample.part() != span.part()) continue;
                    carved++;
                    require(sample.water() == (network.wet() && y <= 62), "Incorrect water assignment");
                    if (sample.part() == GeologyCaves.Part.CHAMBER) {
                        require(terrain.sample(y).rock() == Rock.LIMESTONE, "Non-carbonate chamber");
                        require(terrain.sample(y - 1).rock() == Rock.LIMESTONE, "Non-carbonate lower shell");
                        require(terrain.sample(y + 1).rock() == Rock.LIMESTONE, "Non-carbonate upper shell");
                        for (var neighbor : NEIGHBORS) {
                            int nx = x + neighbor[0];
                            int nz = z + neighbor[1];
                            long adjacentKey = ((long) nx << 32) ^ (nz & 0xffffffffL);
                            Column adjacent = columns.computeIfAbsent(adjacentKey,
                                unused -> generator.predict(nx, nz, HEIGHT, random, field));
                            require(adjacent.sample(y).rock() == Rock.LIMESTONE, "Non-carbonate side shell");
                        }
                    }
                    // X is the longitudinal axis of these passages. A Z crosscut measures the merged local width.
                    int width = width(network, x, y, z, 0, 1);
                    maximumCrossSection = Math.max(maximumCrossSection, width);
                    if (width > 12 && width(network, x, y, z, 1, 0) > 12) {
                        wideVoxels++;
                        require(terrain.sample(y).rock() == Rock.LIMESTONE, "Merged non-carbonate large space");
                    }
                }
            }
        }
        require(chunks.size() > 1, "Network did not cross a chunk boundary");
        if (network.type() == GeologyCaves.Type.KARST) {
            require(wideVoxels > 0, "No wide limestone chamber");
        } else {
            require(maximumCrossSection <= 12, "Fissure crosscut widened beyond 12");
            require(network.target().y() < -32, "Fissure did not reach the deep band");
        }

        Predicate<Point> navigable = network.wet() ? pos -> waterAt(network, pos) : pos -> footAt(network, pos);
        var visited = traverse(network, navigable, network.wet());
        require(visited.contains(network.target()), "Could not reach target from mouth (" + network.id() + ")");
        if (network.returnPoint() != null) {
            Point branch = network.returnPoint();
            require(visited.contains(branch), "Return branch disconnected");
            Predicate<Point> detour = pos -> navigable.test(pos)
                && (pos.x() != branch.x() || Math.abs(pos.z() - branch.z()) <= 1);
            require(traverse(network, detour, network.wet()).contains(network.target()), "Return branch has only one connection");
        }
        if (network.wet()) {
            Point mouth = network.mouth();
            var outside = generator.getBaseColumn(mouth.x(), mouth.z(), HEIGHT, random);
            for (int y = mouth.y() + 1; y <= network.waterTop(); y++) {
                require(outside.getBlock(y).is(Blocks.WATER), "The mouth does not connect to source water");
            }
        }
        System.out.printf("%s %s dry=%s mouth=%s target=%s return=%s chunks=%d volume=%d widthZ=%d wide=%d reachable=%d%n",
            network.type(), network.id(), !network.wet(), network.mouth(), network.target(), network.returnPoint(),
            chunks.size(), carved, maximumCrossSection, wideVoxels, visited.size());
    }

    private static int width(Network cave, int x, int y, int z, int dx, int dz) {
        int count = 1;
        for (int dir : new int[] {-1, 1}) {
            int i = dir;
            while (cave.sample(x + dx * i, y, z + dz * i) != null) {
                count++;
                i += dir;
            }
        }
        return count;
    }

    private static void verifyCarving(Network network, GeologyChunkGenerator generator, GeologyChunkGenerator old,
                                      RandomState random, Registry<Biome> biomes) {
        var coordinates = new HashSet<ChunkPos>();
        for (long key : network.columns().keySet()) {
            coordinates.add(new ChunkPos(Math.floorDiv((int) (key >> 32), 16), Math.floorDiv((int) key, 16)));
        }
        int written = 0;
        for (ChunkPos coordinatesInWorld : coordinates) {
            var chunk = new ProtoChunk(coordinatesInWorld, UpgradeData.EMPTY, HEIGHT, biomes, null);
            var initial = new HashMap<BlockPos, net.minecraft.world.level.block.state.BlockState>();
            var protectedPos = new BlockPos(coordinatesInWorld.getMinBlockX(), -64, coordinatesInWorld.getMinBlockZ());
            chunk.setBlockState(protectedPos, Blocks.BEDROCK.defaultBlockState(), false);
            for (int x = coordinatesInWorld.getMinBlockX(); x <= coordinatesInWorld.getMaxBlockX(); x++) {
                for (int z = coordinatesInWorld.getMinBlockZ(); z <= coordinatesInWorld.getMaxBlockZ(); z++) {
                    for (var span : network.spans(x, z)) {
                        for (int y = span.minY(); y <= span.maxY(); y++) {
                            var p = new BlockPos(x, y, z);
                            var state = network.sample(x, y, z).part() == GeologyCaves.Part.CHAMBER
                                ? Blocks.CALCITE.defaultBlockState() : Blocks.STONE.defaultBlockState();
                            initial.put(p, state);
                            chunk.setBlockState(p, state, false);
                        }
                    }
                }
            }
            old.applyCarvers(null, SEED, random, null, null, chunk, GenerationStep.Carving.AIR);
            for (var entry : initial.entrySet()) require(chunk.getBlockState(entry.getKey()) == entry.getValue(),
                "Old rules altered the input chunk");
            generator.applyCarvers(null, SEED, random, null, null, chunk, GenerationStep.Carving.AIR);
            for (BlockPos p : initial.keySet()) {
                var expected = network.sample(p.getX(), p.getY(), p.getZ()).water() ? Blocks.WATER : Blocks.CAVE_AIR;
                var actual = chunk.getSection(chunk.getSectionIndex(p.getY()))
                    .getBlockState(p.getX() & 15, p.getY() & 15, p.getZ() & 15);
                require(actual.is(expected), "CARVERS disagreed with prediction at " + p + ": " + actual);
                written++;
            }
            require(chunk.getBlockState(protectedPos).is(Blocks.BEDROCK), "CARVERS changed bedrock");
        }
        System.out.println("CARVERS " + network.id() + " chunks=" + coordinates.size() + " verified-written=" + written);
    }

    private static boolean footAt(Network cave, Point pos) {
        return cave.sample(pos.x(), pos.y(), pos.z()) != null
            && cave.sample(pos.x(), pos.y() + 1, pos.z()) != null
            && cave.sample(pos.x(), pos.y() - 1, pos.z()) == null;
    }

    private static boolean waterAt(Network cave, Point pos) {
        var sample = cave.sample(pos.x(), pos.y(), pos.z());
        return sample != null && sample.water();
    }

    private static HashSet<Point> traverse(Network cave, Predicate<Point> open, boolean vertical) {
        var result = new HashSet<Point>();
        var queue = new ArrayDeque<Point>();
        add(cave.mouth(), open, result, queue);
        while (!queue.isEmpty()) {
            Point point = queue.removeFirst();
            for (var direction : NEIGHBORS) {
                for (int dy = vertical ? 0 : -1; dy <= (vertical ? 0 : 1); dy++) {
                    add(new Point(point.x() + direction[0], point.y() + dy, point.z() + direction[1]), open, result, queue);
                }
            }
            if (vertical) {
                add(new Point(point.x(), point.y() - 1, point.z()), open, result, queue);
                add(new Point(point.x(), point.y() + 1, point.z()), open, result, queue);
            }
        }
        return result;
    }

    private static void add(Point point, Predicate<Point> open, HashSet<Point> seen, ArrayDeque<Point> queue) {
        if (open.test(point) && seen.add(point)) queue.addLast(point);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}


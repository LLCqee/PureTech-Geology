package tech.geology.debug;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import tech.geology.world.GeologyCaves;
import tech.geology.world.GeologyDeposits;
import tech.geology.world.GeologyChunkGenerator;
import tech.geology.world.GeologyField;
import tech.geology.world.GeologyHydrocarbons;
import tech.geology.world.GeologyReservoirMarkers;
import tech.geology.world.GeologyReservoirStock;

public final class GeologyCommands {
    private static final int WORLD_LIMIT = 29_999_983;
    private static final int MAX_SAMPLES = 16_384;
    private static final UUID SERVER_CALLER = new UUID(0, 0);
    private static final SimpleCommandExceptionType WORLD_REQUIRED =
        new SimpleCommandExceptionType(Component.translatable("commands.tech_geology.world_required"));

    private GeologyCommands() {}

    private enum Mode {
        PREDICTED("predicted"), ACTUAL("actual");
        final String key;
        Mode(String key) { this.key = key; }
    }

    private enum Axis {
        XY("xy"), ZY("zy"), XZ("xz");
        final String key;
        Axis(String key) { this.key = key; }

        BlockPos at(BlockPos start, int u, int v) {
            return switch (this) {
                case XY -> start.offset(u, v, 0);
                case ZY -> start.offset(0, v, u);
                case XZ -> start.offset(u, 0, v);
            };
        }
    }

    public static void register(RegisterCommandsEvent event) {
        var root = Commands.literal("geology").requires(source -> source.hasPermission(2));
        var bore = Commands.literal("bore");
        for (Mode mode : Mode.values()) {
            bore.then(Commands.literal(mode.key)
                .then(Commands.argument("x", coordinate())
                .then(Commands.argument("z", coordinate())
                    .executes(ctx -> bore(ctx, mode)))));
        }
        var slices = Commands.literal("slice");
        for (Axis axis : Axis.values()) {
            var direction = Commands.literal(axis.key);
            for (Mode mode : Mode.values()) direction.then(sliceArgs(axis, mode));
            slices.then(direction);
        }
        var caves = Commands.literal("caves").then(Commands.argument("x", coordinate())
            .then(Commands.argument("z", coordinate()).executes(ctx -> caves(ctx))));
        var reservoirs = Commands.literal("reservoir");
        reservoirs.then(Commands.literal("predicted").then(Commands.argument("x", coordinate())
            .then(Commands.argument("z", coordinate()).executes(GeologyCommands::reservoirPredicted))));
        reservoirs.then(reservoirPosition("actual", Commands.argument("z", coordinate()).executes(GeologyCommands::reservoirActual)));
        reservoirs.then(reservoirPosition("stock", Commands.argument("z", coordinate()).executes(ctx -> reservoirStock(ctx, false))));
        reservoirs.then(reservoirPosition("draw", Commands.argument("z", coordinate())
            .then(Commands.argument("amount", LongArgumentType.longArg(1))
            .then(Commands.argument("sequence", LongArgumentType.longArg(1)).executes(ctx -> reservoirStock(ctx, true))))));
        event.getDispatcher().register(root.then(bore).then(slices).then(caves).then(reservoirs));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> reservoirPosition(String command,
            ArgumentBuilder<CommandSourceStack, ?> z) {
        return Commands.literal(command).then(Commands.argument("x", coordinate())
            .then(Commands.argument("y", IntegerArgumentType.integer(-2048, 2048)).then(z)));
    }

    private static int reservoirPredicted(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Sampler sampler = sampler(ctx.getSource(), Mode.PREDICTED);
        var cell = sampler.reservoir(value(ctx, "x"), value(ctx, "z"));
        for (var prospect : cell.prospects()) {
            String statusKey = "commands.tech_geology.reservoir." + prospect.status().name().toLowerCase(java.util.Locale.ROOT);
            ctx.getSource().sendSuccess(() -> Component.translatable("commands.tech_geology.reservoir_predicted",
                prospect.id(), Component.translatable(statusKey), prospect.source().toString(), prospect.crest().toString(),
                prospect.spillY(), prospect.count(GeologyHydrocarbons.Phase.OIL), prospect.count(GeologyHydrocarbons.Phase.GAS),
                prospect.oilCapacity(), prospect.gasCapacity()), false);
        }
        if (cell.prospects().isEmpty()) ctx.getSource().sendSuccess(() -> Component.translatable("commands.tech_geology.reservoir_none"), false);
        return cell.prospects().size();
    }

    private static int reservoirActual(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Sampler sampler = sampler(ctx.getSource(), Mode.ACTUAL);
        var marker = naturalReservoir(ctx, sampler);
        if (marker == null) return 0;
        ctx.getSource().sendSuccess(() -> Component.translatable("commands.tech_geology.reservoir_actual", marker.body(),
            Component.translatable("commands.tech_geology.reservoir." + marker.phase().id())), false);
        return 1;
    }

    private static GeologyHydrocarbons.Marker naturalReservoir(CommandContext<CommandSourceStack> ctx, Sampler sampler) {
        var point = new BlockPos(value(ctx, "x"), value(ctx, "y"), value(ctx, "z"));
        LevelChunk chunk = sampler.loadedChunk(point.getX(), point.getZ());
        if (chunk == null) {
            ctx.getSource().sendFailure(Component.translatable("commands.tech_geology.reservoir_unloaded"));
            return null;
        }
        var marker = GeologyReservoirMarkers.actual(chunk, point);
        if (marker == null) {
            ctx.getSource().sendSuccess(() -> Component.translatable("commands.tech_geology.reservoir_no_marker"), false);
            return null;
        }
        return marker;
    }

    private static int reservoirStock(CommandContext<CommandSourceStack> ctx, boolean draw) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Sampler sampler = sampler(source, Mode.ACTUAL);
        var marker = naturalReservoir(ctx, sampler);
        if (marker == null) return 0;
        long initial = sampler.reservoir(value(ctx, "x"), value(ctx, "z")).prospects().stream()
            .filter(prospect -> prospect.id().equals(marker.body()))
            .mapToLong(prospect -> prospect.capacity(marker.phase())).findFirst().orElse(0);
        if (initial <= 0) {
            source.sendFailure(Component.translatable("commands.tech_geology.reservoir_no_stock_plan"));
            return 0;
        }
        int rules = sampler.generator.geologyVersion();
        var data = sampler.level.getDataStorage().computeIfAbsent(GeologyReservoirStock.FACTORY, GeologyReservoirStock.FILE_ID);
        var phase = Component.translatable("commands.tech_geology.reservoir." + marker.phase().id());
        if (!draw) {
            var stock = data.stock(marker, initial, rules);
            source.sendSuccess(() -> Component.translatable("commands.tech_geology.reservoir_stock", marker.body(), phase,
                stock.remaining(), stock.initial(), stock.rules()), false);
            return 1;
        }
        UUID caller = source.getEntity() == null ? SERVER_CALLER : source.getEntity().getUUID();
        long sequence = LongArgumentType.getLong(ctx, "sequence");
        var result = data.draw(marker, initial, rules, caller, LongArgumentType.getLong(ctx, "amount"), sequence);
        var status = Component.translatable("commands.tech_geology.reservoir_draw."
            + result.result().name().toLowerCase(java.util.Locale.ROOT));
        source.sendSuccess(() -> Component.translatable("commands.tech_geology.reservoir_draw", marker.body(), phase,
            sequence, status, result.extracted(), result.stock().remaining()), false);
        if (result.result() == GeologyReservoirStock.Result.CONFLICT || result.result() == GeologyReservoirStock.Result.STALE) return 0;
        return 1;
    }

    private static int caves(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Sampler sampler = sampler(ctx.getSource(), Mode.PREDICTED);
        int x = Math.floorDiv(value(ctx, "x"), sampler.generator.caveCellSize());
        int z = Math.floorDiv(value(ctx, "z"), sampler.generator.caveCellSize());
        int found = 0;
        for (var type : GeologyCaves.Type.values()) {
            var network = sampler.generator.caveCell(type, x, z, sampler.level,
                sampler.level.getChunkSource().randomState(), sampler.field);
            if (network == null) continue;
            String message = network.exposed() ? "commands.tech_geology.cave_found" : "commands.tech_geology.cave_buried";
            ctx.getSource().sendSuccess(() -> Component.translatable(message,
                network.id(), network.mouth().toString(), network.target().toString(),
                network.returnPoint() == null ? "—" : network.returnPoint().toString(),
                network.wet() ? Integer.toString(network.waterTop()) : "—"), false);
            found++;
        }
        if (found == 0) ctx.getSource().sendSuccess(() -> Component.translatable("commands.tech_geology.no_caves", x, z), false);
        return found;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> sliceArgs(Axis axis, Mode mode) {
        return Commands.literal(mode.key)
            .then(Commands.argument("x", coordinate())
            .then(Commands.argument("y", IntegerArgumentType.integer(-2048, 2048))
            .then(Commands.argument("z", coordinate())
            .then(Commands.argument("width", IntegerArgumentType.integer(1, 256))
            .then(Commands.argument("height", IntegerArgumentType.integer(1, 512))
            .then(Commands.argument("step", IntegerArgumentType.integer(1, 16))
                .executes(ctx -> slice(ctx, axis, mode))))))));
    }

    private static IntegerArgumentType coordinate() {
        return IntegerArgumentType.integer(-WORLD_LIMIT, WORLD_LIMIT);
    }

    private static int value(CommandContext<CommandSourceStack> ctx, String name) {
        return IntegerArgumentType.getInteger(ctx, name);
    }

    private static int slice(CommandContext<CommandSourceStack> ctx, Axis axis, Mode mode) throws CommandSyntaxException {
        var source = ctx.getSource();
        Sampler sampler = sampler(source, mode);
        int step = value(ctx, "step");
        int width = value(ctx, "width");
        int height = value(ctx, "height");
        var start = new BlockPos(value(ctx, "x"), value(ctx, "y"), value(ctx, "z"));
        var end = axis.at(start, (width - 1) * step, (height - 1) * step);
        if (width * height > MAX_SAMPLES || end.getX() > WORLD_LIMIT || end.getZ() > WORLD_LIMIT
                || start.getY() < sampler.level.getMinBuildHeight() || end.getY() >= sampler.level.getMaxBuildHeight()) {
            source.sendFailure(Component.translatable("commands.tech_geology.slice_bounds", MAX_SAMPLES));
            return 0;
        }
        try {
            Path directory = directory(sampler.level, axis.key);
            int scale = Math.clamp(512 / Math.max(width, height), 2, 8);
            int left = 54;
            int top = 26;
            BufferedImage image = new BufferedImage(Math.max(380, width * scale + left + 20),
                height * scale + top + 38, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics();
            Map<String, Integer> legend = new TreeMap<>();
            try (BufferedWriter csv = Files.newBufferedWriter(directory.resolve("slice.csv"))) {
                metadata(csv, sampler, axis.key, start, end, step);
                csv.write("x,y,z,surface_y,province,rock_or_block,layer,object,presence\n");
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
                graphics.setColor(Color.BLACK);
                graphics.drawString("Geology " + axis.key.toUpperCase(java.util.Locale.ROOT) + " / " + mode.key
                    + " / step " + step, 8, 17);
                for (int v = 0; v < height; v++) {
                    int row = axis == Axis.XZ ? v : height - v - 1;
                    for (int u = 0; u < width; u++) {
                        BlockPos pos = axis.at(start, u * step, v * step);
                        Sample sample = sampler.at(pos);
                        csv.write(coords(pos) + "," + sample.csv() + "\n");
                        legend.put(sample.state.isEmpty() ? sample.present : sample.state, sample.rgb);
                        graphics.setColor(new Color(sample.rgb));
                        graphics.fillRect(left + u * scale, top + row * scale, scale, scale);
                    }
                }
                graphics.setColor(Color.BLACK);
                graphics.drawString(Integer.toString(axis == Axis.XZ ? start.getZ() : end.getY()), 6, top + 10);
                if (height * scale > 20) {
                    graphics.drawString(Integer.toString(axis == Axis.XZ ? end.getZ() : start.getY()), 6, top + height * scale);
                }
                graphics.drawString("start " + coords(start) + "  end " + coords(end), left, top + height * scale + 18);
            } finally {
                graphics.dispose();
            }
            if (!ImageIO.write(image, "PNG", directory.resolve("slice.png").toFile())) throw new IOException("PNG writer unavailable");
            try (BufferedWriter key = Files.newBufferedWriter(directory.resolve("legend.csv"))) {
                key.write("rock_or_block,rgb\n");
                for (var entry : legend.entrySet()) {
                    key.write(entry.getKey() + "," + String.format(java.util.Locale.ROOT, "#%06x", entry.getValue() & 0xffffff) + "\n");
                }
            }
            source.sendSuccess(() -> Component.translatable("commands.tech_geology.exported", directory.toString()), false);
            return width * height;
        } catch (IOException ex) {
            source.sendFailure(Component.translatable("commands.tech_geology.io_error", ex.getMessage()));
            return 0;
        }
    }

    private static int bore(CommandContext<CommandSourceStack> ctx, Mode mode) throws CommandSyntaxException {
        var source = ctx.getSource();
        Sampler sampler = sampler(source, mode);
        int x = value(ctx, "x");
        int z = value(ctx, "z");
        int bottom = sampler.level.getMinBuildHeight();
        int ceiling = sampler.level.getMaxBuildHeight() - 1;
        try {
            Path directory = directory(sampler.level, "bore");
            Path path = directory.resolve("bore.csv");
            try (BufferedWriter csv = Files.newBufferedWriter(path)) {
                metadata(csv, sampler, "bore", new BlockPos(x, bottom, z), new BlockPos(x, ceiling, z), 1);
                csv.write("x,z,min_y,max_y,surface_y,province,rock_or_block,layer,object,presence\n");
                int high = ceiling;
                Sample previous = sampler.at(new BlockPos(x, ceiling, z));
                for (int y = ceiling - 1; y >= bottom; y--) {
                    Sample current = sampler.at(new BlockPos(x, y, z));
                    if (!current.equals(previous)) {
                        writeInterval(csv, x, z, y + 1, high, previous);
                        high = y;
                        previous = current;
                    }
                }
                writeInterval(csv, x, z, bottom, high, previous);
            }
            source.sendSuccess(() -> Component.translatable("commands.tech_geology.exported", path.toString()), false);
            return 1;
        } catch (IOException ex) {
            source.sendFailure(Component.translatable("commands.tech_geology.io_error", ex.getMessage()));
            return 0;
        }
    }

    private static void writeInterval(BufferedWriter csv, int x, int z, int bottom, int high, Sample sample) throws IOException {
        csv.write(x + "," + z + "," + bottom + "," + high + "," + sample.csv() + "\n");
    }

    private static Sampler sampler(CommandSourceStack source, Mode mode) throws CommandSyntaxException {
        ServerLevel level = source.getLevel();
        if (!level.dimension().equals(ServerLevel.OVERWORLD)
            || !(level.getChunkSource().getGenerator() instanceof GeologyChunkGenerator generator)
            || generator.geologyVersion() < 2) throw WORLD_REQUIRED.create();
        return new Sampler(level, generator, mode);
    }

    private static Path directory(ServerLevel level, String run) throws IOException {
        Path root = level.getServer().getWorldPath(LevelResource.ROOT).resolve("geology_exports");
        Files.createDirectories(root);
        return Files.createTempDirectory(root, run + "-");
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static void metadata(BufferedWriter csv, Sampler sampler, String plane, BlockPos start, BlockPos end, int step)
            throws IOException {
        csv.write("# dimension=" + sampler.level.dimension().location() + " seed=" + sampler.level.getSeed()
            + " rules=" + sampler.generator.geologyVersion() + " source=" + sampler.mode.key + " plane=" + plane
            + " start=" + coords(start) + " end=" + coords(end) + " step=" + step + " coordinates=absolute\n");
    }

    private record Sample(String surface, String province, String state, String layer, String object, String present, int rgb) {
        String csv() { return String.join(",", surface, province, state, layer, object, present); }
    }

    private static final class Sampler {
        private final ServerLevel level;
        private final GeologyChunkGenerator generator;
        private final Mode mode;
        private final GeologyField field;
        private final GeologyDeposits deposits;
        private final Map<Long, GeologyField.Column> columns = new HashMap<>();
        private final Map<Long, NoiseColumn> terrainColumns = new HashMap<>();
        private final Map<Long, List<GeologyDeposits.Target>> depositTargets = new HashMap<>();

        private Sampler(ServerLevel level, GeologyChunkGenerator generator, Mode mode) {
            this.level = level;
            this.generator = generator;
            this.mode = mode;
            this.field = generator.field(level.getChunkSource().randomState());
            this.deposits = generator.deposits(level.getChunkSource().randomState());
        }

        private GeologyHydrocarbons.Cell reservoir(int x, int z) {
            return generator.hydrocarbonCell(x, z, level, level.getChunkSource().randomState(), field);
        }

        private LevelChunk loadedChunk(int x, int z) {
            return level.getChunkSource().getChunkNow(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
        }

        private Sample at(BlockPos pos) {
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();
            if (mode == Mode.ACTUAL) {
                LevelChunk chunk = loadedChunk(x, z);
                if (chunk == null) return new Sample("", "", "", "", "", "not_loaded", 0xb6b6be);
                var state = chunk.getBlockState(pos);
                int surface = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x & 15, z & 15);
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                int fallback = state.getMapColor(EmptyBlockGetter.INSTANCE, pos).col;
                var marker = GeologyReservoirMarkers.actual(chunk, pos);
                return new Sample(Integer.toString(surface), "", id, marker == null ? "" : marker.phase().id(),
                    marker == null ? "" : marker.body(), "present", actualColor(id, fallback));
            }

            long key = ((long) x << 32) ^ (z & 0xffffffffL);
            var column = columns.computeIfAbsent(key, unused ->
                generator.predict(x, z, level, level.getChunkSource().randomState(), field));
            var sample = column.sample(y);
            String surface = Integer.toString(column.surfaceY());
            String province = column.province().name();
            if (sample.rock() != GeologyField.Rock.BEDROCK) {
                var cave = generator.caveSample(x, y, z, level, level.getChunkSource().randomState(), field);
                if (cave != null) return new Sample(surface, province, cave.water() ? "WATER" : "AIR",
                    cave.part().id, cave.id(), "predicted", cave.water() ? 0x497da7 : color(GeologyField.Rock.AIR));
            }
            if (generator.geologyVersion() >= 8 && y > column.bedrockTopY() && y <= column.surfaceY()) {
                var marker = reservoir(x, z).at(x, y, z);
                if (marker != null) {
                    String id = BuiltInRegistries.BLOCK.getKey(GeologyReservoirMarkers.block(marker.phase())).toString();
                    return new Sample(surface, province, id, marker.phase().id(), marker.body(), "predicted", actualColor(id, 0));
                }
            }
            if (generator.geologyVersion() >= 6 && y <= column.surfaceY() && y > column.bedrockTopY()) {
                int chunkX = x >> 4;
                int chunkZ = z >> 4;
                long chunkKey = ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
                var targets = depositTargets.computeIfAbsent(chunkKey, unused -> deposits.candidates(field,
                    chunkX * 16, chunkZ * 16, chunkX * 16 + 15, chunkZ * 16 + 15));
                var placement = generator.depositAt(deposits, targets, column, y, sample);
                if (placement != null) {
                    String id = placement.mineral().blockId();
                    return new Sample(surface, province, id, placement.family().id(), placement.bodyId(),
                        "predicted", actualColor(id, color(sample.rock())));
                }
            }
            if (sample.rock() == GeologyField.Rock.AIR && y > column.surfaceY() && y <= generator.getSeaLevel()) {
                var terrain = terrainColumns.computeIfAbsent(key, unused ->
                    generator.getBaseColumn(x, z, level, level.getChunkSource().randomState()));
                if (terrain.getBlock(y).getFluidState().is(FluidTags.WATER))
                    return new Sample(surface, province, "WATER", "terrain-water", "", "predicted", 0x497da7);
            }
            return new Sample(surface, province, sample.rock().name(), sample.layer(), sample.object(),
                "predicted", color(sample.rock()));
        }
    }

    private static int actualColor(String id, int fallback) {
        return switch (id) {
            case "minecraft:air", "minecraft:cave_air", "minecraft:void_air" -> color(GeologyField.Rock.AIR);
            case "minecraft:water" -> 0x497da7;
            case "minecraft:bedrock" -> color(GeologyField.Rock.BEDROCK);
            case "minecraft:clay" -> color(GeologyField.Rock.SEDIMENT);
            case "minecraft:mud" -> color(GeologyField.Rock.SEDIMENT);
            case "minecraft:yellow_glazed_terracotta" -> 0xe3b13a;
            case "minecraft:lime_glazed_terracotta" -> 0x9dc747;
            case "minecraft:sandstone", "tech_geology:strata_sandstone" -> color(GeologyField.Rock.SANDSTONE);
            case "tech_geology:siltstone" -> color(GeologyField.Rock.SILTSTONE);
            case "tech_geology:shale" -> color(GeologyField.Rock.SHALE);
            case "create:limestone", "minecraft:calcite" -> color(GeologyField.Rock.LIMESTONE);
            case "tech_geology:conglomerate" -> color(GeologyField.Rock.CONGLOMERATE);
            case "minecraft:granite" -> color(GeologyField.Rock.GRANITE);
            case "tech_geology:gneiss" -> color(GeologyField.Rock.GNEISS);
            case "tech_geology:gabbro" -> color(GeologyField.Rock.GABBRO);
            case "minecraft:basalt" -> color(GeologyField.Rock.BASALT);
            case "minecraft:tuff" -> color(GeologyField.Rock.WEATHERED);
            case "tech_geology:peat" -> color(GeologyField.Rock.PEAT);
            case "tech_geology:peridotite" -> 0x697752;
            case "tech_geology:slate" -> 0x535d77;
            case "tech_geology:marble" -> 0xeee9e8;
            case "tech_geology:quartzite" -> 0xc5bdaf;
            case "tech_geology:hematite" -> 0x9a4a3a;
            case "tech_geology:vein_quartz" -> 0xe5e1d9;
            case "tech_geology:magnetite" -> 0x303743;
            case "tech_geology:chalcopyrite" -> 0xa27c36;
            case "tech_geology:sphalerite" -> 0xa46343;
            case "tech_geology:galena" -> 0x8d86a4;
            case "tech_geology:uraninite" -> 0x8a9042;
            case "tech_geology:pentlandite" -> 0x787056;
            case "tech_geology:goethite" -> 0x95663c;
            case "tech_geology:pyrite" -> 0xc1a446;
            case "tech_geology:malachite" -> 0x398b60;
            case "tech_geology:smithsonite" -> 0x86b4a8;
            case "tech_geology:native_gold" -> 0xe3bf61;
            case "tech_geology:cassiterite" -> 0x77524a;
            case "tech_geology:scheelite" -> 0xc4c598;
            case "tech_geology:chromite" -> 0x4c4d53;
            case "tech_geology:gibbsite" -> 0xbca598;
            case "tech_geology:spodumene" -> 0xae8ea6;
            case "tech_geology:gypsum" -> 0xe7d0bc;
            case "tech_geology:halite" -> 0xdcadb0;
            case "tech_geology:fluorite" -> 0x8870a8;
            case "tech_geology:graphite" -> 0x474353;
            case "tech_geology:bituminous_coal" -> 0x222630;
            case "tech_geology:lignite" -> 0x58392c;
            case "tech_geology:redstone_sandstone" -> 0xb24e50;
            case "tech_geology:mineralized_gravel" -> 0x9a846a;
            case "tech_geology:mineralized_rock" -> 0x65746a;
            case "tech_geology:lapis_marble" -> 0x758dc3;
            default -> fallback;
        };
    }

    private static int color(GeologyField.Rock rock) {
        return switch (rock) {
            case AIR -> 0xf5f8fc;
            case BEDROCK -> 0x262528;
            case PEAT -> 0x594234;
            case SEDIMENT -> 0x8a9a9c;
            case SANDSTONE -> 0xcba972;
            case SILTSTONE -> 0xa19c75;
            case SHALE -> 0x667875;
            case LIMESTONE -> 0xd7d2aa;
            case CONGLOMERATE -> 0xa98780;
            case GRANITE -> 0xb1817c;
            case GNEISS -> 0x70838a;
            case GABBRO -> 0x414c43;
            case BASALT -> 0x44465c;
            case WEATHERED -> 0x9b886a;
        };
    }
}

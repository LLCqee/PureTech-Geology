package tech.geology.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import tech.geology.world.GeologyCaves.Point;
import tech.geology.world.GeologyDeposits.Mineral;
import tech.geology.world.GeologyField.Bed;
import tech.geology.world.GeologyField.Column;
import tech.geology.world.GeologyField.Province;
import tech.geology.world.GeologyField.Rock;

/** Bounded petroleum and coalbed-gas prospects. Geometry and charge are planned before any writes. */
public final class GeologyHydrocarbons {
    public static final int CELL_SIZE = 128;
    private static final int OIL_MB_PER_CELL = 120;
    private static final int GAS_MB_PER_CELL = 180;
    private static final int COAL_GAS_MB_PER_CELL = 45;

    public enum Phase {
        GAS, OIL;

        public String id() { return name().toLowerCase(Locale.ROOT); }
    }

    public enum Status {
        CHARGED, IMMATURE_SOURCE, NO_MIGRATION, OPEN_EDGE, BROKEN_CAP, CAVE_BREACH
    }

    public record Marker(String body, Phase phase) {}
    public record Prospect(String id, Status status, Point source, Point crest, int spillY, int gasBaseY,
                           Map<Point, Marker> markers, long oilCapacity, long gasCapacity) {
        public long count(Phase phase) {
            return markers.values().stream().filter(marker -> marker.phase() == phase).count();
        }

        public long capacity(Phase phase) {
            return phase == Phase.OIL ? oilCapacity : gasCapacity;
        }
    }

    public record Cell(List<Prospect> prospects, Map<Point, Marker> markers) {
        public static final Cell EMPTY = new Cell(List.of(), Map.of());

        public Marker at(int x, int y, int z) {
            return markers.get(new Point(x, y, z));
        }
    }

    public interface Terrain {
        Column column(int x, int z);
        boolean cave(int x, int y, int z);
        GeologyDeposits.Placement deposit(int x, int y, int z);
    }

    private record Lens(int x, int z, int crestY, int spillY, int gasBaseY,
                        int radiusX, int radiusZ, double angle, long salt) {}

    private GeologyHydrocarbons() {}

    public static Cell plan(long seed, int cellX, int cellZ, int sea, Terrain terrain) {
        long cellSeed = seed ^ (long) cellX * 0x9e3779b97f4a7c15L ^ (long) cellZ * 0xbf58476d1ce4e5b9L;
        var prospects = new ArrayList<Prospect>(2);
        Prospect trap = oilTrap(cellX, cellZ, sea, terrain, new SplittableRandom(cellSeed ^ 0x6f696cL));
        if (trap != null) prospects.add(trap);
        Prospect coal = coalGas(cellX, cellZ, sea, terrain, new SplittableRandom(cellSeed ^ 0x676173L));
        if (coal != null) prospects.add(coal);
        if (prospects.isEmpty()) return Cell.EMPTY;
        var markers = new HashMap<Point, Marker>();
        for (Prospect prospect : prospects) markers.putAll(prospect.markers);
        return new Cell(List.copyOf(prospects), Map.copyOf(markers));
    }

    private static Prospect oilTrap(int cellX, int cellZ, int sea, Terrain terrain, SplittableRandom random) {
        String id = "shelf-trap/" + cellX + "/" + cellZ;
        Prospect rejected = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            int x = cellX * CELL_SIZE + random.nextInt(33, 96);
            int z = cellZ * CELL_SIZE + random.nextInt(33, 96);
            Column column = terrain.column(x, z);
            if (!shelf(column, sea)) continue;
            Bed sourceBed = bed(column, "lower-shale");
            Bed reservoir = bed(column, "lower-sandstone");
            if (sourceBed == null || reservoir == null || reservoir.maxY() - reservoir.minY() < 3) continue;
            int sourceY = sourceBed.maxY() + column.offset();
            int roof = reservoir.maxY() + column.offset();
            Point source = new Point(x, sourceY, z);
            Point crest = new Point(x, roof, z);
            int spill = roof - 3;
            int gasBase = roof - 1;
            long salt = random.nextLong();
            if (!sealedRoof(column, roof)) {
                if (rejected == null) rejected = dry(id, Status.BROKEN_CAP, source, crest, spill, gasBase);
                continue;
            }
            Status charge = Status.CHARGED;
            if (column.sample(sourceY).rock() != Rock.SHALE || column.surfaceY() - sourceY < 17
                    || Math.floorMod(salt, 11) < 3) charge = Status.IMMATURE_SOURCE;
            else if (!migrates(column, sourceY, reservoir.minY() + column.offset())) charge = Status.NO_MIGRATION;
            var lens = new Lens(x, z, roof, spill, gasBase, random.nextInt(16, 25), random.nextInt(11, 17),
                random.nextDouble(Math.TAU), salt);
            Prospect prospect = fillLens(id, source, lens, terrain, charge);
            if (prospect.status == Status.CHARGED) return prospect;
            if (rejected == null || prospect.status == Status.CAVE_BREACH || closedDry(prospect.status)
                    && rejected.status != Status.CAVE_BREACH) rejected = prospect;
        }
        return rejected;
    }

    private static Prospect fillLens(String id, Point source, Lens lens, Terrain terrain, Status charge) {
        var crest = new Point(lens.x, lens.crestY, lens.z);
        var markers = new HashMap<Point, Marker>();
        int oilCells = 0, gasCells = 0;
        int extent = Math.max(lens.radiusX, lens.radiusZ);
        double cos = Math.cos(lens.angle);
        double sin = Math.sin(lens.angle);
        for (int dx = -extent; dx <= extent; dx++) {
            for (int dz = -extent; dz <= extent; dz++) {
                double along = (dx * cos + dz * sin) / lens.radiusX;
                double across = (dz * cos - dx * sin) / lens.radiusZ;
                double radius = along * along + across * across;
                if (radius > 1) continue;
                int porousTop = lens.crestY - (int) Math.floor(6 * radius);
                if (porousTop <= lens.spillY) continue;
                int x = lens.x + dx, z = lens.z + dz;
                Column c = terrain.column(x, z);
                Bed bed = bed(c, "lower-sandstone");
                if (bed == null || c.province() == Province.DEEP_OCEAN) {
                    if (radius < .46) return dry(id, Status.OPEN_EDGE, source, crest, lens.spillY, lens.gasBaseY);
                    continue;
                }
                int hostRoof = bed.maxY() + c.offset();
                // The porous sand body thins out toward its cemented margin, below the spill plane.
                int top = Math.min(hostRoof, porousTop);
                int bottom = Math.max(bed.minY() + c.offset(), lens.spillY + 1);
                if (bottom > top) continue;
                if (radius > .78) return dry(id, Status.OPEN_EDGE, source, crest, lens.spillY, lens.gasBaseY);
                if (!sealedRoof(c, hostRoof)) return dry(id, Status.BROKEN_CAP, source, crest, lens.spillY, lens.gasBaseY);
                for (int y = bottom; y <= hostRoof + 2; y++) {
                    if (terrain.cave(x, y, z)) return dry(id, Status.CAVE_BREACH, source, crest, lens.spillY, lens.gasBaseY);
                }
                for (int y = bottom; y <= top; y++) {
                    if (!c.sample(y).layer().equals("lower-sandstone") || terrain.deposit(x, y, z) != null) continue;
                    Phase phase = y >= lens.gasBaseY ? Phase.GAS : Phase.OIL;
                    if (phase == Phase.OIL) oilCells++;
                    else gasCells++;
                    if (porous(lens.salt, x, y, z)) markers.put(new Point(x, y, z), new Marker(id, phase));
                }
            }
        }
        if (markers.values().stream().noneMatch(marker -> marker.phase == Phase.GAS)
                || markers.values().stream().noneMatch(marker -> marker.phase == Phase.OIL) || markers.size() < 12) {
            return dry(id, Status.OPEN_EDGE, source, crest, lens.spillY, lens.gasBaseY);
        }
        if (charge != Status.CHARGED) return dry(id, charge, source, crest, lens.spillY, lens.gasBaseY);
        return new Prospect(id, Status.CHARGED, source, crest, lens.spillY, lens.gasBaseY, Map.copyOf(markers),
            (long) oilCells * OIL_MB_PER_CELL, (long) gasCells * GAS_MB_PER_CELL);
    }

    private static boolean closedDry(Status status) {
        return status == Status.IMMATURE_SOURCE || status == Status.NO_MIGRATION;
    }

    private static Prospect coalGas(int cellX, int cellZ, int sea, Terrain terrain, SplittableRandom random) {
        if (random.nextInt(3) == 0) return null;
        String id = "coal-fracture/" + cellX + "/" + cellZ;
        Prospect rejected = null;
        for (int attempt = 0; attempt < 8; attempt++) {
            int x = cellX * CELL_SIZE + random.nextInt(20, 108);
            int z = cellZ * CELL_SIZE + random.nextInt(20, 108);
            Column c = terrain.column(x, z);
            if (c.surfaceY() < sea - 2 || c.province() != Province.BASIN && c.province() != Province.UPLIFT) continue;
            Bed shale = bed(c, "lower-shale");
            if (shale == null || shale.maxY() - shale.minY() < 5) continue;
            for (int y = shale.minY() + c.offset(); y <= shale.maxY() + c.offset() - 2; y++) {
                if (c.surfaceY() - y < 25) continue;
                GeologyDeposits.Placement coal = terrain.deposit(x, y, z);
                if (coal == null || coal.mineral() != Mineral.BITUMINOUS_COAL) continue;
                Prospect prospect = fillCoal(id, c, shale, y, coal.bodyId(), terrain, random);
                if (prospect.status == Status.CHARGED) return prospect;
                if (rejected == null || prospect.status == Status.CAVE_BREACH) rejected = prospect;
                break;
            }
        }
        return rejected;
    }

    private static Prospect fillCoal(String id, Column center, Bed shale, int centerY, String coalBody,
                                     Terrain terrain, SplittableRandom random) {
        Point source = new Point(center.x(), centerY, center.z());
        int fromBase = centerY - shale.minY() - center.offset();
        int trend = random.nextInt(-35, 36);
        long salt = random.nextLong();
        var markers = new HashMap<Point, Marker>();
        int gasCells = 0;
        for (int dx = -15; dx <= 15; dx++) {
            int curve = (int) Math.round(dx * trend / 45.0 + 2.5 * Math.sin(dx / 5.0));
            for (int dz = curve - 1; dz <= curve + 1; dz++) {
                if (Math.abs(dx) > 7 && dz != curve) continue;
                int x = center.x() + dx, z = center.z() + dz;
                Column c = terrain.column(x, z);
                Bed local = bed(c, "lower-shale");
                if (local == null) continue;
                int y = local.minY() + c.offset() + fromBase;
                GeologyDeposits.Placement coal = terrain.deposit(x, y, z);
                if (coal == null || coal.mineral() != Mineral.BITUMINOUS_COAL || !coal.bodyId().equals(coalBody)) continue;
                if (c.sample(y + 1).rock() != Rock.SHALE || c.sample(y + 2).rock() != Rock.SHALE) continue;
                for (int h = y; h <= y + 2; h++) {
                    if (terrain.cave(x, h, z)) return dry(id, Status.CAVE_BREACH, source, source, centerY - 1, centerY);
                }
                gasCells++;
                if (porous(salt, x, y, z)) markers.put(new Point(x, y, z), new Marker(id, Phase.GAS));
            }
        }
        if (markers.size() < 5) return dry(id, Status.BROKEN_CAP, source, source, centerY - 1, centerY);
        return new Prospect(id, Status.CHARGED, source, source, centerY - 1, centerY, Map.copyOf(markers),
            0, (long) gasCells * COAL_GAS_MB_PER_CELL);
    }

    private static boolean shelf(Column column, int sea) {
        return column.surfaceY() < sea && (column.province() == Province.SHELF || column.province() == Province.SLOPE
            && column.oceanWeight() < .46);
    }

    private static boolean migrates(Column column, int sourceY, int reservoirY) {
        if (reservoirY <= sourceY || reservoirY - sourceY > 29) return false;
        for (int y = sourceY + 1; y <= reservoirY; y++) {
            Rock rock = column.sample(y).rock();
            if (rock != Rock.SANDSTONE && rock != Rock.LIMESTONE) return false;
        }
        return true;
    }

    private static boolean sealedRoof(Column column, int roof) {
        if (!column.sample(roof).layer().equals("lower-sandstone")) return false;
        for (int y = roof + 1; y <= roof + 2; y++) {
            Rock rock = column.sample(y).rock();
            if (rock != Rock.SHALE && rock != Rock.SILTSTONE) return false;
        }
        return true;
    }

    private static Bed bed(Column column, String layer) {
        for (Bed bed : column.beds()) if (bed.id().equals(layer)) return bed;
        return null;
    }

    private static boolean porous(long salt, int x, int y, int z) {
        long value = salt ^ (long) x * 73428767 ^ (long) y * 912931 ^ (long) z * 1376312589;
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        return Math.floorMod(value ^ (value >>> 27), 9) < 5;
    }

    private static Prospect dry(String id, Status status, Point source, Point crest, int spillY, int gasBaseY) {
        return new Prospect(id, status, source, crest, spillY, gasBaseY, Map.of(), 0, 0);
    }
}

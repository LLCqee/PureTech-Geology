package tech.geology.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/** Plans complete, bounded cave networks in world coordinates before a chunk writes any blocks. */
public final class GeologyCaves {
    public static final int CELL_SIZE = 256;
    private static final int DEEP_FLOOR = -54;
    private static final int LOOP_START = 7;
    private static final int LOOP_END = 31;
    private static final int LOOP_OFFSET = 7;

    public enum Type {
        KARST("karst"), FISSURE("fissure");
        private final String id;
        Type(String id) { this.id = id; }
    }

    public enum Part {
        CHAMBER("karst-chamber"), GALLERY("karst-gallery"), FISSURE("deep-fissure"),
        POCKET("fissure-pocket"), RETURN("fissure-return");
        public final String id;
        Part(String id) { this.id = id; }
    }

    public enum Mouth { DRY, OCEAN, INLAND_WATER }

    public interface Terrain {
        GeologyField.Column column(int x, int z);
        Mouth mouth(int x, int z, int surface);
        double faultSlope(int x, int z);
        double caveNoise(int x, int y, int z);
        List<GeologyField.Body> nearbyIntrusions();
    }

    public record Point(int x, int y, int z) {
        @Override
        public String toString() { return x + " " + y + " " + z; }
    }

    public record Span(int minY, int maxY, Part part) {}
    public record Sample(String id, Part part, boolean water) {}

    public record Network(String id, Type type, Point mouth, Point target, Point returnPoint,
                          int waterTop, boolean exposed, Map<Long, List<Span>> columns) {
        public List<Span> spans(int x, int z) {
            return columns.getOrDefault(key(x, z), List.of());
        }

        public Sample sample(int x, int y, int z) {
            for (Span span : spans(x, z)) {
                if (y >= span.minY && y <= span.maxY) return new Sample(id, span.part, y <= waterTop);
            }
            return null;
        }

        public boolean wet() { return waterTop != Integer.MIN_VALUE; }
    }

    private record Station(int x, int y, int z, int height) {
        Point point() { return new Point(x, y, z); }
    }

    // The two bands and the cell margins keep independent networks from merging into large voids.
    public static Type typeAt(int z) {
        int local = Math.floorMod(z, CELL_SIZE);
        if (local >= 10 && local <= 138) return Type.FISSURE;
        if (local >= 153 && local <= 228) return Type.KARST;
        return null;
    }

    public static Network plan(long seed, Type type, int cellX, int cellZ, int sea, Terrain terrain) {
        var random = new SplittableRandom(seed ^ Long.rotateLeft((long) cellX * 0x9e3779b97f4a7c15L, 17)
            ^ (long) cellZ * 0xbf58476d1ce4e5b9L ^ (type == Type.KARST ? 0x4c494d455354L : 0x46495353555245L));
        return type == Type.KARST
            ? karst(cellX, cellZ, sea, terrain, random)
            : fissure(cellX, cellZ, sea, terrain, random);
    }

    private static Network karst(int cellX, int cellZ, int sea, Terrain terrain, SplittableRandom random) {
        int originX = cellX * CELL_SIZE;
        int originZ = cellZ * CELL_SIZE;
        for (int attempt = 0; attempt < 10; attempt++) {
            int x = originX + random.nextInt(79, 178);
            int z = originZ + random.nextInt(163, 220);
            GeologyField.Column core = terrain.column(x, z);
            for (GeologyField.Bed bed : core.beds()) {
                if (bed.rock() != GeologyField.Rock.LIMESTONE || bed.maxY() - bed.minY() < 6) continue;
                int centerY = (bed.maxY() + bed.minY()) / 2 + core.offset();
                for (int shift : new int[] {0, -1, 1, -2, 2}) {
                    Point center = new Point(x, centerY + shift, z);
                    int radiusX = random.nextInt(8, 11);
                    int radiusZ = random.nextInt(6, 9);
                    if (core.surfaceY() < center.y + 3 || !limestoneShell(center, radiusX, radiusZ, terrain)) continue;
                    int firstDirection = random.nextBoolean() ? 1 : -1;
                    for (int direction : new int[] {firstDirection, -firstDirection}) {
                        Station[] tunnel = karstEntrance(center, direction, terrain);
                        if (tunnel == null) continue;
                        Station entrance = tunnel[0];
                        Mouth kind = mouth(terrain, entrance);
                        if (kind == Mouth.INLAND_WATER) continue;
                        var builder = new Builder(typeId(Type.KARST, cellX, cellZ), Type.KARST,
                            entrance.point(), new Point(x, center.y - 2, z), null, waterTop(sea, kind));
                        for (int dx = -radiusX; dx <= radiusX; dx++) {
                            for (int dz = -radiusZ; dz <= radiusZ; dz++) {
                                int radiusY = chamberRadiusY(dx, dz, radiusX, radiusZ);
                                if (radiusY >= 0)
                                    builder.add(x + dx, z + dz, center.y - radiusY, center.y + radiusY, Part.CHAMBER);
                            }
                        }
                        builder.tunnel(tunnel, Part.GALLERY);
                        return builder.finish();
                    }
                }
            }
        }
        return null;
    }

    private static int chamberRadiusY(int dx, int dz, int radiusX, int radiusZ) {
        double side = dx * dx / (double) (radiusX * radiusX) + dz * dz / (double) (radiusZ * radiusZ);
        if (side > 1) return -1;
        // The low, gently domed roof fits the playable thickness of the continuous carbonate beds.
        return side <= .52 ? 2 : side <= .94 ? 1 : 0;
    }

    private static boolean limestoneShell(Point center, int rx, int rz, Terrain terrain) {
        for (int dx = -rx - 1; dx <= rx + 1; dx++) {
            for (int dz = -rz - 1; dz <= rz + 1; dz++) {
                int yRadius = chamberRadiusY(dx, dz, rx, rz);
                for (int side : new int[] {-1, 1}) {
                    yRadius = Math.max(yRadius, chamberRadiusY(dx + side, dz, rx, rz));
                    yRadius = Math.max(yRadius, chamberRadiusY(dx, dz + side, rx, rz));
                }
                if (yRadius < 0) continue;
                GeologyField.Column column = terrain.column(center.x + dx, center.z + dz);
                for (int y = center.y - yRadius - 1; y <= center.y + yRadius + 1; y++) {
                    if (column.sample(y).rock() != GeologyField.Rock.LIMESTONE) return false;
                }
            }
        }
        return true;
    }

    private static Station[] karstEntrance(Point center, int direction, Terrain terrain) {
        for (int length : new int[] {58, 64, 72}) {
            int startX = center.x - direction * length;
            int surface = terrain.column(startX, center.z).surfaceY();
            int targetY = center.y - 2;
            if (surface < targetY || surface - targetY > length - 16) continue;
            Station[] path = new Station[length + 1];
            for (int i = 0; i <= length; i++) {
                int y = downhill(surface, targetY, i, length - 13);
                path[i] = new Station(startX + direction * i, y, center.z, 3);
            }
            if (enclosed(path, terrain)) return path;
        }
        return null;
    }

    private static Network fissure(int cellX, int cellZ, int sea, Terrain terrain, SplittableRandom random) {
        int x0 = cellX * CELL_SIZE;
        int z0 = cellZ * CELL_SIZE;
        int baseZ = z0 + random.nextInt(64, 76);
        double slope = Math.clamp(terrain.faultSlope(x0 + 128, baseZ), -.36, .36);
        boolean reverse = random.nextBoolean();
        for (int attempt = 0; attempt < 6; attempt++) {
            int direction = reverse == (attempt % 2 == 0) ? 1 : -1;
            int baseX = direction == 1 ? x0 + 18 : x0 + CELL_SIZE - 19;
            int zShift = (attempt / 2) * (attempt % 2 == 0 ? 4 : -4);
            int startZ = faultZ(baseX - x0, baseZ + zShift, slope);
            int surface = terrain.column(baseX, startZ).surfaceY();
            int targetY = DEEP_FLOOR + random.nextInt(5);
            int length = 206;
            int descent = length - LOOP_END - 4;
            if (surface < targetY + 8 || surface - targetY > descent) continue;
            Station[] path = new Station[length + 1];
            for (int i = 0; i <= length; i++) {
                int x = baseX + i * direction;
                int z = faultZ(x - x0, baseZ + zShift, slope);
                int height = 4 + (int) Math.round(2 * Math.pow(Math.sin(i / 9.0), 2));
                if (i < 10) height = 3;
                path[i] = new Station(x, downhill(surface, targetY, i, descent), z, height);
            }
            if (!enclosed(path, terrain)) continue;
            Station entrance = path[0];
            Mouth kind = mouth(terrain, entrance);
            if (kind == Mouth.INLAND_WATER) continue;
            Station[] branch = new Station[LOOP_END - LOOP_START + 1];
            for (int i = 0; i < branch.length; i++) {
                Station main = path[length - LOOP_END + i];
                branch[i] = new Station(main.x, main.y, main.z + LOOP_OFFSET, 4);
            }
            if (!enclosed(branch, terrain, false)
                    || !crosscutEnclosed(path[length - LOOP_END], branch[0], terrain)
                    || !crosscutEnclosed(path[length - LOOP_START], branch[branch.length - 1], terrain)) continue;
            Station target = path[length - 1];
            var builder = new Builder(typeId(Type.FISSURE, cellX, cellZ), Type.FISSURE, entrance.point(),
                target.point(), branch[branch.length / 2].point(), waterTop(sea, kind));
            builder.tunnel(path, Part.FISSURE);
            builder.tunnel(branch, Part.RETURN);
            // Two narrow crosscuts join the parallel legs, leaving a continuous rib between them.
            builder.crosscut(path[length - LOOP_END], branch[0]);
            builder.crosscut(path[length - LOOP_START], branch[branch.length - 1]);
            return builder.finish();
        }
        return null;
    }

    private static int faultZ(int localX, int baseZ, double slope) {
        return baseZ + (int) Math.round(slope * (localX - 128) + 2 * Math.sin(localX / 17.0));
    }

    private static boolean crosscutEnclosed(Station main, Station branch, Terrain terrain) {
        for (int z = main.z + 2; z <= branch.z - 2; z++) {
            GeologyField.Column column = terrain.column(main.x, z);
            if (main.y <= column.bedrockTopY() + 2 || main.y + 3 > column.surfaceY()) return false;
        }
        return true;
    }

    private static int downhill(int head, int floor, int i, int length) {
        // Slightly steeper at the open end, then grades to a horizontal floor.
        int drop = head - floor;
        int early = Math.min(7, drop);
        if (i <= early) return head - i;
        return head - early - (drop - early) * Math.min(i - early, length - early) / (length - early);
    }

    private static boolean enclosed(Station[] path, Terrain terrain) {
        return enclosed(path, terrain, true);
    }

    private static boolean enclosed(Station[] path, Terrain terrain, boolean openMouth) {
        for (int i = 0; i < path.length; i++) {
            Station station = path[i];
            for (int dz = -1; dz <= 1; dz++) {
                GeologyField.Column column = terrain.column(station.x, station.z + dz);
                if (station.y <= column.bedrockTopY() + 2) return false;
                if (i <= 7 && openMouth) {
                    if (dz == 0 && station.y - 1 > column.surfaceY()) return false;
                } else if (station.y + station.height > column.surfaceY()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Mouth mouth(Terrain terrain, Station entrance) {
        return terrain.mouth(entrance.x, entrance.z, terrain.column(entrance.x, entrance.z).surfaceY());
    }

    private static int waterTop(int sea, Mouth mouth) {
        return mouth == Mouth.OCEAN ? sea - 1 : Integer.MIN_VALUE;
    }

    private static String typeId(Type type, int x, int z) { return type.id + "/" + x + "/" + z; }
    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    private static final class Builder {
        private final String id;
        private final Type type;
        private final Point mouth;
        private final Point target;
        private final Point returnPoint;
        private final int waterTop;
        private final Map<Long, List<Span>> columns = new HashMap<>();

        private Builder(String id, Type type, Point mouth, Point target, Point returnPoint, int waterTop) {
            this.id = id;
            this.type = type;
            this.mouth = mouth;
            this.target = target;
            this.returnPoint = returnPoint;
            this.waterTop = waterTop;
        }

        private void add(int x, int z, int floor, int ceiling, Part part) {
            columns.computeIfAbsent(key(x, z), unused -> new ArrayList<>(1)).add(new Span(floor, ceiling, part));
        }

        private void tunnel(Station[] stations, Part part) {
            for (Station station : stations) {
                for (int dz = -1; dz <= 1; dz++) {
                    add(station.x, station.z + dz, station.y,
                        station.y + station.height - 1 - Math.abs(dz), part);
                }
            }
        }

        private void crosscut(Station main, Station branch) {
            for (int dz = main.z + 2; dz <= branch.z - 2; dz++) {
                add(main.x, dz, main.y, main.y + 2, Part.RETURN);
            }
        }

        private Network finish() {
            columns.replaceAll((position, spans) -> List.copyOf(spans));
            return new Network(id, type, mouth, target, returnPoint, waterTop, true, Map.copyOf(columns));
        }
    }
}

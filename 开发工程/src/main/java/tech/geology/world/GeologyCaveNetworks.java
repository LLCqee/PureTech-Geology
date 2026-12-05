package tech.geology.world;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.Set;
import java.util.function.Predicate;
import tech.geology.world.GeologyCaves.Mouth;
import tech.geology.world.GeologyCaves.Network;
import tech.geology.world.GeologyCaves.Part;
import tech.geology.world.GeologyCaves.Point;
import tech.geology.world.GeologyCaves.Span;
import tech.geology.world.GeologyCaves.Terrain;
import tech.geology.world.GeologyCaves.Type;
import tech.geology.world.GeologyField.Column;
import tech.geology.world.GeologyField.Province;
import tech.geology.world.GeologyField.Rock;

/** Rule 5 cave networks. Room lobes, curved galleries and native cave noise are composed before carving. */
final class GeologyCaveNetworks {
    static final int CELL_SIZE = 128;
    private static final int MARGIN = 5;
    private static final int SHALLOW = 0;
    private static final int DRY = Integer.MIN_VALUE;
    private static final int[][] FACE_OFFSETS = {
        {-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}
    };

    private GeologyCaveNetworks() {}

    static Network plan(long seed, Type type, int cellX, int cellZ, int sea, Terrain terrain, int rules) {
        long position = (long) cellX * 0x9e3779b97f4a7c15L ^ (long) cellZ * 0xbf58476d1ce4e5b9L;
        var random = new SplittableRandom(seed ^ position ^ (type == Type.KARST ? 0x4b41525354L : 0x4652414354555245L));
        int minX = cellX * CELL_SIZE;
        int minZ = cellZ * CELL_SIZE;
        String id = (type == Type.KARST ? "karst/" : "fissure/") + cellX + "/" + cellZ;
        return type == Type.KARST
            ? karst(id, minX, minZ, sea, terrain, random, rules)
            : deep(id, minX, minZ, sea, terrain, random, rules >= 6);
    }

    private static Network karst(String id, int minX, int minZ, int sea, Terrain terrain, SplittableRandom random,
                                 int rules) {
        boolean expanded = rules >= 6;
        boolean grand = rules >= 7;
        for (int attempt = 0; attempt < 10; attempt++) {
            int x = minX + random.nextInt(25, CELL_SIZE - 25);
            int z = minZ + random.nextInt(25, CELL_SIZE - 25);
            var terrainColumn = terrain.column(x, z);
            if (terrainColumn.province() == Province.DEEP_OCEAN) continue;
            for (var bed : terrainColumn.beds()) {
                int lower = Math.max(terrainColumn.bottomY() + 7, bed.minY() + terrainColumn.offset());
                int upper = Math.min(terrainColumn.surfaceY() - 1,
                    (int) Math.min(Integer.MAX_VALUE, (long) bed.maxY() + terrainColumn.offset()));
                if (bed.rock() != Rock.LIMESTONE || upper - lower < 5) continue;
                int y = (lower + upper) / 2;
                var grid = new Grid(minX, minZ, terrainColumn.bottomY() + 7, true, terrain, expanded, grand);
                Point core = new Point(x, y, z);
                double angle = random.nextDouble(Math.TAU);
                double breadth = grand ? 1.72 : expanded ? 1.36 : 1;
                Point lobe = shifted(core, angle, 7 * breadth, 1, 1);
                Point side = shifted(core, angle, -6 * breadth, 2, -1);
                grid.ellipsoid(core.x(), core.y(), core.z(), 9.4, 4.1, 8.5, Part.CHAMBER);
                grid.ellipsoid(lobe.x(), lobe.y(), lobe.z(), 6.0, 3.3, 5.5, Part.CHAMBER);
                grid.ellipsoid(side.x(), side.y(), side.z(), 5.7, 2.9, 5.9, Part.CHAMBER);
                if (grand) {
                    Point vault = shifted(core, angle, 4, -11, 4);
                    Point lowerHall = shifted(core, angle, -8, 6, -5);
                    grid.ellipsoid(vault.x(), vault.y(), vault.z(), 6.0, 3.2, 6.8, Part.CHAMBER);
                    grid.ellipsoid(lowerHall.x(), lowerHall.y(), lowerHall.z(), 5.4, 3.1, 5.0, Part.CHAMBER);
                }

                Point bend = shifted(core, angle, -8 * breadth, 12 * breadth, -1);
                Point end = shifted(core, angle, -18 * breadth, 10 * breadth, random.nextInt(-3, 5));
                grid.gallery(core, bend, 2.2, 2.4, 1.5, Part.GALLERY);
                grid.gallery(bend, end, 1.8, 2.0, -1.9, Part.GALLERY);
                grid.ellipsoid(end.x(), end.y(), end.z(), 3.7, 2.6, 3.2, Part.GALLERY);
                Point branch = shifted(core, angle, 5 * breadth, -14 * breadth, random.nextInt(-3, 3));
                grid.gallery(lobe, branch, 2.1, 2.1, 2.4, Part.GALLERY);
                grid.ellipsoid(branch.x(), branch.y(), branch.z(), 3.8, 2.8, 3.8, Part.GALLERY);

                // Dissolution follows the connected soluble bed. A cutoff can remove a lobe or a branch.
                grid.keepConnected(core);
                if (!grid.hasBroadRoom() || expanded && !grid.majorityLimestone()) continue;
                Opening outlet = grid.opening(sea);
                Point start = outlet == null ? grid.floorNear(bend) : outlet.point;
                if (expanded && start == null) start = grid.floorNear(side);
                Point goal = grid.floorNear(core);
                if (start == null || goal == null) continue;
                int pool = terrainColumn.province() == Province.SHELF && terrainColumn.surfaceY() < sea - 2
                    && random.nextInt(3) == 0 ? goal.y() + 1 : DRY;
                if (outlet == null && pool == DRY) {
                    goal = grid.floorNear(core, grid.walkFrom(start)::contains);
                    if (goal == null) continue;
                }
                return grid.finish(id, Type.KARST, start, goal, null, outlet, pool);
            }
        }
        return null;
    }

    private static Network deep(String id, int minX, int minZ, int sea, Terrain terrain, SplittableRandom random,
                               boolean expanded) {
        int x = minX + 64 + random.nextInt(-11, 12);
        int z = minZ + 64 + random.nextInt(-11, 12);
        var terrainColumn = terrain.column(x, z);
        Profile profile = Profile.forColumn(terrainColumn);
        if (random.nextDouble() >= profile.frequency) return null;
        int bottom = Math.max(-56, terrainColumn.bottomY() + 7);
        if (bottom > -42) return null;
        for (int attempt = 0; attempt < (expanded ? 8 : 5); attempt++) {
            double angle = Math.atan(terrain.faultSlope(x, z)) + random.nextDouble(-.85, .85);
            if (random.nextBoolean()) angle += Math.PI;
            Point upper = new Point(x, profile.roof + random.nextInt(-3, 4), z);
            double sidedness = random.nextBoolean() ? 1 : -1;
            double breadth = expanded ? 1.20 : 1;
            var layout = new Layout(upper, angle, profile.along * breadth, sidedness * profile.across * breadth, bottom + 5);
            Point start = layout.at(-33, -8, 0);
            Point first = layout.varied(-24, 7, -4, random);
            Point fork = layout.varied(-9, 13, -13, random);
            Point middle = layout.varied(8, 13, -22, random);
            Point lower = layout.varied(22, 17, -29, random);
            Point goal = layout.at(32, 1, Math.max(bottom + 5, profile.deepest) - upper.y());
            Point turn = layout.varied(-2, -7, -17, random);
            Point branch = layout.varied(14, -13, -23, random);
            Point ramp = layout.varied(28, -11, -29, random);

            var grid = new Grid(minX, minZ, bottom, false, terrain, expanded, false);
            var main = List.of(start, first, fork, middle, lower, goal);
            grid.path(main, random, Part.FISSURE);
            grid.path(List.of(fork, turn, branch, ramp, goal), random, Part.RETURN);
            Point blind = layout.at(9, 29, -25);
            grid.gallery(middle, blind, 1.6, 2.5, 3.1, Part.FISSURE);
            double pocketScale = .52 + profile.along * .48;
            for (Point node : main) grid.pocket(node, random, pocketScale);
            for (Point node : List.of(turn, branch, ramp, blind)) grid.pocket(node, random, pocketScale);

            if (expanded) connectBasalContact(grid, minX, minZ, bottom, terrain, lower, goal, branch);

            if (random.nextDouble() < profile.upperBranchChance) {
                Point shelf = layout.at(-26, -21, 12);
                Point cleft = layout.at(-35, -30, Math.max(16, profile.branchRise / 2));
                Point recess = layout.at(-23, -39, Math.max(19, profile.branchRise * 3 / 4));
                Point end = layout.at(-11, -32, profile.branchRise + random.nextInt(-5, 6));
                grid.gallery(start, shelf, 2.1, 2.7, -1.5, Part.FISSURE);
                grid.gallery(shelf, cleft, 1.9, 2.9, 2.4, Part.FISSURE);
                grid.gallery(cleft, recess, 2.4, 3.1, -2.6, Part.FISSURE);
                grid.gallery(recess, end, 1.8, 2.4, 2.9, Part.FISSURE);
                grid.ellipsoid(cleft.x(), cleft.y(), cleft.z(), 3.2, 4.0, 3.8, Part.POCKET);
                grid.ellipsoid(recess.x(), recess.y(), recess.z(), 3.5, 3.4, 3.4, Part.POCKET);
            }

            grid.pierceBroadIntersections();
            grid.keepConnected(fork);
            Point bottomPoint = grid.floorNear(goal);
            Point returnPoint = grid.floorNear(branch);
            Opening outlet = grid.opening(sea);
            Point startPoint = outlet == null ? grid.floorNear(start) : outlet.point;
            if (startPoint == null || bottomPoint == null || returnPoint == null || grid.hasBroadRoom()) continue;
            int localWater = random.nextDouble() < profile.poolChance ? bottomPoint.y() + 2 : DRY;
            if (outlet == null && localWater == DRY) {
                Set<Point> feet = grid.walkFrom(startPoint);
                bottomPoint = grid.floorNear(goal, point -> point.y() < -40 && feet.contains(point));
                returnPoint = grid.floorNear(branch, feet::contains);
                if (bottomPoint == null || returnPoint == null) continue;
            }
            return grid.finish(id, Type.FISSURE, startPoint, bottomPoint, returnPoint, outlet, localWater);
        }
        return null;
    }

    private static Point shifted(Point base, double angle, double along, double across, int dy) {
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        return new Point(base.x() + (int) Math.round(along * cos - across * sin), base.y() + dy,
            base.z() + (int) Math.round(along * sin + across * cos));
    }

    private static void connectBasalContact(Grid grid, int minX, int minZ, int bottom, Terrain terrain, Point... routes) {
        Point bestSite = null;
        Point bestRoute = null;
        double minDistance = 44;
        for (GeologyField.Body body : terrain.nearbyIntrusions()) {
            for (int x = minX + 12; x < minX + CELL_SIZE - 12; x += 5) {
                for (int z = minZ + 12; z < minZ + CELL_SIZE - 12; z += 5) {
                    if (Math.abs(body.along(x, z)) > .50 || Math.abs(body.across(x, z)) > .18) continue;
                    int base = body.intrusionBase(x, z);
                    if (base < bottom + 5 || base > -29) continue;
                    for (Point route : routes) {
                        double distance = Math.hypot(Math.hypot(route.x() - x, route.z() - z), 1.4 * (route.y() - base + 2));
                        if (distance >= minDistance) continue;
                        if (!terrain.column(x, z).sample(base + 2).object().equals(body.id())) continue;
                        minDistance = distance;
                        bestSite = new Point(x, base - 2, z);
                        bestRoute = route;
                    }
                }
            }
        }
        if (bestSite == null) return;
        grid.gallery(bestRoute, bestSite, 1.55, 2.25, 2.7, Part.FISSURE);
        grid.ellipsoid(bestSite.x(), bestSite.y(), bestSite.z(), 3.4, 2.5, 3.2, Part.POCKET);
    }

    private record Opening(Point point, int waterTop) {}

    private record Layout(Point upper, double angle, double along, double across, int floor) {
        Point at(double u, double v, int dy) {
            return shifted(upper, angle, u * along, v * across, Math.max(dy, floor - upper.y()));
        }

        Point varied(double u, double v, int dy, SplittableRandom random) {
            return at(u + random.nextDouble(-2.8, 2.8), v + random.nextDouble(-3.5, 3.5), dy + random.nextInt(-2, 3));
        }
    }

    private record Profile(double along, double across, int roof, int deepest, double frequency,
                           double upperBranchChance, int branchRise, double poolChance) {
        static Profile forColumn(Column column) {
            if (column.province() != Province.DEEP_OCEAN && !column.sample(-20).object().isEmpty()) {
                return new Profile(1.03, .77, -9, -50, .95, .38, 37, .18);
            }
            return switch (column.province()) {
                case BASIN -> new Profile(.82, .88, -18, -49, .70, .17, 23, .24);
                case UPLIFT -> new Profile(1, .88, -11, -50, .95, .53, 40, .13);
                case SHELF -> new Profile(.86, .83, -14, -48, .84, .60, 63, .53);
                case SLOPE -> new Profile(.75, .76, -15, -47, .71, .58, 62, .56);
                case DEEP_OCEAN -> new Profile(.60, .62, -16, -45, .51, .46, 61, .68);
            };
        }
    }

    private static final class Grid {
        private final int minX;
        private final int minZ;
        private final int lowerY;
        private final boolean soluble;
        private final Terrain terrain;
        private final boolean expanded;
        private final boolean grand;
        private final Map<Long, NavigableMap<Integer, Part>> columns = new HashMap<>();

        Grid(int minX, int minZ, int lowerY, boolean soluble, Terrain terrain, boolean expanded, boolean grand) {
            this.minX = minX;
            this.minZ = minZ;
            this.lowerY = lowerY;
            this.soluble = soluble;
            this.terrain = terrain;
            this.expanded = expanded;
            this.grand = grand;
        }

        private void path(List<Point> points, SplittableRandom random, Part part) {
            for (int i = 1; i < points.size(); i++) {
                gallery(points.get(i - 1), points.get(i), random.nextDouble(1.7, 2.55),
                    random.nextDouble(2.05, 3.05), random.nextDouble(-4.8, 4.8), part);
            }
        }

        private void pocket(Point core, SplittableRandom random, double scale) {
            ellipsoid(core.x(), core.y(), core.z(), random.nextDouble(3.9, 5.0) * scale,
                random.nextDouble(3.0, 4.5), random.nextDouble(3.7, 4.9) * scale, Part.POCKET);
            ellipsoid(core.x() + random.nextDouble(-2.2, 2.2), core.y() + random.nextDouble(-1.2, 1.8),
                core.z() + random.nextDouble(-2.2, 2.2), 2.8, 2.8, 3.0, Part.POCKET);
        }

        private void gallery(Point a, Point b, double radius, double tall, double bend, Part part) {
            double dx = b.x() - a.x();
            double dz = b.z() - a.z();
            int dy = b.y() - a.y();
            double horizontal = Math.hypot(dx, dz);
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(horizontal + Math.abs(bend), dy)));
            for (int i = 0; i <= steps; i++) {
                double t = i / (double) steps;
                double curve = Math.sin(Math.PI * t) * bend / Math.max(1, horizontal);
                double y = a.y() + dy * t + .85 * Math.sin(Math.TAU * t) * Math.signum(bend);
                double width = radius + .40 * Math.sin(Math.PI * t * 3);
                ellipsoid(a.x() + dx * t - dz * curve, y, a.z() + dz * t + dx * curve,
                    width, tall - .2 * Math.cos(Math.TAU * t), width, part);
            }
        }

        private void ellipsoid(double cx, double cy, double cz, double rx, double ry, double rz, Part part) {
            if (expanded) {
                double horizontal = soluble ? 1.42 : 1.12;
                rx *= horizontal;
                rz *= horizontal;
                ry *= soluble ? 1.52 : 1.16;
            }
            if (grand && part == Part.CHAMBER) {
                rx *= 1.56;
                rz *= 1.56;
                ry *= 1.82;
            }
            for (int x = Math.max(minX + MARGIN, (int) Math.floor(cx - rx - 1));
                 x <= Math.min(minX + CELL_SIZE - MARGIN - 1, (int) Math.ceil(cx + rx + 1)); x++) {
                for (int z = Math.max(minZ + MARGIN, (int) Math.floor(cz - rz - 1));
                     z <= Math.min(minZ + CELL_SIZE - MARGIN - 1, (int) Math.ceil(cz + rz + 1)); z++) {
                    double side = square((x - cx) / rx) + square((z - cz) / rz);
                    if (side > 1.24) continue;
                    for (int y = Math.max(lowerY, (int) Math.floor(cy - ry - 1)); y <= Math.ceil(cy + ry + 1); y++) {
                        double distance = side + square((y - cy) / ry);
                        if (distance > 1.24 || distance > .74 && distance > 1 + terrain.caveNoise(x, y, z)) continue;
                        if (soluble && !solubleAt(x, y, z, part)) continue;
                        if (!soluble && y >= SHALLOW && !shallowFractureAt(x, y, z)) continue;
                        columns.computeIfAbsent(key(x, z), unused -> new TreeMap<>())
                            .merge(y, part, (prior, next) -> next == Part.CHAMBER || next == Part.POCKET ? next : prior);
                    }
                }
            }
        }

        private boolean solubleAt(int x, int y, int z, Part part) {
            var column = terrain.column(x, z);
            if (column.province() == Province.DEEP_OCEAN) return false;
            Rock rock = column.sample(y).rock();
            if (expanded) {
                if (rock == Rock.LIMESTONE) return true;
                if (rock != Rock.SHALE && rock != Rock.SANDSTONE) return false;
                for (int distance = 1; distance <= 3; distance++) {
                    if (column.sample(y - distance).rock() == Rock.LIMESTONE
                            || column.sample(y + distance).rock() == Rock.LIMESTONE) return true;
                }
                return false;
            }
            if (rock != Rock.LIMESTONE) return false;
            if (part != Part.CHAMBER) return true;
            for (int[] d : FACE_OFFSETS) {
                if (terrain.column(x + d[0], z + d[2]).sample(y + d[1]).rock() != Rock.LIMESTONE) return false;
            }
            return true;
        }

        private boolean shallowFractureAt(int x, int y, int z) {
            Column column = terrain.column(x, z);
            if (column.sample(y).rock() == Rock.AIR) return false;
            if (expanded) {
                for (int dy = -4; dy <= 4; dy++) if (column.sample(y + dy).rock() == Rock.LIMESTONE) return false;
            }
            for (int[] d : FACE_OFFSETS) {
                if (terrain.column(x + d[0], z + d[2]).sample(y + d[1]).rock() == Rock.LIMESTONE) return false;
            }
            return column.sample(y).rock() != Rock.LIMESTONE;
        }

        private boolean majorityLimestone() {
            int limestone = 0;
            int chamber = 0;
            for (var entry : columns.entrySet()) {
                Column column = terrain.column(x(entry.getKey()), z(entry.getKey()));
                for (var voxel : entry.getValue().entrySet()) {
                    if (voxel.getValue() != Part.CHAMBER) continue;
                    chamber++;
                    if (column.sample(voxel.getKey()).rock() == Rock.LIMESTONE) limestone++;
                }
            }
            return chamber > 0 && limestone * 100 >= chamber * 57;
        }

        private boolean contains(Point p) {
            var col = columns.get(key(p.x(), p.z()));
            return col != null && col.containsKey(p.y());
        }

        private void keepConnected(Point core) {
            var seen = new HashSet<Point>();
            var queue = new ArrayDeque<Point>();
            if (contains(core)) {
                queue.add(core);
                seen.add(core);
            }
            while (!queue.isEmpty()) {
                Point p = queue.removeFirst();
                for (int[] d : FACE_OFFSETS) {
                    var next = new Point(p.x() + d[0], p.y() + d[1], p.z() + d[2]);
                    if (contains(next) && seen.add(next)) queue.add(next);
                }
            }
            for (var entry : columns.entrySet()) {
                int x = x(entry.getKey());
                int z = z(entry.getKey());
                entry.getValue().keySet().removeIf(y -> !seen.contains(new Point(x, y, z)));
            }
            columns.values().removeIf(Map::isEmpty);
        }

        private int width(int x, int y, int z, int dx, int dz) {
            int count = 1;
            for (int dir : new int[] {-1, 1}) {
                for (int i = dir; contains(new Point(x + dx * i, y, z + dz * i)); i += dir) count++;
            }
            return count;
        }

        private boolean broad(int x, int y, int z) {
            int limit = expanded && !soluble ? 14 : 12;
            return width(x, y, z, 1, 0) > limit && width(x, y, z, 0, 1) > limit;
        }

        private boolean hasBroadRoom() {
            for (var entry : columns.entrySet()) {
                int x = x(entry.getKey());
                int z = z(entry.getKey());
                for (int y : entry.getValue().keySet()) if (broad(x, y, z)) return true;
            }
            return false;
        }

        private void pierceBroadIntersections() {
            var pillars = new ArrayList<Long>();
            for (var entry : columns.entrySet()) {
                int x = x(entry.getKey());
                int z = z(entry.getKey());
                if (Math.floorMod(x, 4) != 0 || Math.floorMod(z, 4) != 0) continue;
                for (int y : entry.getValue().keySet()) {
                    if (!broad(x, y, z)) continue;
                    pillars.add(entry.getKey());
                    break;
                }
            }
            for (long key : pillars) columns.remove(key);
        }

        private Point floorNear(Point p) {
            return floorNear(p, point -> true);
        }

        private Point floorNear(Point p, Predicate<Point> available) {
            Point best = null;
            int distance = Integer.MAX_VALUE;
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    var column = columns.get(key(p.x() + dx, p.z() + dz));
                    if (column == null) continue;
                    for (int y : column.keySet()) {
                        if (column.containsKey(y - 1) || !column.containsKey(y + 1)) continue;
                        int diff = 2 * (dx * dx + dz * dz) + Math.abs(y - p.y());
                        if (diff >= distance) continue;
                        Point point = new Point(p.x() + dx, y, p.z() + dz);
                        if (!available.test(point)) continue;
                        best = point;
                        distance = diff;
                    }
                }
            }
            return best;
        }

        private Set<Point> walkFrom(Point start) {
            var visited = new HashSet<Point>();
            var queue = new ArrayDeque<Point>();
            queue.add(start);
            visited.add(start);
            while (!queue.isEmpty()) {
                Point current = queue.removeFirst();
                for (int[] d : FACE_OFFSETS) {
                    if (d[1] != 0) continue;
                    int x = current.x() + d[0];
                    int z = current.z() + d[2];
                    for (int dy = -1; dy <= 1; dy++) {
                        int y = current.y() + dy;
                        Point next = new Point(x, y, z);
                        if (contains(new Point(x, y - 1, z)) || !contains(next)
                                || !contains(new Point(x, y + 1, z)) || !visited.add(next)) continue;
                        queue.add(next);
                    }
                }
            }
            return visited;
        }

        private Opening opening(int sea) {
            Opening highest = null;
            for (var entry : columns.entrySet()) {
                if (entry.getValue().lastKey() < 18) continue;
                int x = x(entry.getKey());
                int z = z(entry.getKey());
                int surface = terrain.column(x, z).surfaceY();
                if (!entry.getValue().containsKey(surface)) continue;
                Mouth mouth = terrain.mouth(x, z, surface);
                if (mouth == Mouth.INLAND_WATER) continue;
                Point p = new Point(x, surface, z);
                int waterTop = mouth == Mouth.OCEAN ? sea - 1 : DRY;
                if (highest == null || waterTop > highest.waterTop || waterTop == highest.waterTop && p.y() > highest.point.y())
                    highest = new Opening(p, waterTop);
            }
            return highest;
        }

        private Network finish(String id, Type type, Point start, Point goal, Point returning, Opening outlet, int pool) {
            var spans = new HashMap<Long, List<Span>>();
            for (var entry : columns.entrySet()) {
                var runs = new ArrayList<Span>();
                int low = 0;
                int high = 0;
                Part part = null;
                for (var voxel : entry.getValue().entrySet()) {
                    int y = voxel.getKey();
                    if (part != voxel.getValue() || y != high + 1) {
                        if (part != null) runs.add(new Span(low, high, part));
                        part = voxel.getValue();
                        low = y;
                    }
                    high = y;
                }
                runs.add(new Span(low, high, part));
                spans.put(entry.getKey(), List.copyOf(runs));
            }
            return new Network(id, type, start, goal, returning, outlet == null ? pool : outlet.waterTop,
                outlet != null, Map.copyOf(spans));
        }
    }

    private static double square(double x) { return x * x; }
    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }
    private static int x(long key) { return (int) (key >> 32); }
    private static int z(long key) { return (int) key; }
}

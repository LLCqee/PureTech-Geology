package tech.geology.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import tech.geology.world.GeologyField.Bed;
import tech.geology.world.GeologyField.Body;
import tech.geology.world.GeologyField.Column;
import tech.geology.world.GeologyField.Province;
import tech.geology.world.GeologyField.Rock;
import tech.geology.world.GeologyField.Sample;

/** Stable, bounded ore bodies and their host tests. Does not read or generate neighboring chunks. */
public final class GeologyDeposits {
    private static final int CELL = 128;
    private static final int REACH = 108;

    public enum Family {
        NICKEL, URANIUM, REDSTONE, LEAD_ZINC, COPPER, COAL, IRON;

        public String id() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
    }

    public enum Mineral {
        LIGNITE, BITUMINOUS_COAL, HEMATITE, MAGNETITE, CHALCOPYRITE, PYRITE,
        SPHALERITE, GALENA, QUARTZ_BLOCK, VEIN_QUARTZ, REDSTONE_SANDSTONE, URANINITE, PENTLANDITE;

        public String blockId() {
            return (this == QUARTZ_BLOCK ? "minecraft:" : "tech_geology:") + name().toLowerCase(Locale.ROOT);
        }
    }

    public record Placement(Family family, Mineral mineral, String bodyId) {}

    public record Target(Family family, String id, long key, int x, int z, double alongRadius,
                         double acrossRadius, double slope, Body structure) {
        double along(int x, int z) {
            return ((x - this.x) + slope * (z - this.z)) / Math.hypot(1, slope);
        }

        double across(int x, int z) {
            return ((z - this.z) - slope * (x - this.x)) / Math.hypot(1, slope);
        }

        boolean intersects(int minX, int minZ, int maxX, int maxZ) {
            if (structure != null) return structure.intersects(minX - 14, -64, minZ - 14, maxX + 14, 72, maxZ + 14);
            double reach = 1.14 * Math.hypot(alongRadius, acrossRadius);
            return x + reach >= minX && x - reach <= maxX && z + reach >= minZ && z - reach <= maxZ;
        }
    }

    private final long seed;
    private final boolean richer;

    public GeologyDeposits(long seed) {
        this(seed, false);
    }

    public GeologyDeposits(long seed, boolean richer) {
        this.seed = seed;
        this.richer = richer;
    }

    public List<Target> candidates(GeologyField field, int minX, int minZ, int maxX, int maxZ) {
        var targets = new ArrayList<Target>();
        for (int cx = Math.floorDiv(minX - REACH, CELL); cx <= Math.floorDiv(maxX + REACH, CELL); cx++) {
            for (int cz = Math.floorDiv(minZ - REACH, CELL); cz <= Math.floorDiv(maxZ + REACH, CELL); cz++) {
                for (Family family : List.of(Family.COAL, Family.IRON, Family.REDSTONE, Family.URANIUM)) {
                    long key = mix(seed ^ stream(family) ^ (long) cx * 0x6a09e667f3bcc909L ^ (long) cz * 0x9e3779b97f4a7c15L);
                    var random = new SplittableRandom(key);
                    int x = cx * CELL + random.nextInt(12, 116);
                    int z = cz * CELL + random.nextInt(12, 116);
                    double width = random.nextDouble(38, 63);
                    double depth = random.nextDouble(16, 34);
                    if (richer) {
                        width *= family == Family.URANIUM ? 1.14 : 1.24;
                        depth *= family == Family.URANIUM ? 1.23 : 1.35;
                    }
                    Target target = new Target(family, family.id() + "/" + cx + "/" + cz, key, x, z,
                        width, depth, random.nextDouble(-1, 1), null);
                    if (target.intersects(minX, minZ, maxX, maxZ)) targets.add(target);
                }
            }
        }
        for (Body body : field.candidates(minX - 14, -64, minZ - 14, maxX + 14, 72, maxZ + 14)) {
            if (body.kind() == GeologyField.Kind.FAULT) {
                addStructure(targets, Family.LEAD_ZINC, body);
            } else {
                addStructure(targets, Family.NICKEL, body);
                addStructure(targets, Family.COPPER, body);
            }
        }
        targets.sort(Comparator.comparing(Target::family).thenComparing(Target::id));
        return List.copyOf(targets);
    }

    private void addStructure(List<Target> targets, Family family, Body body) {
        long key = mix(seed ^ stream(family) ^ (long) body.x() * 0x94d049bb133111ebL
            ^ (long) body.z() * 0xbf58476d1ce4e5b9L);
        targets.add(new Target(family, family.id() + "/" + body.id(), key, body.x(), body.z(),
            body.radiusX(), body.radiusZ(), body.slope(), body));
    }

    public Placement at(List<Target> targets, Column column, int y, Sample host, boolean redstone, boolean uranium) {
        if (y <= column.bedrockTopY() || y > column.surfaceY() || y > 75
                || host.rock() == Rock.PEAT || host.rock() == Rock.SEDIMENT || host.rock() == Rock.WEATHERED
                || host.rock() == Rock.AIR) return null;
        for (Target target : targets) {
            Mineral mineral = material(target, column, y, host);
            if (mineral == null) continue;
            // A disabled target still owns collisions so the other deposit does not move or expand.
            if (target.family == Family.REDSTONE && !redstone || target.family == Family.URANIUM && !uranium) return null;
            return new Placement(target.family, mineral, target.id);
        }
        return null;
    }

    private Mineral material(Target t, Column c, int y, Sample host) {
        return switch (t.family) {
            case COAL, IRON, REDSTONE, URANIUM -> sediment(t, c, y, host);
            case LEAD_ZINC -> vein(t, c, y, host);
            case COPPER -> contact(t, c, y, host);
            case NICKEL -> basal(t, c, y, host);
        };
    }

    private Mineral sediment(Target t, Column c, int y, Sample host) {
        if (c.province() == Province.DEEP_OCEAN || c.province() == Province.SLOPE) return null;
        int x = c.x();
        int z = c.z();
        double u = t.along(x, z);
        double v = t.across(x, z);
        double longitudinal = u / t.alongRadius;
        double radius = square(longitudinal) + square(v / t.acrossRadius);
        double edge = 1 + .17 * Math.sin(u / 12 + phase(t.key)) + .09 * Math.cos(v / 7);
        if (radius > edge) return null;
        double grade = fraction(mix(t.key ^ (long) x * 73428767L ^ (long) y * 912931L ^ (long) z * 1376312589L));
        int beforeFault = y - c.offset();
        if (t.family == Family.COAL) {
            if (host.rock() != Rock.SHALE || !host.layer().equals("lower-shale")) return null;
            Bed bed = bed(c, host.layer());
            if (bed == null || c.province() != Province.BASIN && (c.province() != Province.UPLIFT
                    || bed.maxY() - bed.minY() < 6)) return null;
            int floor = bed.minY() + 1 + (int) Math.round(.7 * Math.sin(u / 15 + v / 18));
            int depth = beforeFault - floor;
            int thickness = radius < .55 ? (richer ? 5 : 3) : (richer ? 3 : 2);
            if (depth < 0 || depth > thickness) return null;
            // The parting is a bed in the central seam, with local pinch-outs at its margins.
            if (depth == 1 && Math.sin(u / 15 + phase(t.key)) + Math.cos(v / 13) > -.45) return null;
            if (radius > .77 && grade > (richer ? .93 : .86)) return null;
            return y < 23 || (t.key & 3) == 0 ? Mineral.BITUMINOUS_COAL : Mineral.LIGNITE;
        }
        if (t.family == Family.IRON) {
            if (host.rock() != Rock.SILTSTONE || !host.layer().equals("upper-silt")) return null;
            Bed bed = bed(c, host.layer());
            if (bed == null) return null;
            int band = bed.minY() + 1 + (int) Math.round(.6 * Math.sin(u / 14 + phase(t.key)));
            int thickness = (radius < .48 ? 2 : 1) + (richer ? 1 : 0);
            if (beforeFault < band || beforeFault > band + thickness) return null;
            return grade < (richer ? .92 : .80) - .24 * radius ? Mineral.HEMATITE : null;
        }
        if (host.rock() != Rock.SANDSTONE || y < 4 || y > 62) return null;
        Bed bed = bed(c, host.layer());
        if (bed == null || bed.minY() > beforeFault) return null;
        double front = 7 * Math.sin(u / 15 + phase(t.key)) + 2.8 * Math.sin(u / 5.5);
        double distance = Math.abs(v - front);
        if (distance > t.acrossRadius * ((richer ? .34 : .28) + .13 * Math.sin(u / 17 + phase(t.key)))) return null;
        int horizon = bed.minY() + 1 + (int) Math.round(1.4 * Math.sin(u / 15 + phase(t.key)));
        int thickness = (t.family == Family.REDSTONE ? 2 : 1) + (richer ? 1 : 0);
        if (beforeFault < horizon || beforeFault > horizon + thickness) return null;
        if (t.family == Family.REDSTONE) return grade < (richer ? .87 : .76) - radius * .29 ? Mineral.REDSTONE_SANDSTONE : null;
        return grade < (richer ? .62 : .55) - radius * .25 ? Mineral.URANINITE : null;
    }

    private static Bed bed(Column c, String layer) {
        for (Bed bed : c.beds()) if (bed.id().equals(layer)) return bed;
        return null;
    }

    private Mineral vein(Target t, Column c, int y, Sample host) {
        if (host.rock() != Rock.LIMESTONE && host.rock() != Rock.SHALE
                && host.rock() != Rock.SANDSTONE && host.rock() != Rock.GNEISS) return null;
        double u = t.structure.along(c.x(), c.z());
        if (Math.abs(u) > .85 || y < -37 || y > 49) return null;
        double phase = phase(t.key);
        double cross = t.structure.across(c.x(), c.z()) * t.structure.radiusZ();
        double main = 4.2 * Math.sin(u * 8 + phase) + .23 * (y - 10);
        double distance = Math.abs(cross - main);
        double branch = main + Math.max(0, u + .29) * 13 - .12 * (y - 12);
        if (u > -.37 && u < .60) distance = Math.min(distance, Math.abs(cross - branch) * 1.31);
        double width = (richer ? 1.12 : .76) + (richer ? 1.13 : .82) * square(Math.sin(u * 10 + phase));
        if (distance > width || Math.abs(y - (13 + 13 * Math.sin(u * 3 + phase))) > 37 - 12 * Math.abs(u)) return null;
        double band = Math.sin(u * 16 + phase) + .62 * Math.sin(y / 5.7 + u * 4);
        if (band > (richer ? .36 : .53)) return Mineral.SPHALERITE;
        if (band < (richer ? -.32 : -.48)) return Mineral.GALENA;
        return richer ? Mineral.VEIN_QUARTZ : Mineral.QUARTZ_BLOCK;
    }

    private Mineral contact(Target t, Column c, int y, Sample host) {
        if (host.rock() != Rock.GRANITE && host.rock() != Rock.GNEISS && host.rock() != Rock.GABBRO) return null;
        Body body = t.structure;
        double along = body.along(c.x(), c.z());
        double across = body.across(c.x(), c.z());
        double radius = square(along) + square(across);
        if (radius > .82 || y < -35) return null;
        int top = 2 * body.centerY() - body.intrusionBase(c.x(), c.z());
        int relative = y - top;
        if (relative < (richer ? -7 : -5) || relative > (richer ? 22 : 19)) return null;
        double phase = phase(t.key);
        double shell = square((along - .23 * Math.sin(phase)) / (richer ? .84 : .76))
            + square((across - .2 * Math.cos(phase)) / (richer ? .76 : .68)) + square((relative - 4) / (richer ? 20.0 : 17.0));
        if (shell > 1.0 + .17 * Math.sin(along * 17 + across * 6)) return null;
        double veins = Math.abs(Math.sin(along * 41 + y * .28 + phase))
            + .62 * Math.abs(Math.cos(across * 49 - y * .19));
        double grade = fraction(mix(t.key ^ (long) c.x() * 3647321 ^ (long) y * 2909 ^ (long) c.z() * 12731));
        if (relative <= 4 && shell < .58 && grade < (richer ? .23 : .16) && host.rock() == Rock.GABBRO) return Mineral.MAGNETITE;
        if (veins < (richer ? .81 : .65) || shell < .47 && grade < (richer ? .41 : .27)) return Mineral.CHALCOPYRITE;
        return grade < (richer ? .20 : .14) ? Mineral.PYRITE : null;
    }

    private Mineral basal(Target t, Column c, int y, Sample host) {
        if (y > -28 || host.rock() != Rock.GABBRO || !host.object().equals(t.structure.id())) return null;
        Body body = t.structure;
        double along = body.along(c.x(), c.z());
        double across = body.across(c.x(), c.z());
        double phase = phase(t.key);
        double trough = Math.abs(across - .21 * Math.sin(along * 9 + phase));
        double ellipse = square(along / (richer ? .79 : .69)) + square(trough / (richer ? .49 : .41));
        int height = y - body.intrusionBase(c.x(), c.z());
        if (height < 0 || height > 2 + (int) ((richer ? 5 : 3) * (1 - ellipse)) || ellipse > 1) return null;
        double material = Math.sin(along * 11 + across * 8 + phase) + .39 * Math.sin(y * 1.1);
        if (material > .04) return Mineral.PENTLANDITE;
        return material < -.15 ? Mineral.CHALCOPYRITE : Mineral.PYRITE;
    }

    private static long stream(Family family) {
        return switch (family) {
            case COAL -> 0x434f414cL;
            case IRON -> 0x49524f4eL;
            case REDSTONE -> 0x52454453544f4e45L;
            case URANIUM -> 0x5552414e49554dL;
            case LEAD_ZINC -> 0x50425a4eL;
            case COPPER -> 0x434f50504552L;
            case NICKEL -> 0x4e49434b454cL;
        };
    }

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private static double fraction(long value) { return (value >>> 11) * 0x1.0p-53; }
    private static double phase(long value) { return fraction(value) * Math.TAU; }
    private static double square(double value) { return value * value; }
}

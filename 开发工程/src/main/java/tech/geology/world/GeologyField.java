package tech.geology.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Pure world-coordinate model. Callers supply the original terrain and shallow climate inputs. */
public final class GeologyField {
    public static final int REGION_SIZE = 512;
    private static final int OBJECT_REACH = 192;
    private static final long RELIEF = 0x3fdbd90fL;
    private static final long FOLD = 0xb4118519L;
    private static final long FAULTS = 0x4088d2e5L;
    private static final long INTRUSIONS = 0x66e8f04bL;
    private static final long WEATHERING = 0x65c436aaL;
    private static final long CONTACTS = 0x13c72ba1L;
    private final long seed;
    private final int version;

    public GeologyField(long seed, int version) {
        this.version = version;
        this.seed = mix(seed ^ (long) Math.min(version, 2) * 0x9e3779b97f4a7c15L);
    }

    public enum Province { BASIN, UPLIFT, SHELF, SLOPE, DEEP_OCEAN }
    public enum Cover { DEFAULT, WETLAND, WARM_WET, ARID, MOUNTAIN, MARINE }
    public enum Rock {
        AIR, BEDROCK, PEAT, SEDIMENT, SANDSTONE, SILTSTONE, SHALE, LIMESTONE, CONGLOMERATE,
        GRANITE, GNEISS, GABBRO, BASALT, WEATHERED
    }
    public enum Kind { FAULT, INTRUSION }

    public record Region(int x, int z, List<Body> bodies) {}

    public record Body(String id, Kind kind, int x, int z, int radiusX, int radiusZ,
                       int centerY, int height, double slope, int throwY) {
        public boolean intersects(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            double inverse = 1 / (1 + slope * slope);
            double reachX = (radiusX + Math.abs(slope) * radiusZ) * inverse;
            double reachZ = (radiusZ + Math.abs(slope) * radiusX) * inverse;
            return x + reachX >= minX && x - reachX <= maxX
                && z + reachZ >= minZ && z - reachZ <= maxZ
                && (kind == Kind.FAULT || (centerY + height >= minY && centerY - height <= maxY));
        }

        double along(int sx, int sz) {
            return (sx - x + slope * (sz - z)) / radiusX;
        }

        double across(int sx, int sz) {
            return (sz - z - slope * (sx - x)) / radiusZ;
        }

        int displacement(int sx, int sz) {
            if (kind != Kind.FAULT || !intersects(sx, 0, sz, sx, 0, sz)) return 0;
            double a = along(sx, sz);
            double b = across(sx, sz);
            if (Math.abs(a) >= 1 || b <= 0 || b >= 1) return 0;
            double taper = smooth(0, .32, 1 - Math.abs(a)) * (1 - smooth(.62, 1, b));
            return (int) Math.round(throwY * taper);
        }

        public int intrusionBase(int sx, int sz) {
            double a = along(sx, sz);
            double b = across(sx, sz);
            return centerY - (int) Math.floor(height * Math.sqrt(Math.max(0, 1 - a * a - b * b)));
        }

        boolean containsIntrusion(int sx, int sy, int sz) {
            if (kind != Kind.INTRUSION || !intersects(sx, sy, sz, sx, sy, sz)) return false;
            double a = along(sx, sz);
            double b = across(sx, sz);
            double dy = (sy - centerY) / (double) height;
            return a * a + b * b + dy * dy <= 1;
        }
    }

    public record Sample(Rock rock, String layer, String object) {}

    public record Contacts(double continental, double oceanic, double warp, double phase) {
        boolean oceanicAt(int y) {
            double depth = (y + 24) / 56.0;
            double dip = depth * (.19 + .07 * warp);
            double fold = .045 * Math.sin(y / 16.0 + phase);
            return oceanic - dip + fold > 0;
        }

        Rock basementAt(int y) {
            double depth = (y + 28) / 64.0;
            double lean = depth * (.24 + .08 * warp);
            double foliation = .036 * Math.sin(y / 6.0 + phase);
            return continental + lean + foliation > 0 ? Rock.GNEISS : Rock.GRANITE;
        }

        Rock oceanDikeAt(int y) {
            return Math.sin(phase * 2 + y / 7.0) + warp > .38 ? Rock.GABBRO : Rock.BASALT;
        }
    }

    public record Column(int x, int z, int surfaceY, int bottomY, int bedrockTopY, Province province,
                         double oceanWeight, int weathering, int peat, int basementY, int offset,
                         int basaltBaseY, int basaltTopY, boolean basaltic,
                         Rock basement, List<Bed> beds, List<Body> intrusions, Contacts contacts,
                         boolean consolidatedMarine) {
        public Sample sample(int y) {
            if (y > surfaceY || y < bottomY) return new Sample(Rock.AIR, "outside", "");
            if (y <= bedrockTopY) return new Sample(Rock.BEDROCK, "world-bottom", "");
            if (peat > 0 && y <= surfaceY - 2 && y >= surfaceY - 1 - peat)
                return new Sample(Rock.PEAT, "wetland-peat", "");
            Sample rock = bedrockHost(y);
            if (y < surfaceY && y >= surfaceY - weathering && isCrystalline(rock.rock()))
                return new Sample(Rock.WEATHERED, rock.layer(), rock.object());
            return rock;
        }

        public Sample bedrockHost(int y) {
            for (Body body : intrusions) {
                if (body.containsIntrusion(x, y, z)) return new Sample(Rock.GABBRO, "mafic-intrusion", body.id());
            }
            int beforeFault = y - offset;
            if (contacts == null ? basaltic : contacts.oceanicAt(beforeFault)) {
                if (beforeFault > basaltTopY) {
                    if (consolidatedMarine && y < surfaceY - 2) return new Sample(Rock.SILTSTONE, "marine-siltstone", "");
                    return new Sample(Rock.SEDIMENT, "ocean-mud", "");
                }
                if (beforeFault > basaltBaseY) return new Sample(Rock.BASALT, "pillow-basalt", "");
                if (beforeFault > basaltBaseY - 9) {
                    Rock dike = contacts != null ? contacts.oceanDikeAt(beforeFault)
                        : Math.floorMod(x + 2 * z, 7) < 3 ? Rock.GABBRO : Rock.BASALT;
                    return new Sample(dike, "ocean-dikes", "");
                }
                return new Sample(Rock.GABBRO, "ocean-gabbro", "");
            }
            for (Bed bed : beds) {
                if (beforeFault >= bed.minY() && beforeFault <= bed.maxY())
                    return new Sample(bed.rock(), bed.id(), "");
            }
            Rock matrix = contacts != null ? contacts.basementAt(beforeFault) : basement;
            return new Sample(matrix, "continental-basement", "");
        }
    }

    public record Bed(Rock rock, String id, int minY, int maxY) {}

    public Region regionAt(int x, int z) {
        return region(Math.floorDiv(x, REGION_SIZE), Math.floorDiv(z, REGION_SIZE));
    }

    private Region region(int rx, int rz) {
        long fault = key(FAULTS, rx, rz);
        long intrusion = key(INTRUSIONS, rx, rz);
        int x = rx * REGION_SIZE;
        int z = rz * REGION_SIZE;
        return new Region(rx, rz, List.of(
            new Body(id(Kind.FAULT, rx, rz, fault), Kind.FAULT,
                x + bounded(fault, REGION_SIZE), z + bounded(mix(fault), REGION_SIZE),
                160, 82, 0, 0, unit(mix(fault ^ 3)) - .5, 6 + bounded(mix(fault ^ 91), 13)),
            new Body(id(Kind.INTRUSION, rx, rz, intrusion), Kind.INTRUSION,
                x + bounded(intrusion, REGION_SIZE), z + bounded(mix(intrusion), REGION_SIZE),
                108, 85, -22 + bounded(mix(intrusion ^ 41), 18), 15 + bounded(mix(intrusion ^ 7), 12),
                unit(mix(intrusion ^ 31)) - .5, 0)
        ));
    }

    public List<Body> candidates(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        int rx0 = Math.floorDiv(minX - OBJECT_REACH, REGION_SIZE);
        int rz0 = Math.floorDiv(minZ - OBJECT_REACH, REGION_SIZE);
        int rx1 = Math.floorDiv(maxX + OBJECT_REACH, REGION_SIZE);
        int rz1 = Math.floorDiv(maxZ + OBJECT_REACH, REGION_SIZE);
        List<Body> result = new ArrayList<>();
        for (int rx = rx0; rx <= rx1; rx++) {
            for (int rz = rz0; rz <= rz1; rz++) {
                for (Body body : region(rx, rz).bodies()) {
                    if (body.intersects(minX, minY, minZ, maxX, maxY, maxZ)) result.add(body);
                }
            }
        }
        result.sort(Comparator.comparing(Body::kind).thenComparing(Body::id));
        return List.copyOf(result);
    }

    public Column column(int x, int z, int top, int bottom, int sea, double continentalness, Cover cover) {
        return column(x, z, top, bottom, sea, continentalness, cover, candidates(x, bottom, z, x, top, z));
    }

    public Column column(int x, int z, int top, int bottom, int sea, double continentalness, Cover cover,
                         List<Body> candidates) {
        double relief = noise(RELIEF, x, z, 320);
        double folding = noise(FOLD, x, z, 143);
        double local = noise(WEATHERING, x, z, 38);
        boolean shapedContacts = version >= 3;
        double depthWeight = 1 - smooth(sea - 18, sea + 2, top);
        double ocean = (1 - smooth(-.65, -.27, continentalness))
            * (shapedContacts ? lerp(.83, 1, depthWeight) : depthWeight);
        double shelf = 1 - smooth(-.27, -.04, continentalness);
        double basin = smooth(.30, .69, relief) * (1 - smooth(sea + 24, sea + 78, top));
        Province province = ocean > .68 ? Province.DEEP_OCEAN : ocean > .22 ? Province.SLOPE
            : shelf > .47 ? Province.SHELF : basin > .36 ? Province.BASIN : Province.UPLIFT;
        boolean basaltic = ocean > .30 + .32 * noise(RELIEF ^ FOLD, x, z, 112);
        int bottomCap = bottom + (int) Math.floor(noise(WEATHERING ^ 90, x, z, 13) * 4);
        int throwY = 0;
        List<Body> intrusions = new ArrayList<>();
        for (Body body : candidates) {
            if (body.kind() == Kind.FAULT) throwY += body.displacement(x, z);
            else if (body.intersects(x, bottom, z, x, top, z)) intrusions.add(body);
        }
        int fold = (int) Math.round((folding - .5) * 16);
        int datum = sea - 20 + fold;
        int basement = datum - (int) Math.round(8 + 26 * Math.max(basin, shelf * .86));
        basement = Math.max(bottomCap + 1, basement);
        int upperCap = datum + (int) Math.round(23 * Math.max(basin, shelf) - 6);
        if (shapedContacts) {
            double exposure = (1 - smooth(.10, .48, Math.max(basin, shelf)))
                * smooth(upperCap + 4, upperCap + 30, top);
            basement = (int) Math.round(lerp(basement, Math.max(basement, top - throwY), exposure));
        }
        double platform = Math.max(basin, shelf);
        int carbonate = (int) Math.round(11 * smooth(.23, .71, platform));
        if (version >= 7) carbonate += (int) Math.round(13 * smooth(.45, .86, platform));
        int sandstone = (int) Math.round(4 + 6 * basin);
        int lower = basement + 1;
        List<Bed> beds = new ArrayList<>();
        int basalGravel = shapedContacts ? (int) Math.round(4 * smooth(.42, .65, basin)) : basin > .52 ? 4 : 0;
        lower = addBed(beds, Rock.CONGLOMERATE, "basal-gravel", lower, basalGravel);
        lower = addBed(beds, Rock.SHALE, "lower-shale", lower, 5 + (int) (basin * 5));
        if (carbonate > 0) lower = addBed(beds, Rock.LIMESTONE, "carbonate-bed", lower, carbonate);
        lower = addBed(beds, Rock.SANDSTONE, "lower-sandstone", lower, sandstone);
        lower = addBed(beds, Rock.SILTSTONE, "upper-silt", lower, 5 + (int) (shelf * 4));
        lower = addBed(beds, Rock.SHALE, "upper-shale", lower, Math.min(9, Math.max(0, upperCap - lower + 1)));
        if (!shapedContacts && basin < .18 && shelf < .28 && top > upperCap + 12) {
            beds.clear();
            basement = top;
        } else if (upperCap >= lower) {
            beds.add(new Bed(Rock.SANDSTONE, "upper-sandstone", lower, Integer.MAX_VALUE));
        } else {
            Bed youngest = beds.removeLast();
            beds.add(new Bed(youngest.rock(), youngest.id(), youngest.minY(), Integer.MAX_VALUE));
        }

        int weathering = switch (cover) {
            case WETLAND -> 4 + (int) (local * 5);
            case WARM_WET -> 3 + (int) (local * 6);
            case MOUNTAIN, MARINE -> (int) (local * 3);
            case ARID -> 1 + (int) (local * 3);
            default -> 2 + (int) (local * 3);
        };
        int peat = cover == Cover.WETLAND && top >= sea - 5 && top <= sea + 12 && local > .47
            ? 2 + (int) (local * 4) : 0;
        int seaBedRock = sea - 21 - (int) Math.round(ocean * 14) + fold;
        int basaltTop = Math.min(top - 2, seaBedRock) - (int) (local * 3);
        int basaltBase = basaltTop - 9 - (int) (relief * 8);
        double matrixAffinity = noise(FOLD ^ RELIEF, x, z, 237) + (folding - .5) * .30 - .50;
        Rock matrix = matrixAffinity > 0 ? Rock.GNEISS : Rock.GRANITE;
        Contacts contacts = shapedContacts
            ? new Contacts(matrixAffinity, ocean - .46 + (noise(CONTACTS, x, z, 112) - .5) * .20,
                noise(CONTACTS ^ FOLD, x, z, 83) - .5, noise(CONTACTS ^ RELIEF, x, z, 51) * 2 * Math.PI)
            : null;
        return new Column(x, z, top, bottom, bottomCap, province, ocean, weathering, peat,
            basement + throwY, throwY, basaltBase, basaltTop, basaltic, matrix, List.copyOf(beds), List.copyOf(intrusions),
            contacts, version >= 7);
    }

    private static int addBed(List<Bed> beds, Rock rock, String id, int y, int height) {
        if (height > 0) beds.add(new Bed(rock, id, y, y + height - 1));
        return y + height;
    }

    private static boolean isCrystalline(Rock rock) {
        return rock == Rock.GNEISS || rock == Rock.GRANITE || rock == Rock.GABBRO || rock == Rock.BASALT;
    }

    private static String id(Kind kind, int rx, int rz, long key) {
        return (kind == Kind.FAULT ? "fault" : "mafic") + "/" + rx + "/" + rz + "/" + Long.toUnsignedString(key, 16);
    }

    private double noise(long stream, int x, int z, int period) {
        int ax = Math.floorDiv(x, period);
        int az = Math.floorDiv(z, period);
        double tx = smooth(0, 1, Math.floorMod(x, period) / (double) period);
        double tz = smooth(0, 1, Math.floorMod(z, period) / (double) period);
        double near = lerp(unit(key(stream, ax, az)), unit(key(stream, ax + 1, az)), tx);
        double far = lerp(unit(key(stream, ax, az + 1)), unit(key(stream, ax + 1, az + 1)), tx);
        return lerp(near, far, tz);
    }

    private long key(long stream, int x, int z) {
        return mix(seed ^ stream ^ mix(x * 0x9e3779b97f4a7c15L) ^ mix(z * 0xc2b2ae3d27d4eb4fL));
    }

    private static long mix(long n) {
        n = (n ^ (n >>> 30)) * 0xbf58476d1ce4e5b9L;
        n = (n ^ (n >>> 27)) * 0x94d049bb133111ebL;
        return n ^ (n >>> 31);
    }

    private static double unit(long n) { return (n >>> 11) * 0x1.0p-53; }
    private static int bounded(long n, int bound) { return (int) Long.remainderUnsigned(n, bound); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double smooth(double a, double b, double n) {
        double t = Math.clamp((n - a) / (b - a), 0, 1);
        return t * t * (3 - 2 * t);
    }
}

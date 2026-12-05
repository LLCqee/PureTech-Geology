import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import tech.geology.world.GeologyField;
import tech.geology.world.GeologyField.Cover;
import tech.geology.world.GeologyField.Kind;
import tech.geology.world.GeologyField.Province;
import tech.geology.world.GeologyField.Rock;

// Run this source file with Java 21 and build/classes/java/main on the classpath.
class GeologyFieldProbe {
    private static final long SEED = 4217601204L;
    private static final int BOTTOM = -64;
    private static final int SEA = 63;
    private record Point(int x, int y, int z) {}
    private record Probe(GeologyField.Sample rock, List<String> candidates) {}

    public static void main(String[] args) throws IOException {
        int version = args.length > 1 ? Integer.parseInt(args[1]) : 2;
        var field = new GeologyField(SEED, version);
        var points = new ArrayList<Point>();
        int[] edges = {-1025, -1024, -1023, -513, -512, -511, -17, -16, -15, -1, 0, 1, 15, 16, 17, 511, 512, 513};
        for (int x : edges) for (int z : edges) {
            for (int y : new int[]{-64, -48, -32, -16, 0, 17, 42, 56}) points.add(new Point(x, y, z));
        }
        var expected = points.stream().map(point -> sample(field, point)).toList();
        var reverse = new ArrayList<>(points);
        Collections.reverse(reverse);
        var inverse = new ArrayList<>(reverse.stream().map(point -> sample(new GeologyField(SEED, version), point)).toList());
        Collections.reverse(inverse);
        require(expected.equals(inverse), "reverse query order");
        require(expected.equals(points.parallelStream().map(point -> sample(field, point)).toList()), "parallel query order");
        require(field.regionAt(-1, -512).x() == -1 && field.regionAt(-1, -512).z() == -1, "negative ownership");
        require(field.regionAt(-513, 0).x() == -2, "negative region edge");

        int faultCount = 0;
        int intrusionCount = 0;
        int deepCrystalline = 0;
        int columns = 0;
        int peatColumns = 0;
        int carbonateColumns = 0;
        for (int x = -512; x <= 512; x += 4) for (int z = -512; z <= 512; z += 16) {
            var wet = field.column(x, z, 63, BOTTOM, SEA, .2, Cover.WETLAND);
            var dry = field.column(x, z, 63, BOTTOM, SEA, .2, Cover.ARID);
            require(wet.sample(BOTTOM).rock() == Rock.BEDROCK, "bottom coverage");
            require(wet.sample(-48).equals(dry.sample(-48)), "shallow climate changed deep host");
            if (wet.offset() != 0) faultCount++;
            if (wet.sample(-17).object().startsWith("mafic/")) intrusionCount++;
            if (wet.peat() > 0) peatColumns++;
            if (wet.beds().stream().anyMatch(bed -> bed.rock() == Rock.LIMESTONE && bed.maxY() - bed.minY() >= 7))
                carbonateColumns++;
            if (List.of(Rock.GNEISS, Rock.GRANITE, Rock.GABBRO).contains(wet.sample(-48).rock())) deepCrystalline++;
            columns++;
        }
        require(faultCount > 0 && intrusionCount > 0 && peatColumns > 0 && carbonateColumns > 0, "missing sample types");
        require(deepCrystalline >= columns * .95, "continental deep host dominated by sediment");
        require(findCut(field, Kind.FAULT), "no fault dates or lateral offset at fixed marker layer");
        require(findCut(field, Kind.INTRUSION), "no intrusive lower contact in a sampled host");

        var provinces = java.util.EnumSet.noneOf(Province.class);
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        try (BufferedWriter csv = Files.newBufferedWriter(out.resolve("海陆剖面-模拟地形.csv"))) {
            csv.write("x,y,z,surface_y,province,ocean_weight,rock,layer,object,fault_offset,basement_y\n");
            for (int x = -600; x <= 600; x += 4) {
                double t = (x + 600) / 1200.0;
                int top = (int) Math.round(93 - t * 69 + Math.sin(t * 10) * 8);
                double continentalness = .42 - t * 1.27;
                var column = field.column(x, 96, top, BOTTOM, SEA, continentalness, Cover.DEFAULT);
                provinces.add(column.province());
                for (int y = BOTTOM; y <= top; y++) {
                    var sample = column.sample(y);
                    csv.write(x + "," + y + ",96," + top + "," + column.province() + "," + column.oceanWeight()
                        + "," + sample.rock() + "," + sample.layer() + "," + sample.object() + ","
                        + column.offset() + "," + column.basementY() + "\n");
                }
            }
        }
        require(provinces.containsAll(List.of(Province.UPLIFT, Province.SHELF, Province.SLOPE, Province.DEEP_OCEAN)),
            "land-shelf-slope-ocean transect " + provinces);
        if (version >= 3) verifyContactShape(field);
        System.out.printf("seed=%d points=%d repeat=forward/reverse/parallel columns=%d "
            + "fault=%d intrusion=%d peat=%d thick_carbonate=%d deep_crystalline=%d transect=%s%n",
            SEED, points.size(), columns, faultCount, intrusionCount, peatColumns, carbonateColumns, deepCrystalline, provinces);
    }

    private static void verifyContactShape(GeologyField field) {
        int dippingContinental = 0;
        for (int x = -512; x <= 512; x += 2) for (int z = -512; z <= 512; z += 8) {
            var column = field.column(x, z, 67, BOTTOM, SEA, .15, Cover.DEFAULT);
            var shallow = column.sample(-16);
            var deep = column.sample(-48);
            if (shallow.layer().equals("continental-basement") && deep.layer().equals("continental-basement")
                && shallow.rock() != deep.rock()) dippingContinental++;
        }
        require(dippingContinental > 100, "continental contacts still extend down whole columns");
        var crossings = new ArrayList<Integer>();
        for (int y : new int[]{-16, -32, -48}) {
            for (int x = -400; x <= 400; x++) {
                double continentalness = .03 - .86 * ((x + 400) / 800.0);
                var column = field.column(x, 96, 30, BOTTOM, SEA, continentalness, Cover.MARINE);
                var sample = column.sample(y);
                if (sample.layer().startsWith("ocean-") || sample.layer().equals("pillow-basalt")) {
                    crossings.add(x);
                    break;
                }
            }
        }
        require(crossings.size() == 3 && crossings.stream().distinct().count() == 3,
            "ocean-continent boundary repeats at different depths: " + crossings);
        System.out.printf("dipping_continental_columns=%d ocean_crossings_at_y_-16_-32_-48=%s%n",
            dippingContinental, crossings);
    }

    private static boolean findCut(GeologyField field, Kind kind) {
        for (var body : field.candidates(-512, BOTTOM, -512, 512, 96, 512)) {
            if (body.kind() != kind) continue;
            int x = body.x();
            int z = body.z();
            if (kind == Kind.FAULT) {
                var lower = field.column(x, z - 1, 65, BOTTOM, SEA, .03, Cover.DEFAULT);
                var upper = field.column(x, z + 1, 65, BOTTOM, SEA, .03, Cover.DEFAULT);
                if (upper.offset() != lower.offset() && Math.abs(upper.basementY() - lower.basementY()) >= 6) return true;
            } else {
                var center = field.column(x, z, 90, BOTTOM, SEA, .22, Cover.DEFAULT);
                int base = body.intrusionBase(x, z);
                if (center.sample(base).object().equals(body.id()) && !center.sample(base - 1).object().equals(body.id()))
                    return true;
            }
        }
        return false;
    }

    private static Probe sample(GeologyField field, Point point) {
        int x = point.x();
        int z = point.z();
        var fromPoint = field.column(x, z, 65, BOTTOM, SEA, .13, Cover.DEFAULT);
        int cx = Math.floorDiv(x, 16) * 16;
        int cz = Math.floorDiv(z, 16) * 16;
        var candidates = field.candidates(cx, BOTTOM, cz, cx + 15, 319, cz + 15);
        var fromChunk = field.column(x, z, 65, BOTTOM, SEA, .13, Cover.DEFAULT, candidates);
        require(fromPoint.sample(point.y()).equals(fromChunk.sample(point.y())), "chunk and point query disagreement: " + point);
        return new Probe(fromPoint.sample(point.y()), candidates.stream().map(GeologyField.Body::id).toList());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

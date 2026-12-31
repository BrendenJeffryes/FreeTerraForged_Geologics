package etcodehome.freeterraforged.world.worldgen.geology;

import static org.junit.jupiter.api.Assertions.*;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StructuredGeologyTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
    private static final GeologySampler OLD = (x, y, z) -> new RockSample(RockType.STONE,
        Math.floor((y - 0.37) / 7) * 7 + 0.37);
    private static final GeologySampler YOUNG = (x, y, z) -> new RockSample(RockType.CALCITE,
        Math.floor((y - 0.125) / 11) * 11 + 0.125);

    @Test
    void disabledStructuresPreserveTheUnderlyingSampler() {
        var g = geology(GeologySettings.DISABLED);
        for (int x = -100; x < 100; x += 9) for (double y = -100.25; y < 200; y += 13.1) {
            assertEquals(OLD.sample(x, y, 47), g.sample(x, y, 47));
        }
    }

    @Test
    void youngerBedsTerminateAtTheErosionSurface() {
        var cover = geology(GeologySettings.DISABLED.withUnconformities(true));
        int basinX = Integer.MIN_VALUE;
        int basementColumns = 0;
        for (int x = -4096; x <= 4096; x += 16) {
            if (cover.sample(x, 139, 0).type() == RockType.CALCITE) basinX = x;
            if (cover.sample(x, 300, 0).type() == RockType.STONE) basementColumns++;
        }
        assertNotEquals(Integer.MIN_VALUE, basinX, "Young cover must still exist in basins");
        assertTrue(basementColumns > 0, "Elevated terrain must also expose folded basement");
        assertEquals(RockType.STONE, cover.sample(basinX, -100, 0).type());
        double y = 300;
        while (cover.sample(basinX, y, 0).type() == RockType.CALCITE) {
            double boundary = cover.sample(basinX, y, 0).lowerBoundaryY();
            assertEquals(RockType.CALCITE, cover.sample(basinX, boundary, 0).type());
            y = Math.nextDown(boundary);
        }
        assertTrue(y > 64 && y < 140);
    }

    @Test
    void realBedsTraverseFractionalContactsWithoutSkippingOrStalling() {
        var settings = GeologySettings.DEFAULT;
        var g = StructuredGeology.create(42, 256, 64, 0.06F, 1, settings);
        for (int x = -257; x < 300; x += 19) for (int z = -129; z < 200; z += 31) {
            double y = 350.125;
            int count = 0;
            while (y > -200) {
                RockSample rock = g.sample(x, y, z);
                double boundary = rock.lowerBoundaryY();
                assertTrue(Double.isFinite(boundary) && boundary <= y);
                RockSample at = g.sample(x, boundary, z);
                assertEquals(rock, at, "A boundary belongs to the material above it");
                RockSample below = g.sample(x, Math.nextDown(boundary), z);
                assertTrue(below.lowerBoundaryY() < boundary, "Every boundary must advance downward");
                y = Math.nextDown(boundary);
                assertTrue(++count < 1000);
            }
        }
    }

    @Test
    void volcanoFieldInterleavesVolcanicStrataAcrossApron() {
        var volcano = VolcanoField.of(java.util.List.of(new VolcanoField.Volcano(0, 0, 1200, 777L)));
        var settings = GeologySettings.DISABLED.withGeologicalDistribution(true);
        // Force carbonate shelf outside the volcano so the sedimentary -> volcanic transition is unambiguous.
        for (var seq : RegionalSequence.values()) {
            if (seq == RegionalSequence.CARBONATE_SHELF || seq.isVolcanic() || seq.isBiomeDriven()) continue;
            settings = settings.withRegionalPalette(seq,
                etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette.DEFAULT.withWeight(0));
        }
        var g = StructuredGeology.create(42, 889, 64, 0.06F, 1, settings, volcano);

        // Far outside the volcano: pure carbonate shelf.
        assertSame(RegionalSequence.CARBONATE_SHELF, g.bedding(2400, 100, 0).sequence());
        // Deep inside the volcano cone: host rock strata are volcanic.
        int coreVolcanicBeds = 0;
        for (int y = 60; y <= 220; y += 8) {
            var bed = g.bedding(180, y, 0);
            if (bed == null) continue;
            assertTrue(bed.sequence().isVolcanic(), "Core volcano bed should be volcanic: " + bed.sequence());
            coreVolcanicBeds++;
        }
        assertTrue(coreVolcanicBeds > 5, "Expected volcanic host beds inside cone: " + coreVolcanicBeds);
        // In the transition ring (r ~= 0.78 * coneRadius): sedimentary and volcanic beds interleave.
        int volcanicBeds = 0, sedBeds = 0;
        for (int y = 0; y < 320; y += 4) {
            var bed = g.bedding(920, y, 0);
            if (bed == null || bed.sequence() == null) continue;
            if (bed.sequence().isVolcanic()) volcanicBeds++;
            else if (bed.sequence() == RegionalSequence.CARBONATE_SHELF) sedBeds++;
        }
        assertTrue(volcanicBeds > 5 && sedBeds > 5,
            "Volcano apron should interleave sedimentary and volcanic beds: volcanic=" + volcanicBeds + ", sed=" + sedBeds);
    }

    @Test
    void queryOrderAndWorkerCachesCannotChangeStructures() {
        var g = geology(GeologySettings.DEFAULT);
        var task = (java.util.function.Supplier<RockSample[]>) () -> {
            RockSample[] samples = new RockSample[256];
            for (int i = 255; i >= 0; i--) samples[i] = g.sample(i * 7 - 800, i - 100.125, -i * 3);
            return samples;
        };
        var worker = java.util.concurrent.CompletableFuture.supplyAsync(task);
        RockSample[] a = task.get(), b = worker.join();
        assertArrayEquals(a, b);
        for (int i = 0; i < 256; i++) assertEquals(a[i], g.sample(i * 7 - 800, i - 100.125, -i * 3));
    }

    @Test
    void defaultOutcropsRetainVisibleDipInBothBasementAndYoungerCover() {
        var g = StructuredGeology.create(42, 1000, 64, 0.06F, 1,
            GeologySettings.DISABLED.withUnconformities(true));
        int comparable = 0, inclined = 0;
        for (int x = -2048; x <= 2048; x += 64) for (int z = -2048; z <= 2048; z += 64) {
            var bed = g.bedding(x, 200, z);
            if (bed != null && bed.sequence() != null && bed.sequence().isSolid()) continue;
            double y = g.sample(x, 200, z).lowerBoundaryY();
            double dx = g.sample(x + 1, 200, z).lowerBoundaryY() - y;
            double dz = g.sample(x, 200, z + 1).lowerBoundaryY() - y;
            // Skip changes of exposed bed and accent pinch-outs; measure continuous contacts.
            if (Math.abs(dx) > 1 || Math.abs(dz) > 1) continue;
            comparable++;
            if (Math.hypot(dx, dz) > 0.025) inclined++;
        }
        assertTrue(comparable > 1400);
        assertTrue(inclined > comparable * 0.7,
            "Default outcrops should rise more than one block per 40 blocks over most continuous contacts: "
                + inclined + "/" + comparable);
    }

    @Test
    void structuredSpanSweepMatchesSampleAcrossSolidStrataTransitionsAndUnconformities() {
        var settings = GeologySettings.DEFAULT;
        var g = StructuredGeology.create(42, 320, 64, 0.15F, 1.0F, settings);
        ColumnSpans spans = new ColumnSpans();
        int solidVisited = 0, strataVisited = 0;
        for (boolean oreCompatible : new boolean[]{false, true}) {
            for (int x = -640; x <= 640; x += 47) {
                for (int z = -320; z <= 320; z += 79) {
                    spans.reset();
                    g.fillStructuredSpan(x, z, 180, -40, 0.0F, 0.0F, oreCompatible,
                        net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), spans);
                    for (int y = 180; y >= -40; y--) {
                        var expected = etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules
                            .materialFor(g.sample(x, y, z, 0.0F, 0.0F), oreCompatible);
                        assertEquals(expected, spans.get(y),
                            "Span mismatch at (" + x + "," + y + "," + z + ") ore=" + oreCompatible);
                    }
                    var bed = g.bedding(x, 80, z);
                    if (bed != null && bed.sequence() != null) {
                        if (bed.sequence().isSolid()) solidVisited++;
                        else strataVisited++;
                    }
                }
            }
        }
        assertTrue(solidVisited > 10 && strataVisited > 10,
            "Sweep should cover both solid and strata columns: solid=" + solidVisited + ", strata=" + strataVisited);
    }

    @Test
    void unconformityFeathersIndividualCoverBedsAcrossTransitionZone() {
        var settings = GeologySettings.DEFAULT.withUnconformities(true);
        var g = StructuredGeology.create(42, 320, 64, 0.15F, 1.0F, settings);
        int featheredColumns = 0;
        for (int x = -1280; x <= 1280; x += 32) {
            for (int z = -640; z <= 640; z += 64) {
                boolean sawCover = false, sawBasement = false;
                int domainSwitches = 0;
                Boolean prevYoung = null;
                for (int y = 40; y <= 180; y += 2) {
                    var bed = g.bedding(x, y, z);
                    if (bed == null) continue;
                    boolean young = (bed.domain() & 2) != 0;
                    sawCover |= young;
                    sawBasement |= !young;
                    if (prevYoung != null && prevYoung != young) domainSwitches++;
                    prevYoung = young;
                }
                // A sharp contact switches domain at most once; per-bed feathering interleaves cover & basement (>1 switch).
                if (sawCover && sawBasement && domainSwitches >= 3) {
                    featheredColumns++;
                }
            }
        }
        assertTrue(featheredColumns >= 10,
            "Unconformity transition zone should interleave cover and basement beds: featheredColumns=" + featheredColumns);
    }

    private static StructuredGeology geology(GeologySettings settings) {
        return new StructuredGeology(OLD, YOUNG, 42, 256, 64, settings);
    }
}

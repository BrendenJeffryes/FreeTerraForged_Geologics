package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OutcropDecorationTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void crevicesFollowTheExposedBendsAndUseEachBedsRegionalPalette() {
        var chalk = ResourceLocation.withDefaultNamespace("calcite");
        var tuff = ResourceLocation.withDefaultNamespace("tuff");
        var blackstone = ResourceLocation.withDefaultNamespace("blackstone");
        var palettes = Map.of(
            RegionalSequence.CARBONATE_SHELF, new RegionalPalette(List.of(chalk), List.of(chalk), List.of(tuff)),
            RegionalSequence.RED_BEDS, new RegionalPalette(List.of(chalk), List.of(blackstone), List.of(chalk)));
        var settings = Outcrops.NONE.withCreviceShading(1);
        var surface = new OutcropDecoration(twoPalettes(), 42, settings, palettes);
        var cells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                ChunkFilterGrid.getPaddedCell(cells, x, z).height = 120 / 256F;
            }
        }
        // The opening is just across the western chunk boundary, with both shoulders still high.
        ChunkFilterGrid.getPaddedCell(cells, -1, 15).height = 100 / 256F;
        var corner = surface.column(-16, -1, 120, cells, 256);
        assertNotNull(corner);
        var rock = Blocks.CALCITE.defaultBlockState();
        var shade = corner.decorate(107, rock, false);
        assertTrue(shade.is(Blocks.DEEPSLATE) || shade.is(Blocks.BASALT));
        assertSame(Blocks.COAL_BLOCK.defaultBlockState(), corner.decorate(114, rock, false));
        assertSame(rock, corner.decorate(100, rock, false));
        assertSame(rock, corner.decorate(121, rock, false));

        var unshaded = new OutcropDecoration(twoPalettes(), 42, Outcrops.NONE, palettes);
        assertNull(unshaded.column(-16, -1, 120, cells, 256));

        // Removing the inward notch leaves a flat sheer cliff: the flat sheer mid-face (y=107)
        // is NOT painted with synthetic cracks, while the foot right where the sheer wall sits on
        // the floor (y=101) gets grounded inside-corner AO.
        ChunkFilterGrid.getPaddedCell(cells, -1, 14).height = 100 / 256F;
        ChunkFilterGrid.getPaddedCell(cells, -1, 16).height = 100 / 256F;
        for (int dz = 0; dz < 64; dz++) {
            var cliff = surface.column(-16, -1 + dz * 16, 120, cells, 256);
            assertSame(rock, cliff.decorate(107, rock, false));
        }
        var footCliff = surface.column(-16, -1, 120, cells, 256);
        assertTrue(CreviceShading.isDarker(footCliff.decorate(101, rock, false), rock),
            "Expected sheer cliff foot at y=lowestY+1 to receive inside-corner AO");
        ChunkFilterGrid.getPaddedCell(cells, -1, 14).height = 120 / 256F;
        ChunkFilterGrid.getPaddedCell(cells, -1, 15).height = 120 / 256F;
        ChunkFilterGrid.getPaddedCell(cells, -1, 16).height = 120 / 256F;
        assertSame(rock, surface.column(-16, -1, 120, cells, 256).decorate(107, rock, false));
    }

    @Test
    void shadingKeepsTheFaceWhenThePaletteAlreadyReachesOrExceedsCoalDarkness() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var sequence = RegionalSequence.CARBONATE_SHELF;
        var rock = Blocks.CALCITE.defaultBlockState();
        for (String darkest : List.of("coal_block", "black_concrete", "obsidian")) {
            var palette = new RegionalPalette(List.of(ResourceLocation.withDefaultNamespace(darkest)), chalk, chalk);
            var shading = new CreviceShading(Map.of(sequence, palette));
            assertSame(rock, shading.shade(rock, sequence, 1, false));
        }
    }

    @Test
    void gentleOneBlockStairTreadsHaveNoSyntheticCracks() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var gray = List.of(ResourceLocation.withDefaultNamespace("andesite"));
        var palette = new RegionalPalette(chalk, chalk, gray);
        var surface = new OutcropDecoration(twoPalettes(), 42, Outcrops.NONE.withCreviceShading(1),
            Map.of(RegionalSequence.CARBONATE_SHELF, palette));
        var rock = Blocks.CALCITE.defaultBlockState();
        for (int x = 0; x < 256; x++) {
            var stair = surface.new Column(x, 0, 107, 0, 0, -1, 1);
            var lip = surface.new Column(x, 0, 107, 0, 0, -1, 0);
            assertSame(rock, stair.decorate(107, rock, false));
            assertSame(rock, stair.decorate(106, rock, false));
            assertSame(rock, lip.decorate(107, rock, false));
        }
    }

    @Test
    void verticalWeatheringBrightensUpperCliffAndConvexRibsWhileDarkeningRunoffAndWaterline() {
        var stoneList = List.of(ResourceLocation.withDefaultNamespace("stone"));
        var shadingList = List.of(
            ResourceLocation.withDefaultNamespace("tuff"),
            ResourceLocation.withDefaultNamespace("deepslate"),
            ResourceLocation.withDefaultNamespace("mud"));
        var palettes = Map.of(
            RegionalSequence.GRAY_STONE, new RegionalPalette(stoneList, stoneList, List.of(), shadingList, RegionalPalette.DEFAULT_WEIGHT));
        GeologySampler grayGeology = new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.STONE, 64);
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, 0, 0, 64, 128, RegionalSequence.GRAY_STONE);
            }
        };
        var aoOnly = new OutcropDecoration(grayGeology, 42, Outcrops.NONE.withCreviceShading(1), palettes, 0.75, 64);
        var stone = Blocks.STONE.defaultBlockState();

        // 1. Protruding convex rib brightens along its exposed face with AO/curvature (B) on.
        var ribCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                ChunkFilterGrid.getPaddedCell(ribCells, x, z).height = 100 / 256F;
                ChunkFilterGrid.getPaddedCell(ribCells, x, z).gradient = 2.0F;
            }
        }
        // Center column (5, 5) sticks out horizontally at Y=106 with lower shoulders N/S and drop W.
        ChunkFilterGrid.getPaddedCell(ribCells, 5, 5).height = 106 / 256F;
        ChunkFilterGrid.getPaddedCell(ribCells, 6, 5).height = 106 / 256F;
        ChunkFilterGrid.getPaddedCell(ribCells, 5, 4).height = 102 / 256F;
        ChunkFilterGrid.getPaddedCell(ribCells, 5, 6).height = 102 / 256F;
        ChunkFilterGrid.getPaddedCell(ribCells, 6, 4).height = 102 / 256F;
        ChunkFilterGrid.getPaddedCell(ribCells, 6, 6).height = 102 / 256F;
        var ribCol = aoOnly.column(5, 5, 106, ribCells, 256);
        assertNotNull(ribCol);
        int brightenedRib = 0;
        for (int y = 101; y <= 106; y++) {
            var decorated = ribCol.decorate(y, stone, false);
            if (CreviceShading.isBrighter(decorated, stone)) brightenedRib++;
        }
        assertTrue(brightenedRib >= 3, "Expected protruding convex rib to brighten exposed stone, got " + brightenedRib);

        // 2. Aquatic shoreline darkens rock right above waterLevel with B on, and stays independent of pure C.
        var coastCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                var cell = ChunkFilterGrid.getPaddedCell(coastCells, x, z);
                cell.height = (x <= 4 ? 62F : 84F) / 256F;
                cell.gradient = 2.0F;
                if (x <= 4) {
                    cell.terrain = TerrainType.SHALLOW_OCEAN;
                }
            }
        }
        var coastCol = aoOnly.column(5, 5, 84, coastCells, 256);
        assertNotNull(coastCol);
        assertTrue(CreviceShading.isDarker(coastCol.decorate(65, stone, false), stone),
            "Expected damp waterline AO right above ocean level");

        // 3. Hydraulic erosion gully concentrates dark AO on carved concave rock.
        var gullyCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                var cell = ChunkFilterGrid.getPaddedCell(gullyCells, x, z);
                cell.height = 100 / 256F;
                cell.gradient = 2.0F;
            }
        }
        var erodedCenter = ChunkFilterGrid.getPaddedCell(gullyCells, 5, 5);
        erodedCenter.heightErosion = -8.0F / 256.0F;
        ChunkFilterGrid.getPaddedCell(gullyCells, 4, 5).height = 95 / 256F;
        ChunkFilterGrid.getPaddedCell(gullyCells, 5, 4).height = 104 / 256F;
        ChunkFilterGrid.getPaddedCell(gullyCells, 5, 6).height = 104 / 256F;
        var gullyCol = aoOnly.column(5, 5, 100, gullyCells, 256);
        assertNotNull(gullyCol);
        assertTrue(CreviceShading.isDarker(gullyCol.decorate(98, stone, false), stone),
            "Expected eroded concave gully to darken stone with creviceShading enabled");
    }

    @Test
    void customClayHighlightsPaintMountainRidgelinesAndBroadConvexFaces() {
        var stoneList = List.of(ResourceLocation.withDefaultNamespace("stone"));
        var clayHighlights = List.of(ResourceLocation.withDefaultNamespace("clay"));
        var palettes = Map.of(RegionalSequence.GRAY_STONE, new RegionalPalette(
            stoneList, stoneList, List.of(), List.of(), clayHighlights, RegionalPalette.DEFAULT_WEIGHT));
        GeologySampler grayGeology = new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.STONE, 64);
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, 0, 0, 64, 160, RegionalSequence.GRAY_STONE);
            }
        };
        var stone = Blocks.STONE.defaultBlockState();
        var clay = Blocks.CLAY.defaultBlockState();

        // 1. Symmetrical N-S mountain ridgeline (west == east, so local slope is 0 at the crest).
        var ridgeCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                double dx = Math.abs(x - 8.0);
                double h = 140.0 - 0.9 * dx;
                var cell = ChunkFilterGrid.getPaddedCell(ridgeCells, x, z);
                cell.height = (float) (h / 256.0);
                cell.gradient = 2.0F;
            }
        }
        var ridgeOutcrop = new OutcropDecoration(grayGeology, 42, Outcrops.NONE.withCreviceShading(0.6F), palettes, 0.75, 64,
            (wx, wz) -> {
                var c = new etcodehome.freeterraforged.world.worldgen.cell.Cell();
                c.height = (float) ((140.0 - 0.9 * Math.abs(wx - 8.0)) / 256.0);
                c.gradient = 2.0F;
                return c;
            });
        int ridgeClay = 0;
        for (int z = 2; z <= 13; z++) {
            var col = ridgeOutcrop.column(8, z, 140, ridgeCells, 256);
            assertNotNull(col);
            if (col.decorate(140, stone, false).is(Blocks.CLAY)) ridgeClay++;
        }
        assertTrue(ridgeClay >= 10, "Expected mountain ridgeline to highlight with clay, got " + ridgeClay + "/12");

        // 2. Broad convex bulging mountain face (radius ~14, gentle 1-block curvature, clear 6-block curvature).
        var convexLookup = (etcodehome.freeterraforged.world.worldgen.cell.CellLookup) (wx, wz) -> {
            double dz = wz - 8.0;
            // West-facing flank sloping up toward +X, bulging outward along Z around z=8.
            double h = 120.0 + 1.1 * (wx - 8.0) - 0.14 * dz * dz;
            var c = new etcodehome.freeterraforged.world.worldgen.cell.Cell();
            c.height = (float) (h / 256.0);
            c.gradient = 2.0F;
            return c;
        };
        var convexCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                var src = convexLookup.lookup(x, z);
                var dst = ChunkFilterGrid.getPaddedCell(convexCells, x, z);
                dst.height = src.height;
                dst.gradient = src.gradient;
            }
        }
        var convexOutcrop = new OutcropDecoration(grayGeology, 42, Outcrops.NONE.withCreviceShading(0.75F),
            palettes, 0.75, 64, convexLookup);
        var faceCol = convexOutcrop.column(8, 8, 120, convexCells, 256);
        assertNotNull(faceCol);
        assertSame(clay, faceCol.decorate(120, stone, false),
            "Expected broad convex mountain face to highlight with clay");

        // 3. Flat planar ramp stays unhighlighted stone.
        var rampLookup = (etcodehome.freeterraforged.world.worldgen.cell.CellLookup) (wx, wz) -> {
            var c = new etcodehome.freeterraforged.world.worldgen.cell.Cell();
            c.height = (float) ((120.0 + 1.1 * (wx - 8.0)) / 256.0);
            c.gradient = 2.0F;
            return c;
        };
        var rampCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                var src = rampLookup.lookup(x, z);
                var dst = ChunkFilterGrid.getPaddedCell(rampCells, x, z);
                dst.height = src.height;
                dst.gradient = src.gradient;
            }
        }
        var rampOutcrop = new OutcropDecoration(grayGeology, 42, Outcrops.NONE.withCreviceShading(1.0F),
            palettes, 0.75, 64, rampLookup);
        assertSame(stone, rampOutcrop.column(8, 8, 120, rampCells, 256).decorate(120, stone, false));
    }

    @Test
    void ditheringFeathersEdgeTransitionsAndBlendsAdjacentGradientStops() {
        // 1. Edge feathering produces 0% below lo, ~50% at midpoint, and 100% above hi.
        int below = 0, mid = 0, above = 0;
        for (int z = 0; z < 8; z++) {
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    double d = OutcropDecoration.voxelDither(12345L, x, y, z);
                    assertTrue(d >= 0.0 && d < 1.0);
                    if (OutcropDecoration.ditherPasses(0.19, 0.30, 0.10, 0.28, d)) below++;
                    if (OutcropDecoration.ditherPasses(0.39, 0.30, 0.10, 0.28, d)) mid++;
                    if (OutcropDecoration.ditherPasses(0.60, 0.30, 0.10, 0.28, d)) above++;
                }
            }
        }
        assertEquals(0, below);
        assertTrue(mid > 160 && mid < 360, "Expected ~50% dithered mix at midpoint, got " + mid + "/512");
        assertEquals(512, above);

        // 2. Inter-stop dithering blends adjacent stops for both shading and highlight gradients.
        var palette = new RegionalPalette(
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(),
            List.of(ResourceLocation.withDefaultNamespace("tuff"), ResourceLocation.withDefaultNamespace("deepslate")),
            List.of(ResourceLocation.withDefaultNamespace("clay"), ResourceLocation.withDefaultNamespace("diorite")),
            RegionalPalette.DEFAULT_WEIGHT);
        var shading = new CreviceShading(Map.of(RegionalSequence.GRAY_STONE, palette));
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.TUFF.defaultBlockState(), shading.shade(stone, RegionalSequence.GRAY_STONE, 0.58, false, 0.8));
        assertSame(Blocks.DEEPSLATE.defaultBlockState(), shading.shade(stone, RegionalSequence.GRAY_STONE, 0.58, false, 0.2));
        assertSame(Blocks.CLAY.defaultBlockState(), shading.brighten(stone, RegionalSequence.GRAY_STONE, 0.55, false, 0.8));
        assertSame(Blocks.DIORITE.defaultBlockState(), shading.brighten(stone, RegionalSequence.GRAY_STONE, 0.55, false, 0.2));
    }

    @Test
    void brighteningStaysHueHarmoniousAndRespectsOreCompatibleOnly() {
        var shading = new CreviceShading(GeologySettings.DEFAULT_REGIONAL_PALETTES);

        // Neutral grey stone brightens smoothly through andesite -> diorite without turning warm/yellow.
        var mildGray = shading.brighten(Blocks.STONE.defaultBlockState(), RegionalSequence.GRAY_STONE, 0.25, false);
        var strongGray = shading.brighten(Blocks.STONE.defaultBlockState(), RegionalSequence.GRAY_STONE, 0.95, false);
        assertSame(Blocks.ANDESITE.defaultBlockState(), mildGray);
        assertSame(Blocks.DIORITE.defaultBlockState(), strongGray);
        assertSame(Blocks.CALCITE.defaultBlockState(),
            shading.brighten(Blocks.DIORITE.defaultBlockState(), RegionalSequence.WHITE_STONE, 0.6, false));

        // Warm red-brown stone brightens to warm pale tones (white_terracotta), never grey/blue clashing blocks.
        var warmBright = shading.brighten(Blocks.GRANITE.defaultBlockState(), RegionalSequence.RED_BROWN_STONE, 0.85, false);
        assertSame(Blocks.WHITE_TERRACOTTA.defaultBlockState(), warmBright);

        // Ore-compatible mode restricts brightening strictly to STONE_ORE_REPLACEABLES.
        var blocks = BuiltInRegistries.BLOCK;
        var previous = new HashMap<TagKey<Block>, List<Holder<Block>>>();
        blocks.getTags().forEach(tag -> previous.put(tag.getFirst(), tag.getSecond().stream().toList()));
        var tags = new HashMap<>(previous);
        tags.put(BlockTags.STONE_ORE_REPLACEABLES, List.of(Blocks.DIORITE, Blocks.ANDESITE, Blocks.STONE, Blocks.GRANITE, Blocks.TUFF, Blocks.DEEPSLATE)
            .stream().map(blocks::wrapAsHolder).toList());
        blocks.bindTags(tags);
        try {
            var oreBright = shading.brighten(Blocks.STONE.defaultBlockState(), RegionalSequence.GRAY_STONE, 0.95, true);
            assertTrue(oreBright.is(BlockTags.STONE_ORE_REPLACEABLES));
            // Diorite cannot brighten to calcite when ore-compatible-only is enabled.
            assertSame(Blocks.DIORITE.defaultBlockState(),
                shading.brighten(Blocks.DIORITE.defaultBlockState(), RegionalSequence.WHITE_STONE, 1.0, true));
        } finally {
            blocks.bindTags(previous);
        }

        // Custom palette highlights override auto-highlights and order blocks darker-to-brighter.
        var customHighlights = List.of(
            ResourceLocation.withDefaultNamespace("calcite"),
            ResourceLocation.withDefaultNamespace("andesite"),
            ResourceLocation.withDefaultNamespace("diorite"));
        var customPalette = new RegionalPalette(
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(ResourceLocation.withDefaultNamespace("stone")),
            List.of(),
            List.of(),
            customHighlights,
            RegionalPalette.DEFAULT_WEIGHT);
        var customShading = new CreviceShading(Map.of(RegionalSequence.GRAY_STONE, customPalette));
        var stone = Blocks.STONE.defaultBlockState();
        assertSame(Blocks.ANDESITE.defaultBlockState(),
            customShading.brighten(stone, RegionalSequence.GRAY_STONE, 0.2, false));
        assertSame(Blocks.DIORITE.defaultBlockState(),
            customShading.brighten(stone, RegionalSequence.GRAY_STONE, 0.55, false));
        assertSame(Blocks.CALCITE.defaultBlockState(),
            customShading.brighten(stone, RegionalSequence.GRAY_STONE, 1.0, false));
        // Blocks not brighter than the current rock are skipped; already-brightest rock stays unchanged.
        assertSame(Blocks.CALCITE.defaultBlockState(),
            customShading.brighten(Blocks.DIORITE.defaultBlockState(), RegionalSequence.GRAY_STONE, 0.2, false));
        assertSame(Blocks.SMOOTH_QUARTZ.defaultBlockState(),
            customShading.brighten(Blocks.SMOOTH_QUARTZ.defaultBlockState(), RegionalSequence.GRAY_STONE, 1.0, false));
    }

    @Test
    void tuffDarkensToDeepslateOrBasaltAcrossTheWholeSequence() {
        var palette = new RegionalPalette(List.of(ResourceLocation.withDefaultNamespace("diorite")),
            List.of(ResourceLocation.withDefaultNamespace("calcite")), List.of(ResourceLocation.withDefaultNamespace("tuff")));
        var sequence = RegionalSequence.MIGMATITE;
        var shading = new CreviceShading(Map.of(sequence, palette));
        for (var block : List.of(Blocks.DIORITE, Blocks.CALCITE, Blocks.TUFF)) {
            assertSame(Blocks.DEEPSLATE.defaultBlockState(), shading.shade(block.defaultBlockState(), sequence, 0.1, false));
            assertSame(Blocks.BASALT.defaultBlockState(), shading.shade(block.defaultBlockState(), sequence, 1, false));
        }
        assertSame(Blocks.COAL_BLOCK.defaultBlockState(), shading.shade(Blocks.BLACKSTONE.defaultBlockState(), sequence, 1, false));
    }

    @Test
    void missingCustomRolesContributeTheirNativeRocks() {
        var white = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var sequence = RegionalSequence.BASALT_AND_ASH;
        // With only the primary role overridden, the secondary role still includes basalt.
        var shading = new CreviceShading(Map.of(sequence, new RegionalPalette(white, List.of(), white)));
        assertSame(Blocks.BLACKSTONE.defaultBlockState(), shading.shade(Blocks.CALCITE.defaultBlockState(), sequence, 1, false));
    }

    @Test
    void oreCompatibleShadingRequiresADarkerOreHost() {
        var blocks = BuiltInRegistries.BLOCK;
        var previous = new HashMap<TagKey<Block>, List<Holder<Block>>>();
        blocks.getTags().forEach(tag -> previous.put(tag.getFirst(), tag.getSecond().stream().toList()));
        var tags = new HashMap<>(previous);
        tags.put(BlockTags.STONE_ORE_REPLACEABLES, List.of(Blocks.DIORITE, Blocks.ANDESITE, Blocks.STONE, Blocks.GRANITE)
            .stream().map(blocks::wrapAsHolder).toList());
        blocks.bindTags(tags);
        try {
            var diorite = List.of(ResourceLocation.withDefaultNamespace("diorite"));
            var granite = List.of(ResourceLocation.withDefaultNamespace("granite"));
            var light = RegionalSequence.CARBONATE_SHELF;
            var dark = RegionalSequence.RED_BEDS;
            var shading = new CreviceShading(Map.of(light, new RegionalPalette(diorite, diorite, diorite),
                dark, new RegionalPalette(diorite, diorite, granite)));
            var face = Blocks.DIORITE.defaultBlockState();
            assertSame(Blocks.STONE.defaultBlockState(), shading.shade(face, light, 1, true));
            assertSame(face, shading.shade(face, dark, 1, true));
        } finally {
            blocks.bindTags(previous);
        }
    }

    @Test
    void customPaletteShadingOrdersBlocksLightToDarkIntoAGradient() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var sequence = RegionalSequence.CARBONATE_SHELF;
        // Listed out of brightness order: darkest first, lightest in the middle.
        var shadingBlocks = List.of(
            ResourceLocation.withDefaultNamespace("blackstone"),
            ResourceLocation.withDefaultNamespace("tuff"),
            ResourceLocation.withDefaultNamespace("deepslate"));
        var palette = new RegionalPalette(chalk, chalk, chalk, shadingBlocks, RegionalPalette.DEFAULT_WEIGHT);
        var shading = new CreviceShading(Map.of(sequence, palette));
        var face = Blocks.CALCITE.defaultBlockState();

        assertSame(Blocks.TUFF.defaultBlockState(), shading.shade(face, sequence, 0.25, false));
        assertSame(Blocks.DEEPSLATE.defaultBlockState(), shading.shade(face, sequence, 0.55, false));
        assertSame(Blocks.BLACKSTONE.defaultBlockState(), shading.shade(face, sequence, 1.0, false));
        // Blocks not darker than the current rock are skipped, and darker rocks keep their face.
        assertSame(Blocks.BLACKSTONE.defaultBlockState(),
            shading.shade(Blocks.TUFF.defaultBlockState(), sequence, 1.0, false));
        assertSame(Blocks.OBSIDIAN.defaultBlockState(),
            shading.shade(Blocks.OBSIDIAN.defaultBlockState(), sequence, 1.0, false));
    }

    @Test
    void baseContactShadingAccentsRoundedTerrainMoreStronglyThanSheerCliffs() {
        var chalk = List.of(ResourceLocation.withDefaultNamespace("calcite"));
        var gradient = List.of(
            ResourceLocation.withDefaultNamespace("stone"),
            ResourceLocation.withDefaultNamespace("tuff"),
            ResourceLocation.withDefaultNamespace("deepslate"),
            ResourceLocation.withDefaultNamespace("blackstone"));
        var palettes = Map.of(RegionalSequence.CARBONATE_SHELF,
            new RegionalPalette(chalk, chalk, chalk, gradient, RegionalPalette.DEFAULT_WEIGHT));
        var surface = new OutcropDecoration(twoPalettes(), 42, Outcrops.NONE.withCreviceShading(1), palettes);

        // Rounded dome rising above gentle grass ground at Y=100 (faceHeight > 4 in 3x3).
        var roundedCells = ChunkFilterGrid.allocateHolderCells();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                double dx = x - 8.0;
                double dz = z - 8.0;
                double r2 = dx * dx + dz * dz;
                double h = Math.max(100.0, 112.0 - 0.4 * r2);
                var cell = ChunkFilterGrid.getPaddedCell(roundedCells, x, z);
                cell.height = (float) (h / 256.0);
                cell.gradient = h <= 100.5 ? 0.2F : 1.0F;
            }
        }
        // Column at (3, 8) sits on the perimeter above flat grass at (2, 8).
        int roundedY = (int) Math.round(ChunkFilterGrid.getPaddedCell(roundedCells, 3, 8).height * 256.0);
        var roundedCol = surface.column(3, 8, roundedY, roundedCells, 256);
        assertNotNull(roundedCol);
        var rock = Blocks.CALCITE.defaultBlockState();
        assertNotSame(rock, roundedCol.decorate(101, rock, false));
        assertNotSame(rock, roundedCol.decorate(roundedY, rock, false));

        double roundedScore = OutcropDecoration.terrainRoundness(-2, 1, -1, -1, -3, 0, -3, 0, 0, 0);
        double flatRampScore = OutcropDecoration.terrainRoundness(-1, 1, 0, 0, -1, 1, -1, 1, 0, 0);
        double sheerScore = OutcropDecoration.terrainRoundness(-10, 0, 0, 0, -10, 0, -10, 0, 0, 0);
        assertTrue(roundedScore > flatRampScore);
        assertTrue(flatRampScore > sheerScore);
        assertEquals(0, OutcropDecoration.baseContactStrength(1.0, 1, 4.0, roundedScore));
        assertTrue(OutcropDecoration.baseContactStrength(1.0, 2, 12.0, roundedScore)
            > OutcropDecoration.baseContactStrength(1.0, 2, 12.0, sheerScore));
        assertTrue(OutcropDecoration.baseContactStrength(1.0, 3, 20.0, roundedScore)
            > OutcropDecoration.baseContactStrength(1.0, 3, 6.0, roundedScore));
    }

    @Test
    void twoBlockShadingGradientsGenerateBothBlocksOnStoneAndTuff() {
        var seq = RegionalSequence.CARBONATE_SHELF;
        var stonePalette = List.of(ResourceLocation.withDefaultNamespace("stone"));
        var tuffDeepslate = new CreviceShading(Map.of(seq, new RegionalPalette(
            stonePalette, stonePalette, stonePalette,
            List.of(ResourceLocation.withDefaultNamespace("tuff"), ResourceLocation.withDefaultNamespace("deepslate")),
            RegionalPalette.DEFAULT_WEIGHT)));
        assertSame(Blocks.TUFF.defaultBlockState(), tuffDeepslate.shade(Blocks.STONE.defaultBlockState(), seq, 0.35, false));
        assertSame(Blocks.DEEPSLATE.defaultBlockState(), tuffDeepslate.shade(Blocks.STONE.defaultBlockState(), seq, 0.85, false));

        var coarseDirtBrown = new CreviceShading(Map.of(seq, new RegionalPalette(
            stonePalette, stonePalette, stonePalette,
            List.of(ResourceLocation.withDefaultNamespace("coarse_dirt"), ResourceLocation.withDefaultNamespace("brown_terracotta")),
            RegionalPalette.DEFAULT_WEIGHT)));
        // Coarse dirt's texture (~90.4) is darker than both stone (126) and tuff (108.3), so both gradient stops appear.
        assertSame(Blocks.COARSE_DIRT.defaultBlockState(), coarseDirtBrown.shade(Blocks.TUFF.defaultBlockState(), seq, 0.35, false));
        assertSame(Blocks.BROWN_TERRACOTTA.defaultBlockState(), coarseDirtBrown.shade(Blocks.TUFF.defaultBlockState(), seq, 0.85, false));

        var withMud = new CreviceShading(Map.of(seq, new RegionalPalette(
            stonePalette, stonePalette, stonePalette,
            List.of(ResourceLocation.withDefaultNamespace("coarse_dirt"), ResourceLocation.withDefaultNamespace("mud")),
            RegionalPalette.DEFAULT_WEIGHT)));
        assertSame(Blocks.COARSE_DIRT.defaultBlockState(), withMud.shade(Blocks.STONE.defaultBlockState(), seq, 0.35, false));
        assertSame(Blocks.MUD.defaultBlockState(), withMud.shade(Blocks.STONE.defaultBlockState(), seq, 0.85, false));
    }

    @Test
    void mineralStainsPreserveLuminanceBridgeSmoothlyAndWorkIndependentlyOfAO() {
        var shading = new CreviceShading(Map.of());
        // Dark rock maps to dark rust/crimson stain; mid grey bridges through light_gray_terracotta into granite/terracotta;
        // bright rock maps to bright stain (white_terracotta) while preserving luminance.
        var darkStain = shading.stain(Blocks.DEEPSLATE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 1.0, false, 0.0, 0.5);
        var midBridge = shading.stain(Blocks.STONE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 0.40, false, 0.1, 0.5);
        var midCore = shading.stain(Blocks.STONE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 1.0, false, 0.0, 0.5);
        var brightStain = shading.stain(Blocks.DIORITE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 1.0, false, 0.0, 0.5);

        assertTrue(CreviceShading.isDarker(darkStain, midCore), "Dark rock stain should stay darker than mid rock stain: " + darkStain + " vs " + midCore);
        assertSame(Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(), midBridge);
        assertTrue(CreviceShading.isBrighter(brightStain, midCore), "Bright rock stain should stay brighter than mid rock stain: " + brightStain + " vs " + midCore);

        // Ore-compatible mode only produces ore-replaceable stone blocks.
        var oreStain = shading.stain(Blocks.STONE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 1.0, true, 0.0, 0.5);
        assertSame(Blocks.GRANITE.defaultBlockState(), oreStain, "Expected ore-replaceable granite stain");

        // Custom Role.STAIN ramp overrides default mineral stains.
        var customStainPalette = new RegionalPalette(List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(ResourceLocation.withDefaultNamespace("brown_terracotta"),
                ResourceLocation.withDefaultNamespace("orange_terracotta"),
                ResourceLocation.withDefaultNamespace("sandstone")),
            RegionalPalette.DEFAULT_WEIGHT);
        var customShading = new CreviceShading(Map.of(RegionalSequence.GRAY_STONE, customStainPalette));
        assertSame(Blocks.BROWN_TERRACOTTA.defaultBlockState(), customShading.stain(
            Blocks.BLACKSTONE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 1.0, false, 0.0, 0.5));
        assertSame(Blocks.SANDSTONE.defaultBlockState(), customShading.stain(
            Blocks.CALCITE.defaultBlockState(), RegionalSequence.GRAY_STONE,
            CreviceShading.StainKind.LOWER_FLANK, 1.0, false, 0.0, 0.5));

        // Works independently with creviceShading = 0 and mineralStains = 1.0 on a real exposed massif.
        var bedrock = new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.STONE, y);
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return new Bedding(0, 0, 0, 0, 256, RegionalSequence.GRAY_STONE);
            }
        };
        var stainsOnly = new OutcropDecoration(bedrock, 77L, new Outcrops(0.0F, 1.0F));
        assertFalse(stainsOnly.hasShading());
        assertTrue(stainsOnly.hasStains());

        var cells = ChunkFilterGrid.allocateHolderCells();
        for (int lz = -1; lz <= 16; lz++) {
            for (int lx = -1; lx <= 16; lx++) {
                var cell = ChunkFilterGrid.getPaddedCell(cells, lx, lz);
                // Conical rock peak rising 28 blocks from the edge so lower flanks, ledges, and convex crest all appear.
                double dist = Math.hypot(lx - 7.5, lz - 7.5);
                double h = Math.max(80.0, 112.0 - dist * 4.0);
                cell.height = (float) (h / 256.0);
                cell.gradient = dist < 1.5 ? 0.3F : 1.0F;
            }
        }
        int stainedLower = 0, stainedUpper = 0;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int sy = (int) Math.round(ChunkFilterGrid.getPaddedCell(cells, lx, lz).height * 256.0);
                var col = stainsOnly.column(lx, lz, sy, cells, 256);
                assertNotNull(col);
                for (int y = sy; y >= sy - 5; y--) {
                    var out = col.decorate(y, Blocks.STONE.defaultBlockState(), false);
                    if (!out.is(Blocks.STONE)) {
                        if (y < 96) stainedLower++;
                        else stainedUpper++;
                    }
                }
            }
        }
        assertTrue(stainedLower > 0, "Expected lower-flank/ledge mineral stains with AO disabled");
        assertTrue(stainedUpper > 0, "Expected crest/ledge mineral stains on upper peak with AO disabled");
    }

    private static GeologySampler twoPalettes() {
        return new GeologySampler() {
            @Override
            public RockSample sample(int x, double y, int z) {
                return new RockSample(RockType.CALCITE, this.bedding(x, y, z).lowerY());
            }

            @Override
            public Bedding bedding(int x, double y, int z) {
                return y < 110 ? new Bedding(0, 0, 0, 96, 110, RegionalSequence.CARBONATE_SHELF)
                    : new Bedding(0, 1, 0, 110, 124, RegionalSequence.RED_BEDS);
            }
        };
    }

    @Test
    void matchingBedsTrackTheSameBedContinuouslyWithoutFaultJumps() {
        var settings = GeologySettings.DISABLED;
        var geology = StructuredGeology.create(42, 256, 64, 0.1F, 1, settings);
        for (int x = -512; x < 512; x++) {
            var bed = geology.bedding(x, 110, 37);
            var matched = geology.matchingBedding(x + 1, 37, bed);
            assertNotNull(matched);
            assertEquals(bed.band(), matched.band());
            assertEquals(bed.index(), matched.index());
            assertTrue(Math.abs(bed.lowerY() - matched.lowerY()) < 3);
        }
    }
}

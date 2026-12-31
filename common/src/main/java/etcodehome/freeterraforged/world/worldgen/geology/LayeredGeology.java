package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Layers;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Tilted and folded, non-repeating beds within warped cellular geological provinces. */
public final class LayeredGeology implements GeologySampler {
    private static final int BAND_HEIGHT = 32;
    static final int BED_COUNT = 8;
    private static final double TRANSITION_WIDTH = 96.0;
    private static final double TAPER_HALF = 0.10;
    private static final int DARK_PALETTE = 3;
    private static final long COVER_SALT = 0x6a09e667f3bcc909L;
    private static final double[] SOLID_SMOOTH_14 = buildSmoothLut(14);
    private static final double[] SOLID_SMOOTH_6 = buildSmoothLut(6);
    private static final double[] SOLID_SMOOTH_3 = buildSmoothLut(3);

    private static double[] buildSmoothLut(int period) {
        double[] lut = new double[period];
        for (int i = 0; i < period; i++) {
            double t = i / (double) period;
            lut[i] = t * t * (3.0 - 2.0 * t);
        }
        return lut;
    }
    private static final RockType[][] PALETTES = {
        {RockType.STONE, RockType.ANDESITE, RockType.TUFF},
        {RockType.DIORITE, RockType.CALCITE},
        {RockType.GRANITE, RockType.DRIPSTONE, RockType.PACKED_MUD},
        {RockType.BLACKSTONE, RockType.DEEPSLATE, RockType.BASALT}
    };
    public enum FormationStyle { BEDDED, MASSIVE, FOLDED }
    enum Stratigraphy { LEGACY, BASEMENT, COVER }
    private static final FormationStyle[] FORMATIONS = FormationStyle.values();
    // Each profile fills the full 32-block band before bed thickness scaling.
    private static final int[][] FORMATION_THICKNESSES = {
        {3, 2, 3, 2, 8, 3, 8, 3},
        {6, 1, 6, 1, 8, 1, 8, 1},
        {7, 2, 2, 5, 7, 2, 2, 5}
    };

    static FormationStyle formationFor(long province) {
        return FORMATIONS[(int) Math.floorMod(mix(province + 941L), 3L)];
    }

    static int paletteIndex(long province) {
        // Allocate about one quarter of provinces to the dark palette while preserving the other host palettes.
        return (mix(province + 1889L) & 3L) == 0 ? DARK_PALETTE : Math.floorMod(province, DARK_PALETTE);
    }

    private final long seed;
    private final long regionalSeed;
    private final int regionSize;
    private final int seaLevel;
    private final double tiltX, tiltZ, foldStrength;
    private final Layers layers;
    private final double bandHeight;
    private final float regionalBeds;
    private final Stratigraphy stratigraphy;
    private final @Nullable RegionalSequence previewSequence;
    private final @Nullable VolcanoField volcanoField;
    private final boolean geologicalDistribution;
    private final ResolvedPalette[] regionalPalettes = new ResolvedPalette[RegionalSequence.values().length];
    private final SolidPalette[] solidPalettes = new SolidPalette[RegionalSequence.values().length];
    private final int[] paletteWeights = new int[this.regionalPalettes.length];
    // Bounded per-worker caches reuse columns and Voronoi cell grids revisited by surface rules.
    private final ThreadLocal<WorkerState> cache = ThreadLocal.withInitial(WorkerState::new);

    public LayeredGeology(long seed, int regionSize, int seaLevel) {
        this(seed, regionSize, seaLevel, 0.06F, 1.0F);
    }

    public LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding) {
        this(seed, regionSize, seaLevel, tilt, folding, Layers.DEFAULT);
    }

    public LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, 0);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, Stratigraphy.LEGACY);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, stratigraphy, Map.of(), null);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy, Map<RegionalSequence, RegionalPalette> palettes,
                   @Nullable RegionalSequence previewSequence) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, stratigraphy, palettes, previewSequence, null);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy, Map<RegionalSequence, RegionalPalette> palettes,
                   @Nullable RegionalSequence previewSequence, @Nullable VolcanoField volcanoField) {
        this(seed, regionSize, seaLevel, tilt, folding, layers, regionalBeds, stratigraphy, palettes,
            previewSequence, volcanoField, false);
    }

    LayeredGeology(long seed, int regionSize, int seaLevel, float tilt, float folding, Layers layers, float regionalBeds,
                   Stratigraphy stratigraphy, Map<RegionalSequence, RegionalPalette> palettes,
                   @Nullable RegionalSequence previewSequence, @Nullable VolcanoField volcanoField,
                   boolean geologicalDistribution) {
        this.seed = stratigraphy == Stratigraphy.COVER ? seed ^ COVER_SALT : seed;
        this.regionalSeed = seed;
        this.regionSize = Math.max(64, regionSize);
        this.seaLevel = seaLevel;
        double angle = unit(mix(this.seed + 12768L)) * Math.PI * 2;
        double slope = Math.clamp(tilt, 0.0F, 1.0F);
        this.tiltX = Math.cos(angle) * slope;
        this.tiltZ = Math.sin(angle) * slope;
        this.foldStrength = Math.clamp(folding, 0.0F, 2.0F);
        this.layers = layers;
        this.bandHeight = BAND_HEIGHT * (double) layers.bedThicknessScale();
        this.regionalBeds = regionalBeds;
        this.stratigraphy = stratigraphy;
        this.previewSequence = previewSequence;
        this.volcanoField = volcanoField;
        this.geologicalDistribution = geologicalDistribution;
        java.util.Arrays.fill(this.paletteWeights, RegionalPalette.DEFAULT_WEIGHT);
        palettes.forEach((sequence, palette) -> {
            this.paletteWeights[sequence.ordinal()] = palette.weight();
            this.regionalPalettes[sequence.ordinal()] = new ResolvedPalette(sequence, palette);
        });
        for (RegionalSequence sequence : RegionalSequence.values()) {
            if (sequence.isSolid()) {
                this.solidPalettes[sequence.ordinal()] = new SolidPalette(sequence, this.regionalPalettes[sequence.ordinal()]);
            }
        }
    }

    public static LayeredGeology preview(long seed, int regionSize, int seaLevel, float tilt, float folding,
                                         GeologySettings settings, RegionalSequence sequence) {
        return new LayeredGeology(seed, regionSize, seaLevel, tilt, folding, settings.layers(),
            settings.decoration().regionalBeds(), Stratigraphy.BASEMENT, settings.regionalPalettes(), sequence,
            null, settings.geologicalDistribution());
    }

    @Override
    public RockSample sample(int x, double y, int z) {
        return this.sample(x, y, z, 0, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure) {
        return this.sample(x, y, z, cliffExposure, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, float cliffExposure, float mesaWeight) {
        if (!Double.isFinite(y)) {
            throw new IllegalArgumentException("Geology requires a finite elevation");
        }
        float clampedMesa = Math.clamp(mesaWeight, 0.0F, 1.0F);
        ColumnCache cache = this.column(x, z, clampedMesa);
        if (cache.cliffExposure != cliffExposure) {
            cache.cliffExposure = cliffExposure;
            cache.band = Long.MIN_VALUE;
            cache.rock = null;
        }
        if (cache.rock != null && y >= cache.rock.lowerBoundaryY() && y < cache.upper) {
            return cache.rock;
        }
        if (this.stratigraphy != Stratigraphy.LEGACY && cache.provinceCount == 1 && cache.sequences[0].isSolid()) {
            int localFloorY = (int) Math.floor(y);
            cache.upper = localFloorY + 1.0;
            return cache.rock = this.sampleSolidAt(cache, cache.provinces[0], cache.sequences[0], localFloorY, localFloorY);
        }
        long band = this.bandAt(cache, y);
        double base = cache.reference + band * this.bandHeight;
        double bandEnd = cache.reference + (band + 1.0) * this.bandHeight;
        if (cache.band != band) {
            this.prepareBand(cache, band);
        }
        for (int bed = BED_COUNT - 1; bed >= 0; bed--) {
            double lower = base + cache.offsets[bed];
            double upper = bed == BED_COUNT - 1 ? bandEnd : base + cache.offsets[bed + 1];
            if (y >= lower) {
                if (this.stratigraphy != Stratigraphy.LEGACY) {
                    if (cache.bedTapered[bed]) {
                        double mid = 0.5 * (lower + upper);
                        double half = 0.5 * (upper - lower) * cache.bedCenterFrac[bed];
                        double cLo = mid - half;
                        double cHi = mid + half;
                        if (y >= cHi) {
                            return this.sampleTaperOuter(cache, bed, y, cHi, upper);
                        }
                        if (y < cLo) {
                            return this.sampleTaperOuter(cache, bed, y, lower, cLo);
                        }
                        int cSite = cache.bedCenterSite[bed];
                        RegionalSequence cSeq = cache.sequences[cSite];
                        if (cSeq.isSolid()) {
                            int localFloorY = (int) Math.floor(y);
                            double solidLower = Math.max(cLo, (double) localFloorY);
                            cache.upper = Math.min(cHi, (double) (localFloorY + 1));
                            return cache.rock = this.sampleSolidAt(cache, cache.provinces[cSite], cSeq, localFloorY, solidLower);
                        }
                        double cThick = cache.contrastThickness[bed];
                        if (cache.contrasts[bed] != null && cThick > 1e-5) {
                            double seamTop = cLo + cThick;
                            if (y < seamTop) {
                                cache.upper = seamTop;
                                return cache.rock = new RockSample(cache.contrasts[bed], cLo, cache.contrastBlocks[bed]);
                            }
                            cLo = seamTop;
                        }
                        cache.upper = cHi;
                        return cache.rock = new RockSample(cache.types[bed], cLo, cache.hostBlocks[bed]);
                    }
                    int sel = cache.bedSites[bed];
                    RegionalSequence seq = cache.sequences[sel];
                    if (seq != null && seq.isSolid()) {
                        int localFloorY = (int) Math.floor(y);
                        double solidLower = Math.max(lower, (double) localFloorY);
                        cache.upper = Math.min(upper, (double) (localFloorY + 1));
                        return cache.rock = this.sampleSolidAt(cache, cache.provinces[sel], seq, localFloorY, solidLower);
                    }
                }
                RockType lens = bed == cache.gravelBed ? RockType.GRAVEL : cache.contrasts[bed];
                double thickness = bed == cache.gravelBed ? cache.gravelThickness : cache.contrastThickness[bed];
                if (lens != null && thickness > 1e-5) {
                    double lensTop = lower + thickness;
                    if (y < lensTop) {
                        cache.upper = lensTop;
                        BlockState override = bed == cache.gravelBed ? null : cache.contrastBlocks[bed];
                        return cache.rock = new RockSample(lens, lower, override);
                    }
                    lower = lensTop;
                }
                if (cache.lenses[bed] != null && cache.lensThickness[bed] > 1e-5) {
                    double lensTop = lower + cache.lensThickness[bed];
                    if (y < lensTop) {
                        cache.upper = lensTop;
                        return cache.rock = new RockSample(cache.lenses[bed], lower, cache.lensBlocks[bed]);
                    }
                    lower = lensTop;
                }
                cache.upper = upper;
                return cache.rock = new RockSample(cache.types[bed], lower, cache.hostBlocks[bed]);
            }
        }
        throw new IllegalStateException("No geological bed at elevation " + y);
    }

    WorkerState worker() {
        return this.cache.get();
    }

    ColumnCache prepareColumn(WorkerState worker, int x, int z, float cliffExposure, float mesaWeight) {
        float clampedMesa = mesaWeight <= 0.0F ? 0.0F : (mesaWeight >= 1.0F ? 1.0F : mesaWeight);
        ColumnCache cache = this.column(worker, x, z, clampedMesa);
        if (cache.cliffExposure != cliffExposure) {
            cache.cliffExposure = cliffExposure;
            cache.band = Long.MIN_VALUE;
            cache.rock = null;
        }
        return cache;
    }

    /**
     * Zero-allocation top-down band sweep appending descending spans to {@code out} for
     * {@code [bottomY..topY]}. Bit-for-bit identical to calling {@link #sample} per Y.
     */
    void fillLayeredSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            double displacement,
            float cliffExposure,
            float mesaWeight,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        if (topY < bottomY) {
            return;
        }
        WorkerState worker = this.cache.get();
        ColumnCache cache = this.prepareColumn(worker, x, z, cliffExposure, mesaWeight);
        this.fillLayeredSpanPrepared(
            worker, cache, topY, bottomY, null,
            cliffExposure, oreCompatibleOnly, fallbackState, out
        );
    }

    void fillLayeredSpanPrepared(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            float cliffExposure,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        if (topY < bottomY) {
            return;
        }
        if (this.stratigraphy != Stratigraphy.LEGACY) {
            if (cache.provinceCount == 1) {
                this.fillLayeredSpanSingleProvince(
                    worker, cache, topY, bottomY, drape,
                    cliffExposure, oreCompatibleOnly, fallbackState, out
                );
                return;
            }
            this.fillLayeredSpanMultiProvince(
                worker, cache, topY, bottomY, drape,
                cliffExposure, oreCompatibleOnly, fallbackState, out
            );
            return;
        }
        this.fillLayeredSpanLegacy(
            worker, cache, topY, bottomY, drape,
            oreCompatibleOnly, fallbackState, out
        );
    }

    static final class BedBounds {
        long band;
        int index;
        double worldLower;
        double worldUpper;
    }

    void findDrapedBedBounds(
            WorkerState worker,
            ColumnCache cache,
            StructuredGeology.Column drape,
            int worldY,
            boolean oreCompatibleOnly,
            BedBounds out
    ) {
        double localY = drape.worldToCoverLocalProbe(worldY);
        long band = this.bandAt(cache, localY);
        double base = cache.reference + band * this.bandHeight;
        while (drape.coverLocalToWorld(base) > (double) worldY) {
            band--;
            base = cache.reference + band * this.bandHeight;
        }
        double[] offsets;
        if (this.stratigraphy == Stratigraphy.LEGACY) {
            if (cache.offsetBand != band) {
                this.prepareOffsetsOnly(cache, band);
            }
            offsets = cache.offsets;
        } else if (cache.provinceCount == 1) {
            SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
            BandTemplate tpl = worker.bandTemplate(this, seam, cache.provinces[0], cache.sequences[0], band, oreCompatibleOnly);
            offsets = tpl.offsets;
        } else {
            SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
            offsets = worker.scratchOffsets;
            offsets[0] = 0.0;
            offsets[BED_COUNT] = this.bandHeight;
            this.prepareMultiBandTemplates(worker, cache, seam, band, cache.provinceCount, oreCompatibleOnly,
                worker.scratchTemplates, offsets);
        }
        int bed = BED_COUNT - 1;
        while (bed > 0 && (localY < base + offsets[bed] || drape.coverLocalToWorld(base + offsets[bed]) > (double) worldY)) {
            bed--;
        }
        double localLower = base + offsets[bed];
        double localUpper = bed == BED_COUNT - 1
            ? cache.reference + (band + 1.0) * this.bandHeight
            : base + offsets[bed + 1];
        out.band = band;
        out.index = bed;
        out.worldLower = drape.coverLocalToWorld(localLower);
        out.worldUpper = drape.coverLocalToWorld(localUpper);
    }

    private static double toLocalProbe(int wy, @Nullable StructuredGeology.Column drape) {
        return drape == null ? (double) wy : drape.worldToCoverLocalProbe(wy);
    }

    private static double toWorld(double localY, @Nullable StructuredGeology.Column drape) {
        return drape == null ? localY : drape.coverLocalToWorld(localY);
    }

    private void fillLayeredSpanLegacy(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        int curY = topY;
        while (curY >= bottomY) {
            double localTop = toLocalProbe(curY, drape);
            long band = this.bandAt(cache, localTop);
            double base = cache.reference + band * this.bandHeight;
            while (toWorld(base, drape) > (double) curY) {
                band--;
                base = cache.reference + band * this.bandHeight;
            }
            if (cache.band != band) {
                this.prepareBand(worker, cache, band);
            }
            double[] offsets = cache.offsets;
            for (int bed = BED_COUNT - 1; bed >= 0 && curY >= bottomY; bed--) {
                double bedLower = base + offsets[bed];
                if (toWorld(bedLower, drape) > (double) curY) {
                    continue;
                }
                boolean isGravelBed = bed == cache.gravelBed;
                RockType accentType = isGravelBed ? RockType.GRAVEL : cache.contrasts[bed];
                double accentThick = isGravelBed ? cache.gravelThickness : cache.contrastThickness[bed];
                boolean hasAccent = accentType != null && accentThick > 1e-5;
                double accTop = hasAccent ? bedLower + accentThick : bedLower;

                RockType lensType = cache.lenses[bed];
                double lensThick = cache.lensThickness[bed];
                boolean hasLens = lensType != null && lensThick > 1e-5;
                double hostLower = hasLens ? accTop + lensThick : accTop;

                BlockState hostMat = resolveState(cache.types[bed], cache.hostBlocks[bed], oreCompatibleOnly, fallbackState);
                BlockState lensMat = hasLens ? resolveState(lensType, cache.lensBlocks[bed], oreCompatibleOnly, fallbackState) : null;
                BlockState accentMat = hasAccent
                    ? resolveState(accentType, isGravelBed ? null : cache.contrastBlocks[bed], oreCompatibleOnly, fallbackState) : null;
                curY = writeBedSubLayers(
                    curY, bottomY, drape, bedLower, accTop, hostLower,
                    hostMat, lensMat, accentMat, out
                );
            }
        }
    }

    /**
     * Ultra-fast band sweep for single-province non-legacy columns.
     * Reuses a chunk-coherent {@link BandTemplate} cached per {@code (province, sequence, band)}.
     */
    private void fillLayeredSpanSingleProvince(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            float cliffExposure,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        long province = cache.provinces[0];
        RegionalSequence sequence = cache.sequences[0];
        if (sequence.isSolid()) {
            this.fillSolidSpan(worker, cache, province, sequence, topY, bottomY, drape, oreCompatibleOnly, fallbackState, out);
            return;
        }
        BlockState gravelState = resolveState(RockType.GRAVEL, null, oreCompatibleOnly, fallbackState);
        int curY = topY;
        while (curY >= bottomY) {
            double localTop = toLocalProbe(curY, drape);
            long band = this.bandAt(cache, localTop);
            double base = cache.reference + band * this.bandHeight;
            while (toWorld(base, drape) > (double) curY) {
                band--;
                base = cache.reference + band * this.bandHeight;
            }
            SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
            BandTemplate tpl = worker.bandTemplate(this, seam, province, sequence, band, oreCompatibleOnly);
            curY = this.fillBandSingle(
                cache, seam, tpl, base, curY, bottomY, drape,
                cliffExposure, fallbackState, gravelState, out
            );
        }
    }

    private int fillBandSingle(
            ColumnCache cache,
            SeamBandInfo seam,
            BandTemplate tpl,
            double base,
            int curY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            float cliffExposure,
            @Nullable BlockState fallbackState,
            @Nullable BlockState gravelState,
            ColumnSpans out
    ) {
        double lensStrength = cache.lensStrength;
        double maxLensThick = this.layers.lensThickness();
        double contrastWidth = this.layers.contrastThickness() * 0.7;
        double gravelSetting = this.layers.gravelThickness();
        double[] offsets = tpl.offsets;
        int gravelBed = tpl.gravelBed;
        double seamNoise = Double.NaN;
        for (int bed = BED_COUNT - 1; bed >= 0 && curY >= bottomY; bed--) {
            double bedLower = base + offsets[bed];
            if (toWorld(bedLower, drape) > (double) curY) {
                continue;
            }
            double bedHeight = offsets[bed + 1] - offsets[bed];
            double accentThick = 0.0;
            BlockState accentMat = null;
            if (bed == gravelBed) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                double envelope = clamp01(0.4 + 1.6 * seamNoise);
                accentThick = Math.min(envelope * gravelSetting, Math.max(0.0, bedHeight - 1.0));
                accentMat = gravelState;
            } else if (tpl.hasContrast[bed]) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                accentThick = computeContrastThickness(seamNoise, bed == seam.markerBed, bedHeight, contrastWidth, cliffExposure);
                accentMat = tpl.contrastState(bed, fallbackState);
            }
            double accTop = (accentMat != null && accentThick > 1e-5) ? bedLower + accentThick : bedLower;
            double lensThick = 0.0;
            BlockState lensMat = null;
            if (tpl.hasLensCandidate[bed] && lensStrength > 1e-5) {
                lensThick = computeLensThickness(seam.noise120(cache, bed), lensStrength, maxLensThick, bedHeight, accentThick);
                if (lensThick > 1e-5) {
                    lensMat = tpl.lensState(bed, fallbackState);
                }
            }
            BlockState hostMat = tpl.hostState(bed, fallbackState);
            curY = writeBedSubLayers(
                curY, bottomY, drape, bedLower, accTop,
                lensMat != null ? accTop + lensThick : accTop,
                hostMat, lensMat, accentMat != null && accentThick > 1e-5 ? accentMat : null,
                out
            );
        }
        return curY;
    }

    /**
     * High-speed band sweep for multi-province non-legacy columns (volcano aprons, Voronoi province
     * transitions, and badlands blend zones). Split into small C2-friendly methods so HotSpot
     * compiles and inlines immediately even during cold startup.
     */
    private void fillLayeredSpanMultiProvince(
            WorkerState worker,
            ColumnCache cache,
            int topY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            float cliffExposure,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        int pCount = cache.provinceCount;
        BlockState gravelState = resolveState(RockType.GRAVEL, null, oreCompatibleOnly, fallbackState);
        cache.ensureNoise24();
        BandTemplate[] tpls = worker.scratchTemplates;
        double[] offsets = worker.scratchOffsets;
        offsets[0] = 0.0;
        offsets[BED_COUNT] = this.bandHeight;
        int curY = topY;
        while (curY >= bottomY) {
            double localTop = toLocalProbe(curY, drape);
            long band = this.bandAt(cache, localTop);
            double base = cache.reference + band * this.bandHeight;
            while (toWorld(base, drape) > (double) curY) {
                band--;
                base = cache.reference + band * this.bandHeight;
            }
            SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
            this.prepareMultiBandTemplates(worker, cache, seam, band, pCount, oreCompatibleOnly, tpls, offsets);
            curY = this.fillBandMulti(
                worker, cache, seam, tpls, offsets, base, curY, bottomY, drape,
                cliffExposure, fallbackState, gravelState, out
            );
        }
    }

    private void prepareMultiBandTemplates(
            WorkerState worker,
            ColumnCache cache,
            SeamBandInfo seam,
            long band,
            int pCount,
            boolean oreCompatibleOnly,
            BandTemplate[] tpls,
            double[] offsets
    ) {
        long[] provinces = cache.provinces;
        RegionalSequence[] sequences = cache.sequences;
        double[] weights = cache.weights;
        double bh = this.bandHeight;
        if (pCount == 2) {
            BandTemplate tpl0 = worker.bandTemplate(this, seam, provinces[0], sequences[0], band, oreCompatibleOnly);
            tpls[0] = tpl0;
            BandTemplate tpl1 = worker.bandTemplate(this, seam, provinces[1], sequences[1], band, oreCompatibleOnly, tpls, 1);
            tpls[1] = tpl1;
            double w0 = weights[0];
            double w1 = weights[1];
            double[] rc0 = tpl0.rawContact;
            double[] rc1 = tpl1.rawContact;
            for (int bed = 1; bed < BED_COUNT; bed++) {
                offsets[bed] = (0.75 * (w0 * rc0[bed] + w1 * rc1[bed]) + 0.03125 * bed) * bh;
            }
            return;
        }
        for (int s = 0; s < pCount; s++) {
            tpls[s] = worker.bandTemplate(this, seam, provinces[s], sequences[s], band, oreCompatibleOnly, tpls, s);
        }
        for (int bed = 1; bed < BED_COUNT; bed++) {
            double blended = 0.0;
            for (int s = 0; s < pCount; s++) {
                blended += weights[s] * tpls[s].rawContact[bed];
            }
            offsets[bed] = (0.75 * blended + 0.03125 * bed) * bh;
        }
    }

    private int fillBandMulti(
            WorkerState worker,
            ColumnCache cache,
            SeamBandInfo seam,
            BandTemplate[] tpls,
            double[] offsets,
            double base,
            int curY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            float cliffExposure,
            @Nullable BlockState fallbackState,
            @Nullable BlockState gravelState,
            ColumnSpans out
    ) {
        double lensStrength = cache.lensStrength;
        double maxLensThick = this.layers.lensThickness();
        double contrastWidth = this.layers.contrastThickness() * 0.7;
        double gravelSetting = this.layers.gravelThickness();
        int rawGravelBed = seam.rawGravelBed;
        int markerBed = seam.markerBed;
        long band = seam.band;
        int[] bedSites = worker.scratchBedSites;
        TaperInfo taper = worker.scratchTaper;
        TaperInfo prevTaper = worker.scratchPrevTaper;
        seam.ensureNoise24(cache);
        double seamNoise = Double.NaN;
        int computedMask = 0;
        for (int bed = BED_COUNT - 1; bed >= 0 && curY >= bottomY; bed--) {
            double bedLower = base + offsets[bed];
            if (toWorld(bedLower, drape) > (double) curY) {
                continue;
            }
            computeBedTaper(cache, seam, band, bed, taper);
            int topSite = taper.tapered ? taper.outerSite : taper.centerSite;
            bedSites[bed] = topSite;
            computedMask |= (1 << bed);
            if (taper.tapered) {
                double bedUpper = base + offsets[bed + 1];
                double mid = 0.5 * (bedLower + bedUpper);
                double half = 0.5 * (bedUpper - bedLower) * taper.centerFrac;
                double cLo = mid - half;
                double cHi = mid + half;
                BandTemplate outerTpl = tpls[taper.outerSite];
                BandTemplate centerTpl = tpls[taper.centerSite];
                curY = this.writeTaperOuterSpan(worker, cache, outerTpl, bed, curY, bottomY, drape, cHi, fallbackState, out);
                if (curY < bottomY) break;
                if (centerTpl.isSolid) {
                    double wCLo = toWorld(cLo, drape);
                    if (wCLo <= (double) curY) {
                        int yLo = clampWorldLower(wCLo, bottomY, curY);
                        this.fillSolidSpan(worker, cache, centerTpl.province, centerTpl.sequence, curY, yLo, drape, centerTpl.oreCompatibleOnly, fallbackState, out);
                        curY = yLo - 1;
                    }
                } else {
                    double cThick = 0.0;
                    BlockState cMat = null;
                    if (taper.centerFrac > 0.45 && centerTpl.contrastBaseEligible[bed] && !(bed == rawGravelBed && centerTpl.gravelAllowed)) {
                        if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                        double seamFade = clamp01((taper.centerFrac - 0.45) / 0.55);
                        double rawT = computeContrastThickness(seamNoise, bed == markerBed, cHi - cLo, contrastWidth, cliffExposure);
                        cThick = Math.min(rawT * seamFade, Math.max(0.0, (cHi - cLo) - 1.0));
                        if (cThick > 1e-5) {
                            cMat = centerTpl.contrastState(bed, fallbackState);
                        }
                    }
                    double hostLower = cMat != null ? cLo + cThick : cLo;
                    curY = writeBedSubLayers(
                        curY, bottomY, drape, cLo, hostLower, hostLower,
                        centerTpl.hostState(bed, fallbackState), null, cMat, out
                    );
                }
                if (curY < bottomY) break;
                curY = this.writeTaperOuterSpan(worker, cache, outerTpl, bed, curY, bottomY, drape, bedLower, fallbackState, out);
                continue;
            }
            int sel = taper.centerSite;
            BandTemplate tpl = tpls[sel];
            if (tpl.isSolid) {
                double wBedLower = toWorld(bedLower, drape);
                if (wBedLower <= (double) curY) {
                    int yLo = clampWorldLower(wBedLower, bottomY, curY);
                    this.fillSolidSpan(worker, cache, tpl.province, tpl.sequence, curY, yLo, drape, tpl.oreCompatibleOnly, fallbackState, out);
                    curY = yLo - 1;
                }
                continue;
            }
            double bedHeight = offsets[bed + 1] - offsets[bed];
            boolean isGravelBed = bed == rawGravelBed && tpl.gravelAllowed;
            boolean needContrast = !isGravelBed && tpl.contrastBaseEligible[bed];
            boolean needLens = tpl.lensBaseEligible[bed] && lensStrength > 1e-5;
            boolean unitContact = true;
            if (bed > 0 && (needContrast || needLens)) {
                int prevBit = 1 << (bed - 1);
                int prevSel;
                if ((computedMask & prevBit) != 0) {
                    prevSel = bedSites[bed - 1];
                } else {
                    computeBedTaper(cache, seam, band, bed - 1, prevTaper);
                    prevSel = prevTaper.tapered ? prevTaper.outerSite : prevTaper.centerSite;
                    bedSites[bed - 1] = prevSel;
                    computedMask |= prevBit;
                }
                unitContact = prevSel == sel
                    ? tpl.sameSiteUnitContact[bed]
                    : (tpls[prevSel].isSolid
                        || tpls[prevSel].hostTypes[bed - 1] != tpl.hostTypes[bed]
                        || tpls[prevSel].hostBlocks[bed - 1] != tpl.hostBlocks[bed]);
            }
            double accentThick = 0.0;
            BlockState accentMat = null;
            if (isGravelBed) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                double envelope = clamp01(0.4 + 1.6 * seamNoise);
                accentThick = Math.min(envelope * gravelSetting, Math.max(0.0, bedHeight - 1.0));
                accentMat = gravelState;
            } else if (needContrast && unitContact) {
                if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                accentThick = computeContrastThickness(seamNoise, bed == markerBed, bedHeight, contrastWidth, cliffExposure);
                accentMat = tpl.contrastState(bed, fallbackState);
            }
            double accTop = (accentMat != null && accentThick > 1e-5) ? bedLower + accentThick : bedLower;
            double lensThick = 0.0;
            BlockState lensMat = null;
            if (needLens && unitContact) {
                lensThick = computeLensThickness(seam.noise120(cache, bed), lensStrength, maxLensThick, bedHeight, accentThick);
                if (lensThick > 1e-5) {
                    lensMat = tpl.lensState(bed, fallbackState);
                }
            }
            BlockState hostMat = tpl.hostState(bed, fallbackState);
            curY = writeBedSubLayers(
                curY, bottomY, drape, bedLower, accTop,
                lensMat != null ? accTop + lensThick : accTop,
                hostMat, lensMat, accentMat != null && accentThick > 1e-5 ? accentMat : null,
                out
            );
        }
        return curY;
    }

    private static double clamp01(double v) {
        return v <= 0.0 ? 0.0 : (v >= 1.0 ? 1.0 : v);
    }

    private static double computeContrastThickness(
            double seamNoise, boolean isMarker, double bedHeight, double contrastWidth, float cliffExposure) {
        double seamEnvelope = clamp01(0.75 + 1.6 * seamNoise);
        double available = Math.max(0.0, bedHeight - 1.0);
        double thickness = (isMarker ? 0.5 + 0.5 * seamEnvelope : seamEnvelope) * Math.min(contrastWidth, available);
        if (thickness > 0.0 && cliffExposure > 0.0F) {
            double exposedThickness = Math.min(available, 2.0 * Math.min(1.0, contrastWidth));
            thickness += cliffExposure * Math.max(0.0, exposedThickness - thickness);
        }
        return thickness;
    }

    private static double computeLensThickness(
            double lensNoise, double lensStrength, double maxLensThick, double bedHeight, double accentThick) {
        double lensShape = clamp01(lensNoise * 2.5 - 0.15);
        if (lensShape <= 1e-5) {
            return 0.0;
        }
        double rawLens = lensShape * lensStrength * Math.min(maxLensThick, (bedHeight - 1.0) * 0.5);
        double maxAllowed = Math.max(0.0, bedHeight - accentThick - 1.0);
        return Math.min(rawLens, maxAllowed);
    }

    private static int writeBedSubLayers(
            int curY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            double bedLower,
            double accTop,
            double hostLower,
            @Nullable BlockState hostMat,
            @Nullable BlockState lensMat,
            @Nullable BlockState accentMat,
            ColumnSpans out
    ) {
        double wHostLower = toWorld(hostLower, drape);
        if (wHostLower <= (double) curY) {
            int yLo = clampWorldLower(wHostLower, bottomY, curY);
            out.add(curY, yLo, hostMat);
            curY = yLo - 1;
            if (curY < bottomY) return curY;
        }
        if (lensMat != null) {
            double wAccTop = toWorld(accTop, drape);
            if (wAccTop <= (double) curY) {
                int yLo = clampWorldLower(wAccTop, bottomY, curY);
                out.add(curY, yLo, lensMat);
                curY = yLo - 1;
                if (curY < bottomY) return curY;
            }
        }
        if (accentMat != null) {
            double wBedLower = toWorld(bedLower, drape);
            if (wBedLower <= (double) curY) {
                int yLo = clampWorldLower(wBedLower, bottomY, curY);
                out.add(curY, yLo, accentMat);
                curY = yLo - 1;
            }
        }
        return curY;
    }

    static int clampWorldLower(double worldLower, int minY, int maxY) {
        if (worldLower <= (double) minY) {
            return minY;
        }
        if (worldLower >= (double) maxY) {
            return maxY;
        }
        int yLo = (int) worldLower;
        return (double) yLo < worldLower ? yLo + 1 : yLo;
    }

    private static @Nullable BlockState resolveState(
            RockType type,
            @Nullable BlockState paletteBlock,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState
    ) {
        BlockState state;
        if (paletteBlock != null && (!oreCompatibleOnly || paletteBlock.is(BlockTags.STONE_ORE_REPLACEABLES))) {
            state = paletteBlock;
        } else {
            state = GeologicalSurfaceRules.materialFor(type, oreCompatibleOnly);
        }
        return state != null ? state : fallbackState;
    }

    @Override
    public Bedding bedding(int x, double y, int z) {
        return this.bedding(x, y, z, 0);
    }

    @Override
    public Bedding bedding(int x, double y, int z, float mesaWeight) {
        ColumnCache cache = this.column(x, z, Math.clamp(mesaWeight, 0.0F, 1.0F));
        long band = this.bandAt(cache, y);
        if (cache.offsetBand != band) this.prepareOffsetsOnly(cache, band);
        double base = cache.reference + band * this.bandHeight;
        int bed = BED_COUNT - 1;
        while (bed > 0 && y < base + cache.offsets[bed]) bed--;
        return this.bedding(cache, band, bed);
    }

    @Override
    public Bedding matchingBedding(int x, int z, Bedding bed) {
        ColumnCache cache = this.column(x, z, bed.sequence() == RegionalSequence.MESA ? 1.0F : 0.0F);
        if (cache.offsetBand != bed.band()) this.prepareOffsetsOnly(cache, bed.band());
        return this.bedding(cache, bed.band(), bed.index());
    }

    @Override
    public double matchingBeddingLowerY(int x, int z, Bedding bed) {
        ColumnCache cache = this.column(x, z, bed.sequence() == RegionalSequence.MESA ? 1.0F : 0.0F);
        if (cache.offsetBand != bed.band()) this.prepareOffsetsOnly(cache, bed.band());
        double base = cache.reference + bed.band() * this.bandHeight;
        return base + cache.offsets[bed.index()];
    }

    private Bedding bedding(ColumnCache cache, long band, int bed) {
        double base = cache.reference + band * this.bandHeight;
        double top = bed == BED_COUNT - 1 ? cache.reference + (band + 1.0) * this.bandHeight : base + cache.offsets[bed + 1];
        RegionalSequence seq;
        if (cache.band == band) {
            int site = cache.bedTapered[bed] && cache.bedCenterFrac[bed] >= 0.5
                ? cache.bedCenterSite[bed] : cache.bedSites[bed];
            seq = cache.sequences[site];
        } else if (cache.provinceCount == 1) {
            seq = cache.sequences[0];
        } else {
            cache.ensureNoise24();
            long seamHash = mix(this.seed ^ mix(band));
            seq = cache.sequences[selectProvinceFast(cache, bedHash(seamHash, bed))];
        }
        return new Bedding(band, bed, 0, base + cache.offsets[bed], top, seq);
    }

    private long bandAt(ColumnCache cache, double y) {
        long band = (long) Math.floor((y - cache.reference) / this.bandHeight);
        // Check the actual boundaries after floating-point subtraction and division.
        if (cache.reference + band * this.bandHeight > y) return band - 1;
        if (y >= cache.reference + (band + 1.0) * this.bandHeight) return band + 1;
        return band;
    }

    private ColumnCache column(int x, int z, float mesaWeight) {
        return this.column(this.cache.get(), x, z, mesaWeight);
    }

    private ColumnCache column(WorkerState worker, int x, int z, float mesaWeight) {
        ColumnCache[] columns = worker.columns;
        // 32x4 spatial tile covers an entire chunk width plus X borders across 4 consecutive Z rows
        // with zero collisions for OutcropDecoration's (x+-1, z+-1) neighbor lookups while staying L3-resident.
        int slot = ((z & 3) << 5) | (x & 31);
        ColumnCache cache = columns[slot];
        if (cache == null) {
            cache = columns[slot] = new ColumnCache();
        }
        if (!cache.initialized || cache.x != x || cache.z != z || cache.mesaWeight != mesaWeight) {
            cache.initialized = true;
            cache.x = x;
            cache.z = z;
            cache.mesaWeight = mesaWeight;
            cache.noise24Ready = false;
            cache.noise96Ready = false;
            cache.noise120Ready = false;
            cache.solidNoiseReady = false;
            this.prepareProvinces(cache, worker, x, z, mesaWeight);
            cache.band = Long.MIN_VALUE;
            cache.offsetBand = Long.MIN_VALUE;
            cache.rock = null;
        }
        return cache;
    }

    private void prepareOffsetsOnly(ColumnCache cache, long band) {
        cache.offsetBand = band;
        long mixedBand = mix(band);
        if (this.stratigraphy == Stratigraphy.LEGACY) {
            this.prepareLegacyOffsets(cache, band, mixedBand);
        } else {
            this.prepareRegionalOffsets(cache, band, mixedBand);
        }
    }

    private void prepareBand(ColumnCache cache, long band) {
        this.prepareBand(this.cache.get(), cache, band);
    }

    private void prepareBand(WorkerState worker, ColumnCache cache, long band) {
        cache.band = band;
        SeamBandInfo seam = worker.seamBand(band, this.seed, this.regionalBeds, this.layers.contrastFrequency());
        long mixedBand = seam.mixedBand;
        long seamHash = seam.seamHash;
        boolean legacy = this.stratigraphy == Stratigraphy.LEGACY;
        if (cache.offsetBand != band) {
            cache.offsetBand = band;
            if (legacy) {
                this.prepareLegacyOffsets(cache, band, mixedBand);
            } else {
                this.prepareRegionalOffsets(cache, band, mixedBand);
            }
        }
        // Let each bed cross the transition at its own position. All contacts still blend geometrically.
        if (cache.provinceCount == 1) {
            for (int bed = 0; bed < BED_COUNT; bed++) {
                cache.bedSites[bed] = 0;
                cache.bedTapered[bed] = false;
            }
        } else {
            cache.ensureNoise24();
            seam.ensureNoise24(cache);
            TaperInfo taper = worker.scratchTaper;
            for (int bed = 0; bed < BED_COUNT; bed++) {
                if (legacy) {
                    cache.bedSites[bed] = selectProvincePrepared(cache, seam, bed);
                    cache.bedTapered[bed] = false;
                } else {
                    computeBedTaper(cache, seam, band, bed, taper);
                    cache.bedTapered[bed] = taper.tapered;
                    cache.bedCenterSite[bed] = taper.centerSite;
                    cache.bedOuterSite[bed] = taper.outerSite;
                    cache.bedCenterFrac[bed] = taper.centerFrac;
                    // bedSites stores the site exposed at the top of the bed (outerSite when tapered, else centerSite).
                    cache.bedSites[bed] = taper.tapered ? taper.outerSite : taper.centerSite;
                }
            }
        }
        int gravelBed = seam.rawGravelBed;
        // Seam placement and thickness are shared across provinces so seams continue through contacts.
        cache.gravelBed = !cache.bedTapered[gravelBed] && this.layers.gravelThickness() > 0 && seam.gravelBitSet
            && (legacy || cache.sequences[cache.bedSites[gravelBed]].gravelSeams) ? gravelBed : -1;
        double seamNoise = Double.NaN;
        if (cache.gravelBed >= 0) {
            seamNoise = seam.noise96(cache);
            double envelope = Math.clamp(0.4 + 1.6 * seamNoise, 0.0, 1.0);
            double bedHeight = cache.offsets[cache.gravelBed + 1] - cache.offsets[cache.gravelBed];
            cache.gravelThickness = Math.min(envelope * this.layers.gravelThickness(), Math.max(0, bedHeight - 1));
        }
        int markerBed = seam.markerBed;
        double contrastWidth = this.layers.contrastThickness() * (legacy ? 1.0 : 0.7);
        double maxLensThick = this.layers.lensThickness();
        for (int bed = 0; bed < BED_COUNT; bed++) {
            long detailHash = seam.detailHashes[bed];
            if (!legacy && cache.bedTapered[bed]) {
                int oSite = cache.bedOuterSite[bed];
                RegionalSequence oSeq = cache.sequences[oSite];
                RegionalSequence.Profile oProf = cache.profiles[oSite];
                ResolvedPalette oOverride = this.regionalPalettes[oSeq.ordinal()];
                cache.outerTypes[bed] = oProf.rock(bed);
                cache.outerHostBlocks[bed] = oOverride == null ? null : oOverride.host(oProf, band, bed);

                int cSite = cache.bedCenterSite[bed];
                RegionalSequence cSeq = cache.sequences[cSite];
                RegionalSequence.Profile cProf = cache.profiles[cSite];
                ResolvedPalette cOverride = this.regionalPalettes[cSeq.ordinal()];
                cache.types[bed] = cProf.rock(bed);
                cache.hostBlocks[bed] = cOverride == null ? null : cOverride.host(cProf, band, bed);
                cache.lenses[bed] = null;
                cache.lensBlocks[bed] = null;
                cache.lensThickness[bed] = 0;
                cache.contrasts[bed] = null;
                cache.contrastBlocks[bed] = null;
                cache.contrastThickness[bed] = 0;
                double cFrac = cache.bedCenterFrac[bed];
                boolean centerGravel = bed == gravelBed && this.layers.gravelThickness() > 0
                    && seam.gravelBitSet && cSeq.gravelSeams;
                if (!cSeq.isSolid() && cFrac > 0.45 && !centerGravel && (bed == markerBed || seam.contrastEligible[bed])) {
                    cache.contrasts[bed] = cSeq.marker == cache.types[bed] ? cSeq.lens : cSeq.marker;
                    if (cOverride != null) cache.contrastBlocks[bed] = ResolvedPalette.pick(cOverride.contrast, band + bed);
                    if (Double.isNaN(seamNoise)) seamNoise = seam.noise96(cache);
                    double wedgeHeight = (cache.offsets[bed + 1] - cache.offsets[bed]) * cFrac;
                    double seamFade = clamp01((cFrac - 0.45) / 0.55);
                    double rawT = computeContrastThickness(seamNoise, bed == markerBed, wedgeHeight, contrastWidth, cache.cliffExposure);
                    cache.contrastThickness[bed] = Math.min(rawT * seamFade, Math.max(0.0, wedgeHeight - 1.0));
                }
                continue;
            }
            int selected = cache.bedSites[bed];
            RegionalSequence sequence = cache.sequences[selected];
            RegionalSequence.Profile profile = cache.profiles[selected];
            ResolvedPalette override = sequence == null ? null : this.regionalPalettes[sequence.ordinal()];
            int paletteIndex = 0;
            RockType[] palette = null;
            int host = 0;
            if (legacy) {
                long province = cache.provinces[selected];
                long hash = mix(this.seed ^ province ^ mixedBand);
                FormationStyle style = formationFor(province);
                int materialBed = style == FormationStyle.MASSIVE ? bed / 4 : bed;
                long bedHashVal = mix(hash ^ mix(materialBed + 137L));
                paletteIndex = paletteIndex(province);
                palette = PALETTES[paletteIndex];
                long hostHash = bedHashVal;
                if (style == FormationStyle.BEDDED && this.regionalBeds > 0 && unit(mix(hash + 853)) < this.regionalBeds) {
                    hostHash = mix(hash + 857) + (bed & 1);
                }
                host = Math.floorMod(hostHash, palette.length);
                cache.types[bed] = palette[host];
                double texture = noise(bedHashVal + 503, cache.x / 18.0, cache.z / 18.0);
                if (texture > 0.45) {
                    cache.types[bed] = palette[Math.floorMod(hostHash + 1, palette.length)];
                }
            } else {
                cache.types[bed] = profile.rock(bed);
            }
            cache.hostBlocks[bed] = override == null ? null : override.host(profile, band, bed);
            if (!legacy && sequence.isSolid()) {
                cache.lenses[bed] = null;
                cache.lensBlocks[bed] = null;
                cache.lensThickness[bed] = 0;
                cache.contrasts[bed] = null;
                cache.contrastBlocks[bed] = null;
                cache.contrastThickness[bed] = 0;
                continue;
            }
            boolean prevSolid = !legacy && bed > 0 && cache.sequences[cache.bedSites[bed - 1]].isSolid();
            RockType prevType = bed > 0 ? (cache.bedTapered[bed - 1] ? cache.outerTypes[bed - 1] : cache.types[bed - 1]) : null;
            BlockState prevBlock = bed > 0 ? (cache.bedTapered[bed - 1] ? cache.outerHostBlocks[bed - 1] : cache.hostBlocks[bed - 1]) : null;
            boolean unitContact = legacy || bed == 0 || prevSolid || prevType != cache.types[bed]
                || prevBlock != cache.hostBlocks[bed];
            cache.lenses[bed] = null;
            cache.lensBlocks[bed] = null;
            cache.lensThickness[bed] = 0;
            if (unitContact && seam.lensEligible[bed] && cache.lensStrength > 1e-5
                && (legacy || sequence.lens != cache.types[bed])) {
                double lensShape = Math.clamp(seam.noise120(cache, bed) * 2.5 - 0.15, 0.0, 1.0);
                if (lensShape > 1e-5) {
                    cache.lenses[bed] = legacy ? palette[(host + 1) % palette.length] : sequence.lens;
                    if (override != null) cache.lensBlocks[bed] = ResolvedPalette.pick(override.secondary, band + bed);
                    // Reserve host material even when the underlying bed is only two blocks thick.
                    cache.lensThickness[bed] = lensShape * cache.lensStrength * Math.min(maxLensThick,
                        (cache.offsets[bed + 1] - cache.offsets[bed] - 1.0) * 0.5);
                }
            }
            cache.contrasts[bed] = null;
            cache.contrastBlocks[bed] = null;
            // The low two bits retain the original placement when frequency is 0.25.
            if (unitContact && bed != cache.gravelBed && (bed == markerBed || seam.contrastEligible[bed])) {
                if (legacy) {
                    int seamPalette = (paletteIndex + 1 + Math.floorMod(mix(detailHash), PALETTES.length - 1)) % PALETTES.length;
                    RockType[] contrast = PALETTES[seamPalette];
                    cache.contrasts[bed] = contrast[(int) Math.floorMod(mix(detailHash + 1), contrast.length)];
                } else {
                    cache.contrasts[bed] = sequence.marker == cache.types[bed] ? sequence.lens : sequence.marker;
                }
                if (override != null) cache.contrastBlocks[bed] = ResolvedPalette.pick(override.contrast, band + bed);
                if (Double.isNaN(seamNoise)) {
                    seamNoise = seam.noise96(cache);
                }
                double seamEnvelope = Math.clamp(0.75 + 1.6 * seamNoise, 0, 1);
                double available = Math.max(0, cache.offsets[bed + 1] - cache.offsets[bed] - 1);
                double thickness = (bed == markerBed ? 0.5 + 0.5 * seamEnvelope : seamEnvelope) * Math.min(contrastWidth, available);
                if (thickness > 0 && cache.cliffExposure > 0) {
                    double exposedThickness = Math.min(available, 2 * Math.min(1, contrastWidth));
                    thickness += cache.cliffExposure * Math.max(0, exposedThickness - thickness);
                }
                cache.contrastThickness[bed] = thickness;
            }
            // Insertions share the parent bed's finite thickness and always leave host rock.
            double accent = bed == cache.gravelBed ? cache.gravelThickness :
                cache.contrasts[bed] == null ? 0 : cache.contrastThickness[bed];
            if (cache.lensThickness[bed] > 0) {
                cache.lensThickness[bed] = Math.min(cache.lensThickness[bed],
                    Math.max(0, cache.offsets[bed + 1] - cache.offsets[bed] - accent - 1));
            }
        }
    }

    private static long bedHash(long seamHash, int bed) {
        return mix(seamHash ^ mix(bed + 137L));
    }

    private static int selectProvinceFast(ColumnCache cache, long hash) {
        double n = cache.noise24(hash);
        double selector = Math.clamp(0.5 + 0.85 * n, 0.001, 0.999);
        double cumulative = 0;
        int count = cache.provinceCount;
        for (int site = 0; site < count; site++) {
            cumulative += cache.weights[site];
            if (selector < cumulative) return site;
        }
        return count - 1;
    }

    private static int selectProvinceCached(ColumnCache cache, SeamBandInfo seam, int bed) {
        seam.ensureNoise24(cache);
        return selectProvincePrepared(cache, seam, bed);
    }

    private RockSample sampleTaperOuter(ColumnCache cache, int bed, double y, double lower, double upper) {
        int oSite = cache.bedOuterSite[bed];
        RegionalSequence oSeq = cache.sequences[oSite];
        if (oSeq.isSolid()) {
            int localFloorY = (int) Math.floor(y);
            double solidLower = Math.max(lower, (double) localFloorY);
            cache.upper = Math.min(upper, (double) (localFloorY + 1));
            return cache.rock = this.sampleSolidAt(cache, cache.provinces[oSite], oSeq, localFloorY, solidLower);
        }
        cache.upper = upper;
        return cache.rock = new RockSample(cache.outerTypes[bed], lower, cache.outerHostBlocks[bed]);
    }

    private int writeTaperOuterSpan(
            WorkerState worker,
            ColumnCache cache,
            BandTemplate outerTpl,
            int bed,
            int curY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            double lower,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        double wLower = toWorld(lower, drape);
        if (wLower > (double) curY) {
            return curY;
        }
        int yLo = clampWorldLower(wLower, bottomY, curY);
        if (outerTpl.isSolid) {
            this.fillSolidSpan(worker, cache, outerTpl.province, outerTpl.sequence, curY, yLo, drape,
                outerTpl.oreCompatibleOnly, fallbackState, out);
        } else {
            out.add(curY, yLo, outerTpl.hostState(bed, fallbackState));
        }
        return yLo - 1;
    }

    /**
     * Computes Option A centered pinch-out tapering for a bed in a multi-province transition.
     * Keeps full bed thickness for most of the tongue and narrows symmetrically to a 1-block point near the tip.
     */
    private static void computeBedTaper(ColumnCache cache, SeamBandInfo seam, long band, int bed, TaperInfo out) {
        double n = seam.noise24Fast(cache, bed);
        double raw = 0.5 + 0.68 * n;
        double selector = raw <= TAPER_HALF ? TAPER_HALF : (raw >= 1.0 - TAPER_HALF ? 1.0 - TAPER_HALF : raw);
        int count = cache.provinceCount;
        int sel;
        double cumLo, cumHi;
        if (count == 2) {
            double w0 = cache.weights[0];
            if (selector < w0) {
                sel = 0;
                cumLo = 0.0;
                cumHi = w0;
            } else {
                sel = 1;
                cumLo = w0;
                cumHi = 1.0;
            }
        } else {
            cumLo = 0.0;
            sel = count - 1;
            cumHi = 1.0;
            for (int site = 0; site < count; site++) {
                double next = cumLo + cache.weights[site];
                if (selector < next || site == count - 1) {
                    sel = site;
                    cumHi = site == count - 1 ? 1.0 : next;
                    break;
                }
                cumLo = next;
            }
        }
        double dLo = sel > 0 ? selector - cumLo : Double.POSITIVE_INFINITY;
        double dHi = sel + 1 < count ? cumHi - selector : Double.POSITIVE_INFINITY;
        double minD = dLo < dHi ? dLo : dHi;
        if (minD >= TAPER_HALF) {
            out.tapered = false;
            out.centerSite = sel;
            out.outerSite = sel;
            out.centerFrac = 1.0;
            return;
        }
        int leftSite = dLo < dHi ? sel - 1 : sel;
        int rightSite = leftSite + 1;
        double boundary = dLo < dHi ? cumLo : cumHi;
        double u = clamp01((boundary - selector + TAPER_HALF) / (2.0 * TAPER_HALF));
        double smoothLeft = u * u * (3.0 - 2.0 * u);

        boolean leftSolid = cache.sequences[leftSite].isSolid();
        boolean rightSolid = cache.sequences[rightSite].isSolid();
        int centerSite, outerSite;
        double centerFrac;
        if (leftSolid != rightSolid) {
            // Strata always pinches symmetrically to a point inside solid stone.
            centerSite = leftSolid ? rightSite : leftSite;
            outerSite = leftSolid ? leftSite : rightSite;
            double rawFrac = centerSite == leftSite ? smoothLeft : (1.0 - smoothLeft);
            // Fuller shoulder keeps strata tongues thicker longer before tapering smoothly to a 1-block point.
            centerFrac = rawFrac * (1.42 - 0.42 * rawFrac);
        } else {
            // Alternate which side forms the centered pinch-out per bed so both provinces taper cleanly.
            boolean leftInCenter = ((band + bed) & 1L) == 0L;
            centerSite = leftInCenter ? leftSite : rightSite;
            outerSite = leftInCenter ? rightSite : leftSite;
            double rawFrac = leftInCenter ? smoothLeft : (1.0 - smoothLeft);
            centerFrac = rawFrac * (1.35 - 0.35 * rawFrac);
        }
        if (centerFrac >= 1.0 - 1e-5) {
            out.tapered = false;
            out.centerSite = centerSite;
            out.outerSite = centerSite;
            out.centerFrac = 1.0;
        } else if (centerFrac <= 1e-5) {
            out.tapered = false;
            out.centerSite = outerSite;
            out.outerSite = outerSite;
            out.centerFrac = 1.0;
        } else {
            out.tapered = true;
            out.centerSite = centerSite;
            out.outerSite = outerSite;
            out.centerFrac = centerFrac;
        }
    }

    private static final class TaperInfo {
        boolean tapered;
        int centerSite;
        int outerSite;
        double centerFrac;
    }

    private static int selectProvincePrepared(ColumnCache cache, SeamBandInfo seam, int bed) {
        double n = seam.noise24Fast(cache, bed);
        double raw = 0.5 + 0.85 * n;
        double selector = raw <= 0.001 ? 0.001 : (raw >= 0.999 ? 0.999 : raw);
        int count = cache.provinceCount;
        if (count == 2) {
            return selector < cache.weights[0] ? 0 : 1;
        }
        double cumulative = 0;
        for (int site = 0; site < count; site++) {
            cumulative += cache.weights[site];
            if (selector < cumulative) return site;
        }
        return count - 1;
    }

    private void prepareRegionalOffsets(ColumnCache cache, long band, long mixedBand) {
        cache.offsets[0] = 0;
        cache.offsets[BED_COUNT] = this.bandHeight;
        int pCount = cache.provinceCount;
        for (int site = 0; site < pCount; site++) {
            long hash = mix(this.seed ^ cache.provinces[site] ^ mixedBand);
            cache.profiles[site] = cache.sequences[site].profile(hash);
        }
        if (this.regionalBeds == 0.0F) {
            if (pCount == 1) {
                var profile = cache.profiles[0];
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    cache.offsets[bed] = (0.75 * profile.contact(bed) + 0.25 * bed / BED_COUNT) * this.bandHeight;
                }
            } else {
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    double offset = 0;
                    for (int site = 0; site < pCount; site++) {
                        offset += cache.weights[site] * cache.profiles[site].contact(bed);
                    }
                    cache.offsets[bed] = (0.75 * offset + 0.25 * bed / BED_COUNT) * this.bandHeight;
                }
            }
            return;
        }
        long bandWiggle = mix(band + 619);
        for (int bed = 1; bed < BED_COUNT; bed++) {
            long bedMix = mix(bed);
            double offset = 0;
            for (int site = 0; site < pCount; site++) {
                var profile = cache.profiles[site];
                // Keep small accents thin even at maximum variation and keep each bed in order.
                double wiggle = unit(mix(cache.provinces[site] ^ bandWiggle ^ bedMix)) * 2 - 1;
                double variation = 0.35 * this.regionalBeds * Math.min(profile.width(bed - 1), profile.width(bed));
                offset += cache.weights[site] * (profile.contact(bed) + variation * wiggle);
            }
            // Blend a little uniform spacing into the profile so thin accents remain visible at the default scale.
            cache.offsets[bed] = (0.75 * offset + 0.25 * bed / BED_COUNT) * this.bandHeight;
        }
    }

    private void prepareLegacyOffsets(ColumnCache cache, long band, long mixedBand) {
        cache.offsets[0] = 0;
        for (int pair = 0; pair < BED_COUNT / 2; pair++) {
            double offset = 0;
            for (int site = 0; site < cache.provinceCount; site++) {
                long hash = mix(this.seed ^ cache.provinces[site] ^ mixedBand);
                offset += cache.weights[site] * (2 + Math.floorMod(mix(hash + pair), 5L));
            }
            cache.offsets[pair * 2 + 1] = (pair * 8 + offset) * this.layers.bedThicknessScale();
            cache.offsets[pair * 2 + 2] = (pair + 1) * 8 * (double) this.layers.bedThicknessScale();
        }
        if (this.regionalBeds > 0) this.blendRegionalBeds(cache, band);
    }

    private void blendRegionalBeds(ColumnCache cache, long band) {
        double offset = 0;
        for (int bed = 0; bed < BED_COUNT - 1; bed++) {
            for (int site = 0; site < cache.provinceCount; site++) {
                long province = cache.provinces[site];
                int[] thicknesses = FORMATION_THICKNESSES[formationFor(province).ordinal()];
                int index = (mix(province ^ band) & 1) == 0 ? bed : BED_COUNT - 1 - bed;
                offset += cache.weights[site] * thicknesses[index];
            }
            double base = cache.offsets[bed + 1];
            double regional = offset * this.layers.bedThicknessScale();
            cache.offsets[bed + 1] = base + this.regionalBeds * (regional - base);
        }
    }

    /** Dominant province, retained for diagnostics; generation uses all nearby province weights. */
    long regionAt(int x, int z) {
        ColumnCache column = new ColumnCache();
        this.prepareProvinces(column, this.cache.get(), x, z, 0);
        return column.province;
    }

    // Inner 3x3 indices inside the 5x5 Voronoi grid (dz in [-1..1], dx in [-1..1]).
    private static final int[] INNER_3X3_SITES = {6, 7, 8, 11, 12, 13, 16, 17, 18};

    /** Compact smooth weights also blend three-way junctions without changing neighbor pairs. */
    private void prepareProvinces(ColumnCache cache, WorkerState worker, int x, int z, float mesaWeight) {
        double px = x / (double) this.regionSize;
        double pz = z / (double) this.regionSize;
        double wx = px + 0.28 * worker.warpNoiseX.eval(this.seed + 31, px * 0.5, pz * 0.5);
        double wz = pz + 0.28 * worker.warpNoiseZ.eval(this.seed + 47, px * 0.5, pz * 0.5);
        int gx = (int) Math.floor(wx), gz = (int) Math.floor(wz);
        VoronoiGrid vgrid = worker.voronoi(gx, gz, this.seed);
        double[] scratchDist = worker.scratchDist;
        double nearest = Double.POSITIVE_INFINITY;
        // Inner 3x3 sites always contain the nearest site; outer ring sites have distance >= 1.2^2 = 1.44.
        for (int k = 0; k < 9; k++) {
            int site = INNER_3X3_SITES[k];
            double dx = wx - vgrid.sx[site];
            double dz = wz - vgrid.sz[site];
            double distance = dx * dx + dz * dz;
            scratchDist[site] = distance;
            if (distance < nearest) {
                nearest = distance;
                cache.province = vgrid.hashes[site];
            }
        }
        double width = Math.min(TRANSITION_WIDTH, this.regionSize * 0.5);
        double invWidth = this.regionSize / width;
        boolean checkOuter = nearest + (width / this.regionSize) >= 1.44;
        if (checkOuter) {
            for (int site = 0; site < 25; site++) {
                int r = site / 5;
                int c = site - r * 5;
                if (r >= 1 && r <= 3 && c >= 1 && c <= 3) continue;
                double dx = wx - vgrid.sx[site];
                double dz = wz - vgrid.sz[site];
                double distance = dx * dx + dz * dz;
                scratchDist[site] = distance;
                if (distance < nearest) {
                    nearest = distance;
                    cache.province = vgrid.hashes[site];
                }
            }
        }
        double total = 0;
        int active = 0;
        int[] activeSites = worker.scratchActiveSites;
        int limit = checkOuter ? 25 : 9;
        for (int k = 0; k < limit; k++) {
            int site = checkOuter ? k : INNER_3X3_SITES[k];
            // For normally spaced sites this fades across about width/2 blocks on each side.
            double t = (scratchDist[site] - nearest) * invWidth;
            if (t < 1) {
                double weight = (1 - t) * (1 - t);
                long province = vgrid.hashes[site];
                cache.provinces[active] = province;
                if (this.stratigraphy != Stratigraphy.LEGACY) {
                    RegionalSequence seq = vgrid.sequences[site];
                    if (seq == null) {
                        if (this.previewSequence == null) {
                            double activity = 0.0;
                            if (this.geologicalDistribution) {
                                double sx = vgrid.sx[site] * this.regionSize;
                                double sz = vgrid.sz[site] * this.regionSize;
                                // Classify the province at its site, independent of which column is being sampled.
                                activity = magmaticActivity(this.regionalSeed, sx, sz);
                            }
                            seq = RegionalSequence.forProvince(province, this.stratigraphy == Stratigraphy.BASEMENT,
                                activity, this.paletteWeights, this.geologicalDistribution);
                        } else {
                            seq = this.previewSequence;
                        }
                        vgrid.sequences[site] = seq;
                    }
                    cache.sequences[active] = seq;
                }
                activeSites[active] = site;
                cache.weights[active++] = weight;
                total += weight;
            }
        }
        cache.provinceCount = active;
        cache.lensStrength = 0;
        double incline = x * this.tiltX + z * this.tiltZ;
        if (this.foldStrength == 0) {
            for (int site = 0; site < active; site++) {
                double w = cache.weights[site] / total;
                cache.weights[site] = w;
                if (formationFor(cache.provinces[site]) != FormationStyle.MASSIVE) {
                    cache.lensStrength += w;
                }
            }
            cache.reference = this.seaLevel + incline;
        } else {
            double folded = 0;
            double weightTotal = 0;
            for (int i = 0; i < active; i++) {
                double w = cache.weights[i] / total;
                cache.weights[i] = w;
                if (formationFor(cache.provinces[i]) != FormationStyle.MASSIVE) {
                    cache.lensStrength += w;
                }
                int site = activeSites[i];
                vgrid.ensureFoldParams(site, this.regionSize);
                double dx = vgrid.foldDx[site];
                double dz = vgrid.foldDz[site];
                double scale = vgrid.foldScale[site];
                double along = x * dx + z * dz;
                double across = -x * dz + z * dx;
                double warp = scale * 0.18 * worker.foldWarpNoise.eval(this.seed + 71, x / (scale * 0.8), z / (scale * 0.8));
                double phase = vgrid.foldPhase[site];
                double wave = Math.sin((along + warp) * vgrid.foldFreqWave[site] + phase);
                double detail = Math.sin((along * 0.8 + across * 0.6 + warp * 0.5) * vgrid.foldFreqDetail[site] + phase);
                folded += w * vgrid.foldStrength[site] * (0.75 * wave + 0.25 * detail);
                weightTotal += w;
            }
            if (weightTotal > 0) folded /= weightTotal;
            double amplitude = Math.min(96.0, this.regionSize * 0.12) * this.foldStrength;
            cache.reference = this.seaLevel + incline + amplitude * folded;
        }
        if (this.stratigraphy != Stratigraphy.LEGACY && this.previewSequence == null) {
            if (this.volcanoField != null) {
                VolcanoField.Sample volcano = this.volcanoField.sample(x, z);
                if (volcano != null && volcano.volcanicWeight() > 1e-4) {
                    RegionalSequence volcanicSequence = RegionalSequence.volcanicFor(volcano.volcano().hash(), this.paletteWeights);
                    blendEnvironmentalSequence(cache, volcanicSequence, volcano.volcano().hash() ^ 0x517cc1b727220a95L,
                        volcano.volcanicWeight());
                }
            }
            if (mesaWeight > 1e-4F) {
                // Keep the underlying province geometry intact for referenceY while blending Mesa beds seamlessly.
                blendEnvironmentalSequence(cache, RegionalSequence.MESA, cache.province ^ 0x243f6a8885a308d3L, mesaWeight);
            }
        }
    }

    private static void blendEnvironmentalSequence(ColumnCache cache, RegionalSequence sequence, long hash, double blend) {
        double clamped = Math.clamp(blend, 0.0, 1.0);
        if (clamped >= 1.0 - 1e-5) {
            cache.provinces[0] = hash;
            cache.sequences[0] = sequence;
            cache.weights[0] = 1.0;
            cache.provinceCount = 1;
            return;
        }
        double scale = 1.0 - clamped;
        for (int site = 0; site < cache.provinceCount; site++) {
            cache.weights[site] *= scale;
        }
        if (cache.provinceCount < cache.provinces.length) {
            int slot = cache.provinceCount++;
            cache.provinces[slot] = hash;
            cache.sequences[slot] = sequence;
            cache.weights[slot] = clamped;
        }
    }

    /** Regional waves blend with the same continuous weights as bed thicknesses. */
    double referenceY(int x, int z) {
        ColumnCache column = new ColumnCache();
        this.prepareProvinces(column, this.cache.get(), x, z, 0);
        return column.reference;
    }

    /** Zero-allocation lookup of the column's fold reference elevation (independent of mesaWeight). */
    double cachedReferenceY(int x, int z) {
        WorkerState worker = this.cache.get();
        int slot = ((z & 3) << 5) | (x & 31);
        ColumnCache c = worker.columns[slot];
        if (c != null && c.initialized && c.x == x && c.z == z) {
            return c.reference;
        }
        return this.column(worker, x, z, 0.0F).reference;
    }

    static double magmaticActivity(long seed, double x, double z) {
        return noise(seed + 3113, x / 1350.0, z / 1350.0);
    }

    static double noise(long seed, double x, double z) {
        long gx = (long) Math.floor(x), gz = (long) Math.floor(z);
        double tx = x - gx, tz = z - gz;
        tx = tx * tx * (3 - 2 * tx);
        tz = tz * tz * (3 - 2 * tz);
        double a = value(seed, gx, gz) * (1 - tx) + value(seed, gx + 1, gz) * tx;
        double b = value(seed, gx, gz + 1) * (1 - tx) + value(seed, gx + 1, gz + 1) * tx;
        return a * (1 - tz) + b * tz;
    }

    private static double value(long seed, long x, long z) {
        return unit(mix(seed ^ mix(x) ^ Long.rotateLeft(mix(z), 32))) * 2 - 1;
    }

    private static double unit(long value) {
        return (value >>> 11) * 0x1.0p-53;
    }

    static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private RockSample sampleSolidAt(ColumnCache cache, long province, RegionalSequence sequence,
                                     int localFloorY, double lowerBoundaryY) {
        SolidPalette sp = this.solidPalettes[sequence.ordinal()];
        cache.ensureSolidNoise();
        WorkerState worker = this.cache.get();
        SolidPlaneCache macroCache = worker.solidMacroCache;
        SolidPlaneCache mesoCache = worker.solidMesoCache;
        SolidPlaneCache fineCache = worker.solidFineCache;
        long s = mix(this.seed ^ province ^ 0x9e3779b97f4a7c15L);
        long sM1 = s + 101L, sM2 = s + 211L;
        long sE1 = s + 307L, sE2 = s + 409L;
        long sF1 = s + 521L, sF2 = s + 641L;

        long gym = Math.floorDiv(localFloorY, 14);
        double tym = SOLID_SMOOTH_14[Math.floorMod(localFloorY, 14)];
        double m1Lo = macroCache.evalMacro(cache, sM1, gym);
        double macro1 = m1Lo + (macroCache.evalMacro(cache, sM1, gym + 1L) - m1Lo) * tym;
        double m2Lo = macroCache.evalMacro(cache, sM2, gym);
        double macro2 = m2Lo + (macroCache.evalMacro(cache, sM2, gym + 1L) - m2Lo) * tym;

        long gye = Math.floorDiv(localFloorY, 6);
        double tye = SOLID_SMOOTH_6[Math.floorMod(localFloorY, 6)];
        double e1Lo = mesoCache.evalMeso(cache, sE1, gye);
        double meso1 = e1Lo + (mesoCache.evalMeso(cache, sE1, gye + 1L) - e1Lo) * tye;
        double e2Lo = mesoCache.evalMeso(cache, sE2, gye);
        double meso2 = e2Lo + (mesoCache.evalMeso(cache, sE2, gye + 1L) - e2Lo) * tye;

        long gyf = Math.floorDiv(localFloorY, 3);
        double tyf = SOLID_SMOOTH_3[Math.floorMod(localFloorY, 3)];
        double f1Lo = fineCache.evalFine(cache, sF1, gyf);
        double fine1 = f1Lo + (fineCache.evalFine(cache, sF1, gyf + 1L) - f1Lo) * tyf;
        double f2Lo = fineCache.evalFine(cache, sF2, gyf);
        double fine2 = f2Lo + (fineCache.evalFine(cache, sF2, gyf + 1L) - f2Lo) * tyf;

        int slot = selectSolidSlot(sp, macro1, macro2, meso1, meso2, fine1, fine2);
        return new RockSample(sp.types[slot], lowerBoundaryY, sp.blocks[slot]);
    }

    private void fillSolidSpan(
            WorkerState worker,
            ColumnCache cache,
            long province,
            RegionalSequence sequence,
            int topY,
            int bottomY,
            @Nullable StructuredGeology.Column drape,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        if (topY < bottomY) return;
        SolidPalette sp = this.solidPalettes[sequence.ordinal()];
        BlockState[] states = sp.states(oreCompatibleOnly);
        cache.ensureSolidNoise();
        SolidPlaneCache macroCache = worker.solidMacroCache;
        SolidPlaneCache mesoCache = worker.solidMesoCache;
        SolidPlaneCache fineCache = worker.solidFineCache;
        long s = mix(this.seed ^ province ^ 0x9e3779b97f4a7c15L);
        long sM1 = s + 101L, sM2 = s + 211L;
        long sE1 = s + 307L, sE2 = s + 409L;
        long sF1 = s + 521L, sF2 = s + 641L;
        boolean shifted = drape != null;
        boolean hasContrast = sp.contrastCount > 0;
        boolean hasSecondary = sp.secondaryCount > 0;
        final double eps = 1e-9;

        long m1Gy = Long.MIN_VALUE;
        double m1Lo = 0, m1Hi = 0;
        long m2Gy = Long.MIN_VALUE;
        double m2Lo = 0, m2Hi = 0;
        long e1Gy = Long.MIN_VALUE;
        double e1Lo = 0, e1Hi = 0;
        long e2Gy = Long.MIN_VALUE;
        double e2Lo = 0, e2Hi = 0;
        long f1Gy = Long.MIN_VALUE;
        double f1Lo = 0, f1Hi = 0;
        long f2Gy = Long.MIN_VALUE;
        double f2Lo = 0, f2Hi = 0;

        long gym = 0, gye = 0, gyf = 0;
        int remM = 0, remE = 0, remF = 0;
        if (!shifted) {
            gym = Math.floorDiv(topY, 14);
            remM = Math.floorMod(topY, 14);
            gye = Math.floorDiv(topY, 6);
            remE = Math.floorMod(topY, 6);
            gyf = Math.floorDiv(topY, 3);
            remF = Math.floorMod(topY, 3);
        }

        int runTop = topY;
        BlockState runMat = null;
        boolean runOpen = false;

        for (int wy = topY; wy >= bottomY; wy--) {
            if (shifted) {
                double localTop = drape.worldToCoverLocalProbe(wy);
                int localFloorY = (int) Math.floor(localTop);
                while (drape.coverLocalToWorld(localFloorY) > (double) wy) {
                    localFloorY--;
                }
                gym = Math.floorDiv(localFloorY, 14);
                remM = Math.floorMod(localFloorY, 14);
                gye = Math.floorDiv(localFloorY, 6);
                remE = Math.floorMod(localFloorY, 6);
                gyf = Math.floorDiv(localFloorY, 3);
                remF = Math.floorMod(localFloorY, 3);
            }

            double tym = SOLID_SMOOTH_14[remM];
            double tye = SOLID_SMOOTH_6[remE];
            double tyf = SOLID_SMOOTH_3[remF];

            boolean haveM1 = false, haveE1 = false, haveF1 = false;
            boolean haveM2 = false, haveE2 = false, haveF2 = false;
            double macro1 = 0, meso1 = 0, fine1 = 0;
            double macro2 = 0, meso2 = 0, fine2 = 0;

            int slot = -1;
            if (hasContrast) {
                if (gye != e2Gy) {
                    if (gye == e2Gy - 1L) {
                        e2Hi = e2Lo;
                        e2Lo = mesoCache.evalMeso(cache, sE2, gye);
                    } else {
                        e2Lo = mesoCache.evalMeso(cache, sE2, gye);
                        e2Hi = mesoCache.evalMeso(cache, sE2, gye + 1L);
                    }
                    e2Gy = gye;
                }
                meso2 = e2Lo + (e2Hi - e2Lo) * tye;
                haveE2 = true;
                if (0.58 * meso2 > -0.10 - eps) {
                    if (gyf != f1Gy) {
                        if (gyf == f1Gy - 1L) {
                            f1Hi = f1Lo;
                            f1Lo = fineCache.evalFine(cache, sF1, gyf);
                        } else {
                            f1Lo = fineCache.evalFine(cache, sF1, gyf);
                            f1Hi = fineCache.evalFine(cache, sF1, gyf + 1L);
                        }
                        f1Gy = gyf;
                    }
                    fine1 = f1Lo + (f1Hi - f1Lo) * tyf;
                    haveF1 = true;
                    if (gyf != f2Gy) {
                        if (gyf == f2Gy - 1L) {
                            f2Hi = f2Lo;
                            f2Lo = fineCache.evalFine(cache, sF2, gyf);
                        } else {
                            f2Lo = fineCache.evalFine(cache, sF2, gyf);
                            f2Hi = fineCache.evalFine(cache, sF2, gyf + 1L);
                        }
                        f2Gy = gyf;
                    }
                    fine2 = f2Lo + (f2Hi - f2Lo) * tyf;
                    haveF2 = true;
                    if (0.58 * meso2 - 0.28 * fine1 + 0.14 * fine2 > 0.32) {
                        if (sp.contrastCount == 1) {
                            slot = sp.contrastOffset;
                        } else {
                            if (gym != m1Gy) {
                                if (gym == m1Gy - 1L) {
                                    m1Hi = m1Lo;
                                    m1Lo = macroCache.evalMacro(cache, sM1, gym);
                                } else {
                                    m1Lo = macroCache.evalMacro(cache, sM1, gym);
                                    m1Hi = macroCache.evalMacro(cache, sM1, gym + 1L);
                                }
                                m1Gy = gym;
                            }
                            macro1 = m1Lo + (m1Hi - m1Lo) * tym;
                            if (gye != e1Gy) {
                                if (gye == e1Gy - 1L) {
                                    e1Hi = e1Lo;
                                    e1Lo = mesoCache.evalMeso(cache, sE1, gye);
                                } else {
                                    e1Lo = mesoCache.evalMeso(cache, sE1, gye);
                                    e1Hi = mesoCache.evalMeso(cache, sE1, gye + 1L);
                                }
                                e1Gy = gye;
                            }
                            meso1 = e1Lo + (e1Hi - e1Lo) * tye;
                            double roleField = 0.52 * macro1 + 0.34 * meso1 + 0.14 * fine1;
                            slot = sp.contrastOffset + pickSolidIndex(sp.contrastCount, roleField);
                        }
                    }
                }
            }

            if (slot < 0) {
                boolean isSecondary = false;
                if (hasSecondary) {
                    if (!haveM1) {
                        if (gym != m1Gy) {
                            if (gym == m1Gy - 1L) {
                                m1Hi = m1Lo;
                                m1Lo = macroCache.evalMacro(cache, sM1, gym);
                            } else {
                                m1Lo = macroCache.evalMacro(cache, sM1, gym);
                                m1Hi = macroCache.evalMacro(cache, sM1, gym + 1L);
                            }
                            m1Gy = gym;
                        }
                        macro1 = m1Lo + (m1Hi - m1Lo) * tym;
                        haveM1 = true;
                    }
                    double m1Part = 0.52 * macro1;
                    if (m1Part >= 0.39 + eps) {
                        isSecondary = false;
                    } else if (m1Part < -0.57 - eps) {
                        isSecondary = true;
                    } else {
                        if (!haveE1) {
                            if (gye != e1Gy) {
                                if (gye == e1Gy - 1L) {
                                    e1Hi = e1Lo;
                                    e1Lo = mesoCache.evalMeso(cache, sE1, gye);
                                } else {
                                    e1Lo = mesoCache.evalMeso(cache, sE1, gye);
                                    e1Hi = mesoCache.evalMeso(cache, sE1, gye + 1L);
                                }
                                e1Gy = gye;
                            }
                            meso1 = e1Lo + (e1Hi - e1Lo) * tye;
                            haveE1 = true;
                        }
                        double me1Part = m1Part + 0.34 * meso1;
                        if (me1Part >= 0.05 + eps) {
                            isSecondary = false;
                        } else if (me1Part < -0.23 - eps) {
                            isSecondary = true;
                        } else {
                            if (!haveF1) {
                                if (gyf != f1Gy) {
                                    if (gyf == f1Gy - 1L) {
                                        f1Hi = f1Lo;
                                        f1Lo = fineCache.evalFine(cache, sF1, gyf);
                                    } else {
                                        f1Lo = fineCache.evalFine(cache, sF1, gyf);
                                        f1Hi = fineCache.evalFine(cache, sF1, gyf + 1L);
                                    }
                                    f1Gy = gyf;
                                }
                                fine1 = f1Lo + (f1Hi - f1Lo) * tyf;
                                haveF1 = true;
                            }
                            isSecondary = (me1Part + 0.14 * fine1) < -0.09;
                        }
                    }
                }

                int offset = isSecondary ? sp.secondaryOffset : 0;
                int count = isSecondary ? sp.secondaryCount : sp.primaryCount;
                if (count <= 1) {
                    slot = offset;
                } else {
                    if (!haveM2) {
                        if (gym != m2Gy) {
                            if (gym == m2Gy - 1L) {
                                m2Hi = m2Lo;
                                m2Lo = macroCache.evalMacro(cache, sM2, gym);
                            } else {
                                m2Lo = macroCache.evalMacro(cache, sM2, gym);
                                m2Hi = macroCache.evalMacro(cache, sM2, gym + 1L);
                            }
                            m2Gy = gym;
                        }
                        macro2 = m2Lo + (m2Hi - m2Lo) * tym;
                        haveM2 = true;
                    }
                    double m2Part = 0.55 * macro2;
                    if (count == 2) {
                        if (m2Part >= 0.45 + eps) {
                            slot = offset + 1;
                        } else if (m2Part < -0.45 - eps) {
                            slot = offset;
                        } else {
                            if (!haveE2) {
                                if (gye != e2Gy) {
                                    if (gye == e2Gy - 1L) {
                                        e2Hi = e2Lo;
                                        e2Lo = mesoCache.evalMeso(cache, sE2, gye);
                                    } else {
                                        e2Lo = mesoCache.evalMeso(cache, sE2, gye);
                                        e2Hi = mesoCache.evalMeso(cache, sE2, gye + 1L);
                                    }
                                    e2Gy = gye;
                                }
                                meso2 = e2Lo + (e2Hi - e2Lo) * tye;
                                haveE2 = true;
                            }
                            double me2Part = m2Part + 0.32 * meso2;
                            if (me2Part >= 0.13 + eps) {
                                slot = offset + 1;
                            } else if (me2Part < -0.13 - eps) {
                                slot = offset;
                            } else {
                                if (!haveF2) {
                                    if (gyf != f2Gy) {
                                        if (gyf == f2Gy - 1L) {
                                            f2Hi = f2Lo;
                                            f2Lo = fineCache.evalFine(cache, sF2, gyf);
                                        } else {
                                            f2Lo = fineCache.evalFine(cache, sF2, gyf);
                                            f2Hi = fineCache.evalFine(cache, sF2, gyf + 1L);
                                        }
                                        f2Gy = gyf;
                                    }
                                    fine2 = f2Lo + (f2Hi - f2Lo) * tyf;
                                    haveF2 = true;
                                }
                                slot = offset + ((me2Part + 0.13 * fine2) < 0.0 ? 0 : 1);
                            }
                        }
                    } else {
                        int loM = pickSolidIndex(count, m2Part - 0.45 - eps);
                        int hiM = pickSolidIndex(count, m2Part + 0.45 + eps);
                        if (loM == hiM) {
                            slot = offset + loM;
                        } else {
                            if (!haveE2) {
                                if (gye != e2Gy) {
                                    if (gye == e2Gy - 1L) {
                                        e2Hi = e2Lo;
                                        e2Lo = mesoCache.evalMeso(cache, sE2, gye);
                                    } else {
                                        e2Lo = mesoCache.evalMeso(cache, sE2, gye);
                                        e2Hi = mesoCache.evalMeso(cache, sE2, gye + 1L);
                                    }
                                    e2Gy = gye;
                                }
                                meso2 = e2Lo + (e2Hi - e2Lo) * tye;
                                haveE2 = true;
                            }
                            double me2Part = m2Part + 0.32 * meso2;
                            int loE = pickSolidIndex(count, me2Part - 0.13 - eps);
                            int hiE = pickSolidIndex(count, me2Part + 0.13 + eps);
                            if (loE == hiE) {
                                slot = offset + loE;
                            } else {
                                if (!haveF2) {
                                    if (gyf != f2Gy) {
                                        if (gyf == f2Gy - 1L) {
                                            f2Hi = f2Lo;
                                            f2Lo = fineCache.evalFine(cache, sF2, gyf);
                                        } else {
                                            f2Lo = fineCache.evalFine(cache, sF2, gyf);
                                            f2Hi = fineCache.evalFine(cache, sF2, gyf + 1L);
                                        }
                                        f2Gy = gyf;
                                    }
                                    fine2 = f2Lo + (f2Hi - f2Lo) * tyf;
                                    haveF2 = true;
                                }
                                slot = offset + pickSolidIndex(count, me2Part + 0.13 * fine2);
                            }
                        }
                    }
                }
            }

            BlockState mat = states[slot];
            BlockState resolved = mat != null ? mat : fallbackState;
            if (!runOpen) {
                runTop = wy;
                runMat = resolved;
                runOpen = true;
            } else if (resolved != runMat) {
                out.add(runTop, wy + 1, runMat);
                runTop = wy;
                runMat = resolved;
            }

            if (!shifted) {
                if (--remM < 0) { remM = 13; gym--; }
                if (--remE < 0) { remE = 5; gye--; }
                if (--remF < 0) { remF = 2; gyf--; }
            }
        }
        if (runOpen) {
            out.add(runTop, bottomY, runMat);
        }
    }

    private static int selectSolidSlot(
            SolidPalette sp,
            double macro1, double macro2,
            double meso1, double meso2,
            double fine1, double fine2
    ) {
        double roleField = 0.52 * macro1 + 0.34 * meso1 + 0.14 * fine1;
        double variantField = 0.55 * macro2 + 0.32 * meso2 + 0.13 * fine2;
        double accentField = 0.58 * meso2 - 0.28 * fine1 + 0.14 * fine2;
        if (sp.contrastCount > 0 && accentField > 0.32) {
            return sp.contrastOffset + pickSolidIndex(sp.contrastCount, roleField);
        }
        if (sp.secondaryCount > 0 && roleField < -0.09) {
            return sp.secondaryOffset + pickSolidIndex(sp.secondaryCount, variantField);
        }
        return pickSolidIndex(sp.primaryCount, variantField);
    }

    private static int pickSolidIndex(int count, double field) {
        if (count <= 1) return 0;
        if (count == 2) return field < 0.0 ? 0 : 1;
        double u = clamp01(0.5 + field * 1.4);
        int idx = (int) (u * count);
        return idx >= count ? count - 1 : idx;
    }

    private static final class SolidPalette {
        final int primaryCount;
        final int secondaryOffset;
        final int secondaryCount;
        final int contrastOffset;
        final int contrastCount;
        final RockType[] types;
        final @Nullable BlockState[] blocks;
        private volatile BlockState @Nullable [] fullStates;
        private volatile BlockState @Nullable [] oreStates;

        SolidPalette(RegionalSequence sequence, @Nullable ResolvedPalette override) {
            List<RockType> defPrimary = sequence.defaultRocks(RegionalPalette.Role.PRIMARY);
            List<RockType> defSecondary = sequence.defaultRocks(RegionalPalette.Role.SECONDARY);
            List<RockType> defContrast = sequence.defaultRocks(RegionalPalette.Role.CONTRAST);
            BlockState[] ovPrimary = override != null && override.primary.length > 0 ? override.primary : null;
            BlockState[] ovSecondary = override != null && override.secondary.length > 0 ? override.secondary : null;
            BlockState[] ovContrast = override != null && override.contrast.length > 0 ? override.contrast : null;

            this.primaryCount = ovPrimary != null ? ovPrimary.length : defPrimary.size();
            this.secondaryOffset = this.primaryCount;
            this.secondaryCount = ovSecondary != null ? ovSecondary.length : defSecondary.size();
            this.contrastOffset = this.secondaryOffset + this.secondaryCount;
            this.contrastCount = ovContrast != null ? ovContrast.length : defContrast.size();

            int total = this.contrastOffset + this.contrastCount;
            this.types = new RockType[total];
            this.blocks = new BlockState[total];
            fillRole(0, this.primaryCount, defPrimary, ovPrimary, sequence.primaryRock());
            fillRole(this.secondaryOffset, this.secondaryCount, defSecondary, ovSecondary, sequence.lens);
            fillRole(this.contrastOffset, this.contrastCount, defContrast, ovContrast, sequence.marker);
        }

        private void fillRole(int offset, int count, List<RockType> defaults, @Nullable BlockState[] overrides, RockType fallback) {
            for (int i = 0; i < count; i++) {
                this.types[offset + i] = defaults.isEmpty() ? fallback : defaults.get(i % defaults.size());
                this.blocks[offset + i] = overrides != null ? overrides[i] : null;
            }
        }

        BlockState[] states(boolean oreCompatibleOnly) {
            BlockState[] cached = oreCompatibleOnly ? this.oreStates : this.fullStates;
            if (cached != null) return cached;
            BlockState[] resolved = new BlockState[this.types.length];
            for (int i = 0; i < resolved.length; i++) {
                resolved[i] = resolveState(this.types[i], this.blocks[i], oreCompatibleOnly, null);
            }
            if (oreCompatibleOnly) {
                this.oreStates = resolved;
            } else {
                this.fullStates = resolved;
            }
            return resolved;
        }
    }

    private static final class ResolvedPalette {
        final BlockState[] primary;
        final BlockState[] secondary;
        final BlockState[] contrast;

        ResolvedPalette(RegionalSequence sequence, RegionalPalette palette) {
            this.primary = resolve(palette.primary());
            this.secondary = resolve(palette.secondary());
            this.contrast = resolve(palette.contrast());
        }

        private static BlockState[] resolve(List<ResourceLocation> ids) {
            return ids.stream().map(RegionalPalette::resolve).filter(Objects::nonNull).toArray(BlockState[]::new);
        }

        private static @Nullable BlockState pick(BlockState[] blocks, long layer) {
            int len = blocks.length;
            if (len == 0) return null;
            if (len == 1) return blocks[0];
            if (len == 2) return blocks[(int) (layer & 1L)];
            return blocks[Math.floorMod(layer, len)];
        }

        @Nullable BlockState host(RegionalSequence.Profile profile, long band, int bed) {
            BlockState[] target = profile.isPrimary(bed) ? this.primary : this.secondary;
            return pick(target, band + profile.preceding(bed));
        }
    }

    static final class WorkerState {
        final ColumnCache[] columns = new ColumnCache[128];
        final VoronoiGrid[] grids = new VoronoiGrid[4];
        final SeamBandInfo[] seamBands = new SeamBandInfo[32];
        final BandTemplate[] templates = new BandTemplate[128];
        int templateEvict;
        final NoiseCellCache warpNoiseX = new NoiseCellCache();
        final NoiseCellCache warpNoiseZ = new NoiseCellCache();
        final NoiseCellCache foldWarpNoise = new NoiseCellCache();
        final SolidPlaneCache solidMacroCache = new SolidPlaneCache(256);
        final SolidPlaneCache solidMesoCache = new SolidPlaneCache(512);
        final SolidPlaneCache solidFineCache = new SolidPlaneCache(512);
        final double[] scratchDist = new double[25];
        final int[] scratchActiveSites = new int[25];
        final BandTemplate[] scratchTemplates = new BandTemplate[27];
        final BandTemplate[] overflowTemplates = new BandTemplate[27];
        final double[] scratchOffsets = new double[BED_COUNT + 1];
        final int[] scratchBedSites = new int[BED_COUNT];
        final TaperInfo scratchTaper = new TaperInfo();
        final TaperInfo scratchPrevTaper = new TaperInfo();

        VoronoiGrid voronoi(int gx, int gz, long seed) {
            int slot = ((gz & 1) << 1) | (gx & 1);
            VoronoiGrid grid = this.grids[slot];
            if (grid == null) {
                grid = this.grids[slot] = new VoronoiGrid();
            }
            if (!grid.valid || grid.gx != gx || grid.gz != gz) {
                grid.init(gx, gz, seed);
            }
            return grid;
        }

        SeamBandInfo seamBand(long band, long seed, float regionalBeds, float contrastFreq) {
            int slot = (int) band & 31;
            SeamBandInfo info = this.seamBands[slot];
            if (info == null) {
                info = this.seamBands[slot] = new SeamBandInfo();
            }
            if (!info.valid || info.band != band) {
                info.init(band, seed, regionalBeds, contrastFreq);
            }
            return info;
        }

        BandTemplate bandTemplate(
                LayeredGeology owner,
                SeamBandInfo seam,
                long province,
                RegionalSequence sequence,
                long band,
                boolean oreCompatibleOnly
        ) {
            return this.bandTemplate(owner, seam, province, sequence, band, oreCompatibleOnly, null, 0);
        }

        BandTemplate bandTemplate(
                LayeredGeology owner,
                SeamBandInfo seam,
                long province,
                RegionalSequence sequence,
                long band,
                boolean oreCompatibleOnly,
                BandTemplate @Nullable [] pinned,
                int pinnedCount
        ) {
            int base = ((int) band & 31) << 2;
            BandTemplate[] arr = this.templates;
            for (int i = 0; i < 4; i++) {
                BandTemplate tpl = arr[base + i];
                if (tpl == null) {
                    tpl = arr[base + i] = new BandTemplate();
                    tpl.init(owner, seam, province, sequence, band, oreCompatibleOnly);
                    return tpl;
                }
                if (tpl.valid && tpl.band == band && tpl.province == province
                        && tpl.sequence == sequence && tpl.oreCompatibleOnly == oreCompatibleOnly) {
                    return tpl;
                }
            }
            if (pinned != null && pinnedCount >= 4) {
                BandTemplate tpl = this.overflowTemplates[pinnedCount];
                if (tpl == null) {
                    tpl = this.overflowTemplates[pinnedCount] = new BandTemplate();
                }
                tpl.init(owner, seam, province, sequence, band, oreCompatibleOnly);
                return tpl;
            }
            int evict = this.templateEvict++ & 3;
            if (pinned != null && pinnedCount > 0) {
                for (int tries = 0; tries < 4; tries++) {
                    BandTemplate candidate = arr[base + evict];
                    boolean inUse = false;
                    for (int p = 0; p < pinnedCount; p++) {
                        if (pinned[p] == candidate) {
                            inUse = true;
                            break;
                        }
                    }
                    if (!inUse) break;
                    evict = this.templateEvict++ & 3;
                }
            }
            BandTemplate tpl = arr[base + evict];
            tpl.init(owner, seam, province, sequence, band, oreCompatibleOnly);
            return tpl;
        }
    }

    /**
     * Direct-mapped per-worker cache of 4-corner 2D noise plane values for solid-stone 3D octaves.
     * Reuses corner hashes across all columns in a chunk that share the same XZ noise cell and Y plane.
     */
    private static final class SolidPlaneCache {
        private final int mask;
        private final boolean[] valid;
        private final long[] kSeed;
        private final long[] kGy;
        private final long[] kGx;
        private final long[] kGz;
        private final double[] v00;
        private final double[] v10;
        private final double[] v01;
        private final double[] v11;

        SolidPlaneCache(int size) {
            this.mask = size - 1;
            this.valid = new boolean[size];
            this.kSeed = new long[size];
            this.kGy = new long[size];
            this.kGx = new long[size];
            this.kGz = new long[size];
            this.v00 = new double[size];
            this.v10 = new double[size];
            this.v01 = new double[size];
            this.v11 = new double[size];
        }

        double evalMacro(ColumnCache cache, long fieldSeed, long gy) {
            return this.eval(fieldSeed, gy, cache.smGx, cache.smGz, cache.smColHash,
                cache.smC00, cache.smC10, cache.smC01, cache.smC11,
                cache.smTx, cache.smInvTx, cache.smTz, cache.smInvTz);
        }

        double evalMeso(ColumnCache cache, long fieldSeed, long gy) {
            return this.eval(fieldSeed, gy, cache.seGx, cache.seGz, cache.seColHash,
                cache.seC00, cache.seC10, cache.seC01, cache.seC11,
                cache.seTx, cache.seInvTx, cache.seTz, cache.seInvTz);
        }

        double evalFine(ColumnCache cache, long fieldSeed, long gy) {
            return this.eval(fieldSeed, gy, cache.sfGx, cache.sfGz, cache.sfColHash,
                cache.sfC00, cache.sfC10, cache.sfC01, cache.sfC11,
                cache.sfTx, cache.sfInvTx, cache.sfTz, cache.sfInvTz);
        }

        private double eval(
                long fieldSeed, long gy, long gx, long gz, long colHash,
                long c00, long c10, long c01, long c11,
                double tx, double invTx, double tz, double invTz
        ) {
            int slot = (int) ((fieldSeed ^ colHash ^ (gy * 0x94D049BB133111EBL)) & this.mask);
            double c00Val, c10Val, c01Val, c11Val;
            if (this.valid[slot] && this.kSeed[slot] == fieldSeed && this.kGy[slot] == gy
                    && this.kGx[slot] == gx && this.kGz[slot] == gz) {
                c00Val = this.v00[slot];
                c10Val = this.v10[slot];
                c01Val = this.v01[slot];
                c11Val = this.v11[slot];
            } else {
                long planeSeed = fieldSeed ^ Long.rotateLeft(mix(gy), 17);
                c00Val = (mix(planeSeed ^ c00) >>> 11) * 0x1.0p-52 - 1.0;
                c10Val = (mix(planeSeed ^ c10) >>> 11) * 0x1.0p-52 - 1.0;
                c01Val = (mix(planeSeed ^ c01) >>> 11) * 0x1.0p-52 - 1.0;
                c11Val = (mix(planeSeed ^ c11) >>> 11) * 0x1.0p-52 - 1.0;
                this.valid[slot] = true;
                this.kSeed[slot] = fieldSeed;
                this.kGy[slot] = gy;
                this.kGx[slot] = gx;
                this.kGz[slot] = gz;
                this.v00[slot] = c00Val;
                this.v10[slot] = c10Val;
                this.v01[slot] = c01Val;
                this.v11[slot] = c11Val;
            }
            double a = c00Val * invTx + c10Val * tx;
            double b = c01Val * invTx + c11Val * tx;
            return a * invTz + b * tz;
        }
    }

    /** Caches the 4 corner noise values of a single 2D grid cell across chunk-coherent queries. */
    static final class NoiseCellCache {
        private boolean valid;
        private long seed, gx, gz;
        private double v00, v10, v01, v11;

        double eval(long seed, double x, double z) {
            long gx = (long) Math.floor(x);
            long gz = (long) Math.floor(z);
            if (!this.valid || this.seed != seed || this.gx != gx || this.gz != gz) {
                this.valid = true;
                this.seed = seed;
                this.gx = gx;
                this.gz = gz;
                long mx0 = mix(gx);
                long mx1 = mix(gx + 1);
                long mz0 = Long.rotateLeft(mix(gz), 32);
                long mz1 = Long.rotateLeft(mix(gz + 1), 32);
                this.v00 = (mix(seed ^ mx0 ^ mz0) >>> 11) * 0x1.0p-52 - 1.0;
                this.v10 = (mix(seed ^ mx1 ^ mz0) >>> 11) * 0x1.0p-52 - 1.0;
                this.v01 = (mix(seed ^ mx0 ^ mz1) >>> 11) * 0x1.0p-52 - 1.0;
                this.v11 = (mix(seed ^ mx1 ^ mz1) >>> 11) * 0x1.0p-52 - 1.0;
            }
            double tx = x - gx;
            double tz = z - gz;
            tx = tx * tx * (3.0 - 2.0 * tx);
            tz = tz * tz * (3.0 - 2.0 * tz);
            double a = this.v00 * (1.0 - tx) + this.v10 * tx;
            double b = this.v01 * (1.0 - tx) + this.v11 * tx;
            return a * (1.0 - tz) + b * tz;
        }
    }

    /** Per-band seam hashes and chunk-coherent 2D noise corner caches shared across columns. */
    private static final class SeamBandInfo {
        boolean valid;
        long band, mixedBand, seamHash;
        int rawGravelBed, markerBed;
        boolean gravelBitSet;
        final long[] detailHashes = new long[BED_COUNT];
        final boolean[] lensEligible = new boolean[BED_COUNT];
        final boolean[] contrastEligible = new boolean[BED_COUNT];

        // Cached 4-corner noise values for /96 (seam envelope), /120 (lens), and /24 (province selector).
        boolean c96Valid;
        long gx96, gz96;
        double v96_00, v96_10, v96_01, v96_11;

        int c120Mask;
        long gx120, gz120;
        final double[] v120 = new double[BED_COUNT * 4];

        boolean c24Valid;
        long gx24, gz24;
        final double[] v24 = new double[BED_COUNT * 4];

        void init(long band, long seed, float regionalBeds, float contrastFreq) {
            this.valid = true;
            this.band = band;
            this.mixedBand = mix(band);
            this.seamHash = mix(seed ^ this.mixedBand);
            this.rawGravelBed = (int) ((this.seamHash >>> 1) & (BED_COUNT - 1));
            this.gravelBitSet = (this.seamHash & 1L) == 0L;
            double markerChance = regionalBeds * Math.min(0.25, contrastFreq * 0.5);
            this.markerBed = markerChance > 0 && unit(mix(this.seamHash + 719)) < markerChance
                ? Math.floorMod(mix(this.seamHash + 721), BED_COUNT) : -1;
            for (int bed = 0; bed < BED_COUNT; bed++) {
                long dh = bedHash(this.seamHash, bed);
                this.detailHashes[bed] = dh;
                this.lensEligible[bed] = (dh & 3L) == 1L;
                this.contrastEligible[bed] = unit(Long.rotateRight(dh, 2)) < contrastFreq;
            }
            this.c96Valid = false;
            this.c120Mask = 0;
            this.c24Valid = false;
        }

        double noise96(ColumnCache cache) {
            cache.ensureNoise96();
            if (!this.c96Valid || this.gx96 != cache.gx96 || this.gz96 != cache.gz96) {
                this.c96Valid = true;
                this.gx96 = cache.gx96;
                this.gz96 = cache.gz96;
                long s = this.seamHash + 331;
                this.v96_00 = (mix(s ^ cache.c96_00) >>> 11) * 0x1.0p-52 - 1.0;
                this.v96_10 = (mix(s ^ cache.c96_10) >>> 11) * 0x1.0p-52 - 1.0;
                this.v96_01 = (mix(s ^ cache.c96_01) >>> 11) * 0x1.0p-52 - 1.0;
                this.v96_11 = (mix(s ^ cache.c96_11) >>> 11) * 0x1.0p-52 - 1.0;
            }
            double a = this.v96_00 * cache.invTx96 + this.v96_10 * cache.tx96;
            double b = this.v96_01 * cache.invTx96 + this.v96_11 * cache.tx96;
            return a * cache.invTz96 + b * cache.tz96;
        }

        double noise120(ColumnCache cache, int bed) {
            cache.ensureNoise120();
            if (this.c120Mask == 0 || this.gx120 != cache.gx120 || this.gz120 != cache.gz120) {
                this.c120Mask = 0;
                this.gx120 = cache.gx120;
                this.gz120 = cache.gz120;
            }
            int bit = 1 << bed;
            int o = bed << 2;
            double[] v = this.v120;
            if ((this.c120Mask & bit) == 0) {
                this.c120Mask |= bit;
                long s = this.detailHashes[bed] + 811;
                v[o]     = (mix(s ^ cache.c120_00) >>> 11) * 0x1.0p-52 - 1.0;
                v[o + 1] = (mix(s ^ cache.c120_10) >>> 11) * 0x1.0p-52 - 1.0;
                v[o + 2] = (mix(s ^ cache.c120_01) >>> 11) * 0x1.0p-52 - 1.0;
                v[o + 3] = (mix(s ^ cache.c120_11) >>> 11) * 0x1.0p-52 - 1.0;
            }
            double a = v[o] * cache.invTx120 + v[o + 1] * cache.tx120;
            double b = v[o + 2] * cache.invTx120 + v[o + 3] * cache.tx120;
            return a * cache.invTz120 + b * cache.tz120;
        }

        void ensureNoise24(ColumnCache cache) {
            if (!this.c24Valid || this.gx24 != cache.gx24 || this.gz24 != cache.gz24) {
                this.c24Valid = true;
                this.gx24 = cache.gx24;
                this.gz24 = cache.gz24;
                long c00 = cache.c24_00;
                long c10 = cache.c24_10;
                long c01 = cache.c24_01;
                long c11 = cache.c24_11;
                double[] v = this.v24;
                long[] hashes = this.detailHashes;
                for (int bed = 0; bed < BED_COUNT; bed++) {
                    long s = hashes[bed];
                    int o = bed << 2;
                    v[o]     = (mix(s ^ c00) >>> 11) * 0x1.0p-52 - 1.0;
                    v[o + 1] = (mix(s ^ c10) >>> 11) * 0x1.0p-52 - 1.0;
                    v[o + 2] = (mix(s ^ c01) >>> 11) * 0x1.0p-52 - 1.0;
                    v[o + 3] = (mix(s ^ c11) >>> 11) * 0x1.0p-52 - 1.0;
                }
            }
        }

        double noise24Fast(ColumnCache cache, int bed) {
            int o = bed << 2;
            double[] v = this.v24;
            double a = v[o] * cache.invTx24 + v[o + 1] * cache.tx24;
            double b = v[o + 2] * cache.invTx24 + v[o + 3] * cache.tx24;
            return a * cache.invTz24 + b * cache.tz24;
        }
    }

    /** Pre-resolved per-province band layout reused across all columns in the same province & band. */
    private static final class BandTemplate {
        boolean valid;
        boolean isSolid;
        long band, province;
        RegionalSequence sequence;
        boolean oreCompatibleOnly;
        boolean gravelAllowed;
        int gravelBed;
        final double[] rawContact = new double[BED_COUNT];
        final double[] offsets = new double[BED_COUNT + 1];
        final RockType[] hostTypes = new RockType[BED_COUNT];
        final BlockState[] hostBlocks = new BlockState[BED_COUNT];
        final BlockState[] hostStates = new BlockState[BED_COUNT];
        final BlockState[] lensStates = new BlockState[BED_COUNT];
        final RockType[] contrastTypes = new RockType[BED_COUNT];
        final BlockState[] contrastStates = new BlockState[BED_COUNT];
        final boolean[] sameSiteUnitContact = new boolean[BED_COUNT];
        final boolean[] lensBaseEligible = new boolean[BED_COUNT];
        final boolean[] contrastBaseEligible = new boolean[BED_COUNT];
        final boolean[] hasLensCandidate = new boolean[BED_COUNT];
        final boolean[] hasContrast = new boolean[BED_COUNT];

        @Nullable BlockState hostState(int bed, @Nullable BlockState fallbackState) {
            BlockState s = this.hostStates[bed];
            return s != null ? s : fallbackState;
        }

        @Nullable BlockState lensState(int bed, @Nullable BlockState fallbackState) {
            BlockState s = this.lensStates[bed];
            return s != null ? s : fallbackState;
        }

        @Nullable BlockState contrastState(int bed, @Nullable BlockState fallbackState) {
            BlockState s = this.contrastStates[bed];
            return s != null ? s : fallbackState;
        }

        void init(
                LayeredGeology owner,
                SeamBandInfo seam,
                long province,
                RegionalSequence sequence,
                long band,
                boolean oreCompatibleOnly
        ) {
            this.valid = true;
            this.isSolid = sequence.isSolid();
            this.band = band;
            this.province = province;
            this.sequence = sequence;
            this.oreCompatibleOnly = oreCompatibleOnly;

            long hash = mix(owner.seed ^ province ^ seam.mixedBand);
            RegionalSequence.Profile profile = sequence.profile(hash);
            ResolvedPalette override = owner.regionalPalettes[sequence.ordinal()];
            this.rawContact[0] = 0.0;
            this.offsets[0] = 0.0;
            this.offsets[BED_COUNT] = owner.bandHeight;
            if (owner.regionalBeds == 0.0F) {
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    double rc = profile.contact(bed);
                    this.rawContact[bed] = rc;
                    this.offsets[bed] = (0.75 * rc + 0.25 * bed / BED_COUNT) * owner.bandHeight;
                }
            } else {
                long bandWiggle = mix(band + 619);
                for (int bed = 1; bed < BED_COUNT; bed++) {
                    double wiggle = unit(mix(province ^ bandWiggle ^ mix(bed))) * 2.0 - 1.0;
                    double variation = 0.35 * owner.regionalBeds * Math.min(profile.width(bed - 1), profile.width(bed));
                    double rc = profile.contact(bed) + variation * wiggle;
                    this.rawContact[bed] = rc;
                    this.offsets[bed] = (0.75 * rc + 0.25 * bed / BED_COUNT) * owner.bandHeight;
                }
            }

            if (this.isSolid) {
                this.gravelAllowed = false;
                this.gravelBed = -1;
                return;
            }

            this.gravelAllowed = owner.layers.gravelThickness() > 0 && seam.gravelBitSet && sequence.gravelSeams;
            this.gravelBed = this.gravelAllowed ? seam.rawGravelBed : -1;
            RockType prevType = null;
            BlockState prevHostBlock = null;
            for (int bed = 0; bed < BED_COUNT; bed++) {
                RockType hostType = profile.rock(bed);
                BlockState hostBlock = override == null ? null : override.host(profile, band, bed);
                this.hostTypes[bed] = hostType;
                this.hostBlocks[bed] = hostBlock;
                this.hostStates[bed] = resolveState(hostType, hostBlock, oreCompatibleOnly, null);
                boolean unitContact = bed == 0 || prevType != hostType || prevHostBlock != hostBlock;
                this.sameSiteUnitContact[bed] = unitContact;
                prevType = hostType;
                prevHostBlock = hostBlock;

                boolean lensBase = seam.lensEligible[bed] && sequence.lens != hostType;
                this.lensBaseEligible[bed] = lensBase;
                this.hasLensCandidate[bed] = unitContact && lensBase;
                if (lensBase) {
                    BlockState lensBlock = override == null ? null : ResolvedPalette.pick(override.secondary, band + bed);
                    this.lensStates[bed] = resolveState(sequence.lens, lensBlock, oreCompatibleOnly, null);
                } else {
                    this.lensStates[bed] = null;
                }

                boolean contrastBase = bed == seam.markerBed || seam.contrastEligible[bed];
                this.contrastBaseEligible[bed] = contrastBase;
                this.hasContrast[bed] = unitContact && bed != this.gravelBed && contrastBase;
                if (contrastBase) {
                    RockType contrastType = sequence.marker == hostType ? sequence.lens : sequence.marker;
                    this.contrastTypes[bed] = contrastType;
                    BlockState contrastBlock = override == null ? null : ResolvedPalette.pick(override.contrast, band + bed);
                    this.contrastStates[bed] = resolveState(contrastType, contrastBlock, oreCompatibleOnly, null);
                } else {
                    this.contrastTypes[bed] = null;
                    this.contrastStates[bed] = null;
                }
            }
        }
    }

    private static final class VoronoiGrid {
        boolean valid;
        int gx, gz;
        final long[] hashes = new long[25];
        final double[] sx = new double[25];
        final double[] sz = new double[25];
        final RegionalSequence[] sequences = new RegionalSequence[25];
        final boolean[] foldReady = new boolean[25];
        final double[] foldDx = new double[25];
        final double[] foldDz = new double[25];
        final double[] foldScale = new double[25];
        final double[] foldFreqWave = new double[25];
        final double[] foldFreqDetail = new double[25];
        final double[] foldPhase = new double[25];
        final double[] foldStrength = new double[25];

        void init(int gx, int gz, long seed) {
            this.gx = gx;
            this.gz = gz;
            this.valid = true;
            int idx = 0;
            for (int dz = -2; dz <= 2; dz++) {
                long zMix = Long.rotateLeft(mix(gz + dz), 32);
                for (int dx = -2; dx <= 2; dx++) {
                    long hash = mix(seed ^ mix(gx + dx) ^ zMix);
                    this.hashes[idx] = hash;
                    this.sx[idx] = gx + dx + 0.2 + 0.6 * unit(hash);
                    this.sz[idx] = gz + dz + 0.2 + 0.6 * unit(mix(hash));
                    this.sequences[idx] = null;
                    this.foldReady[idx] = false;
                    idx++;
                }
            }
        }

        void ensureFoldParams(int site, int regionSize) {
            if (this.foldReady[site]) return;
            this.foldReady[site] = true;
            long province = this.hashes[site];
            long hash = mix(province + 179L);
            double angle = unit(hash) * Math.PI * 2;
            this.foldDx[site] = Math.cos(angle);
            this.foldDz[site] = Math.sin(angle);
            double scale = regionSize * (0.7 + 0.6 * unit(mix(hash)));
            this.foldScale[site] = scale;
            this.foldFreqWave[site] = (Math.PI * 2.0) / (scale * 0.9);
            this.foldFreqDetail[site] = (Math.PI * 2.0) / (scale * 0.35);
            this.foldPhase[site] = unit(mix(hash + 1)) * Math.PI * 2;
            this.foldStrength[site] = switch (formationFor(province)) {
                case BEDDED -> 0.35;
                case MASSIVE -> 0.12;
                case FOLDED -> 1.0;
            };
        }
    }

    static final class ColumnCache {
        float cliffExposure;
        float mesaWeight;
        boolean initialized;
        boolean noise24Ready, noise96Ready, noise120Ready, solidNoiseReady;
        int x, z, gravelBed, provinceCount;
        double gravelThickness, lensStrength;
        long gx24, gz24;
        double tx24, invTx24, tz24, invTz24;
        long c24_00, c24_10, c24_01, c24_11;
        long gx96, gz96;
        double tx96, invTx96, tz96, invTz96;
        long c96_00, c96_10, c96_01, c96_11;
        long gx120, gz120;
        double tx120, invTx120, tz120, invTz120;
        long c120_00, c120_10, c120_01, c120_11;
        long smGx, smGz, smColHash;
        double smTx, smInvTx, smTz, smInvTz;
        long smC00, smC10, smC01, smC11;
        long seGx, seGz, seColHash;
        double seTx, seInvTx, seTz, seInvTz;
        long seC00, seC10, seC01, seC11;
        long sfGx, sfGz, sfColHash;
        double sfTx, sfInvTx, sfTz, sfInvTz;
        long sfC00, sfC10, sfC01, sfC11;
        final long[] provinces = new long[27];
        final RegionalSequence[] sequences = new RegionalSequence[27];
        final RegionalSequence.Profile[] profiles = new RegionalSequence.Profile[27];
        final int[] bedSites = new int[BED_COUNT];
        final boolean[] bedTapered = new boolean[BED_COUNT];
        final int[] bedCenterSite = new int[BED_COUNT];
        final int[] bedOuterSite = new int[BED_COUNT];
        final double[] bedCenterFrac = new double[BED_COUNT];
        final RockType[] outerTypes = new RockType[BED_COUNT];
        final BlockState[] outerHostBlocks = new BlockState[BED_COUNT];
        final double[] weights = new double[27];
        long province, band, offsetBand;
        double reference, upper;
        RockSample rock;
        final double[] offsets = new double[BED_COUNT + 1];
        final RockType[] types = new RockType[BED_COUNT];
        final RockType[] contrasts = new RockType[BED_COUNT];
        final double[] contrastThickness = new double[BED_COUNT];
        final RockType[] lenses = new RockType[BED_COUNT];
        final double[] lensThickness = new double[BED_COUNT];
        final BlockState[] hostBlocks = new BlockState[BED_COUNT];
        final BlockState[] lensBlocks = new BlockState[BED_COUNT];
        final BlockState[] contrastBlocks = new BlockState[BED_COUNT];

        void ensureNoise24() {
            if (this.noise24Ready) return;
            this.noise24Ready = true;
            double nx = this.x / 24.0;
            double nz = this.z / 24.0;
            long gx = (long) Math.floor(nx);
            long gz = (long) Math.floor(nz);
            this.gx24 = gx;
            this.gz24 = gz;
            double tx = nx - gx;
            double tz = nz - gz;
            this.tx24 = tx * tx * (3.0 - 2.0 * tx);
            this.invTx24 = 1.0 - this.tx24;
            this.tz24 = tz * tz * (3.0 - 2.0 * tz);
            this.invTz24 = 1.0 - this.tz24;
            long mx0 = mix(gx);
            long mx1 = mix(gx + 1);
            long mz0 = Long.rotateLeft(mix(gz), 32);
            long mz1 = Long.rotateLeft(mix(gz + 1), 32);
            this.c24_00 = mx0 ^ mz0;
            this.c24_10 = mx1 ^ mz0;
            this.c24_01 = mx0 ^ mz1;
            this.c24_11 = mx1 ^ mz1;
        }

        double noise24(long seed) {
            return evalGridNoise(seed, this.c24_00, this.c24_10, this.c24_01, this.c24_11,
                this.tx24, this.invTx24, this.tz24, this.invTz24);
        }

        void ensureNoise96() {
            if (this.noise96Ready) return;
            this.noise96Ready = true;
            double nx = this.x / 96.0;
            double nz = this.z / 96.0;
            long gx = (long) Math.floor(nx);
            long gz = (long) Math.floor(nz);
            this.gx96 = gx;
            this.gz96 = gz;
            double tx = nx - gx;
            double tz = nz - gz;
            this.tx96 = tx * tx * (3.0 - 2.0 * tx);
            this.invTx96 = 1.0 - this.tx96;
            this.tz96 = tz * tz * (3.0 - 2.0 * tz);
            this.invTz96 = 1.0 - this.tz96;
            long mx0 = mix(gx);
            long mx1 = mix(gx + 1);
            long mz0 = Long.rotateLeft(mix(gz), 32);
            long mz1 = Long.rotateLeft(mix(gz + 1), 32);
            this.c96_00 = mx0 ^ mz0;
            this.c96_10 = mx1 ^ mz0;
            this.c96_01 = mx0 ^ mz1;
            this.c96_11 = mx1 ^ mz1;
        }

        void ensureNoise120() {
            if (this.noise120Ready) return;
            this.noise120Ready = true;
            double nx = this.x / 120.0;
            double nz = this.z / 120.0;
            long gx = (long) Math.floor(nx);
            long gz = (long) Math.floor(nz);
            this.gx120 = gx;
            this.gz120 = gz;
            double tx = nx - gx;
            double tz = nz - gz;
            this.tx120 = tx * tx * (3.0 - 2.0 * tx);
            this.invTx120 = 1.0 - this.tx120;
            this.tz120 = tz * tz * (3.0 - 2.0 * tz);
            this.invTz120 = 1.0 - this.tz120;
            long mx0 = mix(gx);
            long mx1 = mix(gx + 1);
            long mz0 = Long.rotateLeft(mix(gz), 32);
            long mz1 = Long.rotateLeft(mix(gz + 1), 32);
            this.c120_00 = mx0 ^ mz0;
            this.c120_10 = mx1 ^ mz0;
            this.c120_01 = mx0 ^ mz1;
            this.c120_11 = mx1 ^ mz1;
        }

        void ensureSolidNoise() {
            if (this.solidNoiseReady) return;
            this.solidNoiseReady = true;

            double mx = this.x / 16.0;
            double mz = this.z / 16.0;
            long mgx = (long) Math.floor(mx);
            long mgz = (long) Math.floor(mz);
            this.smGx = mgx;
            this.smGz = mgz;
            this.smColHash = (mgx * 0x9E3779B97F4A7C15L) ^ (mgz * 0xBF58476D1CE4E5B9L);
            double mtx = mx - mgx, mtz = mz - mgz;
            this.smTx = mtx * mtx * (3.0 - 2.0 * mtx);
            this.smInvTx = 1.0 - this.smTx;
            this.smTz = mtz * mtz * (3.0 - 2.0 * mtz);
            this.smInvTz = 1.0 - this.smTz;
            long mmx0 = mix(mgx), mmx1 = mix(mgx + 1L);
            long mmz0 = Long.rotateLeft(mix(mgz), 32), mmz1 = Long.rotateLeft(mix(mgz + 1L), 32);
            this.smC00 = mmx0 ^ mmz0;
            this.smC10 = mmx1 ^ mmz0;
            this.smC01 = mmx0 ^ mmz1;
            this.smC11 = mmx1 ^ mmz1;

            // Rotated 37 deg in XZ to avoid axis-aligned grid artifacts against the macro octave.
            double ex = (0.8 * this.x - 0.6 * this.z) / 6.0;
            double ez = (0.6 * this.x + 0.8 * this.z) / 6.0;
            long egx = (long) Math.floor(ex);
            long egz = (long) Math.floor(ez);
            this.seGx = egx;
            this.seGz = egz;
            this.seColHash = (egx * 0x9E3779B97F4A7C15L) ^ (egz * 0xBF58476D1CE4E5B9L);
            double etx = ex - egx, etz = ez - egz;
            this.seTx = etx * etx * (3.0 - 2.0 * etx);
            this.seInvTx = 1.0 - this.seTx;
            this.seTz = etz * etz * (3.0 - 2.0 * etz);
            this.seInvTz = 1.0 - this.seTz;
            long emx0 = mix(egx), emx1 = mix(egx + 1L);
            long emz0 = Long.rotateLeft(mix(egz), 32), emz1 = Long.rotateLeft(mix(egz + 1L), 32);
            this.seC00 = emx0 ^ emz0;
            this.seC10 = emx1 ^ emz0;
            this.seC01 = emx0 ^ emz1;
            this.seC11 = emx1 ^ emz1;

            // Rotated -53 deg in XZ for natural rocky edge breakup.
            double fx = (0.6 * this.x + 0.8 * this.z) / 3.0;
            double fz = (-0.8 * this.x + 0.6 * this.z) / 3.0;
            long fgx = (long) Math.floor(fx);
            long fgz = (long) Math.floor(fz);
            this.sfGx = fgx;
            this.sfGz = fgz;
            this.sfColHash = (fgx * 0x9E3779B97F4A7C15L) ^ (fgz * 0xBF58476D1CE4E5B9L);
            double ftx = fx - fgx, ftz = fz - fgz;
            this.sfTx = ftx * ftx * (3.0 - 2.0 * ftx);
            this.sfInvTx = 1.0 - this.sfTx;
            this.sfTz = ftz * ftz * (3.0 - 2.0 * ftz);
            this.sfInvTz = 1.0 - this.sfTz;
            long fmx0 = mix(fgx), fmx1 = mix(fgx + 1L);
            long fmz0 = Long.rotateLeft(mix(fgz), 32), fmz1 = Long.rotateLeft(mix(fgz + 1L), 32);
            this.sfC00 = fmx0 ^ fmz0;
            this.sfC10 = fmx1 ^ fmz0;
            this.sfC01 = fmx0 ^ fmz1;
            this.sfC11 = fmx1 ^ fmz1;
        }

        double evalMacroPlane(long seed) {
            return evalGridNoise(seed, this.smC00, this.smC10, this.smC01, this.smC11,
                this.smTx, this.smInvTx, this.smTz, this.smInvTz);
        }

        double evalMesoPlane(long seed) {
            return evalGridNoise(seed, this.seC00, this.seC10, this.seC01, this.seC11,
                this.seTx, this.seInvTx, this.seTz, this.seInvTz);
        }

        double evalFinePlane(long seed) {
            return evalGridNoise(seed, this.sfC00, this.sfC10, this.sfC01, this.sfC11,
                this.sfTx, this.sfInvTx, this.sfTz, this.sfInvTz);
        }

        private static double evalGridNoise(
                long seed,
                long c00, long c10, long c01, long c11,
                double tx, double invTx, double tz, double invTz
        ) {
            double v00 = (mix(seed ^ c00) >>> 11) * 0x1.0p-52 - 1.0;
            double v10 = (mix(seed ^ c10) >>> 11) * 0x1.0p-52 - 1.0;
            double v01 = (mix(seed ^ c01) >>> 11) * 0x1.0p-52 - 1.0;
            double v11 = (mix(seed ^ c11) >>> 11) * 0x1.0p-52 - 1.0;
            double a = v00 * invTx + v10 * tx;
            double b = v01 * invTx + v11 * tx;
            return a * invTz + b * tz;
        }
    }
}

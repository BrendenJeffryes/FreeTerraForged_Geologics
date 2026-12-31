package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Samples folded basement and younger cover across unconformities. */
public final class StructuredGeology implements GeologySampler {
    /** Half-width in world blocks of the per-bed vertical feathering zone straddling the unconformity. */
    static final double TRANSITION_HALF_WIDTH = 14.0;
    /** Vertical distance above the contact over which lower cover draping decays to zero. */
    static final double DRAPE_HEIGHT = 48.0;
    /** Maximum vertical drape offset (kept < 0.45 * DRAPE_HEIGHT so coordinate mapping stays strictly monotonic). */
    private static final double DRAPE_MAX = 20.0;
    private static final double FEATHER_NOISE_SCALE = 22.0;
    private static final long FEATHER_SALT = 0x4b72e69c5d3a1f0bL;

    private final GeologySampler basement, cover;
    private final @Nullable LayeredGeology baseLayered;
    private final @Nullable LayeredGeology coverLayered;
    private final long seed;
    private final double scale;
    private final int seaLevel;
    private final GeologySettings settings;
    private final ThreadLocal<WorkerState> workerState = ThreadLocal.withInitial(WorkerState::new);

    private static final class WorkerState {
        final Column[] columns = new Column[128];
        final LayeredGeology.NoiseCellCache basinNoise = new LayeredGeology.NoiseCellCache();
        final LayeredGeology.NoiseCellCache contactNoise = new LayeredGeology.NoiseCellCache();
        final LayeredGeology.BedBounds scratchBounds = new LayeredGeology.BedBounds();
    }

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings) {
        this(basement, cover, seed, regionSize, seaLevel, settings, null);
    }

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings, @Nullable VolcanoField volcanoField) {
        this.basement = basement;
        this.cover = cover;
        this.baseLayered = basement instanceof LayeredGeology layered ? layered : null;
        this.coverLayered = cover instanceof LayeredGeology layered ? layered : null;
        this.seed = seed;
        this.scale = Math.max(128, regionSize);
        this.seaLevel = seaLevel;
        this.settings = settings;
    }

    /** Shared construction for generation and preview/regression sampling. */
    public static StructuredGeology create(long seed, int regionSize, int seaLevel, float tilt,
                                           float folding, GeologySettings settings) {
        return create(seed, regionSize, seaLevel, tilt, folding, settings, null);
    }

    public static StructuredGeology create(long seed, int regionSize, int seaLevel, float tilt,
                                           float folding, GeologySettings settings, @Nullable VolcanoField volcanoField) {
        float regionalBeds = settings.decoration().regionalBeds();
        return new StructuredGeology(new LayeredGeology(seed, regionSize, seaLevel, tilt, folding, settings.layers(),
            regionalBeds, LayeredGeology.Stratigraphy.BASEMENT, settings.regionalPalettes(), null, volcanoField,
            settings.geologicalDistribution()),
            new LayeredGeology(seed, regionSize, seaLevel, tilt * 0.75F, folding * 0.6F,
                settings.layers(), regionalBeds, LayeredGeology.Stratigraphy.COVER, settings.regionalPalettes(), null, volcanoField,
                settings.geologicalDistribution()),
            seed, regionSize, seaLevel, settings, volcanoField);
    }

    private Column column(int x, int z) {
        return this.column(this.workerState.get(), x, z);
    }

    private Column column(WorkerState worker, int x, int z) {
        Column[] cache = worker.columns;
        // 16x8 spatial tile keeps working set tiny in L2 while avoiding collisions across adjacent columns.
        int slot = ((z & 7) << 4) | (x & 15);
        Column c = cache[slot];
        if (c == null) {
            c = cache[slot] = new Column();
        }
        if (!c.initialized || c.x != x || c.z != z) {
            double contact = this.coverBase(worker, x, z);
            if (this.coverLayered != null && Double.isFinite(contact)) {
                double coverRef = this.coverLayered.cachedReferenceY(x, z);
                double rawShift = (contact - coverRef) - 40.0;
                double drapeShift = DRAPE_MAX * Math.tanh(rawShift / DRAPE_MAX);
                c.setTransition(x, z, contact, drapeShift);
            } else {
                c.setSharp(x, z, contact);
            }
        }
        return c;
    }

    private double coverBase(WorkerState worker, int x, int z) {
        if (!settings.unconformities()) return Double.POSITIVE_INFINITY;
        double px = x / scale, pz = z / scale;
        // The contact rises out of the depositional basins and exposes older beds on their shoulders.
        double basin = Math.clamp(0.5 + 1.5 * worker.basinNoise.eval(seed + 2341, px * 0.5, pz * 0.5), 0, 1);
        return basin == 0 ? Double.POSITIVE_INFINITY : seaLevel + 40
            + 20 * worker.contactNoise.eval(seed + 2311, px * 0.7, pz * 0.7)
            + 192 * (1 - basin) * (1 - basin) / basin;
    }

    private RockSample sampleBasement(Column c, int x, double y, int z, float cliffExposure, float mesaWeight) {
        return this.basement.sample(x, y, z, cliffExposure, mesaWeight);
    }

    private RockSample sampleCoverDraped(Column c, int x, double y, int z, float cliffExposure, float mesaWeight) {
        double localY = c.worldToCoverLocalProbe(y);
        RockSample rock = this.cover.sample(x, localY, z, cliffExposure, mesaWeight);
        double lower = c.coverLocalToWorld(rock.lowerBoundaryY());
        while (lower > y) {
            rock = this.cover.sample(x, Math.nextDown(rock.lowerBoundaryY()), z, cliffExposure, mesaWeight);
            lower = c.coverLocalToWorld(rock.lowerBoundaryY());
        }
        return rock.withLowerBoundary(lower);
    }

    private Bedding coverBeddingAt(Column c, int x, double y, int z, float mesaWeight) {
        double localY = c.worldToCoverLocalProbe(y);
        Bedding bed = this.coverLayered.bedding(x, localY, z, mesaWeight);
        while (c.coverLocalToWorld(bed.lowerY()) > y) {
            bed = this.coverLayered.bedding(x, Math.nextDown(bed.lowerY()), z, mesaWeight);
        }
        return bed;
    }

    private boolean shouldUseCover(Column c, long band, int bed, double bedWorldMidY) {
        double u = Math.clamp((bedWorldMidY - c.contactLo) / (2.0 * TRANSITION_HALF_WIDTH), 0.0, 1.0);
        double wCover = u * u * (3.0 - 2.0 * u);
        long bedSeed = LayeredGeology.mix(this.seed ^ FEATHER_SALT
            ^ LayeredGeology.mix(band) ^ LayeredGeology.mix(bed + 137L));
        double n = c.featherNoise(bedSeed);
        double selector = Math.clamp(0.5 + 0.90 * n, 0.001, 0.999);
        return selector < wCover;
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
        if (!Double.isFinite(y)) throw new IllegalArgumentException("Geology requires a finite elevation");
        Column c = column(x, z);
        if (!c.softTransition) {
            boolean young = settings.unconformities() && y >= c.contact;
            GeologySampler source = young ? cover : basement;
            RockSample rock = source.sample(x, y, z, cliffExposure, mesaWeight);
            double lower = rock.lowerBoundaryY();
            if (young) lower = Math.max(lower, c.contact);
            return lower == rock.lowerBoundaryY() ? rock : rock.withLowerBoundary(lower);
        }
        if (y >= c.contactHi) {
            RockSample rock = this.sampleCoverDraped(c, x, y, z, cliffExposure, mesaWeight);
            return rock.lowerBoundaryY() >= c.contactHi ? rock : rock.withLowerBoundary(c.contactHi);
        }
        if (y < c.contactLo) {
            return this.sampleBasement(c, x, y, z, cliffExposure, mesaWeight);
        }
        Bedding coverBed = this.coverBeddingAt(c, x, y, z, mesaWeight);
        double bedWorldLower = c.coverLocalToWorld(coverBed.lowerY());
        double bedWorldUpper = c.coverLocalToWorld(coverBed.upperY());
        double floorBound = Math.max(bedWorldLower, c.contactLo);
        boolean useCover = this.shouldUseCover(c, coverBed.band(), coverBed.index(),
            0.5 * (bedWorldLower + bedWorldUpper));
        RockSample rock = useCover
            ? this.sampleCoverDraped(c, x, y, z, cliffExposure, mesaWeight)
            : this.sampleBasement(c, x, y, z, cliffExposure, mesaWeight);
        return rock.lowerBoundaryY() >= floorBound ? rock : rock.withLowerBoundary(floorBound);
    }

    @Override
    public void fillColumnSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            Cell cell,
            int terrainScale,
            float mesaWeight,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        this.fillStructuredSpan(x, z, topY, bottomY, 0.0F, mesaWeight, oreCompatibleOnly, fallbackState, out);
    }

    void fillStructuredSpan(
            int x,
            int z,
            int topY,
            int bottomY,
            float cliffExposure,
            float mesaWeight,
            boolean oreCompatibleOnly,
            @Nullable BlockState fallbackState,
            ColumnSpans out
    ) {
        if (topY < bottomY) {
            return;
        }
        WorkerState sgWorker = this.workerState.get();
        Column c = this.column(sgWorker, x, z);
        if (!c.softTransition) {
            int curTop = topY;
            while (curTop >= bottomY) {
                boolean young = this.settings.unconformities() && (double) curTop >= c.contact;
                int subBottom = young ? clampLower(c.contact, bottomY, curTop) : bottomY;
                GeologySampler source = young ? this.cover : this.basement;
                if (source instanceof LayeredGeology layered) {
                    layered.fillLayeredSpan(
                        x, z, curTop, subBottom, 0.0, cliffExposure,
                        mesaWeight, oreCompatibleOnly, fallbackState, out
                    );
                } else {
                    int y = curTop;
                    while (y >= subBottom) {
                        RockSample sample = this.sample(x, y, z, cliffExposure, mesaWeight);
                        BlockState mat = GeologicalSurfaceRules.materialFor(sample, oreCompatibleOnly);
                        if (mat == null) mat = fallbackState;
                        int sb = clampLower(sample.lowerBoundaryY(), subBottom, y);
                        out.add(y, sb, mat);
                        y = sb - 1;
                    }
                }
                curTop = subBottom - 1;
            }
            return;
        }

        LayeredGeology.WorkerState coverWorker = null;
        LayeredGeology.ColumnCache coverCache = null;
        if ((double) topY >= c.contactLo) {
            coverWorker = this.coverLayered.worker();
            coverCache = this.coverLayered.prepareColumn(coverWorker, x, z, cliffExposure, mesaWeight);
        }
        LayeredGeology.WorkerState baseWorker = null;
        LayeredGeology.ColumnCache baseCache = null;

        int curTop = topY;
        // 1. Undraped pure cover above the drape ceiling -> fast cover span sweep.
        if (curTop >= bottomY && (double) curTop >= c.drapeTop) {
            int subBottom = clampLower(c.drapeTop, bottomY, curTop);
            this.coverLayered.fillLayeredSpanPrepared(
                coverWorker, coverCache, curTop, subBottom, null,
                cliffExposure, oreCompatibleOnly, fallbackState, out
            );
            curTop = subBottom - 1;
        }
        // 2. Draped pure cover between the transition ceiling and drape ceiling -> fast BandTemplate sweep.
        if (curTop >= bottomY && (double) curTop >= c.contactHi) {
            int subBottom = clampLower(c.contactHi, bottomY, curTop);
            this.coverLayered.fillLayeredSpanPrepared(
                coverWorker, coverCache, curTop, subBottom, c,
                cliffExposure, oreCompatibleOnly, fallbackState, out
            );
            curTop = subBottom - 1;
        }
        // 3. Per-bed vertical feathering across [contactLo .. contactHi) with run coalescing.
        if (curTop >= bottomY && (double) curTop >= c.contactLo) {
            int subBottom = clampLower(c.contactLo, bottomY, curTop);
            LayeredGeology.BedBounds bounds = sgWorker.scratchBounds;
            int y = curTop;
            int runTop = curTop;
            boolean runOpen = false;
            boolean runCover = false;
            while (y >= subBottom) {
                this.coverLayered.findDrapedBedBounds(coverWorker, coverCache, c, y, oreCompatibleOnly, bounds);
                int bedBottom = clampLower(bounds.worldLower, subBottom, y);
                boolean useCover = this.shouldUseCover(c, bounds.band, bounds.index,
                    0.5 * (bounds.worldLower + bounds.worldUpper));
                if (!runOpen) {
                    runTop = y;
                    runCover = useCover;
                    runOpen = true;
                } else if (useCover != runCover) {
                    int runBot = y + 1;
                    if (runCover) {
                        this.coverLayered.fillLayeredSpanPrepared(
                            coverWorker, coverCache, runTop, runBot, c,
                            cliffExposure, oreCompatibleOnly, fallbackState, out
                        );
                    } else if (this.baseLayered != null) {
                        if (baseWorker == null) {
                            baseWorker = this.baseLayered.worker();
                            baseCache = this.baseLayered.prepareColumn(baseWorker, x, z, cliffExposure, mesaWeight);
                        }
                        this.baseLayered.fillLayeredSpanPrepared(
                            baseWorker, baseCache, runTop, runBot, null,
                            cliffExposure, oreCompatibleOnly, fallbackState, out
                        );
                    } else {
                        this.fillBasementFallback(c, x, z, runTop, runBot, cliffExposure, mesaWeight,
                            oreCompatibleOnly, fallbackState, out);
                    }
                    runTop = y;
                    runCover = useCover;
                }
                y = bedBottom - 1;
            }
            if (runOpen) {
                if (runCover) {
                    this.coverLayered.fillLayeredSpanPrepared(
                        coverWorker, coverCache, runTop, subBottom, c,
                        cliffExposure, oreCompatibleOnly, fallbackState, out
                    );
                } else if (this.baseLayered != null) {
                    if (baseWorker == null) {
                        baseWorker = this.baseLayered.worker();
                        baseCache = this.baseLayered.prepareColumn(baseWorker, x, z, cliffExposure, mesaWeight);
                    }
                    this.baseLayered.fillLayeredSpanPrepared(
                        baseWorker, baseCache, runTop, subBottom, null,
                        cliffExposure, oreCompatibleOnly, fallbackState, out
                    );
                } else {
                    this.fillBasementFallback(c, x, z, runTop, subBottom, cliffExposure, mesaWeight,
                        oreCompatibleOnly, fallbackState, out);
                }
            }
            curTop = subBottom - 1;
        }
        // 4. Pure basement below contactLo -> fast basement span sweep.
        if (curTop >= bottomY) {
            if (this.baseLayered != null) {
                if (baseWorker == null) {
                    baseWorker = this.baseLayered.worker();
                    baseCache = this.baseLayered.prepareColumn(baseWorker, x, z, cliffExposure, mesaWeight);
                }
                this.baseLayered.fillLayeredSpanPrepared(
                    baseWorker, baseCache, curTop, bottomY, null,
                    cliffExposure, oreCompatibleOnly, fallbackState, out
                );
            } else {
                this.fillBasementFallback(c, x, z, curTop, bottomY, cliffExposure, mesaWeight,
                    oreCompatibleOnly, fallbackState, out);
            }
        }
    }

    private void fillBasementFallback(
            Column c, int x, int z, int topY, int bottomY,
            float cliffExposure, float mesaWeight,
            boolean oreCompatibleOnly, @Nullable BlockState fallbackState, ColumnSpans out
    ) {
        int y = topY;
        while (y >= bottomY) {
            RockSample rock = this.sampleBasement(c, x, y, z, cliffExposure, mesaWeight);
            BlockState mat = GeologicalSurfaceRules.materialFor(rock, oreCompatibleOnly);
            if (mat == null) mat = fallbackState;
            int sb = clampLower(rock.lowerBoundaryY(), bottomY, y);
            out.add(y, sb, mat);
            y = sb - 1;
        }
    }

    private static int clampLower(double lower, int minY, int maxY) {
        if (!Double.isFinite(lower)) {
            return minY;
        }
        return LayeredGeology.clampWorldLower(lower, minY, maxY);
    }

    @Override
    public @Nullable Bedding bedding(int x, double y, int z) {
        return this.bedding(x, y, z, 0);
    }

    @Override
    public @Nullable Bedding bedding(int x, double y, int z, float mesaWeight) {
        Column c = this.column(x, z);
        if (!c.softTransition) {
            boolean young = settings.unconformities() && y >= c.contact;
            GeologySampler source = young ? cover : basement;
            Bedding bed = source.bedding(x, y, z, mesaWeight);
            return bed == null ? null : withDomain(bed, young);
        }
        if (y >= c.contactHi) {
            return translateCover(this.coverBeddingAt(c, x, y, z, mesaWeight), c);
        }
        if (y >= c.contactLo) {
            Bedding coverBed = this.coverBeddingAt(c, x, y, z, mesaWeight);
            double bedWorldLower = c.coverLocalToWorld(coverBed.lowerY());
            double bedWorldUpper = c.coverLocalToWorld(coverBed.upperY());
            if (this.shouldUseCover(c, coverBed.band(), coverBed.index(), 0.5 * (bedWorldLower + bedWorldUpper))) {
                return new Bedding(coverBed.band(), coverBed.index(), domain(true),
                    bedWorldLower, bedWorldUpper, coverBed.sequence());
            }
        }
        Bedding bed = this.basement.bedding(x, y, z, mesaWeight);
        return bed == null ? null : withDomain(bed, false);
    }

    @Override
    public @Nullable Bedding matchingBedding(int x, int z, Bedding bed) {
        Column c = this.column(x, z);
        boolean young = (bed.domain() & 2) != 0;
        if (domain(young) != bed.domain()) return null;
        GeologySampler source = young ? this.cover : this.basement;
        Bedding local = source.matchingBedding(x, z, bed);
        if (local == null) return null;
        Bedding translated = young && c.softTransition ? translateCover(local, c) : withDomain(local, young);
        if (settings.unconformities()) {
            double lowerLimit = c.softTransition ? c.contactLo : c.contact;
            double upperLimit = c.softTransition ? c.contactHi : c.contact;
            if (young ? translated.upperY() <= lowerLimit : translated.lowerY() >= upperLimit) {
                return null;
            }
        }
        return translated;
    }

    @Override
    public double matchingBeddingLowerY(int x, int z, Bedding bed) {
        Column c = this.column(x, z);
        boolean young = (bed.domain() & 2) != 0;
        if (domain(young) != bed.domain()) return Double.NaN;
        GeologySampler source = young ? this.cover : this.basement;
        if (!this.settings.unconformities()) {
            return source.matchingBeddingLowerY(x, z, bed);
        }
        Bedding local = source.matchingBedding(x, z, bed);
        if (local == null) return Double.NaN;
        double lowerY = young && c.softTransition ? c.coverLocalToWorld(local.lowerY()) : local.lowerY();
        double upperY = young && c.softTransition ? c.coverLocalToWorld(local.upperY()) : local.upperY();
        double lowerLimit = c.softTransition ? c.contactLo : c.contact;
        double upperLimit = c.softTransition ? c.contactHi : c.contact;
        if (young ? upperY <= lowerLimit : lowerY >= upperLimit) {
            return Double.NaN;
        }
        return lowerY;
    }

    private static Bedding withDomain(Bedding bed, boolean young) {
        return new Bedding(bed.band(), bed.index(), domain(young),
            bed.lowerY(), bed.upperY(), bed.sequence());
    }

    private static Bedding translateCover(Bedding bed, Column column) {
        return new Bedding(bed.band(), bed.index(), domain(true),
            column.coverLocalToWorld(bed.lowerY()), column.coverLocalToWorld(bed.upperY()), bed.sequence());
    }

    private static int domain(boolean young) {
        return young ? 2 : 0;
    }

    static final class Column {
        boolean initialized;
        boolean softTransition;
        boolean featherNoiseReady;
        int x;
        int z;
        double contact;
        double contactLo;
        double contactHi;
        double drapeTop;
        double drapeShift;
        double drapeBase;
        double drapeSlope;
        double invDrapeSlope;
        double fTx, fInvTx, fTz, fInvTz;
        long fC00, fC10, fC01, fC11;

        void setSharp(int x, int z, double contact) {
            this.initialized = true;
            this.softTransition = false;
            this.featherNoiseReady = false;
            this.x = x;
            this.z = z;
            this.contact = contact;
        }

        void setTransition(int x, int z, double contact, double drapeShift) {
            this.initialized = true;
            this.softTransition = true;
            this.featherNoiseReady = false;
            this.x = x;
            this.z = z;
            this.contact = contact;
            this.contactLo = contact - TRANSITION_HALF_WIDTH;
            this.contactHi = contact + TRANSITION_HALF_WIDTH;
            this.drapeTop = contact + DRAPE_HEIGHT;
            this.drapeShift = drapeShift;
            this.drapeBase = contact - drapeShift;
            this.drapeSlope = 1.0 + drapeShift / DRAPE_HEIGHT;
            this.invDrapeSlope = 1.0 / this.drapeSlope;
        }

        double worldToCoverLocal(double wy) {
            if (!this.softTransition || wy >= this.contact + DRAPE_HEIGHT) {
                return wy;
            }
            if (wy <= this.contact) {
                return wy - this.drapeShift;
            }
            return this.drapeBase + (wy - this.contact) * this.drapeSlope;
        }

        double worldToCoverLocalProbe(double wy) {
            if (!this.softTransition) {
                return wy;
            }
            double cy = this.worldToCoverLocal(wy);
            return Math.nextUp(Math.nextUp(Math.nextUp(Math.nextUp(cy))));
        }

        double coverLocalToWorld(double cy) {
            if (!this.softTransition) {
                return cy;
            }
            if (cy >= this.contact + DRAPE_HEIGHT) {
                return cy;
            }
            if (cy <= this.drapeBase) {
                return cy + this.drapeShift;
            }
            return this.contact + (cy - this.drapeBase) * this.invDrapeSlope;
        }

        double featherNoise(long seed) {
            if (!this.featherNoiseReady) {
                this.featherNoiseReady = true;
                double nx = this.x / FEATHER_NOISE_SCALE;
                double nz = this.z / FEATHER_NOISE_SCALE;
                long gx = (long) Math.floor(nx);
                long gz = (long) Math.floor(nz);
                double tx = nx - gx;
                double tz = nz - gz;
                this.fTx = tx * tx * (3.0 - 2.0 * tx);
                this.fInvTx = 1.0 - this.fTx;
                this.fTz = tz * tz * (3.0 - 2.0 * tz);
                this.fInvTz = 1.0 - this.fTz;
                long mx0 = LayeredGeology.mix(gx);
                long mx1 = LayeredGeology.mix(gx + 1L);
                long mz0 = Long.rotateLeft(LayeredGeology.mix(gz), 32);
                long mz1 = Long.rotateLeft(LayeredGeology.mix(gz + 1L), 32);
                this.fC00 = mx0 ^ mz0;
                this.fC10 = mx1 ^ mz0;
                this.fC01 = mx0 ^ mz1;
                this.fC11 = mx1 ^ mz1;
            }
            double v00 = (LayeredGeology.mix(seed ^ this.fC00) >>> 11) * 0x1.0p-52 - 1.0;
            double v10 = (LayeredGeology.mix(seed ^ this.fC10) >>> 11) * 0x1.0p-52 - 1.0;
            double v01 = (LayeredGeology.mix(seed ^ this.fC01) >>> 11) * 0x1.0p-52 - 1.0;
            double v11 = (LayeredGeology.mix(seed ^ this.fC11) >>> 11) * 0x1.0p-52 - 1.0;
            double a = v00 * this.fInvTx + v10 * this.fTx;
            double b = v01 * this.fInvTx + v11 * this.fTx;
            return a * this.fInvTz + b * this.fTz;
        }
    }
}

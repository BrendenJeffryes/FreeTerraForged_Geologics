package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Samples folded basement and younger cover across faults and unconformities. */
public final class StructuredGeology implements GeologySampler {
    private final GeologySampler basement, cover;
    private final long seed;
    private final double scale;
    private final int seaLevel;
    private final GeologySettings settings;
    private final ThreadLocal<WorkerState> workerState = ThreadLocal.withInitial(WorkerState::new);

    private static final class WorkerState {
        final Column[] columns = new Column[128];
        final LayeredGeology.NoiseCellCache faultNoise = new LayeredGeology.NoiseCellCache();
        final LayeredGeology.NoiseCellCache basinNoise = new LayeredGeology.NoiseCellCache();
        final LayeredGeology.NoiseCellCache contactNoise = new LayeredGeology.NoiseCellCache();
    }

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings) {
        this(basement, cover, seed, regionSize, seaLevel, settings, null);
    }

    public StructuredGeology(GeologySampler basement, GeologySampler cover, long seed, int regionSize,
                             int seaLevel, GeologySettings settings, @Nullable VolcanoField volcanoField) {
        this.basement = basement;
        this.cover = cover;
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
            regionalBeds, LayeredGeology.Stratigraphy.BASEMENT, settings.regionalPalettes(), null, volcanoField),
            new LayeredGeology(seed, regionSize, seaLevel, tilt * 0.75F, folding * 0.6F,
                settings.layers(), regionalBeds, LayeredGeology.Stratigraphy.COVER, settings.regionalPalettes(), null, volcanoField),
            seed, regionSize, seaLevel, settings, volcanoField);
    }

    private Column column(int x, int z) {
        WorkerState worker = this.workerState.get();
        Column[] cache = worker.columns;
        // 16x8 spatial tile keeps working set tiny in L2 while avoiding collisions across adjacent columns.
        int slot = ((z & 7) << 4) | (x & 15);
        Column c = cache[slot];
        if (c == null) {
            c = cache[slot] = new Column();
        }
        if (!c.initialized || c.x != x || c.z != z) {
            double displacement = this.displacementAt(worker, x, z);
            double contact = this.coverBase(worker, x, z) + displacement;
            c.set(x, z, displacement, contact);
        }
        return c;
    }

    private double displacementAt(WorkerState worker, int x, int z) {
        if (settings.faultThrow() == 0) return 0;
        return settings.faultThrow() * (this.faultValue(worker, x, z) >= 0 ? 0.5 : -0.5);
    }

    private double faultValue(WorkerState worker, int x, int z) {
        return worker.faultNoise.eval(seed + 2309, x / scale, z / scale);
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
        boolean young = settings.unconformities() && y >= c.contact;
        GeologySampler source = young ? cover : basement;
        // Probe from above in WORLD precision: near cancellation, a world ULP can span many local ULPs.
        // Then descend any contact that actually translates above the requested world elevation.
        double localY = c.toLocal(y);
        RockSample rock = source.sample(x, localY, z, cliffExposure, mesaWeight);
        double lower = c.toWorld(rock.lowerBoundaryY());
        while (lower > y) {
            rock = source.sample(x, Math.nextDown(rock.lowerBoundaryY()), z, cliffExposure, mesaWeight);
            lower = c.toWorld(rock.lowerBoundaryY());
        }
        if (young) lower = Math.max(lower, c.contact);
        return rock.withLowerBoundary(lower);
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
        Column c = this.column(x, z);
        int curTop = topY;
        while (curTop >= bottomY) {
            boolean young = this.settings.unconformities() && (double) curTop >= c.contact;
            int subBottom = young ? clampLower(c.contact, bottomY, curTop) : bottomY;
            GeologySampler source = young ? this.cover : this.basement;
            if (source instanceof LayeredGeology layered) {
                layered.fillLayeredSpan(
                    x, z, curTop, subBottom, c.displacement, cliffExposure,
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
        boolean young = settings.unconformities() && y >= c.contact;
        GeologySampler source = young ? this.cover : this.basement;
        double localY = c.toLocal(y);
        Bedding bed = source.bedding(x, localY, z, mesaWeight);
        while (bed != null && c.toWorld(bed.lowerY()) > y) {
            bed = source.bedding(x, Math.nextDown(bed.lowerY()), z, mesaWeight);
        }
        return bed == null ? null : translate(bed, c, young);
    }

    @Override
    public @Nullable Bedding matchingBedding(int x, int z, Bedding bed) {
        Column c = this.column(x, z);
        boolean young = (bed.domain() & 2) != 0;
        if (domain(c, young) != bed.domain()) return null;
        GeologySampler source = young ? this.cover : this.basement;
        Bedding local = source.matchingBedding(x, z, bed);
        if (local == null) return null;
        Bedding translated = translate(local, c, young);
        if (settings.unconformities() && (young ? translated.upperY() <= c.contact : translated.lowerY() >= c.contact)) {
            return null;
        }
        return translated;
    }

    @Override
    public double matchingBeddingLowerY(int x, int z, Bedding bed) {
        Column c = this.column(x, z);
        boolean young = (bed.domain() & 2) != 0;
        if (domain(c, young) != bed.domain()) return Double.NaN;
        GeologySampler source = young ? this.cover : this.basement;
        if (!this.settings.unconformities()) {
            double localLower = source.matchingBeddingLowerY(x, z, bed);
            return Double.isNaN(localLower) ? Double.NaN : c.toWorld(localLower);
        }
        Bedding local = source.matchingBedding(x, z, bed);
        if (local == null) return Double.NaN;
        double lowerY = c.toWorld(local.lowerY());
        double upperY = c.toWorld(local.upperY());
        if (young ? upperY <= c.contact : lowerY >= c.contact) {
            return Double.NaN;
        }
        return lowerY;
    }

    private static Bedding translate(Bedding bed, Column column, boolean young) {
        return new Bedding(bed.band(), bed.index(), domain(column, young),
            column.toWorld(bed.lowerY()), column.toWorld(bed.upperY()), bed.sequence());
    }

    private static int domain(Column column, boolean young) {
        return (young ? 2 : 0) | (column.displacement < 0 ? 1 : 0);
    }

    private static final class Column {
        boolean initialized;
        int x;
        int z;
        double displacement;
        double contact;

        void set(int x, int z, double displacement, double contact) {
            this.initialized = true;
            this.x = x;
            this.z = z;
            this.displacement = displacement;
            this.contact = contact;
        }

        double toWorld(double y) {
            return y + this.displacement;
        }

        double toLocal(double y) {
            return this.displacement == 0 ? y : Math.nextUp(Math.nextUp(y) - this.displacement);
        }
    }
}

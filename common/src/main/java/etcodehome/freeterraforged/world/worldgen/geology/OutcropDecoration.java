package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Outcrops;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellLookup;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainCategory;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler.Bedding;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Applies material variants to exposed bedding using the finished height field. */
public final class OutcropDecoration {
    private static final double DEFAULT_GROUND_SLOPE_LIMIT = 0.75;
    private static final double SQRT_2 = Math.sqrt(2.0);
    private final GeologySampler bedrock;
    private final long seed;
    private final Outcrops settings;
    private final @Nullable CreviceShading shading;
    private final double groundSlopeLimit;
    private final int waterLevel;
    private final @Nullable CellLookup terrainLookup;

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings) {
        this(bedrock, seed, settings, Map.of());
    }

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings,
                             Map<RegionalSequence, RegionalPalette> palettes) {
        this(bedrock, seed, settings, palettes, DEFAULT_GROUND_SLOPE_LIMIT);
    }

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings,
                             Map<RegionalSequence, RegionalPalette> palettes, double groundSlopeLimit) {
        this(bedrock, seed, settings, palettes, groundSlopeLimit, Integer.MIN_VALUE);
    }

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings,
                             Map<RegionalSequence, RegionalPalette> palettes, double groundSlopeLimit,
                             int waterLevel) {
        this(bedrock, seed, settings, palettes, groundSlopeLimit, waterLevel, null);
    }

    public OutcropDecoration(GeologySampler bedrock, long seed, Outcrops settings,
                             Map<RegionalSequence, RegionalPalette> palettes, double groundSlopeLimit,
                             int waterLevel, @Nullable CellLookup terrainLookup) {
        this.bedrock = bedrock;
        this.seed = seed;
        this.settings = settings;
        this.shading = settings.enabled() ? new CreviceShading(palettes) : null;
        this.groundSlopeLimit = groundSlopeLimit;
        this.waterLevel = waterLevel;
        this.terrainLookup = terrainLookup;
    }

    /** True when crevice/AO base-contact shading (Technique B) is active. */
    public boolean hasShading() {
        return this.shading != null && this.settings.creviceShading() > 0;
    }

    /** True when secondary hue washes / mineral stains (Technique D) are active. */
    public boolean hasStains() {
        return this.shading != null && this.settings.mineralStains() > 0;
    }

    /** Fast O(1) pre-check before sampling bedrock bedding for custom shading block detection. */
    public boolean couldBeShadingBlock(BlockState state, boolean oreCompatibleOnly) {
        return this.shading != null && this.shading.couldBeCustomShadingBlock(state, oreCompatibleOnly);
    }

    /**
     * Computes the lowest cardinal-neighbor surface Y for a padded chunk cell, matching
     * {@link Column#lowestY}. Any block strictly below {@code surfaceY} and at or below this Y
     * is provably untouched by crevice shading.
     */
    public static int quickLowestY(int localX, int localZ, int surfaceY, Cell[] cells, int terrainScale) {
        double center = ChunkFilterGrid.getPaddedCell(cells, localX, localZ).height * terrainScale;
        double west = ChunkFilterGrid.getPaddedCell(cells, localX - 1, localZ).height * terrainScale - center;
        double east = ChunkFilterGrid.getPaddedCell(cells, localX + 1, localZ).height * terrainScale - center;
        double north = ChunkFilterGrid.getPaddedCell(cells, localX, localZ - 1).height * terrainScale - center;
        double south = ChunkFilterGrid.getPaddedCell(cells, localX, localZ + 1).height * terrainScale - center;
        if (!Double.isFinite(west + east + north + south)) return Integer.MAX_VALUE;
        int westY = surfaceY + (int) Math.round(west);
        int eastY = surfaceY + (int) Math.round(east);
        int northY = surfaceY + (int) Math.round(north);
        int southY = surfaceY + (int) Math.round(south);
        return Math.min(Math.min(westY, eastY), Math.min(northY, southY));
    }

    public @Nullable Column column(int x, int z, int surfaceY, @Nullable Cell[] cells, int terrainScale) {
        return this.column(x, z, surfaceY, cells, terrainScale, 0);
    }

    public @Nullable Column column(int x, int z, int surfaceY, @Nullable Cell[] cells, int terrainScale, float mesaWeight) {
        if (this.shading == null || cells == null || cells.length < ChunkFilterGrid.HOLDER_ARRAY_LENGTH) return null;
        int localX = x & 15;
        int localZ = z & 15;
        Cell centerCell = ChunkFilterGrid.getPaddedCell(cells, localX, localZ);
        double center = centerCell.height * terrainScale;
        double west = ChunkFilterGrid.getPaddedCell(cells, localX - 1, localZ).height * terrainScale - center;
        double east = ChunkFilterGrid.getPaddedCell(cells, localX + 1, localZ).height * terrainScale - center;
        double north = ChunkFilterGrid.getPaddedCell(cells, localX, localZ - 1).height * terrainScale - center;
        double south = ChunkFilterGrid.getPaddedCell(cells, localX, localZ + 1).height * terrainScale - center;
        if (!Double.isFinite(west + east + north + south)) return null;
        List<Crevice> crevices = List.of();
        double groundDist = Double.POSITIVE_INFINITY;
        int groundY = Integer.MIN_VALUE;
        double faceHeight = 0;
        double roundness = 0;
        int waterContactY = Integer.MIN_VALUE;
        double planConcavity = 0;
        double profConcavity = 0;
        double planConvexity = 0;
        double ridgeConvexity = 0;
        double lipConvexity = 0;
        double maxRel = Math.max(0, Math.max(Math.max(west, east), Math.max(north, south)));
        double minCardinal = Math.min(Math.min(west, east), Math.min(north, south));
        double minNeighborRel = minCardinal;
        int westY = surfaceY + (int) Math.round(west);
        int eastY = surfaceY + (int) Math.round(east);
        int northY = surfaceY + (int) Math.round(north);
        int southY = surfaceY + (int) Math.round(south);
        int lowestY = Math.min(Math.min(westY, eastY), Math.min(northY, southY));

        double nw = relativeHeight(cells, localX - 1, localZ - 1, terrainScale, center);
        double ne = relativeHeight(cells, localX + 1, localZ - 1, terrainScale, center);
        double sw = relativeHeight(cells, localX - 1, localZ + 1, terrainScale, center);
        double se = relativeHeight(cells, localX + 1, localZ + 1, terrainScale, center);
        boolean finiteDiag = Double.isFinite(nw + ne + sw + se);
        if (finiteDiag) {
            maxRel = Math.max(maxRel, Math.max(Math.max(nw, ne), Math.max(sw, se)));
            minNeighborRel = Math.min(minNeighborRel, Math.min(Math.min(nw, ne), Math.min(sw, se)));
            if (minCardinal <= -3) {
                crevices = new ArrayList<>(4);
                addCrevice(crevices, west, nw, sw, surfaceY);
                addCrevice(crevices, east, ne, se, surfaceY);
                addCrevice(crevices, north, nw, ne, surfaceY);
                addCrevice(crevices, south, sw, se, surfaceY);
            }
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dz == 0) continue;
                    Cell neighbor = ChunkFilterGrid.getPaddedCell(cells, localX + dx, localZ + dz);
                    double relY = neighbor.height * terrainScale - center;
                    int ny = surfaceY + (int) Math.round(relY);
                    if (isAquatic(neighbor)) {
                        int wy = ny;
                        if (this.waterLevel > Integer.MIN_VALUE) {
                            wy = Math.max(wy, this.waterLevel);
                        }
                        if (neighbor.riverWaterLevel > 0.0F) {
                            wy = Math.max(wy, (int) Math.round(neighbor.riverWaterLevel * terrainScale));
                        }
                        if (wy > waterContactY) {
                            waterContactY = wy;
                        }
                        continue;
                    }
                    if (minCardinal < 0 && neighbor.gradient <= this.groundSlopeLimit && ny < surfaceY) {
                        double dist = (dx == 0 || dz == 0) ? 1.0 : SQRT_2;
                        if (dist < groundDist || (dist == groundDist && ny < groundY)) {
                            groundDist = dist;
                            groundY = ny;
                        }
                    }
                }
            }
            if (Double.isFinite(groundDist)) {
                int faceTop = surfaceY + (int) Math.round(maxRel);
                faceHeight = faceTop - groundY;
                if (faceHeight > 4.0) {
                    roundness = terrainRoundness(west, east, north, south, nw, ne, sw, se, 0, 0);
                }
            }

            // Multi-scale omnidirectional curvature (radii 1, 3, and 6):
            // separates two-sided ridgelines/peaks, horizontal convex ribs & concave gullies,
            // and upper cliff-lip / toe-of-slope profile curvature without leaking onto flat sheer mid-walls.
            int exposedDrop = Math.max(0, surfaceY - lowestY);
            double[] curv = new double[6]; // [planConc, profConc, planConv, ridgeConv, lipConv, minRel]
            curv[5] = minNeighborRel;
            accumulateCurvature(curv, west, east, north, south, nw, ne, sw, se, 1, 0.75, exposedDrop);
            sampleScaleCurvature(curv, cells, x, z, localX, localZ, terrainScale, center, 3, 1.0, exposedDrop);
            sampleScaleCurvature(curv, cells, x, z, localX, localZ, terrainScale, center, 6, 1.0, exposedDrop);
            planConcavity = curv[0];
            profConcavity = curv[1];
            planConvexity = curv[2];
            ridgeConvexity = curv[3];
            lipConvexity = curv[4];
            minNeighborRel = curv[5];
        }
        int localBaseY = surfaceY + (int) Math.round(Math.min(0.0, minNeighborRel));
        if (Double.isFinite(groundDist)) {
            localBaseY = Math.min(localBaseY, groundY);
        }
        if (waterContactY == Integer.MIN_VALUE && this.waterLevel > Integer.MIN_VALUE && lowestY <= this.waterLevel) {
            waterContactY = this.waterLevel;
        }
        double carvedBlocks = Math.max(0.0, -centerCell.heightErosion * terrainScale);
        double erosionWeight = Math.clamp(carvedBlocks / 5.0, 0.0, 1.0);

        return new Column(x, z, surfaceY, west, east, north, south, crevices, groundDist, groundY, faceHeight,
            roundness, waterContactY, localBaseY, planConcavity, profConcavity, planConvexity, ridgeConvexity, lipConvexity,
            erosionWeight, mesaWeight);
    }

    private void sampleScaleCurvature(double[] out, Cell[] cells, int wx, int wz, int localX, int localZ,
                                      int terrainScale, double center, int radius, double weight, int exposedDrop) {
        if (this.terrainLookup == null
            && (localX - radius < -1 || localX + radius > 16 || localZ - radius < -1 || localZ + radius > 16)) {
            return;
        }
        double w = sampleRelHeight(cells, wx - radius, wz, localX - radius, localZ, terrainScale, center);
        double e = sampleRelHeight(cells, wx + radius, wz, localX + radius, localZ, terrainScale, center);
        double n = sampleRelHeight(cells, wx, wz - radius, localX, localZ - radius, terrainScale, center);
        double s = sampleRelHeight(cells, wx, wz + radius, localX, localZ + radius, terrainScale, center);
        double nw = sampleRelHeight(cells, wx - radius, wz - radius, localX - radius, localZ - radius, terrainScale, center);
        double ne = sampleRelHeight(cells, wx + radius, wz - radius, localX + radius, localZ - radius, terrainScale, center);
        double sw = sampleRelHeight(cells, wx - radius, wz + radius, localX - radius, localZ + radius, terrainScale, center);
        double se = sampleRelHeight(cells, wx + radius, wz + radius, localX + radius, localZ + radius, terrainScale, center);
        if (!Double.isFinite(w + e + n + s + nw + ne + sw + se)) {
            return;
        }
        double minScaleRel = Math.min(Math.min(Math.min(w, e), Math.min(n, s)), Math.min(Math.min(nw, ne), Math.min(sw, se)));
        if (minScaleRel < out[5]) {
            out[5] = minScaleRel;
        }
        accumulateCurvature(out, w, e, n, s, nw, ne, sw, se, radius, weight, exposedDrop);
    }

    private double sampleRelHeight(Cell[] cells, int wx, int wz, int lx, int lz, int terrainScale, double center) {
        if (lx >= -1 && lx <= 16 && lz >= -1 && lz <= 16) {
            return ChunkFilterGrid.getPaddedCell(cells, lx, lz).height * terrainScale - center;
        }
        return this.terrainLookup.lookup(wx, wz).height * terrainScale - center;
    }

    private static void accumulateCurvature(double[] out, double w, double e, double n, double s,
                                            double nw, double ne, double sw, double se,
                                            int radius, double weight, int exposedDrop) {
        double invR = 1.0 / radius;
        double gx = (e - w) * (0.5 * invR);
        double gz = (s - n) * (0.5 * invR);
        double slope = Math.hypot(gx, gz);
        double hxx = (w + e) * invR;
        double hzz = (n + s) * invR;
        double hxz = (se - sw - ne + nw) * (0.25 * invR);
        double avgNeighbor = ((w + e + n + s) * 0.15 + (nw + ne + sw + se) * 0.10) * invR;

        double planLap = 0;
        double profLap = 0;
        if (slope > 0.05) {
            double ux = gx / slope;
            double uz = gz / slope;
            double tx = -uz;
            double tz = ux;
            planLap = hxx * tx * tx + 2.0 * hxz * tx * tz + hzz * tz * tz;
            profLap = hxx * ux * ux + 2.0 * hxz * ux * uz + hzz * uz * uz;
        }

        // Two-sided ridge drop: positive only when terrain drops on BOTH opposite sides of an axis
        // (N-S, E-W, or either diagonal), so flat sheer cliff edges score 0 while mountain ridgelines score high.
        double dropX = Math.min(-w, -e);
        double dropZ = Math.min(-n, -s);
        double dropD1 = Math.min(-nw, -se);
        double dropD2 = Math.min(-ne, -sw);
        double ridgeRate = 0;
        if (dropX >= 1.2) ridgeRate = Math.max(ridgeRate, dropX * invR);
        if (dropZ >= 1.2) ridgeRate = Math.max(ridgeRate, dropZ * invR);
        if (dropD1 >= 1.2) ridgeRate = Math.max(ridgeRate, dropD1 * (invR / SQRT_2));
        if (dropD2 >= 1.2) ridgeRate = Math.max(ridgeRate, dropD2 * (invR / SQRT_2));

        // Two-sided gully trough: terrain rises on BOTH opposite sides (concave valley/chute).
        double riseX = Math.min(w, e);
        double riseZ = Math.min(n, s);
        double riseD1 = Math.min(nw, se);
        double riseD2 = Math.min(ne, sw);
        double troughRate = 0;
        if (riseX >= 1.2) troughRate = Math.max(troughRate, riseX * invR);
        if (riseZ >= 1.2) troughRate = Math.max(troughRate, riseZ * invR);
        if (riseD1 >= 1.2) troughRate = Math.max(troughRate, riseD1 * (invR / SQRT_2));
        if (riseD2 >= 1.2) troughRate = Math.max(troughRate, riseD2 * (invR / SQRT_2));

        double scalePlanConc = Math.clamp(Math.max(
            Math.max(0.0, planLap - 0.25) / 0.95,
            Math.max(Math.max(0.0, troughRate - 0.22) / 0.65, Math.max(0.0, avgNeighbor - 0.25) / 0.85)), 0.0, 1.0);
        double scaleProfConc = Math.clamp(Math.max(0.0, profLap - 0.35) / 1.15, 0.0, 1.0);
        double scalePlanConv = Math.clamp(Math.max(0.0, -planLap - 0.25) / 0.95, 0.0, 1.0);
        double scaleRidgeConv = Math.clamp(Math.max(0.0, ridgeRate - 0.22) / 0.65, 0.0, 1.0);
        double scaleLipConv = (exposedDrop >= 2 || slope >= 0.65)
            ? Math.clamp(Math.max(0.0, -profLap - 0.35) / 1.15, 0.0, 1.0) : 0.0;

        out[0] = Math.max(out[0], scalePlanConc * weight);
        out[1] = Math.max(out[1], scaleProfConc * weight);
        out[2] = Math.max(out[2], scalePlanConv * weight);
        out[3] = Math.max(out[3], scaleRidgeConv * weight);
        out[4] = Math.max(out[4], scaleLipConv * weight);
    }

    private static boolean isAquatic(Cell cell) {
        return cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()
            || cell.terrain.getCategory() == TerrainCategory.DEEP_OCEAN
            || cell.terrain.getCategory() == TerrainCategory.SHALLOW_OCEAN;
    }

    public static double terrainRoundness(double west, double east, double north, double south,
                                          double nw, double ne, double sw, double se,
                                          double extraContourCurv, double extraProfileCurv) {
        double gx = (east - west) * 0.5;
        double gz = (south - north) * 0.5;
        double slope = Math.hypot(gx, gz);
        double maxDrop = Math.max(0, -Math.min(Math.min(west, east), Math.min(north, south)));
        double sheerFactor = 1.0 / (1.0 + Math.pow(Math.max(0, maxDrop - 2.0) / 2.5, 2));
        double hxx = west + east;
        double hzz = north + south;
        double hxz = (se - sw - ne + nw) * 0.25;
        double contourCurv = 0;
        double profileCurv = 0;
        double domeCurv = Math.max(0, -(hxx + hzz)) * 0.5;
        if (slope > 0.05) {
            double ux = gx / slope;
            double uz = gz / slope;
            double tx = -uz;
            double tz = ux;
            contourCurv = Math.max(0, -(hxx * tx * tx + 2 * hxz * tx * tz + hzz * tz * tz));
            profileCurv = Math.abs(hxx * ux * ux + 2 * hxz * ux * uz + hzz * uz * uz);
        }
        contourCurv = Math.max(contourCurv, extraContourCurv);
        profileCurv = Math.max(profileCurv, extraProfileCurv);
        double curvatureSignal = Math.clamp((contourCurv * 1.4 + profileCurv * 0.7 + domeCurv * 0.9) / 1.2, 0, 1);
        return sheerFactor * (0.25 + 0.75 * curvatureSignal);
    }

    static double baseContactStrength(double horizDist, int dy, double faceHeight, double roundness) {
        if (dy < 0 || faceHeight <= 4.0 || !Double.isFinite(horizDist)) return 0;
        double heightFactor = Math.clamp((faceHeight - 4.0) / 20.0, 0.0, 1.0);
        double reach = (1.2 + 0.5 * roundness) + heightFactor * (2.3 + 3.0 * roundness);
        double dx0 = Math.max(0.0, horizDist - 1.0);
        double dy0 = Math.max(0.0, dy - 1.0);
        double dist = Math.hypot(dx0, dy0);
        if (dist >= reach) return 0;
        double peak = (0.62 + 0.38 * roundness) * (0.55 + 0.45 * Math.min(1.0, (faceHeight - 4.0) / 6.0));
        return peak * Math.clamp(1.0 - dist / reach, 0, 1);
    }

    public boolean canShadeBaseContact(double horizDist, int dy, double faceHeight, double roundness) {
        return this.shading != null && this.settings.creviceShading() > 0
            && baseContactStrength(horizDist, dy, faceHeight, roundness) > 0;
    }

    public BlockState shadeBaseContact(int x, int y, int z, BlockState current, BlockState baseRock,
                                       double horizDist, int groundY, double faceHeight, double roundness,
                                       boolean oreCompatibleOnly) {
        if (this.shading == null || this.settings.creviceShading() <= 0
            || current.is(Blocks.GRAVEL) || current.is(Blocks.PACKED_MUD)) return current;
        double baseStrength = baseContactStrength(horizDist, y - groundY, faceHeight, roundness);
        if (baseStrength <= 0) return current;
        double softContinuity = 0.92 + 0.08 * LayeredGeology.noise(this.seed + 3083, (x - 0.51 * z) / 13, y / 7.0);
        double shade = baseStrength * softContinuity;
        double threshold = 0.84 - 0.62 * this.settings.creviceShading();
        if (!ditherPasses(shade, threshold, 0.06, 0.22, voxelDither(this.seed + 5101L, x, y, z))) return current;
        Bedding bed = this.bedrock.bedding(x, y, z);
        if (bed == null || bed.sequence() == null) return current;
        BlockState shaded = this.shading.shade(baseRock, bed.sequence(),
            Math.min(1, shade) * this.settings.creviceShading(), oreCompatibleOnly,
            voxelDither(this.seed + 5209L, x, y, z));
        if (shaded == baseRock) return current;
        return current == baseRock || CreviceShading.isDarker(shaded, current) ? shaded : current;
    }

    public boolean isShadingBlock(int x, int y, int z, BlockState state, boolean oreCompatibleOnly) {
        if (this.shading == null || !this.shading.couldBeCustomShadingBlock(state, oreCompatibleOnly)) return false;
        Bedding bed = this.bedrock.bedding(x, y, z);
        return bed != null && bed.sequence() != null
            && this.shading.isCustomShadingBlock(bed.sequence(), state, oreCompatibleOnly);
    }

    private static double relativeHeight(Cell[] cells, int x, int z, int scale, double center) {
        return ChunkFilterGrid.getPaddedCell(cells, x, z).height * scale - center;
    }

    private static void addCrevice(List<Crevice> crevices, double front, double left, double right, int surfaceY) {
        // A groove has higher shoulders in the horizontal slice. Let an uneven shoulder
        // shade the edge of the groove without turning the whole side of a ridge dark.
        double lower = Math.min(left, right);
        if (front > -3 || lower < front - 1) return;
        double shoulder = Math.min(0, Math.min((left + right) * 0.5, lower + 3));
        if (shoulder - front < 2) return;
        double enclosure = Math.clamp((lower - front + 3) / 6, 0, 1);
        crevices.add(new Crevice(surfaceY + front, surfaceY + shoulder, enclosure));
    }

    private record Crevice(double floor, double shoulder, double enclosure) {
        double strength(int y) {
            return this.enclosure * Math.clamp(Math.min(y - this.floor - 1, this.shoulder - y) / 3, 0, 1);
        }
    }

    private static double noise3D(long seed, double x, double y, double z) {
        long gx = (long) Math.floor(x);
        long gy = (long) Math.floor(y);
        long gz = (long) Math.floor(z);
        double tx = x - gx;
        double ty = y - gy;
        double tz = z - gz;
        tx = tx * tx * (3.0 - 2.0 * tx);
        ty = ty * ty * (3.0 - 2.0 * ty);
        tz = tz * tz * (3.0 - 2.0 * tz);
        long xm0 = LayeredGeology.mix(gx);
        long xm1 = LayeredGeology.mix(gx + 1L);
        long ym0 = Long.rotateLeft(LayeredGeology.mix(gy), 17);
        long ym1 = Long.rotateLeft(LayeredGeology.mix(gy + 1L), 17);
        long zm0 = Long.rotateLeft(LayeredGeology.mix(gz), 37);
        long zm1 = Long.rotateLeft(LayeredGeology.mix(gz + 1L), 37);

        double c000 = cornerValue(seed ^ xm0 ^ ym0 ^ zm0);
        double c100 = cornerValue(seed ^ xm1 ^ ym0 ^ zm0);
        double c010 = cornerValue(seed ^ xm0 ^ ym1 ^ zm0);
        double c110 = cornerValue(seed ^ xm1 ^ ym1 ^ zm0);
        double c001 = cornerValue(seed ^ xm0 ^ ym0 ^ zm1);
        double c101 = cornerValue(seed ^ xm1 ^ ym0 ^ zm1);
        double c011 = cornerValue(seed ^ xm0 ^ ym1 ^ zm1);
        double c111 = cornerValue(seed ^ xm1 ^ ym1 ^ zm1);

        double x00 = c000 + (c100 - c000) * tx;
        double x10 = c010 + (c110 - c010) * tx;
        double x01 = c001 + (c101 - c001) * tx;
        double x11 = c011 + (c111 - c011) * tx;
        double y0 = x00 + (x10 - x00) * ty;
        double y1 = x01 + (x11 - x01) * ty;
        return y0 + (y1 - y0) * tz;
    }

    private static double cornerValue(long h) {
        return ((LayeredGeology.mix(h) >>> 11) * 0x1.0p-53) * 2.0 - 1.0;
    }

    /**
     * Isotropic 4x4x4 3D ordered Bayer matrix (values in (0, 1)) blended with subtle per-voxel jitter.
     * Adjacent blocks along X, Y, or Z are maximally separated in threshold so horizontal ledges
     * and vertical cliff faces dither cleanly without striping or harsh grid repetition.
     */
    static double voxelDither(long seed, int x, int y, int z) {
        int bx0 = x & 1, by0 = y & 1, bz0 = z & 1;
        int bx1 = (x >> 1) & 1, by1 = (y >> 1) & 1, bz1 = (z >> 1) & 1;
        int o0 = ((bx0 ^ by0 ^ bz0) << 2) | ((by0 ^ bz0) << 1) | bz0;
        int o1 = ((bx1 ^ by1 ^ bz1) << 2) | ((by1 ^ bz1) << 1) | bz1;
        double bayer = (o0 * 8 + o1 + 0.5) / 64.0;
        long h = LayeredGeology.mix(seed ^ LayeredGeology.mix(x)
            ^ Long.rotateLeft(LayeredGeology.mix(y), 19)
            ^ Long.rotateLeft(LayeredGeology.mix(z), 41));
        double jitter = (h >>> 11) * 0x1.0p-53;
        return 0.65 * bayer + 0.35 * jitter;
    }

    /** Smoothly feathers a signal across [threshold - featherBelow, threshold + featherAbove] using {@code dither}. */
    static boolean ditherPasses(double signal, double threshold, double featherBelow, double featherAbove, double dither) {
        double lo = threshold - featherBelow;
        if (signal <= lo) return false;
        double hi = threshold + featherAbove;
        if (signal >= hi) return true;
        double t = (signal - lo) / (hi - lo);
        double coverage = t * t * (3.0 - 2.0 * t);
        return coverage > dither;
    }

    private static double smoothstep(double edge0, double edge1, double value) {
        double t = Math.clamp((value - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    public final class Column {
        private final int x, z, surfaceY, lowestY;
        private final List<Crevice> crevices;
        private final double groundDist, faceHeight, roundness;
        private final int groundY;
        private final int waterContactY;
        private final int localBaseY;
        private final double planConcavity, profConcavity, planConvexity, ridgeConvexity, lipConvexity;
        private final double erosionWeight;
        private final float mesaWeight;

        Column(int x, int z, int surfaceY, double west, double east, double north, double south) {
            this(x, z, surfaceY, west, east, north, south, List.of(), Double.POSITIVE_INFINITY, Integer.MIN_VALUE,
                0, 0, Integer.MIN_VALUE, surfaceY + (int) Math.round(Math.min(0.0,
                    Math.min(Math.min(west, east), Math.min(north, south)))),
                0, 0, 0, 0, 0, 0, 0);
        }

        private Column(int x, int z, int surfaceY, double west, double east, double north, double south,
                       List<Crevice> crevices, double groundDist, int groundY, double faceHeight, double roundness,
                       int waterContactY, int localBaseY, double planConcavity, double profConcavity, double planConvexity,
                       double ridgeConvexity, double lipConvexity, double erosionWeight, float mesaWeight) {
            this.x = x;
            this.z = z;
            this.surfaceY = surfaceY;
            int westY = surfaceY + (int) Math.round(west);
            int eastY = surfaceY + (int) Math.round(east);
            int northY = surfaceY + (int) Math.round(north);
            int southY = surfaceY + (int) Math.round(south);
            this.lowestY = Math.min(Math.min(westY, eastY), Math.min(northY, southY));
            this.crevices = crevices;
            this.groundDist = groundDist;
            this.groundY = groundY;
            this.faceHeight = faceHeight;
            this.roundness = roundness;
            this.waterContactY = waterContactY;
            this.localBaseY = localBaseY;
            this.planConcavity = planConcavity;
            this.profConcavity = profConcavity;
            this.planConvexity = planConvexity;
            this.ridgeConvexity = ridgeConvexity;
            this.lipConvexity = lipConvexity;
            this.erosionWeight = erosionWeight;
            this.mesaWeight = mesaWeight;
        }

        public BlockState decorate(int y, BlockState rock, boolean oreCompatibleOnly) {
            if (shading == null || y > this.surfaceY || (y < this.surfaceY && y <= this.lowestY)
                || rock.is(Blocks.GRAVEL) || rock.is(Blocks.PACKED_MUD)) return rock;

            double intensity = settings.creviceShading();
            double stainIntensity = settings.mineralStains();
            if (intensity <= 0 && stainIntensity <= 0) return rock;

            BlockState result = rock;
            Bedding cachedBed = null;
            boolean bedLoaded = false;

            if (intensity > 0) {
                // Actual crevices, ground/waterline/cliff-foot AO, concave/eroded gullies, and convex rib/ridge/lip highlights.
                double creviceDark = 0;
                if (y > this.lowestY && !this.crevices.isEmpty()) {
                    double creviceStrength = 0;
                    for (Crevice crevice : this.crevices) {
                        creviceStrength = Math.max(creviceStrength, crevice.strength(y));
                    }
                    if (creviceStrength > 0) {
                        double continuity = 0.76 + 0.38 * LayeredGeology.noise(seed + 3019, (this.x + 0.63 * this.z) / 11, y / 8.0);
                        creviceDark = Math.min(1.0, creviceStrength * continuity);
                    }
                }

                double baseAO = 0;
                if (Double.isFinite(this.groundDist)) {
                    double baseStrength = baseContactStrength(this.groundDist, y - this.groundY, this.faceHeight, this.roundness);
                    if (baseStrength > 0) {
                        double softContinuity = 0.92 + 0.08 * LayeredGeology.noise(seed + 3083, (this.x - 0.51 * this.z) / 13, y / 7.0);
                        baseAO = Math.min(1.0, baseStrength * softContinuity);
                    }
                }
                int exposedDrop = this.surfaceY - this.lowestY;
                if (exposedDrop >= 5 && y > this.lowestY && y <= this.lowestY + 3) {
                    double dyFoot = y - this.lowestY;
                    double footHeight = Math.clamp((exposedDrop - 4.0) / 8.0, 0.0, 1.0);
                    double footFalloff = Math.clamp(1.0 - (dyFoot - 1.0) / 2.5, 0.0, 1.0);
                    double softContinuity = 0.92 + 0.08 * LayeredGeology.noise(seed + 3083, (this.x - 0.51 * this.z) / 13, y / 7.0);
                    baseAO = Math.max(baseAO, 0.58 * footHeight * footFalloff * softContinuity);
                }

                double waterAO = 0;
                if (this.waterContactY > Integer.MIN_VALUE) {
                    int dyWater = y - this.waterContactY;
                    if (dyWater >= -1 && dyWater < 6) {
                        double damp = Math.clamp(1.0 - (dyWater + 0.5) / 6.0, 0.0, 1.0);
                        double waterNoise = 0.85 + 0.15 * LayeredGeology.noise(seed + 4447L, this.x / 7.0, this.z / 7.0);
                        waterAO = 0.82 * damp * damp * waterNoise;
                    }
                }

                double concaveDark = Math.max(this.planConcavity * 0.78, this.erosionWeight * 0.52);
                if (this.profConcavity > 0 && y <= this.lowestY + 3) {
                    double toeFalloff = Math.clamp(1.0 - (y - this.lowestY) / 4.0, 0.0, 1.0);
                    concaveDark = Math.max(concaveDark, this.profConcavity * 0.45 * toeFalloff);
                }

                double ridgeBright = this.ridgeConvexity * 0.92;
                double ribBright = this.planConvexity * 0.86;
                double lipBright = 0;
                if (this.lipConvexity > 0 && this.surfaceY - y < 3) {
                    double lipFalloff = Math.clamp(1.0 - (this.surfaceY - y) / 3.0, 0.0, 1.0);
                    lipBright = this.lipConvexity * 0.72 * lipFalloff;
                }

                double hardAO = Math.max(creviceDark, Math.max(baseAO, waterAO));
                double dark = Math.max(hardAO, concaveDark);
                double bright = Math.max(ridgeBright, Math.max(ribBright, lipBright));
                if (dark > 0 || bright > 0) {
                    double brush = hardAO > 0.25 ? 0.0
                        : 0.14 * noise3D(seed + 4337L, this.x / 3.2, y / 3.2, this.z / 3.2);
                    double ditherEdge = voxelDither(seed + 5101L, this.x, y, this.z);
                    double ditherStop = voxelDither(seed + 5209L, this.x, y, this.z);

                    double darkThreshold = 0.84 - 0.62 * intensity;
                    double brightThreshold = 0.80 - 0.54 * intensity;
                    double darkSignal = hardAO > 0.25 ? hardAO
                        : (dark > 0.05 ? Math.max(0.0, dark - 0.55 * bright + brush) : 0.0);
                    double brightSignal = hardAO > 0.25 ? 0.0
                        : (bright > 0.05 ? Math.max(0.0, bright - 0.70 * dark + brush) : 0.0);

                    double darkOut = ditherPasses(darkSignal, darkThreshold, 0.08, 0.24, ditherEdge)
                        ? Math.min(1.0, darkSignal) * intensity : 0.0;
                    double brightOut = hardAO <= 0.25 && ditherPasses(brightSignal, brightThreshold, 0.10, 0.28, ditherEdge)
                        ? Math.clamp((brightSignal - (brightThreshold - 0.10)) / Math.max(0.01, 1.0 - (brightThreshold - 0.10)), 0.08, 1.0) * intensity
                        : 0.0;

                    if (darkOut > 0 && darkOut >= brightOut) {
                        cachedBed = bedrock.bedding(this.x, y, this.z, this.mesaWeight);
                        bedLoaded = true;
                        if (cachedBed != null && cachedBed.sequence() != null) {
                            result = shading.shade(rock, cachedBed.sequence(), darkOut, oreCompatibleOnly, ditherStop);
                        }
                    } else if (brightOut > 0) {
                        cachedBed = bedrock.bedding(this.x, y, this.z, this.mesaWeight);
                        bedLoaded = true;
                        if (cachedBed != null && cachedBed.sequence() != null) {
                            result = shading.brighten(rock, cachedBed.sequence(), brightOut, oreCompatibleOnly, ditherStop);
                        }
                    }
                }
            }

            if (stainIntensity > 0) {
                result = this.applyMineralStain(y, result, stainIntensity, oreCompatibleOnly, cachedBed, bedLoaded);
            }
            return result;
        }

        private BlockState applyMineralStain(int y, BlockState rock, double stainIntensity, boolean oreCompatibleOnly,
                                             @Nullable Bedding cachedBed, boolean bedLoaded) {
            double heightAboveBase = y - this.localBaseY;
            double depthBelowLip = this.surfaceY - y;
            int localRelief = this.surfaceY - this.localBaseY;
            int exposedDrop = this.surfaceY - this.lowestY;

            // 1. Lower-flank mineral bloom: strong near the base of a rock mass, fading up through height 20.
            double flankMask = 0.0;
            if (localRelief >= 4 && heightAboveBase >= 0.0 && heightAboveBase < 20.0) {
                double flankGeo = smoothstep(20.0, 2.0, heightAboveBase);
                double nBroad = 0.5 + 0.5 * noise3D(seed + 6101L, this.x / 18.0, y / 14.0, this.z / 18.0);
                double nDetail = 0.5 + 0.5 * noise3D(seed + 6133L, this.x / 6.5, y / 6.5, this.z / 6.5);
                double patch = smoothstep(0.32, 0.78, 0.72 * nBroad + 0.28 * nDetail);
                flankMask = flankGeo * patch * stainIntensity;
            }

            // 2. Crest / crown highlight wash: hugs convex ridges, peaks, and sunny upper shoulders.
            double crownMask = 0.0;
            double convexity = Math.max(this.ridgeConvexity, Math.max(this.planConvexity * 0.85, this.lipConvexity * 0.75));
            if (convexity > 0.05 && heightAboveBase > 6.0) {
                double crownGeo = convexity * smoothstep(6.0, 22.0, heightAboveBase);
                double nCrown = 0.5 + 0.5 * noise3D(seed + 6203L, this.x / 15.0, y / 13.0, this.z / 15.0);
                double patch = smoothstep(0.28, 0.74, nCrown);
                crownMask = crownGeo * patch * stainIntensity;
            }

            // 3. Ledge rust / moss bleed: vertically stretched stains dripping down from cliff lips and ledges.
            double ledgeMask = 0.0;
            if (exposedDrop >= 3 && depthBelowLip >= 0.0 && depthBelowLip < 6.0) {
                double ledgeGeo = smoothstep(6.0, 0.0, depthBelowLip);
                double nDrip = 0.5 + 0.5 * noise3D(seed + 6311L, this.x / 5.5, y / 12.0, this.z / 5.5);
                double patch = smoothstep(0.38, 0.80, nDrip);
                ledgeMask = ledgeGeo * patch * stainIntensity;
            }

            CreviceShading.StainKind kind = null;
            double mask = 0.0;
            if (flankMask > mask) {
                mask = flankMask;
                kind = CreviceShading.StainKind.LOWER_FLANK;
            }
            if (crownMask > mask) {
                mask = crownMask;
                kind = CreviceShading.StainKind.CROWN;
            }
            if (ledgeMask > mask) {
                mask = ledgeMask;
                double styleNoise = LayeredGeology.noise(seed + 6353L, this.x / 32.0, this.z / 32.0);
                kind = styleNoise < 0.0 ? CreviceShading.StainKind.LEDGE_MOSS : CreviceShading.StainKind.LEDGE_RUST;
            }
            if (kind == null || mask <= 0.02) return rock;

            Bedding bed = bedLoaded ? cachedBed : bedrock.bedding(this.x, y, this.z, this.mesaWeight);
            if (bed == null || bed.sequence() == null) return rock;
            double ditherEdge = voxelDither(seed + 6421L, this.x, y, this.z);
            double ditherStop = voxelDither(seed + 6481L, this.x, y, this.z);
            return shading.stain(rock, bed.sequence(), kind, mask, oreCompatibleOnly, ditherEdge, ditherStop);
        }
    }
}

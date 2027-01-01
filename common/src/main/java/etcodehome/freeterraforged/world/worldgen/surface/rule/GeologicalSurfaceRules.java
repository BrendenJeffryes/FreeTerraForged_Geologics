package etcodehome.freeterraforged.world.worldgen.surface.rule;

import etcodehome.freeterraforged.data.worldgen.preset.settings.MiscellaneousSettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.IPalettedContainerBulk;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.geology.ColumnSpans;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import etcodehome.freeterraforged.world.worldgen.geology.RockSample;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.surface.FastSurfaceBlockColumn;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;

/** Replace a generic stone decision without erasing biome soil, snow, or bedrock. */
public final class GeologicalSurfaceRules {
    private static final java.util.function.Predicate<BlockState> BADLANDS_BAND_PREDICATE =
        GeologicalSurfaceRules::isBadlandsBand;

    private GeologicalSurfaceRules() {}

    public static SurfaceRules.SurfaceRule compose(SurfaceRules.SurfaceRule biome, SurfaceRules.SurfaceRule geology) {
        return compose(biome, geology, true);
    }

    public static SurfaceRules.SurfaceRule compose(SurfaceRules.SurfaceRule biome, SurfaceRules.SurfaceRule geology,
                                                   boolean oreCompatibleOnly) {
        return (x, y, z) -> {
            BlockState surface = biome.tryApply(x, y, z);
            if (surface != null && !surface.is(Blocks.STONE)
                && (oreCompatibleOnly || (!surface.is(Blocks.DEEPSLATE) && !isBadlandsBand(surface)))) {
                return surface;
            }
            BlockState rock = geology.tryApply(x, y, z);
            return rock == null ? surface : rock;
        };
    }

    public static SurfaceRules.SurfaceRule geology(SurfaceRules.Context context, GeneratorContext generator) {
        var settings = generator.preset.miscellaneous();
        boolean oreCompatibleOnly = settings.oreCompatibleStoneOnly;
        if (context.chunk == null) {
            return (x, y, z) -> materialFor(generator.surfaceGeology.sample(x, y, z), oreCompatibleOnly);
        }
        BlockPos.MutableBlockPos support = new BlockPos.MutableBlockPos();
        var chunkPos = context.chunk.getPos();
        Cell[] chunkCells = context.chunk instanceof IChunkCellsHolder holder
            ? holder.freeterraforged$getOrCreateChunkCells(generator) : null;
        BadlandsBlend badlandsBlend = context.biomeGetter == null
            ? BadlandsBlend.NONE
            : BadlandsBlend.create(context.chunk, context.biomeGetter, context.system, generator,
                chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(), support);
        // Rules are context-local; reuse the terrain cell and surface biome for vertical queries.
        return new GeologyColumnRule(context, generator, chunkCells, badlandsBlend, support, oreCompatibleOnly);
    }

    /**
     * Applies structured decorative geology, regional palettes, outcrop AO/highlights, and mineral
     * stains directly to a chunk right after {@link SurfaceSystem#buildSurface} completes.
     *
     * <p>Running structured geology as a dedicated chunk post-pass keeps the {@link SurfaceRules}
     * tree strictly limited to vanilla/modded biome surface rules so GPU surface accelerators
     * (such as Worldgen Accelerator) can compile and run the base surface pass on the GPU with
     * bit-identical CPU verification.
     */
    public static void applyChunkGeology(
            ChunkAccess chunk,
            @Nullable BiomeManager biomeManager,
            GeneratorContext generator,
            @Nullable SurfaceSystem surfaceSystem
    ) {
        applyChunkGeology(chunk, biomeManager == null ? null : biomeManager::getBiome, generator, surfaceSystem);
    }

    public static void applyChunkGeology(
            ChunkAccess chunk,
            @Nullable Function<BlockPos, Holder<Biome>> biomeGetter,
            GeneratorContext generator,
            @Nullable SurfaceSystem surfaceSystem
    ) {
        if (chunk == null || generator == null) {
            return;
        }
        var settings = generator.preset.miscellaneous();
        if (!settings.strataDecorator || !settings.structuredStrata) {
            return;
        }
        boolean oreCompatibleOnly = settings.oreCompatibleStoneOnly;
        var chunkPos = chunk.getPos();
        int minBlockX = chunkPos.getMinBlockX();
        int minBlockZ = chunkPos.getMinBlockZ();
        int minBuildHeight = chunk.getMinBuildHeight();
        int maxBuildHeight = chunk.getMaxBuildHeight();
        int minSection = chunk.getMinSection();
        LevelChunkSection[] sections = chunk.getSections();
        int sectionCount = sections.length;
        int terrainScale = generator.levels.terrainScaleFactor;
        BlockState stoneState = Blocks.STONE.defaultBlockState();
        BlockState deepslateState = Blocks.DEEPSLATE.defaultBlockState();

        Cell[] chunkCells = chunk instanceof IChunkCellsHolder holder
            ? holder.freeterraforged$getOrCreateChunkCells(generator) : null;
        boolean hasOutcrop = generator.outcropDecoration != null
            && chunkCells != null
            && chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BadlandsBlend badlandsBlend = biomeGetter == null
            ? BadlandsBlend.NONE
            : BadlandsBlend.create(chunk, biomeGetter, surfaceSystem, generator, minBlockX, minBlockZ, pos);

        boolean allPlainOpaque = areAllGeologyMaterialsPlainOpaque(settings.geology.regionalPalettes());
        boolean canBypassProto = !(chunk instanceof ProtoChunk proto)
            || proto.getPersistedStatus().isBefore(ChunkStatus.INITIALIZE_LIGHT);
        boolean fastPlainOpaque = allPlainOpaque && canBypassProto;

        Object[][] secPalOwners = null;
        BlockState[][] secPalKeys = null;
        int[][] secPalIds = null;
        long[][] secPalMasks = null;

        Cell fallbackCell = new Cell();
        ColumnSpans colSpans = new ColumnSpans();
        ColumnSpans scratchSpans = null;
        int bottomY = oreCompatibleOnly ? Math.max(minBuildHeight, 0) : minBuildHeight;

        for (int lz = 0; lz < 16; lz++) {
            int wz = minBlockZ + lz;
            for (int lx = 0; lx < 16; lx++) {
                int wx = minBlockX + lx;
                int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
                int topY = Math.min(maxBuildHeight - 1, surfaceY + 1);
                if (topY < bottomY) {
                    continue;
                }
                Cell cell;
                if (chunkCells != null) {
                    cell = chunkCells[(lz << 4) | lx];
                } else {
                    generator.lookup.applyCell(fallbackCell.reset(), wx, wz, true, false);
                    cell = fallbackCell;
                }
                float mesaWeight = badlandsBlend.weight(wx, wz);
                boolean replaceBadlands = !oreCompatibleOnly && mesaWeight > 0.0F;

                colSpans.reset();
                generator.surfaceGeology.fillColumnSpan(
                    wx, wz, topY, bottomY, cell, terrainScale, mesaWeight,
                    oreCompatibleOnly, null, colSpans
                );
                if (colSpans.count() == 0) {
                    continue;
                }

                ColumnSpans activeSpans = colSpans;
                boolean checkGravel = activeSpans.anyGravel();
                int exposedTop = Integer.MIN_VALUE;
                int exposedBottom = Integer.MAX_VALUE;
                boolean checkOutcrop = false;
                if (hasOutcrop) {
                    int outcropLowestY = OutcropDecoration.quickLowestY(lx, lz, surfaceY, chunkCells, terrainScale);
                    exposedTop = Math.min(topY, surfaceY);
                    exposedBottom = Math.max(bottomY, Math.min(surfaceY, outcropLowestY + 1));
                    checkOutcrop = exposedTop >= exposedBottom;
                }
                if (checkGravel || checkOutcrop) {
                    if (scratchSpans == null) {
                        scratchSpans = new ColumnSpans();
                    }
                    activeSpans = materializeAdjustedSpans(
                        chunk, generator, chunkCells, terrainScale, mesaWeight, oreCompatibleOnly,
                        wx, wz, surfaceY, topY, bottomY, checkGravel, checkOutcrop, exposedTop, exposedBottom,
                        colSpans, scratchSpans, pos
                    );
                }

                int spanCount = activeSpans.count();
                if (spanCount == 0) {
                    continue;
                }
                int[] spanTopY = activeSpans.topYs();
                int[] spanBottomY = activeSpans.bottomYs();
                BlockState[] spanStates = activeSpans.states();
                int spanIdx = activeSpans.firstIndexAtOrBelow(topY);
                if (spanIdx >= spanCount) {
                    continue;
                }

                int y = topY;
                while (y >= bottomY && spanIdx < spanCount) {
                    int secIdx = (y >> 4) - minSection;
                    if (secIdx < 0 || secIdx >= sectionCount) {
                        break;
                    }
                    LevelChunkSection section = sections[secIdx];
                    int secBaseY = (secIdx + minSection) << 4;
                    int secBottom = Math.max(bottomY, secBaseY);
                    while (spanIdx < spanCount && spanBottomY[spanIdx] > y) {
                        spanIdx++;
                    }
                    if (spanIdx >= spanCount) {
                        break;
                    }
                    if (!section.hasOnlyAir()) {
                        PalettedContainer<BlockState> container = section.getStates();
                        if (fastPlainOpaque && container instanceof IPalettedContainerBulk bulk) {
                            if (secPalOwners == null) {
                                secPalOwners = new Object[sectionCount][];
                                secPalKeys = new BlockState[sectionCount][];
                                secPalIds = new int[sectionCount][];
                                secPalMasks = new long[sectionCount][];
                            }
                            if (secPalOwners[secIdx] == null) {
                                secPalOwners[secIdx] = new Object[1];
                                secPalKeys[secIdx] = new BlockState[16];
                                secPalIds[secIdx] = new int[18];
                                secPalMasks[secIdx] = new long[2];
                            }
                            spanIdx = bulk.freeterraforged$replaceColumnSpansMulti(
                                lx, lz, y, secBottom, secBaseY,
                                stoneState, deepslateState, 8, oreCompatibleOnly, replaceBadlands,
                                BADLANDS_BAND_PREDICATE,
                                spanTopY, spanBottomY, spanStates, spanCount, spanIdx,
                                secPalOwners[secIdx], secPalKeys[secIdx], secPalIds[secIdx], secPalMasks[secIdx]
                            );
                        } else {
                            while (spanIdx < spanCount) {
                                int sTop = spanTopY[spanIdx];
                                if (sTop < secBottom) {
                                    break;
                                }
                                int sBot = spanBottomY[spanIdx];
                                BlockState repl = spanStates[spanIdx];
                                if (repl != null) {
                                    int yyTop = Math.min(sTop, y);
                                    int yyBot = Math.max(sBot, secBottom);
                                    boolean directWrite = canBypassProto
                                        && (allPlainOpaque || FastSurfaceBlockColumn.isPlainOpaqueRock(repl));
                                    for (int yy = yyTop; yy >= yyBot; yy--) {
                                        int ly = yy & 15;
                                        BlockState current = container.get(lx, ly, lz);
                                        if (current != repl
                                                && isReplaceableRock(current, yy, stoneState, deepslateState, oreCompatibleOnly, replaceBadlands)) {
                                            if (directWrite) {
                                                container.getAndSetUnchecked(lx, ly, lz, repl);
                                            } else {
                                                chunk.setBlockState(pos.set(wx, yy, wz), repl, false);
                                            }
                                        }
                                    }
                                }
                                if (sBot < secBottom) {
                                    break;
                                }
                                spanIdx++;
                            }
                        }
                    }
                    y = secBottom - 1;
                }
            }
        }
    }

    private static boolean isReplaceableRock(
            BlockState state,
            int y,
            BlockState stoneState,
            BlockState deepslateState,
            boolean oreCompatibleOnly,
            boolean replaceBadlands
    ) {
        if (state == stoneState) {
            return true;
        }
        if (oreCompatibleOnly) {
            return false;
        }
        // Vanilla SurfaceRuleData only places deepslate via verticalGradient(0..8); capping at
        // y <= 8 preserves surface volcanic caldera deepslate placed above ground.
        if (y <= 8 && state == deepslateState) {
            return true;
        }
        return replaceBadlands && isBadlandsBand(state);
    }

    private static ColumnSpans materializeAdjustedSpans(
            ChunkAccess chunk,
            GeneratorContext generator,
            @Nullable Cell[] chunkCells,
            int terrainScale,
            float mesaWeight,
            boolean oreCompatibleOnly,
            int wx,
            int wz,
            int surfaceY,
            int topY,
            int bottomY,
            boolean checkGravel,
            boolean checkOutcrop,
            int exposedTop,
            int exposedBottom,
            ColumnSpans src,
            ColumnSpans dst,
            BlockPos.MutableBlockPos pos
    ) {
        dst.reset();
        int[] sTops = src.topYs();
        int[] sBots = src.bottomYs();
        BlockState[] sStates = src.states();
        int n = src.count();
        boolean outcropInitialized = false;
        OutcropDecoration.Column colOutcrop = null;
        for (int i = src.firstIndexAtOrBelow(topY); i < n; i++) {
            int spanTop = Math.min(sTops[i], topY);
            if (spanTop < bottomY) {
                break;
            }
            int spanBot = Math.max(sBots[i], bottomY);
            BlockState state = sStates[i];
            if (state == null) {
                dst.add(spanTop, spanBot, null);
                continue;
            }
            if (checkGravel && state.is(Blocks.GRAVEL)) {
                for (int y = spanTop; y >= spanBot; y--) {
                    dst.add(y, y, supportedGravel(chunk, pos.set(wx, y - 1, wz)));
                }
                continue;
            }
            if (checkOutcrop && !state.is(Blocks.PACKED_MUD) && spanTop >= exposedBottom && spanBot <= exposedTop) {
                int hi = Math.min(spanTop, exposedTop);
                int lo = Math.max(spanBot, exposedBottom);
                if (spanTop > hi) {
                    dst.add(spanTop, hi + 1, state);
                }
                if (!outcropInitialized) {
                    outcropInitialized = true;
                    colOutcrop = generator.outcropDecoration.column(
                        wx, wz, surfaceY, chunkCells, terrainScale, mesaWeight
                    );
                }
                if (colOutcrop == null) {
                    dst.add(hi, lo, state);
                } else {
                    for (int y = hi; y >= lo; y--) {
                        dst.add(y, y, colOutcrop.decorate(y, state, oreCompatibleOnly));
                    }
                }
                if (lo > spanBot) {
                    dst.add(lo - 1, spanBot, state);
                }
                continue;
            }
            dst.add(spanTop, spanBot, state);
        }
        return dst;
    }

    private static final class GeologyColumnRule implements SurfaceRules.SurfaceRule, StrataRule.SpanApplier {
        private final SurfaceRules.Context context;
        private final GeneratorContext generator;
        private final @Nullable Cell[] chunkCells;
        private final BadlandsBlend badlandsBlend;
        private final BlockPos.MutableBlockPos support;
        private final boolean oreCompatibleOnly;
        private final int chunkX;
        private final int chunkZ;
        private final int minBuildHeight;
        private final int terrainScale;
        private final boolean hasOutcrop;
        private final boolean allPlainOpaque;
        private final Cell fallback = new Cell();
        private final ColumnSpans colSpans = new ColumnSpans();
        private @Nullable ColumnSpans scratchSpans;
        private Cell column;
        private int lastX;
        private int lastZ;
        private boolean lastLocal;
        private int surfaceY;
        private int outcropLowestY;
        private float mesaWeight;
        private boolean outcropInitialized;
        private @Nullable OutcropDecoration.Column outcrop;
        private boolean colSpansValid;
        private int colSpansMinY;
        private int colSpansMaxY;

        private GeologyColumnRule(
                SurfaceRules.Context context,
                GeneratorContext generator,
                @Nullable Cell[] chunkCells,
                BadlandsBlend badlandsBlend,
                BlockPos.MutableBlockPos support,
                boolean oreCompatibleOnly
        ) {
            this.context = context;
            this.generator = generator;
            this.chunkCells = chunkCells;
            this.badlandsBlend = badlandsBlend;
            this.support = support;
            this.oreCompatibleOnly = oreCompatibleOnly;
            var chunkPos = context.chunk.getPos();
            this.chunkX = chunkPos.x;
            this.chunkZ = chunkPos.z;
            this.minBuildHeight = context.chunk.getMinBuildHeight();
            this.terrainScale = generator.levels.terrainScaleFactor;
            this.hasOutcrop = generator.outcropDecoration != null
                && chunkCells != null
                && chunkCells.length >= ChunkFilterGrid.HOLDER_ARRAY_LENGTH;
            this.allPlainOpaque = areAllGeologyMaterialsPlainOpaque(generator.preset.miscellaneous().geology.regionalPalettes());
        }

        private void ensureColumn(int x, int z) {
            if (this.column != null && this.lastX == x && this.lastZ == z) {
                return;
            }
            boolean local = (x >> 4) == this.chunkX && (z >> 4) == this.chunkZ;
            this.lastLocal = local;
            if (this.chunkCells != null && local) {
                this.column = this.chunkCells[((z & 15) << 4) | (x & 15)];
            } else {
                this.generator.lookup.applyCell(this.fallback.reset(), x, z, true, false);
                this.column = this.fallback;
            }
            this.surfaceY = local
                ? this.context.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15)
                : this.generator.levels.scale(this.column.height);
            this.mesaWeight = local
                ? this.badlandsBlend.weight(x, z)
                : (this.context.biomeGetter != null
                    && isBadlands(this.context.biomeGetter.apply(this.support.set(x, this.surfaceY, z))) ? 1.0F : 0.0F);
            this.outcropInitialized = false;
            this.outcrop = null;
            this.colSpansValid = false;
            this.outcropLowestY = local && this.hasOutcrop
                ? OutcropDecoration.quickLowestY(x & 15, z & 15, this.surfaceY, this.chunkCells, this.terrainScale)
                : Integer.MAX_VALUE;
            this.lastX = x;
            this.lastZ = z;
        }

        /**
         * Pre-populates {@link #colSpans} once per column using the zero-allocation band sweep
         * from {@code topY} down to {@code minY}. Both {@link #tryApply} (non-fast-path surface/cave
         * blocks) and {@link #applySpan} (underground fast-path spans) share this single pass.
         */
        private void ensureColumnSpans(int x, int z, int topY, int minY) {
            if (this.colSpansValid && topY <= this.colSpansMaxY && minY >= this.colSpansMinY) {
                return;
            }
            int fillMinY = Math.max(this.minBuildHeight, minY);
            int fillMaxY = Math.max(topY, this.surfaceY);
            this.colSpans.reset();
            this.generator.surfaceGeology.fillColumnSpan(
                x, z, fillMaxY, fillMinY, this.column, this.terrainScale, this.mesaWeight,
                this.oreCompatibleOnly, null, this.colSpans
            );
            this.colSpansMinY = fillMinY;
            this.colSpansMaxY = fillMaxY;
            this.colSpansValid = true;
        }

        private @Nullable OutcropDecoration.Column outcropForY(int x, int y, int z) {
            if (!this.lastLocal || !this.hasOutcrop) {
                return null;
            }
            if (y > this.surfaceY || (y < this.surfaceY && y <= this.outcropLowestY)) {
                return null;
            }
            if (!this.outcropInitialized) {
                this.outcropInitialized = true;
                this.outcrop = this.generator.outcropDecoration.column(
                    x, z, this.surfaceY, this.chunkCells, this.terrainScale, this.mesaWeight
                );
            }
            return this.outcrop;
        }

        @Override
        public BlockState tryApply(int x, int y, int z) {
            this.ensureColumn(x, z);
            BlockState material;
            if (this.lastLocal && y >= this.minBuildHeight) {
                this.ensureColumnSpans(x, z, y, this.oreCompatibleOnly ? Math.min(y, 1) : this.minBuildHeight);
                material = this.colSpans.get(y);
            } else {
                material = materialFor(this.generator.surfaceGeology.sample(x, y, z, this.column,
                    this.terrainScale, this.mesaWeight), this.oreCompatibleOnly);
            }
            if (material == null) {
                return null;
            }
            if (material.is(Blocks.GRAVEL)) {
                return supportedGravel(this.context.chunk, this.support.set(x, y - 1, z));
            }
            OutcropDecoration.Column colOutcrop = this.outcropForY(x, y, z);
            return colOutcrop == null ? material : colOutcrop.decorate(y, material, this.oreCompatibleOnly);
        }

        @Override
        public void applySpan(
                int x,
                int z,
                int topY,
                int bottomY,
                @Nullable BlockState fallbackState,
                int localX,
                int localZ,
                FastSurfaceBlockColumn blockColumn
        ) {
            if (topY < bottomY) {
                return;
            }
            this.ensureColumn(x, z);
            this.ensureColumnSpans(x, z, topY, bottomY);
            ColumnSpans activeSpans = this.colSpans;
            boolean checkGravel = activeSpans.anyGravel();
            int exposedTop = Integer.MIN_VALUE;
            int exposedBottom = Integer.MAX_VALUE;
            boolean checkOutcrop = false;
            if (this.lastLocal && this.hasOutcrop) {
                exposedTop = Math.min(topY, this.surfaceY);
                exposedBottom = Math.max(bottomY, Math.min(this.surfaceY, this.outcropLowestY + 1));
                checkOutcrop = exposedTop >= exposedBottom;
            }
            if (checkGravel || checkOutcrop) {
                activeSpans = this.materializeAdjustedSpans(
                    x, z, topY, bottomY, checkGravel, checkOutcrop, exposedTop, exposedBottom
                );
            }
            boolean plainOpaque = this.allPlainOpaque
                && (fallbackState == null || FastSurfaceBlockColumn.isPlainOpaqueRock(fallbackState));
            blockColumn.fillDefaultBlockSpans(localX, localZ, topY, bottomY, fallbackState, activeSpans, plainOpaque);
        }

        private ColumnSpans materializeAdjustedSpans(
                int x,
                int z,
                int topY,
                int bottomY,
                boolean checkGravel,
                boolean checkOutcrop,
                int exposedTop,
                int exposedBottom
        ) {
            ColumnSpans dst = this.scratchSpans;
            if (dst == null) {
                dst = this.scratchSpans = new ColumnSpans();
            }
            dst.reset();
            ColumnSpans src = this.colSpans;
            int[] sTops = src.topYs();
            int[] sBots = src.bottomYs();
            BlockState[] sStates = src.states();
            int n = src.count();
            for (int i = src.firstIndexAtOrBelow(topY); i < n; i++) {
                int spanTop = Math.min(sTops[i], topY);
                if (spanTop < bottomY) {
                    break;
                }
                int spanBot = Math.max(sBots[i], bottomY);
                BlockState state = sStates[i];
                if (state == null) {
                    dst.add(spanTop, spanBot, null);
                    continue;
                }
                if (checkGravel && state.is(Blocks.GRAVEL)) {
                    for (int y = spanTop; y >= spanBot; y--) {
                        dst.add(y, y, supportedGravel(this.context.chunk, this.support.set(x, y - 1, z)));
                    }
                    continue;
                }
                if (checkOutcrop && !state.is(Blocks.PACKED_MUD) && spanTop >= exposedBottom && spanBot <= exposedTop) {
                    int hi = Math.min(spanTop, exposedTop);
                    int lo = Math.max(spanBot, exposedBottom);
                    if (spanTop > hi) {
                        dst.add(spanTop, hi + 1, state);
                    }
                    for (int y = hi; y >= lo; y--) {
                        OutcropDecoration.Column colOutcrop = this.outcropForY(x, y, z);
                        dst.add(y, y, colOutcrop == null ? state : colOutcrop.decorate(y, state, this.oreCompatibleOnly));
                    }
                    if (lo > spanBot) {
                        dst.add(lo - 1, spanBot, state);
                    }
                    continue;
                }
                dst.add(spanTop, spanBot, state);
            }
            return dst;
        }
    }

    private static final class BadlandsBlend {
        private static final BadlandsBlend NONE = new BadlandsBlend(0, 0, 0, 0, null);
        private static final BadlandsBlend FULL = new BadlandsBlend(1, 0, 0, 0, null);
        private static final ThreadLocal<PointCache> POINT_CACHE = ThreadLocal.withInitial(PointCache::new);
        private final float constant;
        private final int originX, originZ, step;
        private final float @Nullable [] corners;

        private static final class PointCache {
            private static final int SIZE = 256;
            private static final int MASK = SIZE - 1;
            SurfaceSystem owner;
            final int[] xs = new int[SIZE];
            final int[] ys = new int[SIZE];
            final int[] zs = new int[SIZE];
            final boolean[] valid = new boolean[SIZE];
            final boolean[] badlands = new boolean[SIZE];

            boolean sample(Function<BlockPos, Holder<Biome>> biomeGetter, @Nullable SurfaceSystem system,
                           BlockPos.MutableBlockPos pos, int wx, int wy, int wz) {
                if (system == null) {
                    return isBadlands(biomeGetter.apply(pos.set(wx, wy, wz)));
                }
                if (this.owner != system) {
                    this.owner = system;
                    java.util.Arrays.fill(this.valid, false);
                }
                int slot = (((wz >> 4) & 15) << 4) | ((wx >> 4) & 15);
                if (this.valid[slot] && this.xs[slot] == wx && this.zs[slot] == wz && this.ys[slot] == wy) {
                    return this.badlands[slot];
                }
                boolean bad = isBadlands(biomeGetter.apply(pos.set(wx, wy, wz)));
                this.xs[slot] = wx;
                this.ys[slot] = wy;
                this.zs[slot] = wz;
                this.badlands[slot] = bad;
                this.valid[slot] = true;
                return bad;
            }
        }

        private BadlandsBlend(float constant, int originX, int originZ, int step, float @Nullable [] corners) {
            this.constant = constant;
            this.originX = originX;
            this.originZ = originZ;
            this.step = step;
            this.corners = corners;
        }

        private static BadlandsBlend create(ChunkAccess chunk, Function<BlockPos, Holder<Biome>> biomeGetter,
                                            @Nullable SurfaceSystem surfaceSystem, GeneratorContext generator,
                                            int minX, int minZ, BlockPos.MutableBlockPos pos) {
            int maxSurfaceY = generator.levels.waterLevel + 32;
            for (int lz = 0; lz < 16; lz += 4) {
                for (int lx = 0; lx < 16; lx += 4) {
                    maxSurfaceY = Math.max(maxSurfaceY, chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz));
                }
            }
            // Quantize Y upward to 64-block bands so adjacent chunks hit PointCache while staying above caves.
            int sampleY = (maxSurfaceY + 63) & ~63;
            // 5x5 coarse biome grid (step 16) centered on the chunk -> 3x3 smoothed interpolation grid spanning [-8, +24].
            final int step = 16;
            final int gridOriginX = minX - 24;
            final int gridOriginZ = minZ - 24;
            PointCache pointCache = POINT_CACHE.get();
            boolean[] grid = new boolean[25];
            int count = 0;
            for (int iz = 0; iz < 5; iz++) {
                int wz = gridOriginZ + iz * step;
                for (int ix = 0; ix < 5; ix++) {
                    int wx = gridOriginX + ix * step;
                    boolean bad = pointCache.sample(biomeGetter, surfaceSystem, pos, wx, sampleY, wz);
                    grid[iz * 5 + ix] = bad;
                    if (bad) count++;
                }
            }
            if (count == 0) return NONE;
            if (count == 25) return FULL;
            float[] corners = new float[9];
            for (int cz = 0; cz < 3; cz++) {
                for (int cx = 0; cx < 3; cx++) {
                    int sum = 0;
                    for (int dz = 0; dz < 3; dz++) {
                        for (int dx = 0; dx < 3; dx++) {
                            if (grid[(cz + dz) * 5 + (cx + dx)]) sum++;
                        }
                    }
                    corners[cz * 3 + cx] = sum / 9.0F;
                }
            }
            return new BadlandsBlend(-1, minX - 8, minZ - 8, step, corners);
        }

        private float weight(int x, int z) {
            if (this.corners == null) return this.constant;
            float fx = Math.clamp((x - this.originX) / (float) this.step, 0.0F, 2.0F);
            float fz = Math.clamp((z - this.originZ) / (float) this.step, 0.0F, 2.0F);
            int ix = Math.min(1, (int) fx);
            int iz = Math.min(1, (int) fz);
            float tx = fx - ix;
            float tz = fz - iz;
            float a = this.corners[iz * 3 + ix] * (1 - tx) + this.corners[iz * 3 + ix + 1] * tx;
            float b = this.corners[(iz + 1) * 3 + ix] * (1 - tx) + this.corners[(iz + 1) * 3 + ix + 1] * tx;
            float v = Math.clamp(a * (1 - tz) + b * tz, 0.0F, 1.0F);
            return v * v * (3.0F - 2.0F * v);
        }
    }

    public static BlockState supportedGravel(ChunkAccess chunk, BlockPos beneath) {
        return beneath.getY() >= chunk.getMinBuildHeight()
            && chunk.getBlockState(beneath).isFaceSturdy(chunk, beneath, Direction.UP)
            ? Blocks.GRAVEL.defaultBlockState() : Blocks.PACKED_MUD.defaultBlockState();
    }

    public static boolean isBadlands(Holder<Biome> biome) {
        return biome.is(BiomeTags.IS_BADLANDS) || biome.is(Biomes.BADLANDS)
            || biome.is(Biomes.ERODED_BADLANDS) || biome.is(Biomes.WOODED_BADLANDS);
    }

    /** Vanilla badlands clay/sandstone strata bands replaced by the structured Mesa pattern. */
    public static boolean isBadlandsBand(BlockState state) {
        return state.is(Blocks.TERRACOTTA) || state.is(Blocks.ORANGE_TERRACOTTA)
            || state.is(Blocks.RED_TERRACOTTA) || state.is(Blocks.WHITE_TERRACOTTA)
            || state.is(Blocks.YELLOW_TERRACOTTA) || state.is(Blocks.BROWN_TERRACOTTA)
            || state.is(Blocks.LIGHT_GRAY_TERRACOTTA) || state.is(Blocks.RED_SANDSTONE);
    }

    private record PaletteBlocksEntry(Map<RegionalSequence, RegionalPalette> key, Set<Block> blocks) {}
    private record PlainOpaqueEntry(Map<RegionalSequence, RegionalPalette> key, boolean plainOpaque) {}

    private static volatile BlockState @Nullable [] fullMaterialTable;
    private static volatile BlockState @Nullable [] oreProxyTable;
    private static volatile @Nullable PaletteBlocksEntry lastPaletteBlocks;
    private static volatile @Nullable PlainOpaqueEntry lastPlainOpaque;
    private static final Map<Map<RegionalSequence, RegionalPalette>, Set<Block>> PALETTE_BLOCK_CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Map<RegionalSequence, RegionalPalette>, Boolean> PALETTE_PLAIN_OPAQUE_CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());

    private static boolean areAllGeologyMaterialsPlainOpaque(Map<RegionalSequence, RegionalPalette> palettes) {
        PlainOpaqueEntry cached = lastPlainOpaque;
        if (cached != null && cached.key == palettes) {
            return cached.plainOpaque;
        }
        boolean result = PALETTE_PLAIN_OPAQUE_CACHE.computeIfAbsent(palettes, map -> {
            BlockState[] full = fullMaterialTable;
            if (full == null) {
                full = buildFullMaterialTable();
                fullMaterialTable = full;
            }
            for (BlockState s : full) {
                if (!FastSurfaceBlockColumn.isPlainOpaqueRock(s)) {
                    return false;
                }
            }
            for (RegionalPalette palette : map.values()) {
                for (var role : RegionalPalette.Role.values()) {
                    for (var id : palette.blocks(role)) {
                        BlockState resolved = RegionalPalette.resolve(id, role);
                        if (resolved != null && !FastSurfaceBlockColumn.isPlainOpaqueRock(resolved)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        });
        lastPlainOpaque = new PlainOpaqueEntry(palettes, result);
        return result;
    }

    public static BlockState materialFor(RockSample sample, boolean oreCompatibleOnly) {
        var override = sample.paletteBlock();
        return override != null && (!oreCompatibleOnly || override.is(BlockTags.STONE_ORE_REPLACEABLES))
            ? override : materialFor(sample.type(), oreCompatibleOnly);
    }

    public static BlockState materialFor(RockType type, boolean oreCompatibleOnly) {
        BlockState[] full = fullMaterialTable;
        if (full == null) {
            full = buildFullMaterialTable();
            fullMaterialTable = full;
        }
        BlockState state = full[type.ordinal()];
        if (!oreCompatibleOnly || state.is(BlockTags.STONE_ORE_REPLACEABLES)) {
            return state;
        }
        BlockState[] proxies = oreProxyTable;
        if (proxies == null) {
            proxies = buildOreProxyTable(full);
            oreProxyTable = proxies;
        }
        return proxies[type.ordinal()];
    }

    private static BlockState[] buildFullMaterialTable() {
        RockType[] values = RockType.values();
        BlockState[] table = new BlockState[values.length];
        for (RockType type : values) {
            table[type.ordinal()] = resolveBaseMaterial(type);
        }
        return table;
    }

    private static BlockState[] buildOreProxyTable(BlockState[] full) {
        RockType[] values = RockType.values();
        BlockState[] table = new BlockState[values.length];
        for (RockType type : values) {
            table[type.ordinal()] = full[oreCompatibleProxy(type).ordinal()];
        }
        return table;
    }

    private static BlockState resolveBaseMaterial(RockType type) {
        return switch (type) {
            case STONE -> Blocks.STONE.defaultBlockState();
            case GRANITE -> Blocks.GRANITE.defaultBlockState();
            case DIORITE -> Blocks.DIORITE.defaultBlockState();
            case ANDESITE -> Blocks.ANDESITE.defaultBlockState();
            case CALCITE -> Blocks.CALCITE.defaultBlockState();
            case TUFF -> Blocks.TUFF.defaultBlockState();
            case DRIPSTONE -> Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case PACKED_MUD -> Blocks.PACKED_MUD.defaultBlockState();
            case GRAVEL -> Blocks.GRAVEL.defaultBlockState();
            case BLACKSTONE -> Blocks.BLACKSTONE.defaultBlockState();
            case DEEPSLATE -> Blocks.DEEPSLATE.defaultBlockState();
            case BASALT -> Blocks.BASALT.defaultBlockState();
            case SANDSTONE -> Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case MUDSTONE -> Blocks.BROWN_TERRACOTTA.defaultBlockState();
            case LIMESTONE -> Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            case GNEISS -> Blocks.POLISHED_DEEPSLATE.defaultBlockState();
            case HORNFELS -> Blocks.DEEPSLATE.defaultBlockState();
            case MARBLE -> Blocks.CALCITE.defaultBlockState();
            case QUARTZITE -> Blocks.CALCITE.defaultBlockState();
            case PALE_SANDSTONE -> Blocks.DIORITE.defaultBlockState();
            case RED_SANDSTONE -> Blocks.GRANITE.defaultBlockState();
            case SHALE -> Blocks.STONE.defaultBlockState();
            case BLACK_SHALE -> Blocks.BLACKSTONE.defaultBlockState();
            case CHALK -> Blocks.CALCITE.defaultBlockState();
            case GYPSUM -> Blocks.SMOOTH_QUARTZ.defaultBlockState();
            case AMPHIBOLITE -> Blocks.DEEPSLATE.defaultBlockState();
            case FELSIC_GNEISS -> Blocks.GRANITE.defaultBlockState();
            case RED_SCORIA -> Blocks.RED_TERRACOTTA.defaultBlockState();
            case PALE_TUFF -> Blocks.DIORITE.defaultBlockState();
            case COASTAL_SANDSTONE -> Blocks.SANDSTONE.defaultBlockState();
            case MARL -> Blocks.WHITE_TERRACOTTA.defaultBlockState();
            case DARK_SHALE -> Blocks.DEEPSLATE.defaultBlockState();
            case CARBONACEOUS_MUDSTONE -> Blocks.GRAY_TERRACOTTA.defaultBlockState();
            case RED_SILTSTONE -> Blocks.TERRACOTTA.defaultBlockState();
            case SILTSTONE -> Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState();
            case GRAY_GNEISS -> Blocks.CYAN_TERRACOTTA.defaultBlockState();
            case FELDSPAR_GNEISS -> Blocks.LIGHT_BLUE_TERRACOTTA.defaultBlockState();
            case MIGMATITIC_GNEISS -> Blocks.PURPLE_TERRACOTTA.defaultBlockState();
            case MICACEOUS_GNEISS -> Blocks.MAGENTA_TERRACOTTA.defaultBlockState();
            case DENSE_BASALT -> Blocks.SMOOTH_BASALT.defaultBlockState();
            case GRAY_TUFF -> Blocks.STONE.defaultBlockState();
            case ALTERED_TUFF -> Blocks.GREEN_TERRACOTTA.defaultBlockState();
            case MESA_SANDSTONE -> Blocks.RED_SANDSTONE.defaultBlockState();
            case ORANGE_CLAYSTONE -> Blocks.ORANGE_TERRACOTTA.defaultBlockState();
            case OCHRE_CLAYSTONE -> Blocks.YELLOW_TERRACOTTA.defaultBlockState();
        };
    }

    public static RockType oreCompatibleProxy(RockType type) {
        return switch (type) {
            case SANDSTONE, COASTAL_SANDSTONE, GRANITE, RED_SANDSTONE, FELSIC_GNEISS, RED_SCORIA, RED_SILTSTONE,
                MIGMATITIC_GNEISS, MICACEOUS_GNEISS, MESA_SANDSTONE, ORANGE_CLAYSTONE -> RockType.GRANITE;
            case LIMESTONE, MARBLE, QUARTZITE, DIORITE, PALE_SANDSTONE, CHALK, GYPSUM, PALE_TUFF, MARL,
                OCHRE_CLAYSTONE -> RockType.DIORITE;
            case MUDSTONE, BASALT, GNEISS, HORNFELS, ANDESITE, BLACK_SHALE, AMPHIBOLITE, DARK_SHALE,
                CARBONACEOUS_MUDSTONE, SILTSTONE, GRAY_GNEISS, FELDSPAR_GNEISS, DENSE_BASALT, ALTERED_TUFF -> RockType.ANDESITE;
            default -> RockType.STONE;
        };
    }

    /** Extra decorative stones inherit the native stone decision during cave carving. */
    public static BlockState carverSubstrate(BlockState state, MiscellaneousSettings settings) {
        if (settings.strataDecorator && settings.structuredStrata && !settings.oreCompatibleStoneOnly
            && (state.is(Blocks.BLACKSTONE) || state.is(Blocks.BASALT) || state.is(Blocks.SMOOTH_BASALT)
                || state.is(Blocks.DRIPSTONE_BLOCK) || state.is(Blocks.PACKED_MUD)
                || state.is(Blocks.POLISHED_DEEPSLATE)
                || state.is(Blocks.SMOOTH_QUARTZ)
                || (state.is(Blocks.COAL_BLOCK) && settings.geology.decoration().outcrops().enabled())
                || usesPaletteBlock(state, settings))) {
            return Blocks.STONE.defaultBlockState();
        }
        return state;
    }

    private static boolean usesPaletteBlock(BlockState state, MiscellaneousSettings settings) {
        Map<RegionalSequence, RegionalPalette> palettes = settings.geology.regionalPalettes();
        if (palettes.isEmpty()) return false;
        PaletteBlocksEntry cached = lastPaletteBlocks;
        Set<Block> blocks;
        if (cached != null && cached.key == palettes) {
            blocks = cached.blocks;
        } else {
            blocks = PALETTE_BLOCK_CACHE.computeIfAbsent(palettes, GeologicalSurfaceRules::resolvePaletteBlocks);
            lastPaletteBlocks = new PaletteBlocksEntry(palettes, blocks);
        }
        return blocks.contains(state.getBlock());
    }

    private static Set<Block> resolvePaletteBlocks(Map<RegionalSequence, RegionalPalette> palettes) {
        Set<Block> blocks = Collections.newSetFromMap(new IdentityHashMap<>());
        for (RegionalPalette palette : palettes.values()) {
            for (var role : RegionalPalette.Role.values()) {
                for (var id : palette.blocks(role)) {
                    BlockState resolved = RegionalPalette.resolve(id, role);
                    if (resolved != null) {
                        blocks.add(resolved.getBlock());
                    }
                }
            }
        }
        return blocks;
    }

}

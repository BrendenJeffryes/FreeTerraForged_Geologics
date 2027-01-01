package etcodehome.freeterraforged.server.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.platform.ConfigUtil;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.CellLookup;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;
import etcodehome.freeterraforged.world.worldgen.feature.ScreeFeature;
import etcodehome.freeterraforged.world.worldgen.geology.OutcropDecoration;
import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Live operator-only geology reloader: re-reads the active preset's JSON from disk,
 * rebuilds geology & outcrop samplers in-place, and repaints exposed rock across loaded chunks.
 */
final class GeologyReloadService {
    private static final int MAX_REPAINT_CHUNK_RADIUS = 10;

    private GeologyReloadService() {
    }

    record ReloadResult(
        Path presetFile,
        int chunksScanned,
        int chunksModified,
        int blocksUpdated,
        long elapsedMs,
        float creviceShading
    ) {}

    static ReloadResult reloadAndRepaint(ServerLevel level, GeneratorContext ctx, BlockPos center) throws IOException {
        long startNanos = System.nanoTime();
        Path presetFile = findPresetFile(ctx.preset);
        if (presetFile == null) {
            throw new IOException("No preset JSON found in " + ConfigUtil.ftf("presets").toAbsolutePath().normalize());
        }

        String raw = Files.readString(presetFile);
        JsonElement json = JsonParser.parseString(raw);
        Preset updated = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json)
            .getOrThrow(msg -> new IllegalArgumentException("Invalid preset JSON in " + presetFile.getFileName() + ": " + msg));

        var oldMisc = ctx.preset.miscellaneous();
        Map<RegionalSequence, RegionalPalette> oldPalettes = oldMisc.geology.regionalPalettes();
        OutcropDecoration oldOutcrop = ctx.outcropDecoration;
        boolean oldOreOnly = oldMisc.oreCompatibleStoneOnly;

        ctx.reloadGeology(updated);

        var newMisc = ctx.preset.miscellaneous();
        Map<RegionalSequence, RegionalPalette> newPalettes = newMisc.geology.regionalPalettes();
        boolean newOreOnly = newMisc.oreCompatibleStoneOnly;
        Set<Block> replaceableRocks = buildReplaceableRockSet(oldPalettes, newPalettes);

        int viewDist = level.getServer() != null ? level.getServer().getPlayerList().getViewDistance() : 8;
        int radius = Math.clamp(viewDist, 2, MAX_REPAINT_CHUNK_RADIUS);
        int centerChunkX = center.getX() >> 4;
        int centerChunkZ = center.getZ() >> 4;
        int terrainScale = ctx.levels.terrainScaleFactor;
        CellLookup lookup = (wx, wz) ->
            ctx.filteredChunkCache.getFilteredChunk(wx >> 4, wz >> 4)[((wz & 15) << 4) | (wx & 15)];

        int chunksScanned = 0;
        int chunksModified = 0;
        int blocksUpdated = 0;
        MutableBlockPos pos = new MutableBlockPos();
        MutableBlockPos below = new MutableBlockPos();

        for (int dcz = -radius; dcz <= radius; dcz++) {
            for (int dcx = -radius; dcx <= radius; dcx++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(centerChunkX + dcx, centerChunkZ + dcz);
                if (chunk == null) continue;
                chunksScanned++;
                int updatedInChunk = repaintChunk(level, chunk, ctx, lookup, terrainScale, newOreOnly,
                    oldOutcrop, oldOreOnly, replaceableRocks, pos, below);
                if (updatedInChunk > 0) {
                    chunksModified++;
                    blocksUpdated += updatedInChunk;
                    chunk.setUnsaved(true);
                }
            }
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        var outcrops = newMisc.geology.decoration().outcrops();
        return new ReloadResult(presetFile, chunksScanned, chunksModified, blocksUpdated, elapsedMs,
            outcrops.creviceShading());
    }

    private static int repaintChunk(ServerLevel level, LevelChunk chunk, GeneratorContext ctx, CellLookup lookup,
                                    int terrainScale, boolean oreOnly, @Nullable OutcropDecoration oldOutcrop,
                                    boolean oldOreOnly, Set<Block> replaceableRocks,
                                    MutableBlockPos pos, MutableBlockPos below) {
        if (!(chunk instanceof IChunkCellsHolder holder)) return 0;
        Cell[] chunkCells = holder.freeterraforged$getOrCreateChunkCells(ctx);
        if (chunkCells == null || chunkCells.length < ChunkFilterGrid.HOLDER_ARRAY_LENGTH) return 0;

        ChunkPos chunkPos = chunk.getPos();
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        int minBuildHeight = chunk.getMinBuildHeight();
        OutcropDecoration newOutcrop = ctx.outcropDecoration;
        int[] updated = {0};

        // 1. Repaint exposed rock spans with refreshed surfaceGeology + OutcropDecoration.
        boolean[] rockCandidate = new boolean[16 * 16];
        int[] surfaceYs = new int[16 * 16];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int wx = minX + lx;
                int wz = minZ + lz;
                int colIdx = (lz << 4) | lx;
                int sy = findRockTopY(chunk, lx, lz, wx, wz, pos);
                surfaceYs[colIdx] = sy;
                if (sy <= minBuildHeight) continue;

                Cell cell = chunkCells[colIdx];
                int lowestY = OutcropDecoration.quickLowestY(lx, lz, sy, chunkCells, terrainScale);
                int bottomY = Math.max(minBuildHeight, Math.min(sy, lowestY) - 2);
                boolean badlands = GeologicalSurfaceRules.isBadlands(level.getBiome(pos.set(wx, sy, wz)));
                float mesaWeight = badlands ? 1.0F : 0.0F;
                OutcropDecoration.Column colOutcrop = newOutcrop != null
                    ? newOutcrop.column(wx, wz, sy, chunkCells, terrainScale, mesaWeight) : null;

                boolean topIsRock = false;
                for (int y = sy; y >= bottomY; y--) {
                    BlockState current = chunk.getBlockState(pos.set(wx, y, wz));
                    if (!isRepaintableBlock(current, wx, y, wz, y == sy, sy - lowestY, oldOutcrop, oldOreOnly, replaceableRocks)) {
                        continue;
                    }
                    if (y == sy) topIsRock = true;
                    BlockState next = GeologicalSurfaceRules.materialFor(
                        ctx.surfaceGeology.sample(wx, y, wz, cell, terrainScale, mesaWeight), oreOnly);
                    if (next.is(Blocks.GRAVEL)) {
                        next = GeologicalSurfaceRules.supportedGravel(chunk, below.set(wx, y - 1, wz));
                    } else if (colOutcrop != null) {
                        next = colOutcrop.decorate(y, next, oreOnly);
                    }
                    if (next != current) {
                        chunk.setBlockState(pos, next, false);
                        level.getChunkSource().blockChanged(pos);
                        updated[0]++;
                    }
                }
                if (topIsRock && !badlands) {
                    rockCandidate[colIdx] = true;
                }
            }
        }

        // 2. Re-apply ScreeFeature base-contact AO across the chunk when Technique B (creviceShading) is enabled.
        if (newOutcrop != null && newOutcrop.hasShading()) {
            final int radius = 4;
            final int stride = 16 + 2 * radius;
            boolean[] isGround = new boolean[stride * stride];
            int[] topY = new int[stride * stride];
            boolean anyCandidate = false;
            for (int lz = -radius; lz < 16 + radius; lz++) {
                for (int lx = -radius; lx < 16 + radius; lx++) {
                    int wx = minX + lx;
                    int wz = minZ + lz;
                    int idx = (lz + radius) * stride + (lx + radius);
                    int sy;
                    BlockState top;
                    if (lx >= 0 && lx < 16 && lz >= 0 && lz < 16) {
                        int colIdx = (lz << 4) | lx;
                        sy = surfaceYs[colIdx];
                        top = chunk.getBlockState(pos.set(wx, sy, wz));
                        if (rockCandidate[colIdx]) anyCandidate = true;
                    } else {
                        sy = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, wx, wz);
                        top = level.getBlockState(pos.set(wx, sy, wz));
                    }
                    topY[idx] = sy;
                    boolean ground = (ScreeFeature.isGroundCover(top) || top.is(Blocks.GRAVEL))
                        && !newOutcrop.isShadingBlock(wx, sy, wz, top, oreOnly);
                    isGround[idx] = ground;
                }
            }
            if (anyCandidate) {
                ScreeFeature.shadeGroundContacts(chunk, chunkCells, lookup, ctx.surfaceGeology, newOutcrop,
                    terrainScale, oreOnly, isGround, topY, rockCandidate, radius, changedPos -> {
                        level.getChunkSource().blockChanged(changedPos);
                        updated[0]++;
                    });
            }
        }

        return updated[0];
    }

    private static int findRockTopY(LevelChunk chunk, int lx, int lz, int wx, int wz, MutableBlockPos pos) {
        int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
        int minY = chunk.getMinBuildHeight();
        while (y > minY) {
            BlockState state = chunk.getBlockState(pos.set(wx, y, wz));
            if (!state.isAir() && state.getFluidState().isEmpty()
                    && !state.is(BlockTags.LEAVES) && !state.is(Blocks.SNOW)) {
                return y;
            }
            y--;
        }
        return minY;
    }

    private static boolean isRepaintableBlock(BlockState state, int wx, int y, int wz, boolean isTop, int exposedDrop,
                                              @Nullable OutcropDecoration oldOutcrop, boolean oldOreOnly,
                                              Set<Block> replaceableRocks) {
        if (state.isAir() || !state.getFluidState().isEmpty()
                || state.is(Blocks.GRAVEL) || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.SAND) || state.is(Blocks.RED_SAND)
                || state.is(Blocks.BEDROCK)) {
            return false;
        }
        if (replaceableRocks.contains(state.getBlock())) {
            return true;
        }
        // Soil-like custom shading blocks (e.g. coarse_dirt, mud) are only repainted on exposed cliff faces
        // where the previous shading palette actually placed them — preserving natural meadows/soil.
        return oldOutcrop != null
            && (!isTop || exposedDrop >= 2)
            && oldOutcrop.isShadingBlock(wx, y, wz, state, oldOreOnly);
    }

    private static Set<Block> buildReplaceableRockSet(Map<RegionalSequence, RegionalPalette> oldPalettes,
                                                      Map<RegionalSequence, RegionalPalette> newPalettes) {
        Set<Block> rocks = Collections.newSetFromMap(new IdentityHashMap<>());
        for (RockType type : RockType.values()) {
            Block block = GeologicalSurfaceRules.materialFor(type, false).getBlock();
            if (block != Blocks.GRAVEL) {
                rocks.add(block);
            }
        }
        // Include standard accent/highlight rocks that CreviceShading can emit.
        rocks.add(Blocks.COBBLESTONE);
        rocks.add(Blocks.COBBLED_DEEPSLATE);
        rocks.add(Blocks.COAL_BLOCK);
        rocks.add(Blocks.CLAY);
        rocks.add(Blocks.SMOOTH_QUARTZ);
        rocks.add(Blocks.SANDSTONE);
        rocks.add(Blocks.RED_SANDSTONE);
        rocks.add(Blocks.WHITE_TERRACOTTA);
        rocks.add(Blocks.LIGHT_GRAY_TERRACOTTA);
        rocks.add(Blocks.GRAY_TERRACOTTA);
        rocks.add(Blocks.BROWN_TERRACOTTA);
        rocks.add(Blocks.TERRACOTTA);
        rocks.add(Blocks.ORANGE_TERRACOTTA);
        rocks.add(Blocks.YELLOW_TERRACOTTA);
        rocks.add(Blocks.RED_TERRACOTTA);
        rocks.add(Blocks.BLACK_TERRACOTTA);
        rocks.add(Blocks.GREEN_TERRACOTTA);
        rocks.add(Blocks.MOSSY_COBBLESTONE);
        rocks.add(Blocks.POLISHED_BLACKSTONE);

        // Include non-soil custom blocks from both old and new regional palettes.
        for (Map<RegionalSequence, RegionalPalette> map : List.of(oldPalettes, newPalettes)) {
            for (RegionalPalette palette : map.values()) {
                for (RegionalPalette.Role role : RegionalPalette.Role.values()) {
                    for (var id : palette.blocks(role)) {
                        BlockState resolved = RegionalPalette.resolve(id, role);
                        if (resolved != null && !ScreeFeature.isGroundCover(resolved) && !resolved.is(Blocks.GRAVEL)) {
                            rocks.add(resolved.getBlock());
                        }
                    }
                }
            }
        }
        return rocks;
    }

    static @Nullable Path findPresetFile(Preset activePreset) {
        return findPresetFile(activePreset, List.of(
            ConfigUtil.ftf("presets"),
            ConfigUtil.legacy_tf("presets"),
            ConfigUtil.legacy_rtf("presets")
        ));
    }

    static @Nullable Path findPresetFile(Preset activePreset, List<Path> searchDirs) {
        String targetName = activePreset.presentation() != null ? activePreset.presentation().presetName : null;
        String cleanName = targetName != null ? targetName.trim() : "";

        // 1. Exact or case-insensitive filename match (<presetName>.json)
        if (!cleanName.isEmpty()) {
            String expectedFile = cleanName + ".json";
            for (Path dir : searchDirs) {
                if (!Files.isDirectory(dir)) continue;
                Path exact = dir.resolve(expectedFile);
                if (Files.isRegularFile(exact)) {
                    return exact;
                }
                try (Stream<Path> stream = Files.list(dir)) {
                    Path ciMatch = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().equalsIgnoreCase(expectedFile))
                        .findFirst()
                        .orElse(null);
                    if (ciMatch != null) return ciMatch;
                } catch (IOException ignored) {
                }
            }

            // 2. Scan JSON files for matching presentation.presetName
            for (Path dir : searchDirs) {
                if (!Files.isDirectory(dir)) continue;
                try (Stream<Path> stream = Files.list(dir)) {
                    List<Path> candidates = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .toList();
                    for (Path candidate : candidates) {
                        if (cleanName.equalsIgnoreCase(readPresetName(candidate))) {
                            return candidate;
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }

        // 3. Fallback: most recently modified .json preset file
        Path newest = null;
        FileTime newestTime = null;
        for (Path dir : searchDirs) {
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> stream = Files.list(dir)) {
                List<Path> candidates = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .toList();
                for (Path candidate : candidates) {
                    FileTime modified = Files.getLastModifiedTime(candidate);
                    if (newestTime == null || modified.compareTo(newestTime) > 0) {
                        newestTime = modified;
                        newest = candidate;
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return newest;
    }

    private static @Nullable String readPresetName(Path file) {
        try {
            JsonElement root = JsonParser.parseString(Files.readString(file));
            if (root.isJsonObject()) {
                JsonObject obj = root.getAsJsonObject();
                if (obj.has("presentation") && obj.get("presentation").isJsonObject()) {
                    JsonObject pres = obj.getAsJsonObject("presentation");
                    if (pres.has("presetName") && pres.get("presetName").isJsonPrimitive()) {
                        return pres.get("presetName").getAsString().trim();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}

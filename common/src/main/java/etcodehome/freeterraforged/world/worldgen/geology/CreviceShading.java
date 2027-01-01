package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette.Role;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Selects cliff accents darker than the whole regional sequence, or a custom light-to-dark palette gradient. */
public final class CreviceShading {
    private static final List<Role> ROCK_ROLES = List.of(Role.PRIMARY, Role.SECONDARY, Role.CONTRAST);
    enum StainKind { LOWER_FLANK, CROWN, LEDGE_MOSS, LEDGE_RUST }
    // Mean RGB of the vanilla 1.21.1 side textures. Several distinct rocks share a
    // map color, and calcite's map color is darker than diorite's.
    private static final Map<Block, Integer> ROCK_COLORS = Map.ofEntries(
        Map.entry(Blocks.STONE, 0x7E7E7E),
        Map.entry(Blocks.ANDESITE, 0x888889),
        Map.entry(Blocks.DIORITE, 0xBDBCBD),
        Map.entry(Blocks.CLAY, 0xA1A7B1),
        Map.entry(Blocks.GRANITE, 0x956756),
        Map.entry(Blocks.CALCITE, 0xDFE0DD),
        Map.entry(Blocks.TUFF, 0x6C6D67),
        Map.entry(Blocks.DRIPSTONE_BLOCK, 0x866C5D),
        Map.entry(Blocks.PACKED_MUD, 0x8E6B50),
        Map.entry(Blocks.DIRT, 0x866043),
        Map.entry(Blocks.COARSE_DIRT, 0x77553B),
        Map.entry(Blocks.ROOTED_DIRT, 0x90674C),
        Map.entry(Blocks.MUD, 0x3C393C),
        Map.entry(Blocks.MOSS_BLOCK, 0x596D2D),
        Map.entry(Blocks.COBBLESTONE, 0x7F7F7F),
        Map.entry(Blocks.COBBLED_DEEPSLATE, 0x4D4D50),
        Map.entry(Blocks.MOSSY_COBBLESTONE, 0x6E765E),
        Map.entry(Blocks.DEEPSLATE, 0x505053),
        Map.entry(Blocks.POLISHED_DEEPSLATE, 0x484949),
        Map.entry(Blocks.BLACKSTONE, 0x2A2429),
        Map.entry(Blocks.COAL_BLOCK, 0x101010),
        Map.entry(Blocks.OBSIDIAN, 0x0F0B19),
        Map.entry(Blocks.BLACK_CONCRETE, 0x080A0F),
        Map.entry(Blocks.BLACK_WOOL, 0x15151A),
        Map.entry(Blocks.BLACK_TERRACOTTA, 0x251710),
        Map.entry(Blocks.POLISHED_BLACKSTONE, 0x353139),
        Map.entry(Blocks.BASALT, 0x49494E),
        Map.entry(Blocks.SMOOTH_BASALT, 0x49484E),
        Map.entry(Blocks.SMOOTH_QUARTZ, 0xEDE6E0),
        Map.entry(Blocks.SANDSTONE, 0xD8CB9C),
        Map.entry(Blocks.RED_SANDSTONE, 0xBB631D),
        Map.entry(Blocks.TERRACOTTA, 0x985E44),
        Map.entry(Blocks.BROWN_TERRACOTTA, 0x4D3324),
        Map.entry(Blocks.WHITE_TERRACOTTA, 0xD2B2A1),
        Map.entry(Blocks.RED_TERRACOTTA, 0x8F3D2F),
        Map.entry(Blocks.ORANGE_TERRACOTTA, 0xA25426),
        Map.entry(Blocks.YELLOW_TERRACOTTA, 0xBA8523),
        Map.entry(Blocks.LIGHT_GRAY_TERRACOTTA, 0x876B62),
        Map.entry(Blocks.GRAY_TERRACOTTA, 0x3A2A24),
        Map.entry(Blocks.CYAN_TERRACOTTA, 0x575B5B),
        Map.entry(Blocks.LIGHT_BLUE_TERRACOTTA, 0x716D8A),
        Map.entry(Blocks.PURPLE_TERRACOTTA, 0x764656),
        Map.entry(Blocks.MAGENTA_TERRACOTTA, 0x96586D),
        Map.entry(Blocks.GREEN_TERRACOTTA, 0x4C532A));

    private static final List<Tone> ACCENTS = List.of(Blocks.DIORITE, Blocks.ANDESITE, Blocks.STONE, Blocks.GRANITE,
        Blocks.TUFF, Blocks.DEEPSLATE, Blocks.BASALT, Blocks.BLACKSTONE, Blocks.COAL_BLOCK).stream()
        .map(block -> Tone.fromRgb(block.defaultBlockState(), ROCK_COLORS.get(block))).toList();
    private static final List<Tone> HIGHLIGHTS = List.of(
        Blocks.BASALT, Blocks.DEEPSLATE, Blocks.TUFF, Blocks.TERRACOTTA, Blocks.GRANITE,
        Blocks.DRIPSTONE_BLOCK, Blocks.LIGHT_GRAY_TERRACOTTA, Blocks.STONE, Blocks.ANDESITE,
        Blocks.WHITE_TERRACOTTA, Blocks.DIORITE, Blocks.SANDSTONE, Blocks.CALCITE, Blocks.SMOOTH_QUARTZ).stream()
        .map(block -> Tone.fromRgb(block.defaultBlockState(), ROCK_COLORS.get(block))).toList();
    private static final Map<Block, Tone> ROCK_TONES = buildRockTones();
    private static final StainRamp RUST_CRIMSON_RAMP = buildStainRamp(
        List.of(Blocks.GRAY_TERRACOTTA, Blocks.BROWN_TERRACOTTA, Blocks.RED_TERRACOTTA,
            Blocks.TERRACOTTA, Blocks.GRANITE, Blocks.WHITE_TERRACOTTA),
        Blocks.LIGHT_GRAY_TERRACOTTA);
    private static final StainRamp OCHRE_CROWN_RAMP = buildStainRamp(
        List.of(Blocks.BROWN_TERRACOTTA, Blocks.ORANGE_TERRACOTTA, Blocks.PACKED_MUD,
            Blocks.YELLOW_TERRACOTTA, Blocks.SANDSTONE),
        Blocks.DRIPSTONE_BLOCK);
    private static final StainRamp MOSS_LEDGE_RAMP = buildStainRamp(
        List.of(Blocks.GREEN_TERRACOTTA, Blocks.TUFF, Blocks.MOSSY_COBBLESTONE),
        Blocks.MOSSY_COBBLESTONE);
    private static final StainRamp TRAVERTINE_WARM_RAMP = buildStainRamp(
        List.of(Blocks.DRIPSTONE_BLOCK, Blocks.PACKED_MUD, Blocks.YELLOW_TERRACOTTA,
            Blocks.WHITE_TERRACOTTA, Blocks.SANDSTONE),
        Blocks.WHITE_TERRACOTTA);
    private static final StainRamp UMBER_FLANK_RAMP = buildStainRamp(
        List.of(Blocks.GRAY_TERRACOTTA, Blocks.BROWN_TERRACOTTA, Blocks.RED_TERRACOTTA,
            Blocks.ORANGE_TERRACOTTA, Blocks.TERRACOTTA),
        Blocks.DRIPSTONE_BLOCK);
    private static final StainRamp ORE_WARM_RAMP = buildStainRamp(
        List.of(Blocks.DEEPSLATE, Blocks.TUFF, Blocks.GRANITE, Blocks.DIORITE),
        Blocks.GRANITE);
    private static final StainRamp ORE_CROWN_RAMP = buildStainRamp(
        List.of(Blocks.TUFF, Blocks.ANDESITE, Blocks.DIORITE),
        Blocks.ANDESITE);

    private static StainRamp buildStainRamp(List<Block> blocks, @Nullable Block bridge) {
        List<Tone> tones = new ArrayList<>(blocks.size());
        for (Block block : blocks) {
            Tone tone = Tone.of(block.defaultBlockState());
            if (tone != null) tones.add(tone);
        }
        tones.sort(Comparator.comparingDouble(Tone::brightness));
        Tone bridgeTone = bridge == null ? null : Tone.of(bridge.defaultBlockState());
        return new StainRamp(List.copyOf(tones), bridgeTone);
    }

    private static Map<Block, Tone> buildRockTones() {
        Map<Block, Tone> tones = new IdentityHashMap<>(ROCK_COLORS.size() * 2);
        ROCK_COLORS.forEach((block, rgb) -> tones.put(block, Tone.fromRgb(block.defaultBlockState(), rgb)));
        return tones;
    }

    /** Mean RGB of the vanilla side texture for known decorative stones, or {@code -1} if unknown. */
    public static int textureRgb(Block block) {
        return ROCK_COLORS.getOrDefault(block, -1);
    }

    private final Map<RegionalSequence, Tone> fullPaletteFloors = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, Tone> orePaletteFloors = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> fullPaletteHighlights = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> orePaletteHighlights = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> customFullShading = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> customOreShading = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> customFullHighlights = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> customOreHighlights = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, @Nullable StainRamp> customFullStains = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, @Nullable StainRamp> customOreStains = new EnumMap<>(RegionalSequence.class);
    private final Set<Block> anyCustomFullShading = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Block> anyCustomOreShading = Collections.newSetFromMap(new IdentityHashMap<>());

    CreviceShading(Map<RegionalSequence, RegionalPalette> palettes) {
        for (var sequence : RegionalSequence.values()) {
            var palette = palettes.getOrDefault(sequence, RegionalPalette.DEFAULT);
            List<Tone> fullSeqTones = sequenceTones(sequence, palette, false);
            List<Tone> oreSeqTones = sequenceTones(sequence, palette, true);
            this.fullPaletteFloors.put(sequence, darkestOf(fullSeqTones));
            this.orePaletteFloors.put(sequence, darkestOf(oreSeqTones));
            this.fullPaletteHighlights.put(sequence, fullSeqTones);
            this.orePaletteHighlights.put(sequence, oreSeqTones);
            List<Tone> fullCustom = customTones(palette.shading(), Role.SHADING, false, true);
            List<Tone> oreCustom = customTones(palette.shading(), Role.SHADING, true, true);
            this.customFullShading.put(sequence, fullCustom);
            this.customOreShading.put(sequence, oreCustom);
            this.customFullHighlights.put(sequence, customTones(palette.highlights(), Role.HIGHLIGHT, false, false));
            this.customOreHighlights.put(sequence, customTones(palette.highlights(), Role.HIGHLIGHT, true, false));
            List<Tone> fullStains = customTones(palette.stains(), Role.STAIN, false, false);
            List<Tone> oreStains = customTones(palette.stains(), Role.STAIN, true, false);
            this.customFullStains.put(sequence, fullStains.isEmpty() ? null : new StainRamp(fullStains, null));
            this.customOreStains.put(sequence, oreStains.isEmpty() ? null : new StainRamp(oreStains, null));
            for (Tone tone : fullCustom) {
                this.anyCustomFullShading.add(tone.block().getBlock());
            }
            for (Tone tone : oreCustom) {
                this.anyCustomOreShading.add(tone.block().getBlock());
            }
        }
    }

    BlockState shade(BlockState rock, RegionalSequence sequence, double strength, boolean oreCompatibleOnly) {
        return shade(rock, sequence, strength, oreCompatibleOnly, 0.5);
    }

    BlockState shade(BlockState rock, RegionalSequence sequence, double strength, boolean oreCompatibleOnly, double dither) {
        List<Tone> custom = (oreCompatibleOnly ? this.customOreShading : this.customFullShading).get(sequence);
        if (custom != null && !custom.isEmpty()) {
            return shadeWithGradient(rock, custom, strength, dither);
        }
        Tone original = Tone.of(rock);
        Tone darkest = (oreCompatibleOnly ? this.orePaletteFloors : this.fullPaletteFloors).get(sequence);
        if (original == null || darkest == null) return rock;
        // An intrusion or custom palette can put an even darker rock on the face.
        Tone reference = original.brightness() < darkest.brightness() ? original : darkest;
        double brightness = reference.brightness();
        double ceiling = brightness - Math.max(5, 0.10 * brightness);
        double dim = 0.80 - 0.15 * strength;
        double r = reference.red() * dim;
        double g = reference.green() * dim;
        double b = reference.blue() * dim;
        double bestDistance = Double.POSITIVE_INFINITY;
        BlockState best = rock;
        for (Tone tone : ACCENTS) {
            if (tone.brightness() > ceiling
                || (oreCompatibleOnly && !tone.block().is(BlockTags.STONE_ORE_REPLACEABLES))) continue;
            double distance = tone.distanceTo(r, g, b);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = tone.block();
            }
        }
        return best;
    }

    /**
     * Selects a custom highlight gradient block when configured on the regional palette,
     * or falls back to a hue-harmonious rock brighter than {@code rock}.
     */
    BlockState brighten(BlockState rock, RegionalSequence sequence, double strength, boolean oreCompatibleOnly) {
        return brighten(rock, sequence, strength, oreCompatibleOnly, 0.5);
    }

    BlockState brighten(BlockState rock, RegionalSequence sequence, double strength, boolean oreCompatibleOnly, double dither) {
        if (strength <= 0) return rock;
        List<Tone> custom = (oreCompatibleOnly ? this.customOreHighlights : this.customFullHighlights).get(sequence);
        if (custom != null && !custom.isEmpty()) {
            return brightenWithGradient(rock, custom, strength, dither);
        }
        Tone original = Tone.of(rock);
        if (original == null) return rock;
        double s = Math.clamp(strength, 0.0, 1.0);
        double origL = original.brightness();
        double minL = origL + 6.0;
        double maxL = origL + 36.0 + 68.0 * s;
        double targetL = Math.min(238.0, origL + 12.0 + 60.0 * s);
        double targetCr = (original.red() - origL) * 0.75;
        double targetCg = (original.green() - origL) * 0.75;
        double targetCb = (original.blue() - origL) * 0.75;

        BlockState best = rock;
        double bestScore = Double.POSITIVE_INFINITY;

        List<Tone> seqTones = (oreCompatibleOnly ? this.orePaletteHighlights : this.fullPaletteHighlights).get(sequence);
        if (seqTones != null) {
            for (int i = 0; i < seqTones.size(); i++) {
                Tone tone = seqTones.get(i);
                double score = highlightScore(tone, minL, maxL, targetL, targetCr, targetCg, targetCb, oreCompatibleOnly);
                if (score < Double.POSITIVE_INFINITY) {
                    // Slight preference for lighter rocks that already belong to this region's palette.
                    score *= 0.85;
                    if (score < bestScore) {
                        bestScore = score;
                        best = tone.block();
                    }
                }
            }
        }

        for (int i = 0; i < HIGHLIGHTS.size(); i++) {
            Tone tone = HIGHLIGHTS.get(i);
            double score = highlightScore(tone, minL, maxL, targetL, targetCr, targetCg, targetCb, oreCompatibleOnly);
            if (score < bestScore) {
                bestScore = score;
                best = tone.block();
            }
        }
        return best;
    }

    /**
     * Applies a 2D luminance-preserving hue wash / mineral stain across {@code mask in [0, 1]}.
     * Preserves the host block's luminance (dark shadow stays dark, bright highlight stays bright)
     * while cross-fading smoothly through an optional bridge block using 3D dithering.
     */
    BlockState stain(BlockState rock, RegionalSequence sequence, StainKind kind, double mask,
                     boolean oreCompatibleOnly, double ditherEdge, double ditherStop) {
        if (mask <= 0) return rock;
        StainRamp ramp = (oreCompatibleOnly ? this.customOreStains : this.customFullStains).get(sequence);
        if (ramp == null) {
            ramp = defaultStainRamp(sequence, kind, oreCompatibleOnly);
        }
        if (ramp == null || ramp.tones().isEmpty()) return rock;

        Tone original = Tone.of(rock);
        double targetL = original != null ? original.brightness() : 126.0;
        BlockState targetBlock = pickLuminanceMatched(ramp.tones(), targetL, ditherStop);
        if (targetBlock.is(rock.getBlock())) return rock;

        double m = Math.clamp(mask, 0.0, 1.0);
        Tone bridge = ramp.bridge();
        if (bridge != null
                && !bridge.block().is(rock.getBlock())
                && !bridge.block().is(targetBlock.getBlock())
                && Math.abs(bridge.brightness() - targetL) <= 45.0
                && (!oreCompatibleOnly || bridge.block().is(BlockTags.STONE_ORE_REPLACEABLES))) {
            if (m <= 0.50) {
                double t = smoothstep01(m * 2.0);
                return t > ditherEdge ? bridge.block() : rock;
            }
            double t = smoothstep01((m - 0.50) * 2.0);
            return t > ditherEdge ? targetBlock : bridge.block();
        }
        double t = smoothstep01(m);
        return t > ditherEdge ? targetBlock : rock;
    }

    private static @Nullable StainRamp defaultStainRamp(RegionalSequence sequence, StainKind kind, boolean oreCompatibleOnly) {
        if (oreCompatibleOnly) {
            return kind == StainKind.CROWN ? ORE_CROWN_RAMP : ORE_WARM_RAMP;
        }
        return switch (sequence) {
            case WHITE_STONE, CARBONATE_SHELF -> switch (kind) {
                case LOWER_FLANK, LEDGE_RUST -> TRAVERTINE_WARM_RAMP;
                case CROWN -> OCHRE_CROWN_RAMP;
                case LEDGE_MOSS -> MOSS_LEDGE_RAMP;
            };
            case RED_BEDS, RED_BROWN_STONE, MESA -> switch (kind) {
                case LOWER_FLANK, LEDGE_RUST -> UMBER_FLANK_RAMP;
                case CROWN -> OCHRE_CROWN_RAMP;
                case LEDGE_MOSS -> MOSS_LEDGE_RAMP;
            };
            default -> switch (kind) {
                case LOWER_FLANK, LEDGE_RUST -> RUST_CRIMSON_RAMP;
                case CROWN -> OCHRE_CROWN_RAMP;
                case LEDGE_MOSS -> MOSS_LEDGE_RAMP;
            };
        };
    }

    private static BlockState pickLuminanceMatched(List<Tone> tones, double targetL, double ditherStop) {
        int size = tones.size();
        if (size == 1 || targetL <= tones.get(0).brightness()) {
            return tones.get(0).block();
        }
        if (targetL >= tones.get(size - 1).brightness()) {
            return tones.get(size - 1).block();
        }
        for (int i = 0; i < size - 1; i++) {
            Tone lo = tones.get(i);
            Tone hi = tones.get(i + 1);
            if (targetL <= hi.brightness()) {
                double span = hi.brightness() - lo.brightness();
                double frac = span <= 1e-6 ? 0.5 : (targetL - lo.brightness()) / span;
                return frac > ditherStop ? hi.block() : lo.block();
            }
        }
        return tones.get(size - 1).block();
    }

    private static double smoothstep01(double t) {
        double c = Math.clamp(t, 0.0, 1.0);
        return c * c * (3.0 - 2.0 * c);
    }

    private record StainRamp(List<Tone> tones, @Nullable Tone bridge) {}

    private static double highlightScore(Tone tone, double minL, double maxL, double targetL,
                                         double targetCr, double targetCg, double targetCb,
                                         boolean oreCompatibleOnly) {
        if (oreCompatibleOnly && !tone.block().is(BlockTags.STONE_ORE_REPLACEABLES)) {
            return Double.POSITIVE_INFINITY;
        }
        double candL = tone.brightness();
        if (candL < minL || candL > maxL) {
            return Double.POSITIVE_INFINITY;
        }
        double dCr = (tone.red() - candL) - targetCr;
        double dCg = (tone.green() - candL) - targetCg;
        double dCb = (tone.blue() - candL) - targetCb;
        double chromaDistSq = dCr * dCr + dCg * dCg + dCb * dCb;
        if (chromaDistSq > 950.0) {
            return Double.POSITIVE_INFINITY;
        }
        double dL = candL - targetL;
        return dL * dL + 3.5 * chromaDistSq;
    }

    static boolean isBrighter(BlockState candidate, BlockState current) {
        Tone candidateTone = Tone.of(candidate);
        Tone currentTone = Tone.of(current);
        return candidateTone != null && currentTone != null && candidateTone.brightness() > currentTone.brightness() + 1.0;
    }

    static boolean isDarker(BlockState candidate, BlockState current) {
        Tone candidateTone = Tone.of(candidate);
        Tone currentTone = Tone.of(current);
        return candidateTone != null && (currentTone == null || candidateTone.brightness() < currentTone.brightness() - 1.0);
    }

    boolean couldBeCustomShadingBlock(BlockState state, boolean oreCompatibleOnly) {
        return (oreCompatibleOnly ? this.anyCustomOreShading : this.anyCustomFullShading).contains(state.getBlock());
    }

    boolean isCustomShadingBlock(RegionalSequence sequence, BlockState state, boolean oreCompatibleOnly) {
        List<Tone> custom = (oreCompatibleOnly ? this.customOreShading : this.customFullShading).get(sequence);
        if (custom == null || custom.isEmpty()) return false;
        for (int i = 0; i < custom.size(); i++) {
            if (custom.get(i).block().is(state.getBlock())) return true;
        }
        return false;
    }

    private static BlockState shadeWithGradient(BlockState rock, List<Tone> custom, double strength, double dither) {
        Tone original = Tone.of(rock);
        int start = 0;
        int size = custom.size();
        if (original != null) {
            double threshold = original.brightness() - 1.0;
            // custom is sorted in descending order of brightness.
            while (start < size && !(custom.get(start).brightness() < threshold)) {
                start++;
            }
        }
        int eligibleCount = size - start;
        if (eligibleCount <= 0) return rock;
        double t = Math.clamp((strength - 0.22) / 0.72, 0, 1);
        int index = pickDitheredStop(t, eligibleCount, dither);
        return custom.get(start + index).block();
    }

    private static BlockState brightenWithGradient(BlockState rock, List<Tone> custom, double strength, double dither) {
        Tone original = Tone.of(rock);
        int start = 0;
        int size = custom.size();
        if (original != null) {
            double threshold = original.brightness() + 1.0;
            // custom is sorted in ascending order of brightness.
            while (start < size && !(custom.get(start).brightness() > threshold)) {
                start++;
            }
        }
        int eligibleCount = size - start;
        if (eligibleCount <= 0) return rock;
        double t = Math.clamp((strength - 0.15) / 0.80, 0, 1);
        int index = pickDitheredStop(t, eligibleCount, dither);
        return custom.get(start + index).block();
    }

    private static int pickDitheredStop(double t, int count, double dither) {
        if (count <= 1) return 0;
        double pos = t * (count - 1);
        int low = Math.min(count - 1, (int) Math.floor(pos));
        if (low >= count - 1) return count - 1;
        double frac = pos - low;
        return frac > dither ? low + 1 : low;
    }

    private static List<Tone> customTones(List<net.minecraft.resources.ResourceLocation> ids, Role role,
                                          boolean oreCompatibleOnly, boolean descending) {
        if (ids.isEmpty()) return List.of();
        var states = new LinkedHashSet<BlockState>();
        for (var id : ids) {
            BlockState state = RegionalPalette.resolve(id, role);
            if (state != null && (!oreCompatibleOnly || state.is(BlockTags.STONE_ORE_REPLACEABLES))) {
                states.add(state);
            }
        }
        if (states.isEmpty()) return List.of();
        List<Tone> tones = new ArrayList<>(states.size());
        for (BlockState state : states) {
            Tone tone = Tone.of(state);
            tones.add(tone != null ? tone : new Tone(state, 0, 0, 0));
        }
        Comparator<Tone> byBrightness = Comparator.comparingDouble(Tone::brightness);
        tones.sort(descending ? byBrightness.reversed() : byBrightness);
        return List.copyOf(tones);
    }

    private static List<Tone> sequenceTones(RegionalSequence sequence, RegionalPalette palette, boolean oreCompatibleOnly) {
        var states = new LinkedHashSet<BlockState>();
        for (Role role : ROCK_ROLES) {
            var overrides = palette.blocks(role).stream().map(RegionalPalette::resolve).filter(Objects::nonNull).toList();
            var eligible = oreCompatibleOnly
                ? overrides.stream().filter(block -> block.is(BlockTags.STONE_ORE_REPLACEABLES)).toList() : overrides;
            states.addAll(eligible);
            // Beds fall back to their native rock when a role has no override or the override cannot host ores.
            if (eligible.isEmpty() || eligible.size() < overrides.size()) {
                for (RockType type : sequence.defaultRocks(role)) {
                    states.add(GeologicalSurfaceRules.materialFor(type, oreCompatibleOnly));
                }
            }
        }
        List<Tone> tones = new ArrayList<>(states.size());
        for (BlockState state : states) {
            Tone tone = Tone.of(state);
            if (tone != null) {
                tones.add(tone);
            }
        }
        return List.copyOf(tones);
    }

    private static @Nullable Tone darkestOf(List<Tone> tones) {
        Tone darkest = null;
        for (Tone tone : tones) {
            if (darkest == null || tone.brightness() < darkest.brightness()) darkest = tone;
        }
        return darkest;
    }

    private record Tone(BlockState block, int red, int green, int blue) {
        private static @Nullable Tone of(BlockState block) {
            Tone cached = ROCK_TONES.get(block.getBlock());
            if (cached != null) return cached;
            MapColor color = block.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            return color == MapColor.NONE ? null : fromRgb(block, color.col);
        }

        private static Tone fromRgb(BlockState block, int rgb) {
            return new Tone(block, rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255);
        }

        private double brightness() {
            return this.red * 0.2126 + this.green * 0.7152 + this.blue * 0.0722;
        }

        private double distanceTo(double red, double green, double blue) {
            double dr = this.red - red;
            double dg = this.green - green;
            double db = this.blue - blue;
            return dr * dr + dg * dg + db * db;
        }
    }
}

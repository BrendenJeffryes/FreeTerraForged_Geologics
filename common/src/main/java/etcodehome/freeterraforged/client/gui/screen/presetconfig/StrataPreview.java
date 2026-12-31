package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import com.mojang.blaze3d.platform.NativeImage;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.world.worldgen.geology.CreviceShading;
import etcodehome.freeterraforged.world.worldgen.geology.GeologySampler;
import etcodehome.freeterraforged.world.worldgen.geology.LayeredGeology;
import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import etcodehome.freeterraforged.world.worldgen.geology.RockType;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import org.jetbrains.annotations.Nullable;

import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.IdentityHashMap;

final class StrataPreview extends AbstractWidget implements AutoCloseable {
    static final int MIN_ZOOM = 1;
    static final int MAX_ZOOM = 100;
    private static final double MIN_ZOOM_VERTICAL_BLOCKS = 768.0;
    private static final double MAX_ZOOM_VERTICAL_BLOCKS = 48.0;

    static final int IMAGE_WIDTH = 384;
    private static final int IMAGE_HEIGHT = 192;
    private static final int[] SLICE_OFFSETS = {0, 1, -1, 3, -3, 7, -7};
    private static final int SLICE_COUNT = SLICE_OFFSETS.length * 2;

    private final Preset preset;
    private final long seed;
    private final PositionalRandomFactory deepslateRandom;
    private final IntSupplier zoom;
    private final IntSupplier centerY;
    private final IntSupplier slice;
    private final Supplier<@Nullable RegionalSequence> selectedPalette;
    private final DynamicTexture texture;
    private final ResourceLocation textureId;
    private final Block[] samples = new Block[IMAGE_WIDTH * IMAGE_HEIGHT];
    private Frame frame;
    private CrossSection crossSection;

    StrataPreview(Preset preset, long seed, IntSupplier zoom, IntSupplier centerY, IntSupplier slice,
                  int x, int y, int width, int height) {
        this(preset, seed, zoom, centerY, slice, () -> null, x, y, width, height);
    }

    StrataPreview(Preset preset, long seed, IntSupplier zoom, IntSupplier centerY, IntSupplier slice,
                  Supplier<@Nullable RegionalSequence> selectedPalette, int x, int y, int width, int height) {
        super(x, y, width, height, Component.translatable("freeterraforged.gui.strataPreview.title"));
        this.preset = preset;
        this.seed = seed;
        this.deepslateRandom = WorldgenRandom.Algorithm.XOROSHIRO.newInstance(seed).forkPositional()
            .fromHashOf(ResourceLocation.withDefaultNamespace("deepslate")).forkPositional();
        this.zoom = zoom;
        this.centerY = centerY;
        this.slice = slice;
        this.selectedPalette = selectedPalette;
        this.texture = new DynamicTexture(new NativeImage(IMAGE_WIDTH, IMAGE_HEIGHT, false));
        this.textureId = Minecraft.getInstance().getTextureManager().register("freeterraforged-strata-preview", this.texture);
        this.active = false;
    }

    static int verticalBlocksForZoom(int zoomLevel) {
        double t = Math.clamp((zoomLevel - MIN_ZOOM) / (double) (MAX_ZOOM - MIN_ZOOM), 0.0, 1.0);
        return Math.max(16, (int) Math.round(MIN_ZOOM_VERTICAL_BLOCKS
            * Math.pow(MAX_ZOOM_VERTICAL_BLOCKS / MIN_ZOOM_VERTICAL_BLOCKS, t)));
    }

    static int nextSlice(int current) {
        return (current + 1) % SLICE_COUNT;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int x = this.getX();
        int y = this.getY();
        var font = Minecraft.getInstance().font;
        var settings = this.preset.miscellaneous();
        RegionalSequence palette = this.selectedPalette.get();
        graphics.fill(x - 1, y - 1, x + this.width + 1, y + this.height + 1, 0xFF101316);
        if (palette == null && (!settings.strataDecorator || !settings.structuredStrata)) {
            graphics.drawWordWrap(font, Component.translatable("freeterraforged.gui.strataPreview.disabled"),
                x + 6, y + 6, this.width - 12, 0xFFE2E5E7);
            return;
        }

        var world = this.preset.world().properties;
        int minY = -Math.max(0, world.worldDepth);
        int maxY = Math.max(0, world.worldHeight - 1);
        int baseVertical = verticalBlocksForZoom(this.zoom.getAsInt());
        int verticalSpan = Math.min(baseVertical, maxY - minY + 1);
        double aspect = Math.max(0.5, (double) this.width / Math.max(1, this.height));
        int horizontalSpan = Math.max(16, (int) Math.round(baseVertical * aspect));
        int bottom = Math.clamp(this.centerY.getAsInt() - verticalSpan / 2, minY, maxY - verticalSpan + 1);
        Frame current = new Frame(settings.strataRegionSize, world.seaLevel, settings.geologicalTilt,
            settings.geologicalFolding, settings.geology, palette == null && settings.oreCompatibleStoneOnly,
            horizontalSpan, bottom, verticalSpan, this.slice.getAsInt(), minY, maxY, palette);
        if (!current.equals(this.frame)) {
            this.renderSection(current);
            this.frame = current;
        }

        graphics.blit(this.textureId, x, y, this.width, this.height,
            0.0F, 0.0F, IMAGE_WIDTH, IMAGE_HEIGHT, IMAGE_WIDTH, IMAGE_HEIGHT);
        CrossSection section = this.crossSection;
        Component caption = Component.translatable("freeterraforged.gui.strataPreview.coordinates",
            section.alongX() ? "Z" : "X", section.fixed(), current.bottom(), current.bottom() + current.verticalSpan() - 1);
        if (current.oreCompatibleOnly()) {
            caption = Component.translatable("freeterraforged.gui.strataPreview.deepslate", caption);
        }
        if (palette == null) {
            graphics.drawWordWrap(font, caption, x, y + this.height + 5, this.width, 0xFFE2E5E7);
        }
        if (mouseX >= x && mouseX < x + this.width && mouseY >= y && mouseY < y + this.height) {
            int column = (mouseX - x) * IMAGE_WIDTH / this.width;
            int row = (mouseY - y) * IMAGE_HEIGHT / this.height;
            int pixel = row * IMAGE_WIDTH + column;
            Component material = this.samples[pixel].getName();
            graphics.renderTooltip(font, Component.translatable("freeterraforged.gui.strataPreview.sample",
                material, section.x(column, current.span()), current.y(row), section.z(column, current.span())), mouseX, mouseY);
        }
    }

    private void renderSection(Frame frame) {
        StructuredGeology geology = frame.palette() == null ? StructuredGeology.create(this.seed, frame.regionSize(),
            frame.seaLevel(), frame.tilt(), frame.folding(), frame.geology()) : null;
        GeologySampler sampler = geology != null ? geology : LayeredGeology.preview(this.seed, frame.regionSize(),
            frame.seaLevel(), frame.tilt(), frame.folding(), frame.geology(), frame.palette());
        CrossSection section = geology != null ? frame.crossSection() : new CrossSection(true, 0);
        this.crossSection = section;
        NativeImage pixels = this.texture.getPixels();
        boolean hasOreTag = BuiltInRegistries.BLOCK.getTag(BlockTags.STONE_ORE_REPLACEABLES).isPresent();
        var customColors = new IdentityHashMap<Block, Integer>();
        Block[] materials = new Block[RockType.values().length];
        int[] colors = new int[materials.length];
        RockType[] visibleTypes = RockType.values();
        for (RockType type : RockType.values()) {
            if (frame.oreCompatibleOnly()) {
                boolean oreStone = hasOreTag ? GeologicalSurfaceRules.materialFor(type, false).is(BlockTags.STONE_ORE_REPLACEABLES)
                    : type == RockType.STONE || type == RockType.GRANITE || type == RockType.ANDESITE || type == RockType.DIORITE;
                if (!oreStone) visibleTypes[type.ordinal()] = GeologicalSurfaceRules.oreCompatibleProxy(type);
            }
            materials[type.ordinal()] = GeologicalSurfaceRules.materialFor(type, false).getBlock();
            colors[type.ordinal()] = color(type);
        }
        for (int column = 0; column < IMAGE_WIDTH; column++) {
            int x = section.x(column, frame.span());
            int z = section.z(column, frame.span());
            for (int row = 0; row < IMAGE_HEIGHT; row++) {
                int y = frame.y(row);
                int index = row * IMAGE_WIDTH + column;
                // The bundled overworld preserves the vanilla 0–8 deepslate transition in ore mode.
                boolean deep = frame.oreCompatibleOnly() && (y <= 0
                    || (y < 8 && this.deepslateRandom.at(x, y, z).nextFloat() < 1 - y / 8.0));
                var sample = deep ? null : sampler.sample(x, y, z);
                var custom = sample == null ? null : sample.paletteBlock();
                RockType visible = sample == null ? RockType.DEEPSLATE : visibleTypes[sample.type().ordinal()];
                int color;
                if (custom != null && (!frame.oreCompatibleOnly() || (hasOreTag
                    ? custom.is(BlockTags.STONE_ORE_REPLACEABLES)
                    : custom.is(Blocks.STONE) || custom.is(Blocks.GRANITE) || custom.is(Blocks.ANDESITE) || custom.is(Blocks.DIORITE)))) {
                    this.samples[index] = custom.getBlock();
                    color = customColors.computeIfAbsent(custom.getBlock(), block -> {
                        int rgb = CreviceShading.textureRgb(block);
                        return abgr(rgb >= 0 ? rgb : block.defaultBlockState().getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col);
                    });
                } else {
                    this.samples[index] = materials[visible.ordinal()];
                    color = colors[visible.ordinal()];
                }
                pixels.setPixelRGBA(column, row, color);
            }
        }
        this.texture.upload();
    }

    private static int color(RockType type) {
        int rgb = switch (type) {
            case STONE -> 0x7E7E7E;
            case GRANITE -> 0x956756;
            case DIORITE -> 0xBDBCBD;
            case ANDESITE -> 0x888889;
            case CALCITE -> 0xDFE0DD;
            case TUFF -> 0x6C6D67;
            case DRIPSTONE -> 0x866C5D;
            case GRAVEL -> 0x847F7F;
            case PACKED_MUD -> 0x8E6B50;
            case BLACKSTONE -> 0x2A2429;
            case DEEPSLATE -> 0x505053;
            case BASALT -> 0x49494E;
            case SANDSTONE -> 0x866C5D;
            case MUDSTONE -> 0x4D3324;
            case LIMESTONE -> 0x866C5D;
            case GNEISS -> 0x484949;
            case HORNFELS -> 0x505053;
            case MARBLE -> 0xECE4D4;
            case QUARTZITE -> 0xEBE6D9;
            case PALE_SANDSTONE -> 0xBDBCBD;
            case RED_SANDSTONE -> 0x956756;
            case SHALE -> 0x7E7E7E;
            case BLACK_SHALE -> 0x2A2429;
            case CHALK -> 0xDFE0DD;
            case GYPSUM -> 0xECE7DE;
            case AMPHIBOLITE -> 0x505053;
            case FELSIC_GNEISS -> 0x956756;
            case RED_SCORIA -> 0x933E31;
            case PALE_TUFF -> 0xBDBCBD;
            case COASTAL_SANDSTONE -> 0xD9C89D;
            case MARL -> 0xD2B2A1;
            case DARK_SHALE -> 0x505053;
            case CARBONACEOUS_MUDSTONE -> 0x3A2A24;
            case RED_SILTSTONE -> 0x985E44;
            case SILTSTONE -> 0x876B62;
            case GRAY_GNEISS -> 0x575B5B;
            case FELDSPAR_GNEISS -> 0x716D8A;
            case MIGMATITIC_GNEISS -> 0x764656;
            case MICACEOUS_GNEISS -> 0x96586D;
            case DENSE_BASALT -> 0x49484E;
            case GRAY_TUFF -> 0x7E7E7E;
            case ALTERED_TUFF -> 0x4C532A;
            case MESA_SANDSTONE -> 0xBB631D;
            case ORANGE_CLAYSTONE -> 0xA25426;
            case OCHRE_CLAYSTONE -> 0xBA8523;
        };
        return abgr(rgb);
    }

    private static int abgr(int rgb) {
        return 0xFF000000 | ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | (rgb >>> 16);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput narration) {
        this.defaultButtonNarrationText(narration);
    }

    @Override
    public void close() {
        Minecraft.getInstance().getTextureManager().release(this.textureId);
    }

    private record Frame(int regionSize, int seaLevel, float tilt, float folding, GeologySettings geology,
                         boolean oreCompatibleOnly, int span, int bottom, int verticalSpan, int slice, int minY, int maxY,
                         @Nullable RegionalSequence palette) {
        CrossSection crossSection() {
            int section = Math.floorMod(this.slice, SLICE_COUNT);
            int fixed = SLICE_OFFSETS[section / 2] * Math.clamp(this.regionSize / 3, 64, 1024);
            return new CrossSection(section % 2 == 0, fixed);
        }

        int y(int row) {
            return this.bottom + (IMAGE_HEIGHT - 1 - row) * this.verticalSpan / IMAGE_HEIGHT;
        }
    }

    private record CrossSection(boolean alongX, int fixed) {
        int x(int column, int span) {
            return this.alongX ? this.along(column, span) : this.fixed;
        }

        int z(int column, int span) {
            return this.alongX ? this.fixed : this.along(column, span);
        }

        private int along(int column, int span) {
            return column * span / IMAGE_WIDTH - span / 2;
        }
    }
}

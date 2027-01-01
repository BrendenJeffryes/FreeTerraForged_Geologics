package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** Regional spawn weight and optional ordered block overrides for each role. */
public record RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary,
                              List<ResourceLocation> contrast, List<ResourceLocation> shading,
                              List<ResourceLocation> highlights, List<ResourceLocation> stains, int weight) {
    public static final int DEFAULT_WEIGHT = 1;
    public static final int MAX_WEIGHT = 100;
    public static final RegionalPalette DEFAULT = new RegionalPalette(List.of(), List.of(), List.of());
    public static final Codec<RegionalPalette> CODEC = RecordCodecBuilder.create(instance -> instance.group(
        ResourceLocation.CODEC.listOf().optionalFieldOf("primary", List.of()).forGetter(RegionalPalette::primary),
        ResourceLocation.CODEC.listOf().optionalFieldOf("secondary", List.of()).forGetter(RegionalPalette::secondary),
        ResourceLocation.CODEC.listOf().optionalFieldOf("contrast", List.of()).forGetter(RegionalPalette::contrast),
        ResourceLocation.CODEC.listOf().optionalFieldOf("shading", List.of()).forGetter(RegionalPalette::shading),
        ResourceLocation.CODEC.listOf().optionalFieldOf("highlights", List.of()).forGetter(RegionalPalette::highlights),
        ResourceLocation.CODEC.listOf().optionalFieldOf("stains", List.of()).forGetter(RegionalPalette::stains),
        Codec.intRange(0, MAX_WEIGHT).optionalFieldOf("weight", DEFAULT_WEIGHT).forGetter(RegionalPalette::weight)
    ).apply(instance, RegionalPalette::new));

    public enum Role { PRIMARY, SECONDARY, CONTRAST, SHADING, HIGHLIGHT, STAIN }

    public RegionalPalette {
        primary = List.copyOf(primary);
        secondary = List.copyOf(secondary);
        contrast = List.copyOf(contrast);
        shading = List.copyOf(shading);
        highlights = List.copyOf(highlights);
        stains = List.copyOf(stains);
        if (weight < 0 || weight > MAX_WEIGHT) {
            throw new IllegalArgumentException("Regional palette weight must be between 0 and " + MAX_WEIGHT);
        }
    }

    public RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary, List<ResourceLocation> contrast) {
        this(primary, secondary, contrast, List.of(), List.of(), List.of(), DEFAULT_WEIGHT);
    }

    public RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary, List<ResourceLocation> contrast, int weight) {
        this(primary, secondary, contrast, List.of(), List.of(), List.of(), weight);
    }

    public RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary, List<ResourceLocation> contrast,
                           List<ResourceLocation> shading, int weight) {
        this(primary, secondary, contrast, shading, List.of(), List.of(), weight);
    }

    public RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary, List<ResourceLocation> contrast,
                           List<ResourceLocation> shading, List<ResourceLocation> highlights, int weight) {
        this(primary, secondary, contrast, shading, highlights, List.of(), weight);
    }

    public List<ResourceLocation> blocks(Role role) {
        return switch (role) {
            case PRIMARY -> this.primary;
            case SECONDARY -> this.secondary;
            case CONTRAST -> this.contrast;
            case SHADING -> this.shading;
            case HIGHLIGHT -> this.highlights;
            case STAIN -> this.stains;
        };
    }

    public RegionalPalette with(Role role, List<ResourceLocation> blocks) {
        return switch (role) {
            case PRIMARY -> new RegionalPalette(blocks, this.secondary, this.contrast, this.shading, this.highlights, this.stains, this.weight);
            case SECONDARY -> new RegionalPalette(this.primary, blocks, this.contrast, this.shading, this.highlights, this.stains, this.weight);
            case CONTRAST -> new RegionalPalette(this.primary, this.secondary, blocks, this.shading, this.highlights, this.stains, this.weight);
            case SHADING -> new RegionalPalette(this.primary, this.secondary, this.contrast, blocks, this.highlights, this.stains, this.weight);
            case HIGHLIGHT -> new RegionalPalette(this.primary, this.secondary, this.contrast, this.shading, blocks, this.stains, this.weight);
            case STAIN -> new RegionalPalette(this.primary, this.secondary, this.contrast, this.shading, this.highlights, blocks, this.weight);
        };
    }

    public RegionalPalette withWeight(int value) {
        return new RegionalPalette(this.primary, this.secondary, this.contrast, this.shading, this.highlights, this.stains, value);
    }

    public boolean contains(ResourceLocation block) {
        return this.primary.contains(block) || this.secondary.contains(block)
            || this.contrast.contains(block) || this.shading.contains(block)
            || this.highlights.contains(block) || this.stains.contains(block);
    }

    public static @Nullable BlockState resolve(ResourceLocation id) {
        return resolve(id, Role.PRIMARY);
    }

    public static @Nullable BlockState resolve(ResourceLocation id, Role role) {
        if (!BuiltInRegistries.BLOCK.containsKey(id)) return null;
        Block block = BuiltInRegistries.BLOCK.get(id);
        BlockState state = block.defaultBlockState();
        // Keep palette blocks suitable as bulk bedrock and safe to place in the surface pass.
        if (block instanceof FallingBlock || block instanceof EntityBlock
                || state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) < 0
                || !state.getFluidState().isEmpty()) {
            return null;
        }
        if (role == Role.SHADING || role == Role.HIGHLIGHT || role == Role.STAIN) {
            return Block.isShapeFullBlock(state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))
                && !state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() ? state : null;
        }
        return state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) ? state : null;
    }
}

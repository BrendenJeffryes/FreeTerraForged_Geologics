package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Decoration;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.terrain.TerrainType;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Uses finished terrain as input when choosing decorative rock. */
public record TerrainStrata(GeologySampler bedrock, long seed, int seaLevel, Decoration decoration) implements GeologySampler {
    private static final int CLIFF_DEPTH = 48;
    private static final int PALETTE_DEPTH = 12;

    @Override
    public RockSample sample(int x, double y, int z) {
        return this.bedrock.sample(x, y, z);
    }

    @Override
    public RockSample sample(int x, double y, int z, Cell cell, int terrainScale) {
        return this.sample(x, y, z, cell, terrainScale, 0);
    }

    @Override
    public RockSample sample(int x, double y, int z, Cell cell, int terrainScale, float mesaWeight) {
        if (terrainScale <= 0 || !Float.isFinite(cell.height)) {
            return this.bedrock.sample(x, y, z, 0, mesaWeight);
        }
        double surface = (double) cell.height * terrainScale;
        double upper = Math.nextUp(surface + 1);
        double cliffBase = surface - CLIFF_DEPTH;
        float cliffExposure = 0;
        if (this.decoration.cliffAccents() > 0 && Float.isFinite(cell.gradient)) {
            float slope = Math.clamp((cell.gradient - 0.45F) / 0.35F, 0, 1);
            cliffExposure = this.decoration.cliffAccents() * slope * slope * (3 - 2 * slope);
        }
        boolean accent = cliffExposure > 0 && y >= cliffBase && y < upper;
        RockSample rock = this.bedrock.sample(x, y, z, accent ? cliffExposure : 0, mesaWeight);
        if (cliffExposure > 0 && y >= cliffBase) rock = atBoundary(rock, accent ? cliffBase : upper);
        if (this.decoration.terrainPalettes() == 0 || y < surface - PALETTE_DEPTH
            || cell.terrain == null || cell.terrain.isRiver() || cell.terrain.isWetland()) {
            return rock;
        }

        boolean volcanic = cell.terrain.isVolcano();
        boolean coastal = cell.terrain.isCoast() || cell.terrain == TerrainType.ISLAND_BEACH;
        if (!volcanic && !coastal) return rock;

        double patch = Math.clamp(0.45 + LayeredGeology.noise(this.seed + 2617, x / 40.0, z / 40.0), 0, 1);
        double terrainInfluence = volcanic ? Math.clamp(cell.terrainRegionEdge * 4, 0, 1)
            : Math.clamp(1 - Math.abs(surface - this.seaLevel) / 24, 0, 1);
        double thickness = PALETTE_DEPTH * this.decoration.terrainPalettes() * patch * terrainInfluence;
        double base = surface - thickness;
        if (thickness <= 0 || y < base) return rock;
        if (y >= upper) return atBoundary(rock, upper);

        // Limit the palette to a subset of beds so the underlying sequence is visible through it.
        RockType material = switch (rock.type()) {
            case STONE, ANDESITE -> volcanic ? RockType.TUFF : RockType.COASTAL_SANDSTONE;
            case GRANITE, DRIPSTONE, PACKED_MUD, MUDSTONE, LIMESTONE -> volcanic ? RockType.ANDESITE : RockType.COASTAL_SANDSTONE;
            default -> rock.type();
        };
        return atBoundary(material == rock.type() ? rock : new RockSample(material, rock.lowerBoundaryY()), base);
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
        if (topY < bottomY) {
            return;
        }
        if (!(this.bedrock instanceof StructuredGeology structured)) {
            GeologySampler.super.fillColumnSpan(
                x, z, topY, bottomY, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out
            );
            return;
        }
        if (terrainScale <= 0 || !Float.isFinite(cell.height)) {
            structured.fillStructuredSpan(
                x, z, topY, bottomY, 0.0F, mesaWeight, oreCompatibleOnly, fallbackState, out
            );
            return;
        }
        double surface = (double) cell.height * terrainScale;
        boolean hasPaletteOverlay = this.decoration.terrainPalettes() > 0
            && cell.terrain != null
            && !cell.terrain.isRiver()
            && !cell.terrain.isWetland()
            && (cell.terrain.isVolcano() || cell.terrain.isCoast() || cell.terrain == TerrainType.ISLAND_BEACH);
        int curTop = topY;
        if (hasPaletteOverlay) {
            double paletteFloor = surface - PALETTE_DEPTH;
            if ((double) curTop >= paletteFloor) {
                int paletteBottom = LayeredGeology.clampWorldLower(paletteFloor, bottomY, curTop);
                GeologySampler.super.fillColumnSpan(
                    x, z, curTop, paletteBottom, cell, terrainScale, mesaWeight, oreCompatibleOnly, fallbackState, out
                );
                curTop = paletteBottom - 1;
                if (curTop < bottomY) {
                    return;
                }
            }
        }
        float cliffExposure = 0.0F;
        if (this.decoration.cliffAccents() > 0 && Float.isFinite(cell.gradient)) {
            float slope = Math.clamp((cell.gradient - 0.45F) / 0.35F, 0.0F, 1.0F);
            cliffExposure = this.decoration.cliffAccents() * slope * slope * (3.0F - 2.0F * slope);
        }
        if (cliffExposure > 0.0F) {
            double upper = Math.nextUp(surface + 1.0);
            if ((double) curTop >= upper) {
                int aboveBottom = LayeredGeology.clampWorldLower(upper, bottomY, curTop);
                structured.fillStructuredSpan(
                    x, z, curTop, aboveBottom, 0.0F, mesaWeight, oreCompatibleOnly, fallbackState, out
                );
                curTop = aboveBottom - 1;
                if (curTop < bottomY) {
                    return;
                }
            }
            double cliffBase = surface - CLIFF_DEPTH;
            if ((double) curTop >= cliffBase) {
                int accentBottom = LayeredGeology.clampWorldLower(cliffBase, bottomY, curTop);
                structured.fillStructuredSpan(
                    x, z, curTop, accentBottom, cliffExposure, mesaWeight, oreCompatibleOnly, fallbackState, out
                );
                curTop = accentBottom - 1;
                if (curTop < bottomY) {
                    return;
                }
            }
        }
        structured.fillStructuredSpan(
            x, z, curTop, bottomY, 0.0F, mesaWeight, oreCompatibleOnly, fallbackState, out
        );
    }

    private static RockSample atBoundary(RockSample rock, double boundary) {
        return rock.lowerBoundaryY() >= boundary ? rock : rock.withLowerBoundary(boundary);
    }
}

package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import net.minecraft.resources.ResourceLocation;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Controls decorative rock structure. */
public record GeologySettings(boolean unconformities, Layers layers,
                              Decoration decoration, Map<RegionalSequence, RegionalPalette> regionalPalettes,
                              boolean geologicalDistribution) {
    public static final Map<RegionalSequence, RegionalPalette> DEFAULT_REGIONAL_PALETTES = Map.ofEntries(
        Map.entry(RegionalSequence.CARBONATE_SHELF, new RegionalPalette(
            List.of(),
            blocks("diorite", "stone"),
            List.of(),
            blocks("andesite", "cobblestone", "diorite"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.DELTA_PLAIN, new RegionalPalette(
            blocks("stone"),
            blocks("andesite", "tuff"),
            blocks("dripstone_block", "packed_mud", "granite"),
            blocks("cobblestone", "tuff", "deepslate", "mud"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.BANDED_GNEISS, new RegionalPalette(
            blocks("granite"),
            blocks("deepslate", "dripstone_block"),
            blocks("tuff", "packed_mud"),
            blocks("coarse_dirt", "brown_terracotta"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.RED_BEDS, new RegionalPalette(
            List.of(),
            List.of(),
            blocks("terracotta", "deepslate", "red_terracotta"),
            blocks("coarse_dirt", "brown_terracotta"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.MIGMATITE, new RegionalPalette(
            blocks("diorite", "calcite"),
            blocks("blackstone", "basalt"),
            blocks("andesite"),
            blocks("deepslate", "mud", "blackstone"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.BASALT_AND_ASH, new RegionalPalette(
            blocks("tuff", "stone"),
            blocks("basalt", "deepslate"),
            blocks("andesite"),
            blocks("blackstone", "deepslate", "mud"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.VOLCANIC_ARC, new RegionalPalette(
            List.of(),
            List.of(),
            blocks("tuff", "granite"),
            blocks("cobblestone", "tuff", "deepslate", "mud"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.WHITE_STONE, new RegionalPalette(
            List.of(),
            List.of(),
            List.of(),
            blocks("andesite", "cobblestone", "tuff"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.RED_BROWN_STONE, new RegionalPalette(
            blocks("granite", "terracotta"),
            blocks("packed_mud", "dripstone_block"),
            List.of(),
            blocks("coarse_dirt", "brown_terracotta"),
            RegionalPalette.DEFAULT_WEIGHT)),
        Map.entry(RegionalSequence.GRAY_STONE, new RegionalPalette(
            blocks("stone", "andesite"),
            blocks("tuff", "cobblestone"),
            List.of(),
            blocks("cobblestone", "tuff", "deepslate", "mud"),
            RegionalPalette.DEFAULT_WEIGHT))
    );
    public static final GeologySettings DEFAULT = new GeologySettings(true, Layers.DEFAULT,
        Decoration.DEFAULT, DEFAULT_REGIONAL_PALETTES, false);
    public static final GeologySettings DISABLED = new GeologySettings(false, Layers.DEFAULT,
        Decoration.NONE, Map.of(), false);
    private static final String REGIONAL_PALETTE_REQUIRED = "At least one regional palette must have a positive weight";
    static final Codec<Map<RegionalSequence, RegionalPalette>> REGIONAL_PALETTES_CODEC =
        Codec.unboundedMap(Codec.STRING, RegionalPalette.CODEC)
            .flatXmap(GeologySettings::decodePalettes, GeologySettings::encodePalettes);
    public static final Codec<GeologySettings> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.BOOL.optionalFieldOf("unconformities", DEFAULT.unconformities).forGetter(GeologySettings::unconformities),
        Layers.CODEC.optionalFieldOf("layers", Layers.DEFAULT).forGetter(GeologySettings::layers),
        Decoration.CODEC.optionalFieldOf("decoration", Decoration.DEFAULT).forGetter(GeologySettings::decoration),
        REGIONAL_PALETTES_CODEC.optionalFieldOf("regionalPalettes", DEFAULT_REGIONAL_PALETTES)
            .forGetter(GeologySettings::regionalPalettes),
        Codec.BOOL.optionalFieldOf("geologicalDistribution", DEFAULT.geologicalDistribution)
            .forGetter(GeologySettings::geologicalDistribution)
    ).apply(i, GeologySettings::new));

    private static List<ResourceLocation> blocks(String... names) {
        return List.of(names).stream().map(ResourceLocation::withDefaultNamespace).toList();
    }

    public static RegionalPalette defaultRegionalPalette(RegionalSequence sequence) {
        return DEFAULT_REGIONAL_PALETTES.getOrDefault(sequence, RegionalPalette.DEFAULT);
    }

    public GeologySettings {
        Objects.requireNonNull(layers, "layers");
        Objects.requireNonNull(decoration, "decoration");
        regionalPalettes = Map.copyOf(regionalPalettes);
        if (!RegionalSequence.hasRegionalPalette(regionalPalettes, null)) {
            throw new IllegalArgumentException(REGIONAL_PALETTE_REQUIRED);
        }
    }

    private static DataResult<Map<RegionalSequence, RegionalPalette>> decodePalettes(Map<String, RegionalPalette> raw) {
        var decoded = new EnumMap<RegionalSequence, RegionalPalette>(RegionalSequence.class);
        for (var entry : raw.entrySet()) {
            var sequence = RegionalSequence.bySerializedName(entry.getKey());
            if (sequence != null) {
                decoded.put(sequence, entry.getValue());
            }
        }
        return RegionalSequence.hasRegionalPalette(decoded, null)
            ? DataResult.success(Map.copyOf(decoded)) : DataResult.error(() -> REGIONAL_PALETTE_REQUIRED);
    }

    private static DataResult<Map<String, RegionalPalette>> encodePalettes(Map<RegionalSequence, RegionalPalette> palettes) {
        if (!RegionalSequence.hasRegionalPalette(palettes, null)) {
            return DataResult.error(() -> REGIONAL_PALETTE_REQUIRED);
        }
        var encoded = new LinkedHashMap<String, RegionalPalette>();
        for (var entry : palettes.entrySet()) {
            encoded.put(entry.getKey().getSerializedName(), entry.getValue());
        }
        return DataResult.success(encoded);
    }

    public GeologySettings(boolean unconformities, Layers layers, Decoration decoration,
                           Map<RegionalSequence, RegionalPalette> regionalPalettes) {
        this(unconformities, layers, decoration, regionalPalettes, false);
    }

    public GeologySettings(boolean unconformities) {
        this(unconformities, Layers.DEFAULT);
    }

    public GeologySettings(boolean unconformities, Layers layers) {
        this(unconformities, layers, Decoration.DEFAULT);
    }

    public GeologySettings(boolean unconformities, Layers layers, Decoration decoration) {
        this(unconformities, layers, decoration, Map.of(), false);
    }

    public GeologySettings withRegionalPalette(RegionalSequence sequence, RegionalPalette palette) {
        var palettes = new EnumMap<RegionalSequence, RegionalPalette>(RegionalSequence.class);
        palettes.putAll(this.regionalPalettes);
        if (palette.equals(RegionalPalette.DEFAULT)) {
            palettes.remove(sequence);
        } else {
            palettes.put(sequence, palette);
        }
        return new GeologySettings(this.unconformities, this.layers, this.decoration, palettes, this.geologicalDistribution);
    }

    public GeologySettings withUnconformities(boolean value) {
        return new GeologySettings(value, layers, decoration, this.regionalPalettes, this.geologicalDistribution);
    }

    public GeologySettings withLayers(Layers value) {
        return new GeologySettings(unconformities, value, decoration, this.regionalPalettes, this.geologicalDistribution);
    }

    public GeologySettings withDecoration(Decoration value) {
        return new GeologySettings(unconformities, layers, value, this.regionalPalettes, this.geologicalDistribution);
    }

    public GeologySettings withGeologicalDistribution(boolean value) {
        return new GeologySettings(unconformities, layers, decoration, this.regionalPalettes, value);
    }

    /** Zero disables each enhancement. */
    public record Decoration(float cliffAccents, float regionalBeds, float terrainPalettes, Outcrops outcrops) {
        public static final Decoration NONE = new Decoration(0, 0, 0, Outcrops.NONE);
        public static final Decoration DEFAULT = new Decoration(1.0F, 0, 0, Outcrops.DEFAULT);
        public static final Codec<Decoration> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.floatRange(0, 1).optionalFieldOf("cliffAccents", DEFAULT.cliffAccents).forGetter(Decoration::cliffAccents),
            Codec.floatRange(0, 1).optionalFieldOf("regionalBeds", DEFAULT.regionalBeds).forGetter(Decoration::regionalBeds),
            Codec.floatRange(0, 1).optionalFieldOf("terrainPalettes", DEFAULT.terrainPalettes).forGetter(Decoration::terrainPalettes),
            Outcrops.CODEC.optionalFieldOf("outcrops", Outcrops.DEFAULT).forGetter(Decoration::outcrops)
        ).apply(i, Decoration::new));

        public Decoration {
            checkRange("cliff accents", cliffAccents);
            checkRange("regional beds", regionalBeds);
            checkRange("terrain palettes", terrainPalettes);
            Objects.requireNonNull(outcrops, "outcrops");
        }

        public Decoration(float cliffAccents, float regionalBeds, float terrainPalettes) {
            this(cliffAccents, regionalBeds, terrainPalettes, Outcrops.DEFAULT);
        }

        private static void checkRange(String setting, float value) {
            if (!Float.isFinite(value) || value < 0 || value > 1) {
                throw new IllegalArgumentException("Invalid " + setting + ": " + value);
            }
        }

        public Decoration withCliffAccents(float value) {
            return new Decoration(value, regionalBeds, terrainPalettes, outcrops);
        }

        public Decoration withRegionalBeds(float value) {
            return new Decoration(cliffAccents, value, terrainPalettes, outcrops);
        }

        public Decoration withTerrainPalettes(float value) {
            return new Decoration(cliffAccents, regionalBeds, value, outcrops);
        }

        public Decoration withOutcrops(Outcrops value) {
            return new Decoration(cliffAccents, regionalBeds, terrainPalettes, value);
        }
    }

    public record Outcrops(float creviceShading, float mineralStains) {
        public static final Outcrops NONE = new Outcrops(0F, 0F);
        public static final Outcrops DEFAULT = NONE;
        public static final Codec<Outcrops> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.floatRange(0, 1).optionalFieldOf("creviceShading", DEFAULT.creviceShading).forGetter(Outcrops::creviceShading),
            Codec.floatRange(0, 1).optionalFieldOf("mineralStains", DEFAULT.mineralStains).forGetter(Outcrops::mineralStains)
        ).apply(i, Outcrops::new));

        public Outcrops {
            if (!Float.isFinite(creviceShading) || creviceShading < 0 || creviceShading > 1) {
                throw new IllegalArgumentException("Invalid crevice shading: " + creviceShading);
            }
            if (!Float.isFinite(mineralStains) || mineralStains < 0 || mineralStains > 1) {
                throw new IllegalArgumentException("Invalid mineral stains: " + mineralStains);
            }
        }

        public Outcrops(float creviceShading) {
            this(creviceShading, 0F);
        }

        public boolean enabled() {
            return creviceShading > 0 || mineralStains > 0;
        }

        public Outcrops withCreviceShading(float value) {
            return new Outcrops(value, this.mineralStains);
        }

        public Outcrops withMineralStains(float value) {
            return new Outcrops(this.creviceShading, value);
        }
    }

    /** Thicknesses are in blocks, except for the scale applied to all host beds. */
    public record Layers(float bedThicknessScale, float contrastFrequency, float contrastThickness,
                         float gravelThickness, float lensThickness) {
        public static final float MIN_BED_SCALE = 0.5F;
        public static final float MAX_BED_SCALE = 3.0F;
        public static final float MAX_CONTRAST_THICKNESS = 6.0F;
        public static final float MAX_GRAVEL_THICKNESS = 4.0F;
        public static final float MAX_LENS_THICKNESS = 6.0F;
        public static final Layers DEFAULT = new Layers(0.79F, 0.6554878F, 2.9884977F, 1.0F, 2.0522344F);
        public static final Codec<Layers> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.floatRange(MIN_BED_SCALE, MAX_BED_SCALE).optionalFieldOf("bedThicknessScale", DEFAULT.bedThicknessScale).forGetter(Layers::bedThicknessScale),
            Codec.floatRange(0, 1).optionalFieldOf("contrastFrequency", DEFAULT.contrastFrequency).forGetter(Layers::contrastFrequency),
            Codec.floatRange(0, MAX_CONTRAST_THICKNESS).optionalFieldOf("contrastThickness", DEFAULT.contrastThickness).forGetter(Layers::contrastThickness),
            Codec.floatRange(0, MAX_GRAVEL_THICKNESS).optionalFieldOf("gravelThickness", DEFAULT.gravelThickness).forGetter(Layers::gravelThickness),
            Codec.floatRange(0, MAX_LENS_THICKNESS).optionalFieldOf("lensThickness", DEFAULT.lensThickness).forGetter(Layers::lensThickness)
        ).apply(i, Layers::new));

        public Layers {
            checkRange(bedThicknessScale, MIN_BED_SCALE, MAX_BED_SCALE, "bed thickness scale");
            checkRange(contrastFrequency, 0, 1, "contrast frequency");
            checkRange(contrastThickness, 0, MAX_CONTRAST_THICKNESS, "contrast thickness");
            checkRange(gravelThickness, 0, MAX_GRAVEL_THICKNESS, "gravel thickness");
            checkRange(lensThickness, 0, MAX_LENS_THICKNESS, "lens thickness");
        }

        private static void checkRange(float value, float min, float max, String name) {
            if (!Float.isFinite(value) || value < min || value > max) {
                throw new IllegalArgumentException("Invalid geological " + name + ": " + value);
            }
        }

        public Layers withBedThicknessScale(float value) {
            return new Layers(value, contrastFrequency, contrastThickness, gravelThickness, lensThickness);
        }

        public Layers withContrastFrequency(float value) {
            return new Layers(bedThicknessScale, value, contrastThickness, gravelThickness, lensThickness);
        }

        public Layers withContrastThickness(float value) {
            return new Layers(bedThicknessScale, contrastFrequency, value, gravelThickness, lensThickness);
        }

        public Layers withGravelThickness(float value) {
            return new Layers(bedThicknessScale, contrastFrequency, contrastThickness, value, lensThickness);
        }

        public Layers withLensThickness(float value) {
            return new Layers(bedThicknessScale, contrastFrequency, contrastThickness, gravelThickness, value);
        }
    }
}

package etcodehome.freeterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

class MiscellaneousSettingsTest {
    @Test
    void geologicalStructuresSurviveCopyAndJsonAndValidateTheirRanges() {
        var settings = MiscellaneousSettings.makeDefault();
        settings.geology = new GeologySettings(true);
        var copy = settings.copy();
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow().getAsJsonObject();
        assertEquals(settings.geology, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology);
        settings.geology = GeologySettings.DISABLED;
        assertTrue(copy.geology.unconformities());
        assertFalse(copy.geology.geologicalDistribution());
        assertEquals(new GeologySettings(false), copy.geology.withUnconformities(false));
        var geoDist = copy.geology.withGeologicalDistribution(true);
        assertTrue(geoDist.geologicalDistribution());
        var geoDistJson = GeologySettings.CODEC.encodeStart(JsonOps.INSTANCE, geoDist).getOrThrow();
        assertEquals(geoDist, GeologySettings.CODEC.parse(JsonOps.INSTANCE, geoDistJson).getOrThrow());
        // Legacy faultThrow fields from older presets are ignored cleanly on decode.
        var geologyJson = json.getAsJsonObject("geology");
        assertFalse(geologyJson.has("faultThrow"));
        geologyJson.addProperty("faultThrow", 64.0F);
        assertEquals(copy.geology, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology);
        json.remove("geology");
        assertEquals(GeologySettings.DEFAULT, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology);
    }

    @Test
    void layerControlsSurvivePresetCopyAndOlderJsonUsesOriginalLayering() {
        var settings = MiscellaneousSettings.makeDefault();
        var layers = new GeologySettings.Layers(1.75F, 0.6F, 4.5F, 3.5F, 0.5F);
        settings.geology = settings.geology.withLayers(layers);
        var copy = settings.copy();
        assertEquals(layers, copy.geology.layers());
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow().getAsJsonObject();
        assertEquals(layers, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.layers());
        json.getAsJsonObject("geology").remove("layers");
        assertEquals(GeologySettings.Layers.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.layers());
    }

    @Test
    void legacyIgneousFieldsAreIgnoredAndNotSerialized() {
        var preset = Presets.makeFTFDefault();
        preset.miscellaneous().geology = preset.miscellaneous().geology.withUnconformities(false);
        var copy = preset.miscellaneous().copy();

        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow().getAsJsonObject();
        var geologyJson = json.getAsJsonObject("geology");
        assertFalse(geologyJson.has("intrusions"));
        assertFalse(geologyJson.has("igneous"));
        geologyJson.addProperty("intrusions", true);
        var legacyIgneous = new com.google.gson.JsonObject();
        legacyIgneous.addProperty("plutons", true);
        legacyIgneous.addProperty("diapirs", true);
        legacyIgneous.addProperty("sills", true);
        legacyIgneous.addProperty("regionalHistory", true);
        geologyJson.add("igneous", legacyIgneous);
        assertEquals(copy.geology, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology);

        var snapshot = EffectivePresetSnapshot.create(preset);
        var snapshotGeology = snapshot.getAsJsonObject("miscellaneous").getAsJsonObject("geology");
        assertFalse(snapshotGeology.has("intrusions"));
        assertFalse(snapshotGeology.has("igneous"));
        snapshotGeology.addProperty("intrusions", true);
        snapshotGeology.add("igneous", legacyIgneous);
        assertEquals(copy.geology, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot).getOrThrow().miscellaneous().geology);
    }

    @Test
    void decorationControlsSurviveCopyAndSerializationAndShadingDefaultsToZero() {
        var preset = Presets.makeFTFDefault();
        var settings = preset.miscellaneous();
        assertEquals(0, settings.geology.decoration().outcrops().creviceShading());
        assertEquals(0, settings.geology.decoration().outcrops().mineralStains());
        var decoration = GeologySettings.Decoration.DEFAULT.withCliffAccents(0.75F).withRegionalBeds(1)
            .withTerrainPalettes(0.4F).withOutcrops(new GeologySettings.Outcrops(0.8F, 0.65F));
        settings.geology = settings.geology.withDecoration(decoration);
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, settings.copy()).getOrThrow().getAsJsonObject();
        var decorationJson = json.getAsJsonObject("geology").getAsJsonObject("decoration");
        var outcropsJson = decorationJson.getAsJsonObject("outcrops");
        assertFalse(decorationJson.has("mesaDepth"));
        assertFalse(outcropsJson.has("weathering"));
        assertFalse(outcropsJson.has("partings"));
        assertFalse(outcropsJson.has("crossBedding"));
        decorationJson.addProperty("mesaDepth", 24);
        outcropsJson.addProperty("weathering", 1.0F);
        outcropsJson.addProperty("partings", 0.5F);
        outcropsJson.addProperty("crossBedding", 1);
        assertEquals(decoration, MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration());

        var snapshot = EffectivePresetSnapshot.create(preset);
        var snapshotDecoration = snapshot.getAsJsonObject("miscellaneous").getAsJsonObject("geology")
            .getAsJsonObject("decoration");
        var snapshotOutcrops = snapshotDecoration.getAsJsonObject("outcrops");
        assertFalse(snapshotDecoration.has("mesaDepth"));
        assertFalse(snapshotOutcrops.has("weathering"));
        assertFalse(snapshotOutcrops.has("partings"));
        assertFalse(snapshotOutcrops.has("crossBedding"));
        snapshotDecoration.addProperty("mesaDepth", 24);
        snapshotOutcrops.addProperty("weathering", 1.0F);
        snapshotOutcrops.addProperty("partings", 0.5F);
        snapshotOutcrops.addProperty("crossBedding", 1);
        assertEquals(decoration, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshot)
            .getOrThrow().miscellaneous().geology.decoration());
        outcropsJson.remove("creviceShading");
        outcropsJson.addProperty("cliffWeathering", 0.5F);
        var decodedOutcrops = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration().outcrops();
        assertEquals(0, decodedOutcrops.creviceShading());
        decorationJson.remove("outcrops");
        assertEquals(GeologySettings.Outcrops.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration().outcrops());
        json.getAsJsonObject("geology").remove("decoration");
        assertEquals(GeologySettings.Decoration.DEFAULT,
            MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().geology.decoration());
        assertThrows(IllegalArgumentException.class, () -> decoration.withCliffAccents(Float.NaN));
    }

    @Test
    void oreRestrictionAndBedDeformationSurviveCopyAndSerialization() {
        var settings = MiscellaneousSettings.makeDefault();
        settings.oreCompatibleStoneOnly = true;
        settings.snowCoversSmallPlants = false;
        settings.structuredStrata = false;
        settings.geologicalTilt = 1.0F;
        settings.geologicalFolding = 1.5F;
        var copy = settings.copy();
        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow();
        var decoded = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertTrue(decoded.oreCompatibleStoneOnly);
        assertFalse(decoded.snowCoversSmallPlants);
        assertFalse(decoded.structuredStrata);
        assertEquals(1.0F, decoded.geologicalTilt);
        assertEquals(1.5F, decoded.geologicalFolding);
    }

    @Test
    void legacyPresetFieldsGetTheNewStrataDefaultsWithShadingOff() {
        var defaults = MiscellaneousSettings.makeDefault();
        assertEquals(765, defaults.strataRegionSize);
        assertFalse(defaults.oreCompatibleStoneOnly);
        assertTrue(defaults.structuredStrata);
        assertEquals(0.0F, defaults.geology.decoration().outcrops().creviceShading());
        assertFalse(defaults.geology.decoration().outcrops().enabled());
        assertEquals(1.0F, defaults.geology.decoration().cliffAccents());
        assertEquals(GeologySettings.DEFAULT_REGIONAL_PALETTES, defaults.geology.regionalPalettes());

        var json = MiscellaneousSettings.CODEC.encodeStart(JsonOps.INSTANCE, defaults).getOrThrow().getAsJsonObject();
        assertFalse(json.has("structuredStrata"));
        var decoded = MiscellaneousSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertTrue(decoded.structuredStrata);
        assertEquals(0.19210085F, decoded.geologicalTilt);
        assertEquals(1.2938946F, decoded.geologicalFolding);
        assertEquals(GeologySettings.DEFAULT, decoded.geology);
    }
}

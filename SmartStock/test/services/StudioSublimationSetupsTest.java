package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.SublimationSurface;
import publishing.SublimationModel;
import publishing.SublimationSurface.Point;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StudioSublimationSetupsTest {
    @TempDir Path directory;

    @Test void modelRoundTripsThroughStoreBackupAndOldClientsPreserveIt() throws Exception {
        var source = new StudioSublimationSetups(directory.resolve("source"));
        var outline = List.of(new Point(0, 0), new Point(1, 0), new Point(1, 1), new Point(0, 1));
        var model = new SublimationModel(SublimationModel.Shape.PANEL, 100, 80, 5, "#ffffff",
                outline, List.of(), List.of(), false);
        var saved = source.save(2, 500, 345L, new LanApiClient.SublimationSetup(0, List.of(), Map.of(), model));
        assertEquals(saved, source.save(2, 500, 345L, new LanApiClient.SublimationSetup(0, List.of(), Map.of())));
        var archive = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(archive)) {
            source.exportTo(zip);
        }
        var files = new java.util.HashMap<String, byte[]>();
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive.toByteArray()))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
                files.put(entry.getName(), zip.readAllBytes());
        }
        var restored = new StudioSublimationSetups(directory.resolve("restored"));
        restored.restoreFrom(StudioSublimationSetups.validateBackup(files));
        assertEquals(saved, restored.read(2, 500, 345L));
        assertThrows(java.io.IOException.class, () -> StudioSublimationSetups.validateBackup(Map.of(
                "studio-sublimation/store-2/../../elsewhere.json", new byte[0])));
    }

    @Test void taperedWrapRequiresPhysicalRegistrationBeforeVerification() {
        var outline = List.of(new Point(0, 0), new Point(1, 0), new Point(1, 1), new Point(0, 1));
        var surface = new SublimationSurface("wrap", "Wrap", SublimationSurface.Kind.TAPERED_WRAP, 205, 80,
                3, true, outline, outline, List.of(), List.of(), true);
        var rings = List.of(new SublimationModel.Ring(0, 28), new SublimationModel.Ring(40, 38),
                new SublimationModel.Ring(100, 38));
        var wrap = new SublimationModel.Placement("wrap", SublimationModel.Face.WRAP, 0, 10, 0, 300);
        var model = new SublimationModel(SublimationModel.Shape.ROUND, 76, 100, 76, "#eeeeee",
                List.of(), rings, List.of(wrap), true);
        assertThrows(IllegalArgumentException.class, () -> model.validate(List.of(surface)));
        var calibrated = new SublimationModel.Placement("wrap", SublimationModel.Face.WRAP, 0, 10, 0, 300, List.of(
                new SublimationModel.UvRow(10, List.of(new Point(.1, .75), new Point(.9, .75))),
                new SublimationModel.UvRow(90, List.of(new Point(0, .25), new Point(1, .25)))));
        var updated = new SublimationModel(SublimationModel.Shape.ROUND, 76, 100, 76, "#eeeeee",
                List.of(), rings, List.of(calibrated), true);
        assertDoesNotThrow(() -> updated.validate(List.of(surface)));
    }

    @Test void setupRevisionsRejectStaleChangesAndKeepVariantsAndStoresSeparate() throws Exception {
        var store = new StudioSublimationSetups(directory);
        var outline = List.of(new Point(0, 0), new Point(1, 0), new Point(1, 1), new Point(0, 1));
        var safe = List.of(new Point(.1, .1), new Point(.9, .1), new Point(.9, .9), new Point(.1, .9));
        var face = new SublimationSurface("face", "Face", SublimationSurface.Kind.FLAT, 100, 80, 3, true,
                outline, safe, List.of(), List.of(), false);
        var request = new LanApiClient.SublimationSetup(0, List.of(face), Map.of());
        var saved = store.save(1, 11, 42L, request);
        assertEquals(1, saved.revision());
        assertEquals(saved, store.save(1, 11, 42L, request));
        assertEquals(saved, new StudioSublimationSetups(directory).read(1, 11, 42L));
        assertEquals(0, store.read(2, 11, 42L).revision());
        assertEquals(0, store.read(1, 11, 43L).revision());
        assertEquals(0, store.read(1, 11, null).revision());
        assertThrows(StudioSublimationSetups.Conflict.class, () ->
                store.save(1, 11, 42L, new LanApiClient.SublimationSetup(0, List.of(), Map.of())));
        var uncalibrated = new SublimationSurface("face", "Face", SublimationSurface.Kind.FLAT, 100, 80, 3, true,
                outline, safe, List.of(), List.of(), true);
        assertThrows(IllegalArgumentException.class, () ->
                store.save(1, 11, 42L, new LanApiClient.SublimationSetup(1, List.of(uncalibrated), Map.of())));
        assertEquals(saved, store.read(1, 11, 42L));
    }
}

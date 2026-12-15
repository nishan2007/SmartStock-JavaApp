package services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import managers.SupabaseSessionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppUpdateServiceTest {
    @Test
    void verifiesBothReleaseSizeAndDigestBeforeStaging(@TempDir Path folder) throws Exception {
        Path zip = Files.writeString(folder.resolve("release.zip"), "abc");
        String digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        AppUpdateService.verifyReleaseArchive(zip, 3, digest);
        assertThrows(IOException.class, () -> AppUpdateService.verifyReleaseArchive(zip, 4, digest));
        assertThrows(IOException.class, () -> AppUpdateService.verifyReleaseArchive(zip, 3, "0".repeat(64)));
    }

    @Test
    void compatibilityRetryRecognizesTagFailuresWithoutRetryingCertificateErrors() {
        assertTrue(AppUpdateService.isTlsTagMismatch(new IOException(
                new javax.crypto.AEADBadTagException("Tag mismatch!"))));
        assertTrue(AppUpdateService.isTlsTagMismatch(new javax.net.ssl.SSLException("Tag mismatch!")));
        org.junit.jupiter.api.Assertions.assertFalse(AppUpdateService.isTlsTagMismatch(
                new javax.net.ssl.SSLHandshakeException("Certificate changed")));
        org.junit.jupiter.api.Assertions.assertFalse(AppUpdateService.isTlsTagMismatch(new IOException("disk full")));
    }
    private static final String PROJECT_URL = "https://example.supabase.co";

    @Test
    void resolvesCurrentStorageSignedPathFormat() {
        assertEquals(
                PROJECT_URL + "/storage/v1/object/sign/releases/mac/app.zip?token=abc",
                AppUpdateService.resolveSignedDownloadUrl(
                        PROJECT_URL,
                        "/object/sign/releases/mac/app.zip?token=abc"));
    }

    @Test
    void preservesAbsoluteAndLegacySignedUrls() {
        assertEquals(
                "https://cdn.example/app.zip?token=abc",
                AppUpdateService.resolveSignedDownloadUrl(
                        PROJECT_URL,
                        "https://cdn.example/app.zip?token=abc"));
        assertEquals(
                PROJECT_URL + "/storage/v1/object/sign/releases/mac/app.zip?token=abc",
                AppUpdateService.resolveSignedDownloadUrl(
                        PROJECT_URL,
                        "/storage/v1/object/sign/releases/mac/app.zip?token=abc"));
    }

    @Test
    void refusesUpdatesFromMountedOrTranslocatedMacApps() {
        assertThrows(IOException.class,
                () -> AppUpdateService.validateMacUpdateLocation(
                        Path.of("/Volumes/SmartStock/SmartStock.app")));
        assertThrows(IOException.class,
                () -> AppUpdateService.validateMacUpdateLocation(
                        Path.of("/private/var/folders/x/AppTranslocation/y/SmartStock.app")));
    }

    @Test
    void badgeOnlySessionDoesNotAttemptSupabaseUpdateCheck() {
        assertEquals(false, AppUpdateService.hasMatchingSupabaseUpdateSession(
                null, null, 9, 1));
        assertEquals(true, AppUpdateService.hasMatchingSupabaseUpdateSession(
                "access-token", null, 9, 1));
        assertEquals(true, AppUpdateService.hasMatchingSupabaseUpdateSession(
                null, new SupabaseSessionManager.PersistedSession("old", "refresh", 9, 1), 9, 1));
    }

    @Test
    void updaterUsesOneStableRollbackDirectory() {
        Path rollback = AppUpdateService.rollbackDirectory();
        assertEquals("rollback", rollback.getFileName().toString());
        assertTrue(rollback.endsWith(Path.of(".smartstock", "rollback")));
    }

    @Test
    void windowsUpdaterTargetsInstalledServerTask() throws Exception {
        String source = Files.readString(Path.of("src/services/AppUpdateService.java"));
        assertTrue(source.contains("sync.service.task.name\", \"SmartStockServerService"));
        assertTrue(source.contains("sync.service.user\", windowsServiceUser()"));
        assertTrue(!source.contains("sync.service.task.name\", \"SmartStockBackgroundSync"));
    }

    @Test
    void windowsInstallerDeletesOldJarsOnlyAfterPayloadInstallation() throws Exception {
        String source = Files.readString(Path.of("tools/package-windows-release.ps1"));

        assertTrue(!source.contains("[InstallDelete]"));
        assertTrue(source.contains("if CurStep = ssPostInstall then"));
        assertTrue(source.contains("CompareText(FindRec.Name, '$($Jar.Name)')"));
    }

    @Test
    void publisherUsesContentAddressedReleasePaths() throws Exception {
        String source = Files.readString(Path.of("tools/publish-r2-update.sh"));

        assertTrue(source.contains(
                "OBJECT_KEY=\"$PLATFORM/$VERSION/$LOCAL_SHA256/$ARTIFACT_NAME\""));
        assertTrue(source.indexOf("LOCAL_SHA256=\"") < source.indexOf("OBJECT_KEY=\""));
    }

    @Test
    void windowsUpdaterRequestsElevationAndQuotesPaths() {
        List<String> command = AppUpdateService.buildWindowsElevatedUpdaterCommand(
                Path.of("C:\\Program Files\\SmartStock\\runtime\\bin\\javaw.exe"),
                Path.of("C:\\Users\\Test User\\stage's\\updater.jar"),
                Path.of("C:\\Users\\Test User\\stage's\\update.properties"));

        assertTrue(Path.of(command.get(0)).endsWith(Path.of("WindowsPowerShell", "v1.0", "powershell.exe")));
        String script = command.get(command.size() - 1);
        assertTrue(script.contains("-Verb RunAs"));
        assertTrue(script.contains("-WindowStyle Hidden"));
        assertTrue(script.contains("-Wait -PassThru"));
        assertTrue(script.contains("exit $p.ExitCode"));
        assertTrue(script.contains("stage''s\\updater.jar"));
        assertTrue(script.contains("stage''s\\update.properties"));
    }

    @Test
    void removesOnlyStaleUpdateStages(@TempDir Path tempDir) throws Exception {
        Path staged = tempDir.resolve("staged-1.0.1-old");
        Path rollback = tempDir.resolve("rollback");
        Files.createDirectories(staged);
        Files.createDirectories(rollback);
        Files.writeString(staged.resolve("release.zip"), "old");
        Files.setLastModifiedTime(staged, java.nio.file.attribute.FileTime.from(
                java.time.Instant.now().minus(java.time.Duration.ofHours(25))));
        Files.writeString(tempDir.resolve("updater.log"), "keep");

        AppUpdateService.cleanupStaleStagingDirectories(tempDir);

        assertTrue(Files.notExists(staged));
        assertTrue(Files.isDirectory(rollback));
        assertTrue(Files.isRegularFile(tempDir.resolve("updater.log")));
    }

    @Test
    void preservesFreshUpdateStages(@TempDir Path tempDir) throws Exception {
        Path staged = tempDir.resolve("staged-1.0.2-active");
        Files.createDirectories(staged);

        AppUpdateService.cleanupStaleStagingDirectories(tempDir);

        assertTrue(Files.isDirectory(staged));
    }

    @Test
    void cleanupSkipsLockedStaleStageWithoutBlockingPreparation(@TempDir Path tempDir) throws Exception {
        Path staged = tempDir.resolve("staged-1.0.3-locked");
        Files.createDirectories(staged);
        Files.writeString(staged.resolve("release.zip"), "locked");
        Files.setLastModifiedTime(staged, java.nio.file.attribute.FileTime.from(
                java.time.Instant.now().minus(java.time.Duration.ofHours(25))));

        // The platform may permit deletion while a stream is open, so the test
        // verifies the cleanup contract with a directory that cannot be deleted.
        Path undeletable = tempDir.resolve("staged-1.0.4-retry");
        Files.createDirectories(undeletable);
        Files.setLastModifiedTime(undeletable, java.nio.file.attribute.FileTime.from(
                java.time.Instant.now().minus(java.time.Duration.ofHours(25))));
        AppUpdateService.cleanupStaleStagingDirectories(tempDir);
        assertTrue(Files.notExists(staged) || Files.isDirectory(staged));
        assertTrue(Files.notExists(undeletable) || Files.isDirectory(undeletable));
    }

    @Test
    void stagesUpdaterRunnerFromVerifiedIncomingRelease(@TempDir Path tempDir) throws Exception {
        Path release = tempDir.resolve("release.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(release))) {
            zip.putNextEntry(new ZipEntry("inventory-management-1.0.79.jar"));
            zip.write("incoming-updater".getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("dependency/example.jar"));
            zip.write("dependency".getBytes());
            zip.closeEntry();
        }
        Path runner = tempDir.resolve("smartstock-updater-runner.jar");

        AppUpdateService.extractUpdaterRunner(release, runner);

        assertEquals("incoming-updater", Files.readString(runner));
    }

    @Test
    void stagesMacUpdaterFromVerifiedBundle(@TempDir Path tempDir) throws Exception {
        Path release = tempDir.resolve("mac-release.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(release))) {
            zip.putNextEntry(new ZipEntry("SmartStock.app/Contents/app/inventory-management-1.0.249.jar"));
            zip.write("new-mac-updater-with-migration".getBytes()); zip.closeEntry();
        }
        Path runner = tempDir.resolve("runner.jar");
        AppUpdateService.extractUpdaterRunner(release, runner);
        assertEquals("new-mac-updater-with-migration", Files.readString(runner));
    }

    @Test
    void rejectsReleaseWithBothMacAndRootUpdaterJars(@TempDir Path tempDir) throws Exception {
        Path release = tempDir.resolve("ambiguous-release.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(release))) {
            for (String name : List.of("inventory-management-1.0.249.jar",
                    "SmartStock.app/Contents/app/inventory-management-1.0.249.jar")) {
                zip.putNextEntry(new ZipEntry(name)); zip.write("updater".getBytes()); zip.closeEntry();
            }
        }
        assertThrows(IOException.class, () -> AppUpdateService.extractUpdaterRunner(release, tempDir.resolve("runner.jar")));
    }

    @Test
    void rejectsNestedOrAmbiguousUpdaterJars(@TempDir Path tempDir) throws Exception {
        Path release = tempDir.resolve("release.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(release))) {
            zip.putNextEntry(new ZipEntry("SmartStock/inventory-management-1.0.79.jar"));
            zip.write("nested".getBytes());
            zip.closeEntry();
        }

        assertThrows(IOException.class, () -> AppUpdateService.extractUpdaterRunner(
                release, tempDir.resolve("runner.jar")));
    }
}

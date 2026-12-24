package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationLargeFiles;
import publishing.StudioDriveIdentity;
import services.LanApiClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.UUID;

final class SublimationItemTemplates {
    @FunctionalInterface
    interface Locator { Destination find(long item, int location) throws Exception; }
    record ServerItem(long item, int location) {
        String id() {
            return UUID.nameUUIDFromBytes(("Sublimation:" + location + ":" + item).getBytes(StandardCharsets.UTF_8)).toString();
        }
        Destination resolve(SharedPublicationLibrary library) throws Exception {
            if (library == null) throw new IOException("Reconnect to the shared Sublimation library.");
            return library.sublimationItem(this);
        }
    }
    record Destination(Path file, StudioDriveIdentity identity, ServerItem server, String serverRevision) {
        Destination(Path file, StudioDriveIdentity identity) { this(file, identity, null, null); }
        boolean missing() { return server == null ? Files.notExists(file) : serverRevision.isEmpty(); }
    }
    record Opened(Path file, String revision, Publication document, ServerItem server) {}

    static Destination destination(long item, int location, SharedPublicationLibrary library) throws Exception {
        var drive = driveDestination(item, location);
        return drive != null ? drive : new ServerItem(item, location).resolve(library);
    }

    static Destination driveDestination(long item, int location) throws Exception {
        var catalog = LanApiClient.studioDriveCatalog("SUBLIMATION");
        String filename = "Sublimation item " + item + ".sspub";
        if (catalog.has("enabled") && catalog.get("enabled").getAsBoolean()) {
            var drive = SmartDriveTemplatePicker.sublimationDestination(catalog);
            if (location > 0 && !drive.store().equals(Integer.toString(location)))
                throw new IOException("The active store changed. Refresh the sublimation catalog.");
            var id = UUID.nameUUIDFromBytes(("Sublimation:" + drive.store() + ":" + item).getBytes(StandardCharsets.UTF_8));
            return new Destination(drive.folder().resolve(filename), new StudioDriveIdentity(id.toString(), drive.store(), "SUBLIMATION"));
        }
        return null;
    }

    static boolean manages(Path path) {
        return path != null && path.getFileName().toString().matches("Sublimation item [1-9][0-9]*\\.sspub");
    }

    static boolean isItem(Path path, long item) {
        return path != null && path.getFileName().toString().equals("Sublimation item " + item + ".sspub");
    }

    static Opened open(Destination destination) throws Exception {
        if (destination.missing()) throw new IOException("No shared template for this product yet. Choose New design to start one.");
        Path file = destination.file().toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) throw new IOException("The item template is unavailable.");
        var opened = PublicationLargeFiles.openVerified(file, PublicationLargeFiles.cache());
        String revision = opened.revision();
        if (destination.server() != null && !revision.equals(destination.serverRevision()))
            throw new IOException("The shared template changed. Open the product again.");
        var saved = opened.document();
        if (saved.sublimationBleed == null) throw new IOException("The saved item file is not a sublimation template.");
        saved.smartDrive = destination.identity();
        return new Opened(file, revision, saved, destination.server());
    }

    static Opened append(Destination destination, Publication selection) throws Exception {
        Path file = destination.file().toAbsolutePath().normalize();
        if (destination.server() == null) Files.createDirectories(file.getParent());
        if (destination.missing()) {
            selection.smartDrive = destination.identity();
            selection.validate();
            return new Opened(file, "", selection, destination.server());
        }
        return appendExisting(destination, selection);
    }

    static Opened appendExisting(Destination destination, Publication selection) throws Exception {
        var opened = open(destination);
        var next = SublimationSheet.applyCatalogSize(opened.document(), selection);
        appendPage(next);
        next.validate();
        return new Opened(opened.file(), opened.revision(), next, destination.server());
    }

    static int resumePage(Publication document) {
        Integer savedPage = document.sublimationResumePage;
        return savedPage != null && savedPage >= 0 && savedPage < document.pages.size()
                ? savedPage : document.pages.size() - 1;
    }

    static void appendPage(Publication document) {
        if (document.pages.size() >= 500) throw new IllegalArgumentException("At most 500 template pages.");
        var names = new HashSet<String>();
        for (var page : document.pages) names.add(page.name);
        int number = document.pages.size() + 1;
        while (names.contains("Design " + number)) number++;
        var page = new Publication.Page();
        page.name = "Design " + number;
        document.pages.add(page);
    }

    private SublimationItemTemplates() {}
}

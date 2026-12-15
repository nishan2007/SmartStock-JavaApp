package services;

import data.EnvironmentProfile;
import publishing.Publication;
import publishing.SublimationSurface;
import utils.SecureFilePermissions;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Store-local, atomically replaced catalog setups. Catalog dimensions remain in PostgreSQL. */
final class StudioSublimationSetups {
    private static final class Local {
        static final StudioSublimationSetups INSTANCE =
                new StudioSublimationSetups(EnvironmentProfile.active().file("studio-sublimation"));
    }
    static StudioSublimationSetups current() { return Local.INSTANCE; }

    private final Path root;

    StudioSublimationSetups(Path root) { this.root = root; }

    private Path path(int location, long item, Long variant) {
        return root.resolve("store-" + location).resolve(item + "-" + (variant == null ? 0 : variant) + ".json");
    }

    LanApiClient.SublimationSetup read(int location, long item, Long variant) throws IOException {
        Path path = path(location, item, variant);
        if (!Files.exists(path)) return new LanApiClient.SublimationSetup(0, List.of(), Map.of());
        return Publication.JSON.fromJson(Files.readString(path), LanApiClient.SublimationSetup.class);
    }

    synchronized LanApiClient.SublimationSetup save(int location, long item, Long variant,
                                                     LanApiClient.SublimationSetup request) throws IOException {
        if (request == null) throw new IllegalArgumentException("Invalid sublimation setup.");
        var current = read(location, item, variant);
        var nextModel = request.model() == null ? current.model() : request.model();
        if (nextModel != null && nextModel.equals(current.model())
                && (!current.surfaces().equals(request.surfaces()) || !current.photos().equals(request.photos()))) {
            nextModel = nextModel.draft();
        }
        request = new LanApiClient.SublimationSetup(request.revision(), request.surfaces(), request.photos(), nextModel);
        validate(request);
        // A retried request after a lost response can reuse the committed revision.
        if (current.revision() == request.revision() + 1 && current.surfaces().equals(request.surfaces())
                && current.photos().equals(request.photos())
                && (Objects.equals(current.model(), request.model())
                    || request.model() != null && Objects.equals(current.model(), request.model().draft()))) return current;
        if (request.revision() != current.revision()) throw new Conflict();
        var saved = new LanApiClient.SublimationSetup(current.revision() + 1, request.surfaces(), request.photos(), request.model());
        replace(path(location, item, variant), Publication.JSON.toJson(saved).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return saved;
    }

    static final String BACKUP_PREFIX = "studio-sublimation/";
    private static final long MAX_SETUP_BYTES = 2_000_000;
    private static final String SETUP_ENTRY = "store-[1-9][0-9]*/[1-9][0-9]*-(?:0|[1-9][0-9]*)\\.json";

    synchronized void exportTo(java.util.zip.ZipOutputStream archive) throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.find(root, 2, (path, info) -> info.isRegularFile())) {
            for (Path file : files.toList()) {
                String key = root.relativize(file).toString().replace('\\', '/');
                if (!key.matches(SETUP_ENTRY)) continue;
                if (Files.size(file) > MAX_SETUP_BYTES) throw new IOException("A sublimation setup is too large.");
                archive.putNextEntry(new java.util.zip.ZipEntry(BACKUP_PREFIX + key));
                Files.copy(file, archive);
                archive.closeEntry();
            }
        }
    }

    static Map<String, byte[]> validateBackup(Map<String, byte[]> entries) throws IOException {
        var setups = new LinkedHashMap<String, byte[]>();
        for (var entry : entries.entrySet()) {
            if (!entry.getKey().startsWith(BACKUP_PREFIX)) continue;
            String key = entry.getKey().substring(BACKUP_PREFIX.length());
            if (!key.matches(SETUP_ENTRY) || entry.getValue().length > MAX_SETUP_BYTES)
                throw new IOException("Invalid sublimation setup backup entry.");
            try {
                var setup = Publication.JSON.fromJson(new String(entry.getValue(), java.nio.charset.StandardCharsets.UTF_8),
                        LanApiClient.SublimationSetup.class);
                validate(setup);
            } catch (IllegalArgumentException | com.google.gson.JsonParseException ex) {
                throw new IOException("Invalid sublimation setup in the backup.", ex);
            }
            setups.put(key, entry.getValue());
        }
        return setups;
    }

    synchronized void restoreFrom(Map<String, byte[]> setups) throws IOException {
        for (var entry : setups.entrySet()) replace(root.resolve(entry.getKey()), entry.getValue());
    }

    private void replace(Path path, byte[] bytes) throws IOException {
        Files.createDirectories(path.getParent());
        SecureFilePermissions.restrictDirectoryToOwner(root);
        SecureFilePermissions.restrictDirectoryToOwner(path.getParent());
        Path pending = Files.createTempFile(path.getParent(), ".setup-", ".tmp");
        try {
            Files.write(pending, bytes);
            SecureFilePermissions.restrictFileToOwner(pending);
            Files.move(pending, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static void validate(LanApiClient.SublimationSetup request) throws IOException {
        if (request == null || request.revision() < 0 || request.surfaces() == null || request.surfaces().size() > 8
                || request.photos() == null || request.photos().size() > 12)
            throw new IllegalArgumentException("Invalid sublimation setup.");
        Set<String> ids = new HashSet<>(), usedPhotos = new HashSet<>();
        for (SublimationSurface surface : request.surfaces()) {
            if (surface == null || !ids.add(surface.id()))
                throw new IllegalArgumentException("Each surface needs a unique identifier.");
            surface.validate();
            for (var view : surface.views()) usedPhotos.add(view.asset());
        }
        if (request.model() != null) request.model().validate(request.surfaces());
        if (!usedPhotos.equals(request.photos().keySet()))
            throw new IllegalArgumentException("Every product view needs its corresponding photo.");
        int total = 0;
        for (var photo : request.photos().entrySet()) {
            String encoded = photo.getValue();
            if (encoded == null || encoded.length() > 600_000 || (total += encoded.length()) > 1_800_000)
                throw new IllegalArgumentException("The product photos exceed the setup size limit.");
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (!photo.getKey().equals(LanSecurity.sha256(encoded)))
                throw new IllegalArgumentException("The product photo does not match its asset identifier.");
            try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                if (input == null) throw new IllegalArgumentException("The product photo is unreadable.");
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IllegalArgumentException("The product photo is unreadable.");
                var reader = readers.next();
                try {
                    reader.setInput(input);
                    if (!Set.of("JPEG", "PNG").contains(reader.getFormatName().toUpperCase(Locale.ROOT))
                            || reader.getWidth(0) > 1600 || reader.getHeight(0) > 1600 || reader.read(0) == null)
                        throw new IllegalArgumentException("Use a JPEG or PNG product photo up to 1600 pixels per edge.");
                } finally {
                    reader.dispose();
                }
            } catch (javax.imageio.IIOException ex) {
                throw new IllegalArgumentException("The product photo is unreadable.", ex);
            }
        }
    }

    static final class Conflict extends IOException {
        Conflict() { super("The setup changed on another workstation. Reload it before saving."); }
    }
}

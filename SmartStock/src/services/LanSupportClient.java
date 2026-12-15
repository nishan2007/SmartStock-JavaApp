package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import models.ManagedDevice;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil;
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemReader;
import org.bouncycastle.util.io.pem.PemWriter;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/** Registers the installed Windows helper and mirrors the local operator's assigned targets. */
public final class LanSupportClient {
    private static final Gson JSON = new Gson();
    private static final Path LOCAL = Path.of(System.getProperty("user.home"), ".smartstock", "lan-support");
    private static final Path IDENTITY = LOCAL.resolve("operator").resolve("identity");
    private static final Path DIRECTORY = LOCAL.resolve("managed-targets.json");

    private LanSupportClient() {}

    public static void sync() throws Exception {
        if (!System.getProperty("os.name", "").startsWith("Windows")
                || data.EnvironmentProfile.active() != data.EnvironmentProfile.PRODUCTION) return;
        String programData = System.getenv("ProgramData");
        if (programData == null) return;
        Path enrollment = Path.of(programData, "SmartStockLanSupport", "machine-id.txt");
        if (!Files.isRegularFile(enrollment) || Files.size(enrollment) > 128) return;
        String machineId = Files.readString(enrollment).strip();
        var response = LanApiClient.syncLanSupport(machineId);
        if (!Files.isRegularFile(IDENTITY)) return;
        String localKey = publicKey(readIdentity(IDENTITY));
        var targets = JSON.fromJson(response.get("targets"), LanSupportService.Target[].class);
        var authorized = java.util.Arrays.stream(targets).filter(target -> localKey.equals(target.operatorKey())).toList();
        atomicWrite(DIRECTORY, JSON.toJson(authorized));
    }

    public static void registerOperator() throws Exception {
        sync();
        JsonObject body = new JsonObject();
        body.addProperty("action","LAN_SUPPORT_OPERATOR");
        body.addProperty("publicKey", publicKey(ensureIdentity(IDENTITY)));
        LanApiClient.updateLanSupport(body);
        sync();
    }

    public static void assign(String deviceId, String operatorId) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("action","LAN_SUPPORT_ASSIGN");
        body.addProperty("deviceId",deviceId);
        body.addProperty("maintenanceDeviceId",operatorId);
        LanApiClient.updateLanSupport(body);
    }

    public static void clearOperator(String deviceId) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("action","LAN_SUPPORT_CLEAR_OPERATOR");
        body.addProperty("deviceId",deviceId);
        LanApiClient.updateLanSupport(body);
    }

    public static void exportTrust(Path target, String address) throws Exception {
        String fingerprint = LanApiClient.lanSupportFingerprint();
        int port = LanApiClient.lanSupportPort();
        if (!address.matches("[0-9.]{7,15}") || !address.equals(LanSupportService.privateAddress(InetAddress.getByName(address)))) {
            throw new IOException("Enter the store server's private IPv4 address.");
        }
        if (fingerprint == null || !fingerprint.matches("(?i)[0-9a-f]{64}") || port < 1 || port > 65535) {
            throw new IOException("Pair this computer with the store server before exporting its identity.");
        }
        Files.writeString(target, JSON.toJson(new StoreTrust(address, port, fingerprint)),
                java.nio.file.StandardOpenOption.CREATE_NEW);
    }

    static synchronized Ed25519PrivateKeyParameters ensureIdentity(Path identity) throws Exception {
        if (!Files.isRegularFile(identity)) {
            Path folder = identity.getParent();
            Files.createDirectories(folder);
            var acl = Files.getFileAttributeView(folder, AclFileAttributeView.class);
            if (acl == null || Files.isSymbolicLink(folder)) throw new IOException("Windows could not protect the SSH identity directory.");
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT).build()));
            var key = new Ed25519PrivateKeyParameters(new SecureRandom());
            StringWriter text = new StringWriter();
            try (var pem = new PemWriter(text)) {
                pem.writeObject(new PemObject("OPENSSH PRIVATE KEY", OpenSSHPrivateKeyUtil.encodePrivateKey(key)));
            }
            atomicWrite(identity, text.toString());
        }
        return readIdentity(identity);
    }

    private static Ed25519PrivateKeyParameters readIdentity(Path identity) throws Exception {
        try (var reader = new PemReader(new StringReader(Files.readString(identity)))) {
            return (Ed25519PrivateKeyParameters) OpenSSHPrivateKeyUtil.parsePrivateKeyBlob(reader.readPemObject().getContent());
        }
    }

    static String publicKey(Ed25519PrivateKeyParameters key) throws IOException {
        return "ssh-ed25519 " + Base64.getEncoder().encodeToString(OpenSSHPublicKeyUtil.encodePublicKey(key.generatePublicKey()));
    }

    private static void atomicWrite(Path path, String data) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "lan-support-", ".tmp");
        try {
            Files.writeString(temporary, data);
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public record State(List<ManagedDevice> devices, List<Status> lanSupport) {}
    public record Status(String deviceId, Integer storeId, boolean operator, String maintenanceDeviceId, String address, boolean online) {}
    private record StoreTrust(String address, int port, String fingerprint) {}
}

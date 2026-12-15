package services;

import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Store-local authorization and public connection metadata for Windows SSH. */
final class LanSupportService {
    private static final String ELIGIBLE = """
            is_approved AND NOT is_blocked AND credential_status='CLAIMED'
            AND access_mode IN ('CLIENT','SERVER') AND os_name ILIKE 'Windows%'
            AND last_store_id IS NOT NULL
            """;
    static final String SUPPORT_ACCOUNT = "smartstocksupport";

    private LanSupportService() {}

    static String privateAddress(InetAddress address) {
        if (address == null || address.getAddress().length != 4) return null;
        byte[] octets = address.getAddress();
        int first = octets[0] & 255;
        int second = octets[1] & 255;
        return first == 10 || (first == 172 && second >= 16 && second <= 31) || (first == 192 && second == 168)
                ? address.getHostAddress() : null;
    }

    static void enroll(Connection db, UUID device, String machineId) throws Exception {
        if (machineId == null || !machineId.matches("[0-9a-f]{64}")) throw invalid("Invalid Windows enrollment ID.");
        try (var p = db.prepareStatement("""
                INSERT INTO lan_support_devices(device_id,machine_id)
                SELECT device_id,? FROM devices WHERE device_id=? AND
                """ + ELIGIBLE + """
                ON CONFLICT (device_id) DO UPDATE SET machine_id=EXCLUDED.machine_id
                WHERE lan_support_devices.machine_id=EXCLUDED.machine_id
                """)) {
            p.setString(1, machineId);
            p.setObject(2, device);
            if (p.executeUpdate() != 1) throw invalid("This Windows enrollment could not be linked to the approved device.");
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) throw invalid("This Windows enrollment is already linked to another device.");
            throw e;
        }
    }

    static Map<String, Object> poll(Connection db, String token, String address, String hostKey) throws Exception {
        if (token == null || !token.matches("[0-9a-f]{64}") || address == null) {
            throw invalid("A local Windows enrollment is required.");
        }
        String machineId = LanSecurity.sha256(token);
        if (hostKey != null && !hostKey.isBlank()) key(hostKey);
        try (var p = db.prepareStatement("""
                UPDATE lan_support_devices support SET address=?, seen_at=clock_timestamp(),
                    host_key=COALESCE(NULLIF(?,''),support.host_key)
                FROM devices WHERE support.device_id=devices.device_id AND support.machine_id=? AND
                """ + ELIGIBLE)) {
            p.setString(1, address);
            p.setString(2, hostKey);
            p.setString(3, machineId);
            if (p.executeUpdate() == 0) return Map.of("enabled", false);
        }
        try (var p = db.prepareStatement("""
                SELECT operator_support.address, operator_support.operator_key
                FROM lan_support_devices target_support JOIN devices target USING(device_id)
                JOIN lan_support_devices operator_support ON operator_support.device_id=target_support.maintenance_device_id
                JOIN devices operator ON operator.device_id=operator_support.device_id
                WHERE target_support.machine_id=? AND target.last_store_id=operator.last_store_id
                  AND target.is_approved AND NOT target.is_blocked AND target.credential_status='CLAIMED'
                  AND operator.is_approved AND NOT operator.is_blocked AND operator.credential_status='CLAIMED'
                  AND operator_support.seen_at > clock_timestamp() - interval '5 minutes'
                  AND operator_support.operator_key IS NOT NULL
                  AND operator_support.address <> target_support.address
                """)) {
            p.setString(1, machineId);
            try (var rows = p.executeQuery()) {
                if (!rows.next()) return Map.of("enabled", false);
                return Map.of("enabled", true, "deviceAddress", address, "maintenanceAddress", rows.getString(1),
                        "operatorKey", rows.getString(2));
            }
        }
    }

    static void registerOperator(Connection db, UUID device, String publicKey) throws Exception {
        key(publicKey);
        try (var p = db.prepareStatement("""
                UPDATE lan_support_devices support SET operator_key=?
                FROM devices WHERE support.device_id=devices.device_id AND support.device_id=?
                  AND (support.operator_key IS NULL OR support.operator_key=?)
                  AND
                """ + ELIGIBLE)) {
            p.setString(1, publicKey);
            p.setObject(2, device);
            p.setString(3, publicKey);
            if (p.executeUpdate() != 1) throw invalid("Enroll this Windows PC first. An existing maintenance key must be cleared before it can be replaced.");
        }
    }

    static void clearOperator(Connection db, UUID device) throws SQLException {
        try (var p = db.prepareStatement("UPDATE lan_support_devices SET operator_key=NULL WHERE device_id=?")) {
            p.setObject(1, device);
            p.executeUpdate();
        }
        try (var p = db.prepareStatement("UPDATE lan_support_devices SET maintenance_device_id=NULL WHERE maintenance_device_id=?")) {
            p.setObject(1, device);
            p.executeUpdate();
        }
    }

    static void revokeDevice(Connection db, UUID device) throws SQLException {
        try (var p = db.prepareStatement("DELETE FROM lan_support_devices WHERE device_id=?")) {
            p.setObject(1, device);
            p.executeUpdate();
        }
    }

    static void assign(Connection db, UUID device, UUID operator) throws Exception {
        if (device.equals(operator)) throw invalid("Select a different PC for maintenance.");
        Integer targetStore = null;
        Integer operatorStore = null;
        try (var p = db.prepareStatement("""
                SELECT device_id, last_store_id, operator_key FROM devices JOIN lan_support_devices USING(device_id)
                WHERE device_id IN (?,?) AND
                """ + ELIGIBLE + """
                ORDER BY device_id FOR UPDATE
                """)) {
            p.setObject(1, device);
            p.setObject(2, operator);
            try (var rows = p.executeQuery()) {
                while (rows.next()) {
                    if (device.equals(rows.getObject(1))) targetStore = rows.getInt(2);
                    else if (rows.getString(3) != null) operatorStore = rows.getInt(2);
                }
            }
        }
        if (operator != null && (targetStore == null || !targetStore.equals(operatorStore))) {
            throw invalid("Both devices must be approved and enrolled in the same store, and the maintenance PC must have a registered key.");
        }
        try (var p = db.prepareStatement("UPDATE lan_support_devices SET maintenance_device_id=? WHERE device_id=?")) {
            p.setObject(1, operator);
            p.setObject(2, device);
            if (p.executeUpdate() != 1) throw invalid("The selected device no longer exists.");
        }
    }

    static List<Status> status(Connection db) throws SQLException {
        try (var p = db.prepareStatement("""
                SELECT device_id, last_store_id, operator_key IS NOT NULL,
                       maintenance_device_id, address, seen_at > clock_timestamp() - interval '5 minutes'
                FROM devices JOIN lan_support_devices USING(device_id)
                """); var rows = p.executeQuery()) {
            List<Status> result = new ArrayList<>();
            while (rows.next()) result.add(new Status(rows.getString(1), (Integer) rows.getObject(2), rows.getBoolean(3),
                    rows.getString(4), rows.getString(5), rows.getBoolean(6)));
            return result;
        }
    }

    static List<Target> directory(Connection db, UUID operator) throws SQLException {
        try (var p = db.prepareStatement("""
                SELECT target.device_id, COALESCE(NULLIF(target.device_name,''), NULLIF(target.hostname,''), target.device_id::text),
                       locations.name, target_support.address, operator_support.address, target_support.host_key,
                       operator_support.operator_key
                FROM lan_support_devices target_support JOIN devices target USING(device_id)
                JOIN lan_support_devices operator_support ON operator_support.device_id=target_support.maintenance_device_id
                JOIN devices operator ON operator.device_id=operator_support.device_id
                JOIN locations ON locations.location_id=target.last_store_id
                WHERE operator.device_id=? AND target.last_store_id=operator.last_store_id
                  AND operator.is_approved AND NOT operator.is_blocked AND operator.credential_status='CLAIMED'
                  AND target.is_approved AND NOT target.is_blocked AND target.credential_status='CLAIMED'
                  AND target_support.seen_at > clock_timestamp() - interval '5 minutes'
                  AND operator_support.seen_at > clock_timestamp() - interval '5 minutes'
                  AND operator_support.operator_key IS NOT NULL
                  AND target_support.host_key IS NOT NULL
                  AND target_support.address <> operator_support.address
                """)) {
            p.setObject(1, operator);
            List<Target> result = new ArrayList<>();
            try (var rows = p.executeQuery()) {
                while (rows.next()) result.add(new Target(rows.getString(1), rows.getString(2), rows.getString(3),
                        rows.getString(4), rows.getString(5), SUPPORT_ACCOUNT, rows.getString(6), rows.getString(7)));
            }
            return result;
        }
    }

    private static void key(String value) throws LanDeviceAdminService.RuleViolation {
        if (value == null || !value.matches("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI[A-Za-z0-9+/]{43}")) {
            throw invalid("A valid OpenSSH Ed25519 public key is required.");
        }
    }

    private static LanDeviceAdminService.RuleViolation invalid(String message) {
        return new LanDeviceAdminService.RuleViolation(400, "LAN_SUPPORT_INVALID", message);
    }

    record Status(String deviceId, Integer storeId, boolean operator, String maintenanceDeviceId, String address, boolean online) {}
    record Target(String deviceId, String deviceName, String storeName, String deviceAddress, String maintenanceAddress,
                  String supportUser, String hostKey, String operatorKey) {}
}

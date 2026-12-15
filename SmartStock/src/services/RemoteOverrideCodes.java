package services;

import com.google.gson.JsonObject;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Store-local authority for temporary, transaction-bound manager approvals. */
final class RemoteOverrideCodes {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("APPLY_SALE_DISCOUNT", "Sale and item discounts"),
            Map.entry("SALE_DISCOUNT_OVERRIDE", "Discounts above the store limit"),
            Map.entry("CHANGE_SALE_ITEM_PRICE", "Sale and quotation price changes"),
            Map.entry("RETURN_OVERRIDE", "Returns above the approval limit"),
            Map.entry("CUSTOM_ORDER_PRICE_OVERRIDE", "Custom-order price changes"),
            Map.entry("CUSTOM_ORDER_LINE_DISCOUNT", "Custom-order line discounts"),
            Map.entry("CUSTOM_ORDER_DEPOSIT_OVERRIDE", "Custom-order deposit exceptions"),
            Map.entry("CUSTOM_ORDER_REFUND_APPROVAL", "Custom-order refunds above the approval limit"),
            Map.entry("CUSTOM_ORDER_DEFER_PRICING", "Accepting an order before pricing"),
            Map.entry("CUSTOM_ORDER_UNPRICED_DELIVERY_OVERRIDE", "Delivery before pricing"),
            Map.entry("CUSTOM_ORDER_FILE_SIZE_OVERRIDE", "Oversized custom-order files"),
            Map.entry("SET_CREDIT_LIMIT", "Transaction credit-limit exceptions"),
            Map.entry("RECEIVING_STOCK_OVERRIDE", "Stock receiving exceptions"),
            Map.entry("TIME_CLOCK_OVERRIDE", "Time clock exceptions"));

    private RemoteOverrideCodes() { }

    record Register(int store, int employee, UUID device, UUID session) { }

    record Scope(String workflow, String target) { }

    record Grant(UUID id, int issuer, String issuerName, String reason, List<String> permissions, String activeUntil) {
        Map<String, Object> display() {
            return Map.of("id", id, "issuerName", issuerName, "reason", reason,
                    "approvals", permissions.stream().map(LABELS::get).toList(),
                    "permissions", permissions, "activeUntil", activeUntil);
        }
    }

    static final class Rejected extends Exception {
        final String code;

        Rejected(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    static boolean canIssue(Set<String> permissions) {
        return permissions.stream().anyMatch(LABELS::containsKey);
    }

    static Map<String, Object> web(Connection c, int store, int issuer, Set<String> permissions,
                                   String route, JsonObject body) throws Exception {
        Set<String> current = currentPermissions(c, store, issuer);
        List<String> allowed = permissions.stream().filter(current::contains).filter(LABELS::containsKey).sorted().toList();
        if (allowed.isEmpty()) throw new Rejected("ACCESS_DENIED", "You have no supported approvals at this store.");
        return switch (route) {
            case "overrides/list" -> Map.of("approvals", allowed.stream().map(LABELS::get).toList(),
                    "codes", list(c, store, issuer), "storeName", storeName(c, store));
            case "overrides/issue" -> issue(c, store, issuer, allowed, string(body, "reason"));
            case "overrides/revoke" -> {
                UUID id = uuid(body, "id");
                try (var p = c.prepareStatement("""
                        UPDATE lan_override_codes SET ended_at=clock_timestamp(),end_status='Revoked'
                        WHERE id=? AND location_id=? AND issuer_user_id=? AND ended_at IS NULL
                        """)) {
                    p.setObject(1, id);
                    p.setInt(2, store);
                    p.setInt(3, issuer);
                    if (p.executeUpdate() != 0) audit(c, id, issuer, "REVOKED", "");
                }
                yield Map.of("codes", list(c, store, issuer));
            }
            default -> throw new Rejected("ACCESS_DENIED", "This override action is unavailable.");
        };
    }

    private static String storeName(Connection c, int store) throws SQLException {
        try (var p = c.prepareStatement("SELECT name FROM locations WHERE location_id=?")) {
            p.setInt(1, store);
            try (var rows = p.executeQuery()) {
                return rows.next() ? rows.getString(1) : "";
            }
        }
    }

    private static Map<String, Object> issue(Connection c, int store, int issuer, List<String> permissions,
                                             String reason) throws Exception {
        if (reason.isBlank() || reason.length() > 500) {
            throw new Rejected("VALIDATION_ERROR", "Enter an override reason of up to 500 characters.");
        }
        try (var p = c.prepareStatement("""
                INSERT INTO lan_override_code_keys(location_id,digest_key) VALUES (?,?)
                ON CONFLICT(location_id) DO NOTHING
                """)) {
            p.setInt(1, store);
            p.setString(2, LanSecurity.randomToken());
            p.executeUpdate();
        }
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 12; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        String raw = code.toString();
        String formatted = raw.substring(0, 4) + "-" + raw.substring(4, 8) + "-" + raw.substring(8);
        UUID id = UUID.randomUUID();
        try (var p = c.prepareStatement("""
                INSERT INTO lan_override_codes(id,location_id,issuer_user_id,code_digest,permissions,reason,enter_by)
                VALUES (?,?,?,?,?,?,clock_timestamp()+interval '10 minutes') RETURNING enter_by
                """)) {
            p.setObject(1, id);
            p.setInt(2, store);
            p.setInt(3, issuer);
            p.setString(4, digest(c, store, raw));
            p.setArray(5, c.createArrayOf("text", permissions.toArray(String[]::new)));
            p.setString(6, reason);
            try (var rows = p.executeQuery()) {
                rows.next();
                String enterBy = instant(rows, "enter_by");
                audit(c, id, issuer, "ISSUED", reason);
                return Map.of("id", id, "code", formatted, "enterBy", enterBy,
                        "approvals", permissions.stream().map(LABELS::get).toList());
            }
        }
    }

    private static List<Map<String, Object>> list(Connection c, int store, int issuer) throws SQLException {
        List<Map<String, Object>> codes = new ArrayList<>();
        try (var p = c.prepareStatement("""
                SELECT a.id,a.reason,a.enter_by,a.active_until,COALESCE(u.full_name,u.username,'') AS employee,
                       a.workflow,a.target,
                       CASE WHEN a.ended_at IS NOT NULL THEN a.end_status
                            WHEN COALESCE(a.active_until,a.enter_by)<=clock_timestamp() THEN 'Expired'
                            WHEN a.claimed_at IS NOT NULL AND NOT EXISTS (
                                SELECT 1 FROM lan_api_sessions s WHERE s.session_id=a.session_id
                                AND s.revoked_at IS NULL AND s.expires_at>clock_timestamp()
                                AND s.absolute_expires_at>clock_timestamp()) THEN 'Ended'
                            WHEN a.claimed_at IS NULL THEN 'Ready' ELSE 'Active' END AS status
                FROM lan_override_codes a LEFT JOIN users u ON u.user_id=a.employee_user_id
                WHERE a.location_id=? AND a.issuer_user_id=? ORDER BY a.created_at DESC LIMIT 30
                """)) {
            p.setInt(1, store);
            p.setInt(2, issuer);
            try (var rows = p.executeQuery()) {
                while (rows.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rows.getObject("id"));
                    row.put("reason", rows.getString("reason"));
                    row.put("status", rows.getString("status"));
                    row.put("employee", rows.getString("employee"));
                    row.put("workflow", rows.getString("workflow"));
                    row.put("target", rows.getString("target"));
                    row.put("enterBy", instant(rows, "enter_by"));
                    row.put("activeUntil", instant(rows, "active_until"));
                    codes.add(row);
                }
            }
        }
        return codes;
    }

    static Grant claim(Connection c, Register register, Scope scope, String code) throws Exception {
        return claim(c, register, scope, code, "");
    }

    static Grant claim(Connection c, Register register, Scope scope, String code, String requiredPermission)
            throws Exception {
        String raw = code.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
        if (raw.length() != 12 || !raw.chars().allMatch(ch -> ALPHABET.indexOf(ch) >= 0)) return null;
        String digest = digest(c, register.store(), raw);
        if (digest == null) return null;
        try (var p = c.prepareStatement("""
                SELECT id,issuer_user_id,permissions
                FROM lan_override_codes
                WHERE location_id=? AND code_digest=? AND ended_at IS NULL
                  AND ((claimed_at IS NULL AND enter_by>clock_timestamp())
                    OR (device_id=? AND session_id=? AND employee_user_id=? AND workflow=? AND target=?
                        AND active_until>clock_timestamp()))
                FOR UPDATE
                """)) {
            p.setInt(1, register.store());
            p.setString(2, digest);
            bindRegister(p, 3, register, scope);
            try (var rows = p.executeQuery()) {
                if (!rows.next()) return null;
                List<String> issued = permissions(rows);
                if (currentPermissions(c, register.store(), rows.getInt("issuer_user_id")).stream()
                        .filter(issued::contains).filter(permissionsFor(scope.workflow())::contains)
                        .noneMatch(permission -> requiredPermission.isEmpty() || requiredPermission.equals(permission))) {
                    return null;
                }
                UUID id = rows.getObject("id", UUID.class);
                try (var claim = c.prepareStatement("""
                        UPDATE lan_override_codes SET claimed_at=clock_timestamp(),
                            active_until=clock_timestamp()+interval '30 minutes',
                            device_id=?,session_id=?,employee_user_id=?,workflow=?,target=?
                        WHERE id=? AND claimed_at IS NULL
                        """)) {
                    bindRegister(claim, 1, register, scope);
                    claim.setObject(6, id);
                    if (claim.executeUpdate() != 0) audit(c, id, register.employee(), "ATTACHED",
                            scope.workflow() + " " + scope.target() + " at " + register.device());
                }
                return require(c, register, scope, id);
            }
        }
    }

    static boolean allowAttempt(Connection c, UUID device) throws SQLException {
        try (var p = c.prepareStatement("""
                INSERT INTO lan_override_attempts(device_id,window_start,attempts) VALUES (?,clock_timestamp(),1)
                ON CONFLICT(device_id) DO UPDATE SET
                    attempts=CASE WHEN lan_override_attempts.window_start<clock_timestamp()-interval '1 minute'
                        THEN 1 ELSE LEAST(11,lan_override_attempts.attempts+1) END,
                    window_start=CASE WHEN lan_override_attempts.window_start<clock_timestamp()-interval '1 minute'
                        THEN clock_timestamp() ELSE lan_override_attempts.window_start END
                RETURNING attempts
                """)) {
            p.setObject(1, device);
            try (var rows = p.executeQuery()) {
                rows.next();
                return rows.getInt(1) <= 10;
            }
        }
    }

    static Grant require(Connection c, Register register, Scope scope, UUID id) throws Exception {
        try (var p = c.prepareStatement("""
                SELECT a.issuer_user_id,COALESCE(NULLIF(TRIM(u.full_name),''),u.username) AS issuer_name,
                       a.reason,a.permissions,a.active_until
                FROM lan_override_codes a JOIN users u ON u.user_id=a.issuer_user_id
                WHERE a.id=? AND a.location_id=? AND a.device_id=? AND a.session_id=? AND a.employee_user_id=?
                  AND a.workflow=? AND a.target=? AND a.ended_at IS NULL AND a.active_until>clock_timestamp()
                FOR UPDATE OF a
                """)) {
            p.setObject(1, id);
            p.setInt(2, register.store());
            bindRegister(p, 3, register, scope);
            try (var rows = p.executeQuery()) {
                if (rows.next()) {
                    int issuer = rows.getInt("issuer_user_id");
                    Set<String> current = currentPermissions(c, register.store(), issuer);
                    List<String> applicable = permissions(rows).stream().filter(current::contains)
                            .filter(permissionsFor(scope.workflow())::contains).toList();
                    if (!applicable.isEmpty()) {
                        return new Grant(id, issuer, rows.getString("issuer_name"), rows.getString("reason"),
                                applicable, instant(rows, "active_until"));
                    }
                }
            }
        }
        throw new Rejected("OVERRIDE_INACTIVE", "This override has expired, ended, or does not belong to this transaction.");
    }

    static LanSalesService.Approval approve(Connection c, Register register, Grant grant, String permission,
                                            String action, String reason) throws Exception {
        if (!grant.permissions().contains(permission)) {
            throw new Rejected("OVERRIDE_PERMISSION_REQUIRED", "This override does not cover " + action + ".");
        }
        String detail = reason == null || reason.isBlank() ? grant.reason() : reason.trim();
        audit(c, grant.id(), register.employee(), "APPLIED", action + " | " + detail);
        return new LanSalesService.Approval(grant.issuer(), grant.issuerName(), detail);
    }

    static void close(Connection c, Register register, UUID id, String status, String detail) throws SQLException {
        try (var p = c.prepareStatement("""
                UPDATE lan_override_codes SET ended_at=clock_timestamp(),end_status=?
                WHERE id=? AND location_id=? AND device_id=? AND session_id=? AND employee_user_id=? AND ended_at IS NULL
                """)) {
            p.setString(1, status);
            p.setObject(2, id);
            p.setInt(3, register.store());
            p.setObject(4, register.device());
            p.setObject(5, register.session());
            p.setInt(6, register.employee());
            if (p.executeUpdate() != 0) audit(c, id, register.employee(), status.toUpperCase(Locale.ROOT), detail);
        }
    }

    static void bindSavedOrder(Connection c, Register register, Grant grant, long orderId) throws SQLException {
        try (var p = c.prepareStatement("UPDATE lan_override_codes SET target=? WHERE id=?")) {
            p.setString(1, Long.toString(orderId));
            p.setObject(2, grant.id());
            p.executeUpdate();
        }
        audit(c, grant.id(), register.employee(), "ORDER_SAVED", Long.toString(orderId));
    }

    static Set<String> permissionsFor(String workflow) {
        return switch (workflow) {
            case "SALE", "SALES_TASK" ->
                    Set.of("APPLY_SALE_DISCOUNT", "SALE_DISCOUNT_OVERRIDE", "CHANGE_SALE_ITEM_PRICE");
            case "RETURN" -> Set.of("RETURN_OVERRIDE");
            case "CUSTOM_ORDER" -> Set.of("CUSTOM_ORDER_PRICE_OVERRIDE", "CUSTOM_ORDER_LINE_DISCOUNT",
                    "CUSTOM_ORDER_DEPOSIT_OVERRIDE", "CUSTOM_ORDER_REFUND_APPROVAL", "CUSTOM_ORDER_DEFER_PRICING",
                    "CUSTOM_ORDER_UNPRICED_DELIVERY_OVERRIDE", "CUSTOM_ORDER_FILE_SIZE_OVERRIDE", "SET_CREDIT_LIMIT");
            case "QUOTATION" -> Set.of("CHANGE_SALE_ITEM_PRICE", "CUSTOM_ORDER_PRICE_OVERRIDE");
            case "INVOICE" -> Set.of("SET_CREDIT_LIMIT");
            case "RECEIVING" -> Set.of("RECEIVING_STOCK_OVERRIDE");
            case "TIME_CLOCK" -> Set.of("TIME_CLOCK_OVERRIDE");
            default -> Set.of();
        };
    }

    static String string(JsonObject body, String field) {
        return body.has(field) && body.get(field).isJsonPrimitive() && body.getAsJsonPrimitive(field).isString()
                ? body.get(field).getAsString().trim() : "";
    }

    static UUID uuid(JsonObject body, String field) throws Rejected {
        String value = string(body, field);
        try {
            if (value.length() == 36) return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            // Report the same validation error for each malformed identifier.
        }
        throw new Rejected("VALIDATION_ERROR", "The transaction identifier is invalid.");
    }

    private static List<String> permissions(ResultSet rows) throws SQLException {
        return Arrays.asList((String[]) rows.getArray("permissions").getArray());
    }

    private static Set<String> currentPermissions(Connection c, int store, int issuer) throws SQLException {
        Set<String> keys = new java.util.HashSet<>();
        try (var p = c.prepareStatement("""
                SELECT UPPER(p.permission_key) FROM users u
                JOIN user_locations ul ON ul.user_id=u.user_id
                JOIN role_permissions rp ON rp.role_id=u.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE u.user_id=? AND u.is_active=TRUE AND ul.location_id=?
                """)) {
            p.setInt(1, issuer);
            p.setInt(2, store);
            try (var rows = p.executeQuery()) {
                while (rows.next()) keys.add(rows.getString(1));
            }
        }
        return keys;
    }

    private static String digest(Connection c, int store, String raw) throws SQLException {
        try (var p = c.prepareStatement("SELECT digest_key FROM lan_override_code_keys WHERE location_id=?")) {
            p.setInt(1, store);
            try (var rows = p.executeQuery()) {
                return rows.next() ? LanSecurity.hmacSha256(rows.getString(1), raw) : null;
            }
        }
    }

    private static void bindRegister(PreparedStatement p, int index, Register register, Scope scope) throws SQLException {
        p.setObject(index, register.device());
        p.setObject(index + 1, register.session());
        p.setInt(index + 2, register.employee());
        p.setString(index + 3, scope.workflow());
        p.setString(index + 4, scope.target());
    }

    private static String instant(ResultSet rows, String field) throws SQLException {
        var time = rows.getTimestamp(field);
        return time == null ? null : time.toInstant().toString();
    }

    private static void audit(Connection c, UUID id, int actor, String event, String detail) throws SQLException {
        try (var p = c.prepareStatement("""
                INSERT INTO lan_override_events(override_id,actor_user_id,event_type,detail) VALUES (?,?,?,?)
                """)) {
            p.setObject(1, id);
            p.setInt(2, actor);
            p.setString(3, event);
            p.setString(4, detail);
            p.executeUpdate();
        }
    }
}

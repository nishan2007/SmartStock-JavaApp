package services;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RemoteOverrideCodesDatabaseTest {
    private static final String URL = "jdbc:postgresql://127.0.0.1:55463/smartstock_override_test";
    private static final Set<String> PERMISSIONS = Set.of("APPLY_SALE_DISCOUNT", "CHANGE_SALE_ITEM_PRICE",
            "CUSTOM_ORDER_LINE_DISCOUNT", "CUSTOM_ORDER_PRICE_OVERRIDE", "EMPLOYEE_MANAGEMENT");

    @BeforeAll static void setup() throws Exception {
        String configured = System.getProperty("smartstock.override.test.jdbc", "");
        assumeTrue(!configured.isBlank());
        assertEquals(URL, configured);
        try (Connection c = open(); var s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE IF NOT EXISTS locations(location_id integer PRIMARY KEY,name text NOT NULL DEFAULT 'Test store');
                    ALTER TABLE locations ADD COLUMN IF NOT EXISTS name text NOT NULL DEFAULT 'Test store';
                    CREATE TABLE IF NOT EXISTS users(user_id integer PRIMARY KEY,username text,full_name text,
                        is_active boolean,role_id integer);
                    CREATE TABLE IF NOT EXISTS user_locations(user_id integer,location_id integer,
                        PRIMARY KEY(user_id,location_id));
                    CREATE TABLE IF NOT EXISTS permissions(permission_id integer PRIMARY KEY,permission_key text);
                    CREATE TABLE IF NOT EXISTS role_permissions(role_id integer,permission_id integer,
                        PRIMARY KEY(role_id,permission_id));
                    CREATE TABLE IF NOT EXISTS lan_api_sessions(session_id uuid PRIMARY KEY,revoked_at timestamptz,
                        expires_at timestamptz,absolute_expires_at timestamptz);
                    INSERT INTO locations VALUES (1),(2) ON CONFLICT DO NOTHING;
                    INSERT INTO users VALUES (1,'issuer','Manager',true,1),(2,'first','Cashier A',true,2),
                        (3,'second','Cashier B',true,2) ON CONFLICT DO NOTHING;
                    INSERT INTO user_locations VALUES (1,1),(2,1),(3,1),(3,2) ON CONFLICT DO NOTHING;
                    INSERT INTO permissions VALUES (1,'APPLY_SALE_DISCOUNT'),(2,'CHANGE_SALE_ITEM_PRICE'),
                        (3,'CUSTOM_ORDER_LINE_DISCOUNT'),(4,'CUSTOM_ORDER_PRICE_OVERRIDE') ON CONFLICT DO NOTHING;
                    INSERT INTO role_permissions VALUES (1,1),(1,2),(1,3),(1,4) ON CONFLICT DO NOTHING;
                    """);
            String migration = SqlScriptRunner.readResource("database/migrations/v1_after/20261211150000_remote_override_codes.sql");
            SqlScriptRunner.runSql(c, migration);
            SqlScriptRunner.runSql(c, migration);
        }
    }

    @Test void supportsMultipleSaleApprovalsAndEndsWithTheSale() throws Exception {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            var register = register(1, 2);
            var cart = new RemoteOverrideCodes.Scope("SALE", UUID.randomUUID().toString());
            String code = issue(c);
            var grant = RemoteOverrideCodes.claim(c, register, cart, code);
            assertNotNull(grant);
            assertEquals(Set.of("APPLY_SALE_DISCOUNT","CHANGE_SALE_ITEM_PRICE"), Set.copyOf(grant.permissions()));
            assertEquals(grant.id(), RemoteOverrideCodes.claim(c, register, cart, code).id());
            assertNull(RemoteOverrideCodes.claim(c, register(1, 3), cart, code));
            assertNull(RemoteOverrideCodes.claim(c, register(2, 3), cart, code));
            assertEquals(1, RemoteOverrideCodes.approve(c,register,grant,"APPLY_SALE_DISCOUNT","Item discount",null).approverUserId());
            RemoteOverrideCodes.approve(c,register,grant,"CHANGE_SALE_ITEM_PRICE","Price change",null);
            assertThrows(RemoteOverrideCodes.Rejected.class, () ->
                    RemoteOverrideCodes.approve(c,register,grant,"EMPLOYEE_MANAGEMENT","Change role",null));
            RemoteOverrideCodes.close(c, register, grant.id(), "Completed", "Sale 42");
            assertThrows(RemoteOverrideCodes.Rejected.class, () -> RemoteOverrideCodes.require(c,register,cart,grant.id()));
            assertNull(RemoteOverrideCodes.claim(c, register, cart, code));
            c.rollback();
        }
    }

    @Test void movesDraftApprovalToOneSavedCustomOrderAndRechecksPermissions() throws Exception {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            var register = register(1, 2);
            var draft = new RemoteOverrideCodes.Scope("CUSTOM_ORDER", UUID.randomUUID().toString());
            var grant = RemoteOverrideCodes.claim(c,register,draft,issue(c));
            assertNotNull(grant);
            RemoteOverrideCodes.bindSavedOrder(c,register,grant,41L);
            var order = new RemoteOverrideCodes.Scope("CUSTOM_ORDER", "41");
            assertNotNull(RemoteOverrideCodes.require(c,register,order,grant.id()));
            assertThrows(RemoteOverrideCodes.Rejected.class, () -> RemoteOverrideCodes.require(c,register,draft,grant.id()));
            assertThrows(RemoteOverrideCodes.Rejected.class, () ->
                    RemoteOverrideCodes.require(c,register,new RemoteOverrideCodes.Scope("CUSTOM_ORDER","42"),grant.id()));
            var active = RemoteOverrideCodes.require(c,register,order,grant.id());
            RemoteOverrideCodes.approve(c,register,active,"CUSTOM_ORDER_LINE_DISCOUNT","Discount",null);
            try (var s = c.createStatement()) {
                s.executeUpdate("DELETE FROM role_permissions WHERE role_id=1 AND permission_id=3");
            }
            var reduced = RemoteOverrideCodes.require(c,register,order,grant.id());
            assertEquals(Set.of("CUSTOM_ORDER_PRICE_OVERRIDE"), Set.copyOf(reduced.permissions()));
            assertThrows(RemoteOverrideCodes.Rejected.class, () ->
                    RemoteOverrideCodes.approve(c,register,reduced,"CUSTOM_ORDER_LINE_DISCOUNT","Discount",null));
            JsonObject revoke = new JsonObject();
            revoke.addProperty("id",grant.id().toString());
            RemoteOverrideCodes.web(c,1,1,PERMISSIONS,"overrides/revoke",revoke);
            assertThrows(RemoteOverrideCodes.Rejected.class, () -> RemoteOverrideCodes.require(c,register,order,grant.id()));
            c.rollback();
        }
    }

    @Test void simultaneousClaimLetsOnlyOneEmployeeAttachTheCode() throws Exception {
        String code;
        try (Connection c = open()) {
            c.setAutoCommit(false);
            code = issue(c);
            c.commit();
        }
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> claimAtStart(start, code, register(1,2)));
            var second = executor.submit(() -> claimAtStart(start, code, register(1,3)));
            start.countDown();
            assertNotEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test void rejectsExpiredAndThrottlesRepeatedAttempts() throws Exception {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            var register = register(1, 2);
            try (var s = c.createStatement()) {
                s.execute("UPDATE lan_override_codes SET enter_by=clock_timestamp()-interval '1 second' WHERE claimed_at IS NULL");
            }
            String code = issue(c);
            try (var s = c.createStatement()) {
                s.execute("UPDATE lan_override_codes SET enter_by=clock_timestamp()-interval '1 second' WHERE claimed_at IS NULL");
            }
            assertNull(RemoteOverrideCodes.claim(c,register,new RemoteOverrideCodes.Scope("SALE",UUID.randomUUID().toString()),code));
            for (int i = 0; i < 10; i++) assertTrue(RemoteOverrideCodes.allowAttempt(c,register.device()));
            assertFalse(RemoteOverrideCodes.allowAttempt(c,register.device()));
            c.rollback();
        }
    }

    private static boolean claimAtStart(CountDownLatch start, String code, RemoteOverrideCodes.Register register)
            throws Exception {
        start.await();
        try (Connection c = open()) {
            c.setAutoCommit(false);
            var grant = RemoteOverrideCodes.claim(c, register,
                    new RemoteOverrideCodes.Scope("SALE", UUID.randomUUID().toString()), code);
            c.commit();
            return grant != null;
        }
    }

    private static Connection open() throws Exception {
        return DriverManager.getConnection(URL, "override_test", "");
    }

    private static RemoteOverrideCodes.Register register(int store, int employee) {
        return new RemoteOverrideCodes.Register(store,employee,UUID.randomUUID(),UUID.randomUUID());
    }

    private static String issue(Connection c) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("reason","Approve customer pricing");
        return (String) RemoteOverrideCodes.web(c,1,1,PERMISSIONS,"overrides/issue",body).get("code");
    }
}

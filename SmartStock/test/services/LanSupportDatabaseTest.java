package services;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LanSupportDatabaseTest {
    private static final String URL = "jdbc:postgresql://127.0.0.1:55461/smartstock_lan_support_test";
    private static final String OPERATOR_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI" + "A".repeat(43);
    private static final String HOST_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI" + "B".repeat(43);

    @Test void assignmentAuthorizesTheLiveMaintenancePcAndRevokesItWhenBlockedOrCleared() throws Exception {
        try (Connection db = fixture()) {
            String targetToken = "a".repeat(64);
            String operatorToken = "b".repeat(64);
            UUID target = insertDevice(db,"Front Register",1);
            UUID operator = insertDevice(db,"Support PC",1);
            UUID otherStore = insertDevice(db,"Other Store PC",2);
            LanSupportService.enroll(db,target,LanSecurity.sha256(targetToken));
            LanSupportService.enroll(db,operator,LanSecurity.sha256(operatorToken));
            LanSupportService.enroll(db,otherStore,LanSecurity.sha256("c".repeat(64)));
            assertThrows(LanDeviceAdminService.RuleViolation.class, () -> LanSupportService.assign(db,target,operator));
            LanSupportService.registerOperator(db,operator,OPERATOR_KEY);
            LanSupportService.registerOperator(db,otherStore,OPERATOR_KEY);
            assertThrows(LanDeviceAdminService.RuleViolation.class, () -> LanSupportService.assign(db,target,otherStore));
            assertThrows(LanDeviceAdminService.RuleViolation.class, () -> LanSupportService.assign(db,target,target));
            assertThrows(LanDeviceAdminService.RuleViolation.class, () -> LanSupportService.registerOperator(db,operator,HOST_KEY));
            LanSupportService.assign(db,target,operator);
            assertFalse((boolean)LanSupportService.poll(db,targetToken,"192.168.5.20",null).get("enabled"));
            LanSupportService.poll(db,operatorToken,"192.168.5.10",null);
            var policy = LanSupportService.poll(db,targetToken,"192.168.5.20",HOST_KEY);
            assertEquals(true,policy.get("enabled"));
            assertEquals(OPERATOR_KEY,policy.get("operatorKey"));
            assertEquals("192.168.5.10",policy.get("maintenanceAddress"));
            var directory = LanSupportService.directory(db,operator);
            assertEquals(1,directory.size());
            assertEquals("Front Register",directory.get(0).deviceName());
            assertEquals(HOST_KEY,directory.get(0).hostKey());
            assertTrue(LanSupportService.directory(db,otherStore).isEmpty());
            try (var p = db.prepareStatement("UPDATE devices SET is_blocked=true WHERE device_id=?")) {
                p.setObject(1,operator);
                p.executeUpdate();
            }
            assertFalse((boolean)LanSupportService.poll(db,targetToken,"192.168.5.20",null).get("enabled"));
            assertTrue(LanSupportService.directory(db,operator).isEmpty());
            LanSupportService.revokeDevice(db,operator);
            assertNull(LanSupportService.status(db).stream().filter(s -> s.deviceId().equals(target.toString()))
                    .findFirst().orElseThrow().maintenanceDeviceId());
            db.rollback();
        }
    }

    @Test void serverRequiresDeviceManagementPermissionForAssignments() throws Exception {
        try (Connection db = fixture()) {
            var action = new JsonObject();
            action.addProperty("action","LAN_SUPPORT_ASSIGN");
            var error = assertThrows(LanDeviceAdminService.RuleViolation.class,
                    () -> LanDeviceAdminService.support(db,action,99,UUID.randomUUID()));
            assertEquals("PERMISSION_DENIED",error.code());
            db.rollback();
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void generatesAnOwnerProtectedSshIdentityThatWindowsOpenSshCanRead(@TempDir Path temporary) throws Exception {
        Path keygen = Path.of(System.getenv("SystemRoot"),"System32","OpenSSH","ssh-keygen.exe");
        assumeTrue(Files.isRegularFile(keygen));
        Path identity = temporary.resolve("operator").resolve("identity");
        String registered = LanSupportClient.publicKey(LanSupportClient.ensureIdentity(identity));
        var read = new ProcessBuilder(keygen.toString(),"-y","-f",identity.toString()).redirectErrorStream(true).start();
        String result = new String(read.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).strip();
        assertEquals(0,read.waitFor(),result);
        assertEquals(registered,result.split("\\s+",3)[0] + " " + result.split("\\s+",3)[1]);
        assertEquals(registered,LanSupportClient.publicKey(LanSupportClient.ensureIdentity(identity)));
    }

    private static Connection fixture() throws Exception {
        String configured = System.getProperty("smartstock.lan.support.test.jdbc","");
        assumeTrue(!configured.isBlank());
        assertEquals(URL,configured);
        Connection db = DriverManager.getConnection(URL,"lan_support_test","");
        db.setAutoCommit(false);
        try (var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TABLE devices(device_id uuid PRIMARY KEY, device_name text, hostname text, last_store_id int,
                       is_approved boolean, is_blocked boolean, credential_status text, access_mode text, os_name text);
                    CREATE TABLE locations(location_id int PRIMARY KEY, name text);
                    CREATE TABLE users(user_id int,role_id int);
                    CREATE TABLE permissions(permission_id int,permission_key text);
                    CREATE TABLE role_permissions(role_id int,permission_id int);
                    INSERT INTO locations VALUES(1,'Pilot'),(2,'Other');
                    """);
            SqlScriptRunner.runResource(db,"database/migrations/v1_after/20261202140000_lan_support.sql");
            SqlScriptRunner.runResource(db,"database/migrations/v1_after/20261202140000_lan_support.sql");
            return db;
        } catch (Exception ex) {
            db.close();
            throw ex;
        }
    }

    private static UUID insertDevice(Connection db, String name, int store) throws Exception {
        UUID id = UUID.randomUUID();
        try (var p = db.prepareStatement("INSERT INTO devices VALUES(?,?,NULL,?,true,false,'CLAIMED','CLIENT','Windows')")) {
            p.setObject(1,id);
            p.setString(2,name);
            p.setInt(3,store);
            p.executeUpdate();
        }
        return id;
    }
}

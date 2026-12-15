package ui.screens;

import data.DatabaseMode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseSetupServiceStatusTest {
    @Test
    void remoteAdminStartsOnHttpsAndPreservesAnExistingGatewayPort() {
        var register = new data.DatabaseConfig(DatabaseMode.CLIENT, "", "", "", "POS-SERVER", 8443, 5, 60);
        var remote = new data.DatabaseConfig(DatabaseMode.REMOTE_ADMIN, "", "", "", "gateway.example.test", 9443, 5, 60);
        assertEquals(443, DatabaseSetup.setupPort(DatabaseMode.REMOTE_ADMIN, register));
        assertEquals(9443, DatabaseSetup.setupPort(DatabaseMode.REMOTE_ADMIN, remote));
        assertEquals(8443, DatabaseSetup.setupPort(DatabaseMode.CLIENT, remote));
        assertEquals(5432, DatabaseSetup.setupPort(DatabaseMode.SERVER, remote));
        assertFalse(WelcomeFrame.isSetupRequired(remote, true, false));
        assertTrue(WelcomeFrame.isSetupRequired(remote.withLocationId(null), true, false));
    }

    @Test
    void registerSetupReplacesLoopbackWithStoreServerAndKeepsExplicitHosts() {
        assertEquals("POS-SERVER", DatabaseSetup.registerSetupHost(DatabaseMode.CLIENT, "127.0.0.1"));
        assertEquals("POS-SERVER", DatabaseSetup.registerSetupHost(DatabaseMode.CLIENT, "localhost"));
        assertEquals("10.0.0.20", DatabaseSetup.registerSetupHost(DatabaseMode.CLIENT, "10.0.0.20"));
        assertEquals("127.0.0.1", DatabaseSetup.registerSetupHost(DatabaseMode.SERVER, "127.0.0.1"));
    }
    @Test
    void recognizesMacAndWindowsServiceStates() {
        assertTrue(DatabaseSetup.serviceLooksRunning("postgresql@17 started nishan", "postgres"));
        assertTrue(DatabaseSetup.serviceLooksRunning("postgresql-x64-17   Running", "postgres"));
        assertFalse(DatabaseSetup.serviceLooksRunning("postgresql@17 stopped", "postgres"));
        assertTrue(DatabaseSetup.serviceLooksRunning("state = running\npid = 42", "smartstock"));
        assertTrue(DatabaseSetup.serviceLooksRunning("Status: Running", "smartstock"));
        assertTrue(DatabaseSetup.serviceLooksRunning("TaskName : SmartStockServerService\nState    : Running", "smartstock"));
        assertFalse(DatabaseSetup.serviceLooksRunning("TaskName : SmartStockServerService\nState    : Ready", "smartstock"));
        assertFalse(DatabaseSetup.serviceLooksRunning("Could not find service", "smartstock"));
    }

    @Test
    void connectionSaveAlsoPersistsAnEnteredServerCredential() throws Exception {
        String source = Files.readString(Path.of("src/ui/screens/DatabaseSetup.java"));
        assertTrue(source.contains("ServerSupabaseCredentials.install(serverCredential)"));
        assertTrue(source.contains("Connection settings and Supabase server credential saved securely."));
        assertFalse(source.contains("badge-only cloud operations"));
    }

    @Test
    void windowsSetupUsesTheActiveEnvironmentInsideDatabaseSetup() throws Exception {
        String source = Files.readString(Path.of("src/ui/screens/DatabaseSetup.java"));
        assertTrue(source.contains("Complete Windows Server Setup"));
        assertTrue(source.contains("installWindowsProductionServer"));
        assertTrue(source.contains("Windows will ask for administrator approval"));
        assertTrue(source.contains("savePublicConfig(EnvironmentProfile.active()"));
        assertFalse(source.contains("saveProductionPublicConfig("));
    }
}

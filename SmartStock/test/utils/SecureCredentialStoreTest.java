package utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecureCredentialStoreTest {
    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void nativeSessionProtectionInteroperatesWithWindowsPowerShell() throws Exception {
        String sample = "test-only-session-1234";
        String encrypted = SecureCredentialStore.protectWindows(sample);
        var process = SecureCredentialStore.windowsPowerShell("""
                $ErrorActionPreference='Stop'
                $s=ConvertTo-SecureString ([Console]::In.ReadToEnd())
                $credential=[System.Management.Automation.PSCredential]::new('test',$s)
                if ($credential.GetNetworkCredential().Password -cne 'test-only-session-1234') { exit 1 }
                [Console]::Write((ConvertFrom-SecureString $s))
                """).start();
        try (var stdin = process.getOutputStream()) {
            stdin.write(encrypted.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        try {
            assertTrue(process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS));
            org.junit.jupiter.api.Assertions.assertEquals(0, process.exitValue());
            String legacy = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII);
            org.junit.jupiter.api.Assertions.assertEquals(sample, SecureCredentialStore.unprotectWindows(legacy));
        } finally {
            process.destroyForcibly();
        }
    }

    @Test
    void windowsCredentialHelperDoesNotInheritPowerShellCoreModulePath() {
        ProcessBuilder builder = new ProcessBuilder("powershell.exe");
        builder.environment().put("PSModulePath", "C:\\incompatible\\powershell-core-modules");

        SecureCredentialStore.sanitizeWindowsPowerShellEnvironment(builder);

        assertFalse(builder.environment().keySet().stream()
                .anyMatch(key -> "PSModulePath".equalsIgnoreCase(key)));
    }

    @Test
    void buildsNonInteractiveWindowsCredentialHelper() {
        ProcessBuilder builder = SecureCredentialStore.windowsPowerShell("Write-Output ok");

        assertTrue(builder.command().contains("-NoProfile"));
        assertTrue(builder.command().contains("-NonInteractive"));
    }
}

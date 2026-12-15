package app;

import com.sun.jna.Platform;
import data.DatabaseConfig;
import data.DatabaseMode;
import services.LanApiClient;

/** Checks the paired device's server policy before a Windows scheduled launch opens a window. */
final class DeviceAutoLaunch {
    private DeviceAutoLaunch() { }

    static boolean shouldOpen() {
        if (!Platform.isWindows() || !DatabaseConfig.hasConfigFile()
                || DatabaseConfig.load().mode() == DatabaseMode.DISPLAY || alreadyRunning()) return false;

        for (int attempt = 0; attempt < 6; attempt++) {
            try {
                if (!LanApiClient.isPaired() && !LanApiClient.claimApprovedCredential()) return false;
                return LanApiClient.isDeviceAutoLaunchEnabled() && !alreadyRunning();
            } catch (LanApiClient.LanApiException ex) {
                if (!ex.retryable() || attempt == 5) return false;
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            } catch (Exception ex) {
                return false;
            }
        }
        return false;
    }

    private static boolean alreadyRunning() {
        ProcessHandle current = ProcessHandle.current();
        String launcher = current.info().command().orElse("");
        if (!launcher.toLowerCase(java.util.Locale.ROOT).endsWith("\\smartstock.exe")) return false;
        try (var processes = ProcessHandle.allProcesses()) {
            return processes.anyMatch(process -> process.pid() != current.pid()
                    && process.info().command().filter(launcher::equalsIgnoreCase).isPresent());
        }
    }
}

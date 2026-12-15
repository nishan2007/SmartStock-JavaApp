package app;

import data.DB;
import data.DatabaseConfig;
import data.DatabaseMode;
import services.SyncServiceStatusService;
import services.SyncWorker;
import services.LanApiServer;
import services.ServerRoleGuard;
import services.SchedulerWebRuntimeController;
import services.EmployeeWebRuntimeController;
import services.WalletEnrollmentServer;

import java.sql.Connection;

public final class SyncServiceMain {
    private static volatile boolean running = true;
    private static volatile LanApiServer lanApiServer;
    private static volatile SchedulerWebRuntimeController schedulerWeb;
    private static volatile EmployeeWebRuntimeController employeeWeb;
    private static volatile WalletEnrollmentServer walletEnrollment;

    private SyncServiceMain() {
    }

    public static void main(String[] args) {
        services.LanHttpsTransport.preserveDefaultProvider();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            running = false;
            services.StoreNetworkProvisioning.close();
            if (schedulerWeb != null) schedulerWeb.close();
            if (employeeWeb != null) employeeWeb.close();
            if (walletEnrollment != null) walletEnrollment.close();
            if (lanApiServer != null) {
                lanApiServer.close();
            }
            if (DatabaseConfig.load().mode() == DatabaseMode.SERVER) {
                SyncServiceStatusService.mark("Stopped", "SmartStock background sync is stopping.");
            }
        }, "smartstock-sync-shutdown"));

        System.out.println("Starting SmartStock background sync service.");
        try {
            if (DatabaseConfig.load().mode() == DatabaseMode.SERVER) {
                services.LocalDatabaseBootstrapService.reconcileConfiguredCredential();
                SyncServiceStatusService.mark("Starting", "SmartStock background sync is starting.");
            }
        } catch (Exception ex) {
            System.err.println("Saved local server credential reconciliation will retry during setup: "
                    + ex.getMessage());
        }
        DatabaseMode waitingMode = null;
        while (running) {
            DatabaseConfig config = DatabaseConfig.load();
            int intervalSeconds = Math.max(15, config.syncIntervalSeconds());
            if (config.mode() != DatabaseMode.SERVER) {
                stopLanApiForInactiveRole();
                if (waitingMode != config.mode()) {
                    waitingMode = config.mode();
                    System.out.println("Background sync is inactive in " + waitingMode + " mode.");
                }
                sleepSeconds(intervalSeconds);
                continue;
            }
            waitingMode = null;

            try (Connection connection = DB.getConnection()) {
                if (!services.ServerSetupGuardService.authorizeBackgroundService(connection)) {
                    stopLanApiForInactiveRole();
                    SyncServiceStatusService.mark("Waiting", ServerRoleGuard.safeMessage());
                    sleepSeconds(intervalSeconds);
                    continue;
                }
                SyncServiceStatusService.mark("Running", "Local database is online. Running cloud sync every " + intervalSeconds + " seconds.");
            } catch (Exception ex) {
                stopLanApiForInactiveRole();
                System.err.println("Server role or local database unavailable; waiting: " + ex.getMessage());
                SyncServiceStatusService.mark("Waiting", "Server role could not be verified: " + ex.getMessage());
                sleepSeconds(Math.min(intervalSeconds, 15));
                continue;
            }

            if (ServerRoleGuard.state() == ServerRoleGuard.State.RETIRED
                    || ServerRoleGuard.state() == ServerRoleGuard.State.FENCED
                    || ServerRoleGuard.state() == ServerRoleGuard.State.STANDBY) {
                stopLanApiForInactiveRole();
                SyncServiceStatusService.mark("Waiting", ServerRoleGuard.safeMessage());
                sleepSeconds(intervalSeconds);
                continue;
            }

            ensureLanApiStarted();

            SyncWorker.runOnceSafely(SyncServiceStatusService.processLabel("Background Sync"));
            SyncWorker.SyncStatus status = SyncWorker.latestStatus();
            if (status.lastError() == null) {
                SyncServiceStatusService.mark("Running", status.message());
            } else {
                SyncServiceStatusService.mark("Failed", status.lastError());
            }
            sleepSeconds(intervalSeconds);
        }
    }

    private static void ensureLanApiStarted() {
        if (lanApiServer != null) return;
        synchronized (SyncServiceMain.class) {
            if (lanApiServer != null) return;
            try {
                lanApiServer = LanApiServer.start();
                schedulerWeb = SchedulerWebRuntimeController.start();
                employeeWeb = EmployeeWebRuntimeController.start(lanApiServer);
                services.StoreNetworkProvisioning.start(() -> {
                    LanApiServer current=lanApiServer;
                    if(current!=null){
                        try{current.refreshManagedStorefront();}
                        catch(Exception e){System.err.println("Managed storefront startup will retry: "+e.getClass().getSimpleName());}
                        try{current.refreshMobileWebIdentity();}
                        catch(Exception e){throw new IllegalStateException("Browser listener reload failed.",e);}
                    }
                },lanApiServer.hasStoreKeyRelayListener());
                try {
                    walletEnrollment = WalletEnrollmentServer.startIfConfigured();
                } catch (Exception walletError) {
                    System.err.println("Apple Wallet enrollment gateway could not start: "
                            + walletError.getMessage());
                }
                SyncServiceStatusService.mark("Running",
                        "SmartStock LAN service is online on HTTPS port " + LanApiServer.DEFAULT_PORT + ".");
            } catch (Exception ex) {
                System.err.println("SmartStock LAN service could not start: " + ex.getMessage());
                SyncServiceStatusService.mark("Failed", "LAN service could not start: " + ex.getMessage());
            }
        }
    }

    private static void stopLanApiForInactiveRole() {
        if (DatabaseConfig.load().mode() != DatabaseMode.SERVER
                || (ServerRoleGuard.state() != ServerRoleGuard.State.PRIMARY
                && ServerRoleGuard.state() != ServerRoleGuard.State.DRAINING)) {
            services.StoreNetworkProvisioning.close();
        }
        synchronized (SyncServiceMain.class) {
            if (schedulerWeb != null) {
                schedulerWeb.close();
                schedulerWeb = null;
            }
            if (employeeWeb != null) {
                employeeWeb.close();
                employeeWeb = null;
            }
            if (walletEnrollment != null) {
                walletEnrollment.close();
                walletEnrollment = null;
            }
            if (lanApiServer != null) {
                lanApiServer.close();
                lanApiServer = null;
            }
        }
    }

    private static void sleepSeconds(int seconds) {
        try {
            Thread.sleep(Math.max(1, seconds) * 1000L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}

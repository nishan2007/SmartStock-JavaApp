import data.DatabaseConfig;
import data.DatabaseMode;
import data.EnvironmentProfile;
import services.LanApiClient;
import services.ServerProvisioningService;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Run from the source installer with the freshly built SmartStock classpath. */
public final class PrepareInstallation {
    public static void main(String[] args) throws Exception {
        if (args.length != 6) throw new IllegalArgumentException("Expected mode, profile, host, port, database and interval.");
        DatabaseMode mode = switch (args[0]) {
            case "server" -> DatabaseMode.SERVER;
            case "client" -> DatabaseMode.CLIENT;
            case "remote-admin" -> DatabaseMode.REMOTE_ADMIN;
            default -> throw new IllegalArgumentException("Unknown SmartStock role.");
        };
        EnvironmentProfile profile = EnvironmentProfile.from(args[1]);
        if (profile != EnvironmentProfile.active()) throw new IllegalStateException("The selected environment changed.");
        String host = args[2];
        int port = Integer.parseInt(args[3]);
        int interval = Integer.parseInt(args[5]);
        if (port < 1 || port > 65535 || interval <= 0) throw new IllegalArgumentException("Invalid port or sync interval.");
        DatabaseConfig previous = DatabaseConfig.load();
        boolean same = previous.mode() == mode && host.equalsIgnoreCase(previous.serverHost())
                && port == previous.serverPort();
        DatabaseConfig config;
        if (mode == DatabaseMode.SERVER) {
            if (!host.equals("127.0.0.1") || !args[4].matches("[A-Za-z0-9_-]+"))
                throw new IllegalArgumentException("A local SmartStock database is required.");
            String jdbc = "jdbc:postgresql://127.0.0.1:" + port + "/" + args[4];
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String user = input.readLine(), password = input.readLine();
            if (user == null || user.isBlank() || password == null || password.isBlank())
                throw new IllegalArgumentException("Local server credentials are required.");
            config = new DatabaseConfig(mode, jdbc, user, password, host, port,
                    same && jdbc.equals(previous.jdbcUrl()) ? previous.locationId() : null, interval);
            System.out.println(ServerProvisioningService.provisionLocalOnly(config).message());
        } else {
            config = DatabaseConfig.fromForm(mode, "", "", "", host, port,
                    same ? previous.locationId() : null, interval);
        }
        LanApiClient.saveConnectionSettings(config);
        // Finder and launchd do not inherit the installer shell's environment.
        String selected = System.getenv("SMARTSTOCK_ENVIRONMENT");
        if (selected != null && !selected.isBlank()) EnvironmentProfile.activate(profile);
    }
}

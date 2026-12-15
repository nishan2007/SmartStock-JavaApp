package ui.screens;

import managers.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import ui.components.AppMenuBar;

import javax.swing.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
class RemoteAdminMenuTest {
    @Test
    void storeActionsRespectConnectionModeWithoutChangingEmployeePermissions() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String mode = System.getProperty("smartstock.db.mode");
            String role = SessionManager.getCurrentRole();
            String[] previous = SessionManager.getCurrentPermissions().toArray(String[]::new);
            JFrame owner = new JFrame();
            try {
                SessionManager.setCurrentRole("ADMIN");
                SessionManager.setCurrentPermissions(new String[]{"MAKE_SALE", "PROCESS_RETURNS",
                        "BALANCE_DRAWER", "RECEIVING_INVENTORY", "VIEW_SALES_TASKS", "STORE_KEYS_SELF",
                        "VIEW_REPORTS", "VIEW_RECEIVING_HISTORY"});
                Map<String, JMenuItem> remote = menu(owner, "REMOTE_ADMIN");
                Map<String, JMenuItem> register = menu(owner, "CLIENT");
                for (String item : List.of("Make a Sale", "Returns", "Balance Draw", "Receiving Inventory",
                        "Sales Tasks", "Store Keys", "Sync Now")) {
                    assertFalse(remote.get(item).isEnabled(), item);
                    assertTrue(register.get(item).isEnabled(), item);
                }
                for (String item : List.of("Change Store", "Reports", "Receiving History", "AI Models",
                        "Remote Change Status")) {
                    assertTrue(remote.get(item).isVisible() && remote.get(item).isEnabled(), item);
                }
                assertFalse(register.get("Remote Change Status").isVisible());
            } finally {
                owner.dispose();
                SessionManager.setCurrentRole(role);
                SessionManager.setCurrentPermissions(previous);
                if (mode == null) System.clearProperty("smartstock.db.mode");
                else System.setProperty("smartstock.db.mode", mode);
            }
        });
    }

    private static Map<String, JMenuItem> menu(JFrame owner, String mode) {
        System.setProperty("smartstock.db.mode", mode);
        Map<String, JMenuItem> items = new HashMap<>();
        for (var component : AppMenuBar.create(owner, "MainMenu").getComponents()) {
            if (component instanceof JMenu menu) {
                for (var child : menu.getMenuComponents()) {
                    if (child instanceof JMenuItem item) items.put(item.getText(), item);
                }
            }
        }
        return items;
    }
}

package services;

import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.PreferencesFactory;

/** In-memory installation identity for the disposable HTTPS test JVMs only. */
public final class IsolatedHttpsProfile implements PreferencesFactory {
    private final MemoryPreferences root = new MemoryPreferences(null, "");

    public AbstractPreferences systemRoot() { return root; }
    public AbstractPreferences userRoot() { return root; }

    static void initialize() throws IOException {
        // Changing user.home alone leaves macOS preferences and Keychain shared
        // with the installed application. Choose the owner-only file backend
        // only in a disposable child, after native socket initialization.
        System.setProperty("java.util.prefs.PreferencesFactory", IsolatedHttpsProfile.class.getName());
        if (System.getProperty("os.name").startsWith("Mac")) {
            SocketChannel.open().close();
            System.setProperty("os.name", "Linux");
        }
    }

    private static final class MemoryPreferences extends AbstractPreferences {
        private final Map<String, String> values = new HashMap<>();
        private final Map<String, MemoryPreferences> children = new HashMap<>();
        private MemoryPreferences(MemoryPreferences parent, String name) { super(parent, name); }
        protected String getSpi(String key) { return values.get(key); }
        protected void putSpi(String key, String value) { values.put(key, value); }
        protected void removeSpi(String key) { values.remove(key); }
        protected void removeNodeSpi() { values.clear(); children.clear(); }
        protected String[] keysSpi() { return values.keySet().toArray(String[]::new); }
        protected String[] childrenNamesSpi() { return children.keySet().toArray(String[]::new); }
        protected AbstractPreferences childSpi(String name) {
            return children.computeIfAbsent(name, key -> new MemoryPreferences(this, key));
        }
        protected void syncSpi() { }
        protected void flushSpi() { }
    }
}

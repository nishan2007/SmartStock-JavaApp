package gy.deckers.studio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class StudioImageGenPanelTest {
    @Test void loadingModelStatusEnablesGenerateForAnExistingPrompt() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        CountDownLatch readinessRead = new CountDownLatch(1);
        CountDownLatch generateEnabled = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            var panel = new StudioImageGenPanel(() -> {
                assertTrue(readinessRead.await(5, TimeUnit.SECONDS));
                var response = new JsonObject();
                response.addProperty("ready", true);
                response.add("sessions", new JsonArray());
                return response;
            });
            JTextArea prompt = control(panel, JTextArea.class, null);
            JButton generate = control(panel, JButton.class, "Generate");
            assertNotNull(prompt);
            assertNotNull(generate);
            prompt.setText("A red mug on a white table");
            generate.addPropertyChangeListener("enabled", event -> {
                if (Boolean.TRUE.equals(event.getNewValue())) generateEnabled.countDown();
            });
            panel.open();
            assertFalse(generate.isEnabled());
        });
        readinessRead.countDown();
        assertTrue(generateEnabled.await(5, TimeUnit.SECONDS));
    }

    private static <T extends Component> T control(Container panel, Class<T> type, String label) {
        for (Component child : panel.getComponents()) {
            if (type.isInstance(child) && (label == null || child instanceof JButton button && label.equals(button.getText())))
                return type.cast(child);
            if (child instanceof Container container) {
                T nested = control(container, type, label);
                if (nested != null) return nested;
            }
        }
        return null;
    }
}

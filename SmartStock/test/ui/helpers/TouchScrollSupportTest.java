package ui.helpers;

import org.junit.jupiter.api.Test;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TouchScrollSupportTest {
    @Test void twoContactsPanOnceAndSuppressPromotedButtonEvents() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JButton button = new JButton("Sell");
            JScrollPane pane = scroll(button);
            var gesture = new TouchScrollSupport.Gesture(() -> true);
            List<AWTEvent> delivered = new ArrayList<>();
            gesture.down(11, true, button, new Point(200, 200));
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_PRESSED, 200, 200), delivered::add));
            gesture.down(22, false, button, new Point(240, 200));
            gesture.move(11, new Point(160, 140));
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_DRAGGED, 160, 140), delivered::add));
            gesture.move(22, new Point(200, 140));
            assertEquals(new Point(40, 60), pane.getViewport().getViewPosition());
            gesture.up(22);
            gesture.move(11, new Point(90, 80));
            gesture.up(11);
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_RELEASED, 90, 80), delivered::add));
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_CLICKED, 90, 80), delivered::add));
            assertTrue(delivered.isEmpty());
            assertEquals(new Point(40, 60), pane.getViewport().getViewPosition());
            gesture.down(33, true, button, new Point(20, 20));
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_PRESSED, 20, 20), delivered::add));
            gesture.up(33);
            assertFalse(gesture.handle(event(button, MouseEvent.MOUSE_RELEASED, 20, 20), delivered::add));
            assertEquals(1, delivered.size());
        });
    }

    @Test void rawPanWorksWithoutMouseEventsAndLateTapIsDiscarded() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = new JTable(100, 4);
            JScrollPane pane = scroll(table);
            var gesture = new TouchScrollSupport.Gesture(() -> true);
            gesture.down(1, true, table, new Point(150, 150));
            gesture.down(2, false, table, new Point(200, 150));
            gesture.move(2, new Point(200, 110));
            gesture.up(1);
            gesture.move(2, new Point(200, 90));
            gesture.up(2);
            assertEquals(new Point(0, 20), pane.getViewport().getViewPosition());
            for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED}) {
                assertTrue(gesture.handle(event(table, id, 150, 150), ignored -> fail()));
            }
            gesture.down(3, true, table, new Point(50, 50));
            gesture.down(4, false, table, new Point(70, 50));
            gesture.cancel();
            gesture.move(4, new Point(70, 10));
            assertEquals(new Point(0, 20), pane.getViewport().getViewPosition());
        });
    }

    @Test void hoverPanelsAndSplitPaneContentsCanScroll() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JPanel content = new JPanel();
            JLabel label = new JLabel("Preview");
            label.addMouseMotionListener(new MouseMotionAdapter() { });
            content.add(label);
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, content, new JPanel());
            JScrollPane pane = scroll(split);
            assertSame(pane.getViewport(), TouchScrollSupport.findViewport(label));
            content.putClientProperty("SmartStock.touchScroll", false);
            assertNull(TouchScrollSupport.findViewport(label));
        });
    }

    @Test void nestedPanePassesUnusedAxisAndEdgeMovementToOuterPane() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JPanel innerContent = new JPanel();
            JScrollPane inner = scroll(innerContent);
            inner.getViewport().setViewSize(new Dimension(800, inner.getViewport().getExtentSize().height));
            JPanel outerContent = new JPanel();
            outerContent.add(inner);
            JScrollPane outer = scroll(outerContent);
            TouchScrollSupport.scrollBy(inner.getViewport(), 100, 120);
            assertEquals(new Point(100, 0), inner.getViewport().getViewPosition());
            assertEquals(new Point(0, 120), outer.getViewport().getViewPosition());
            int maximum = 800 - inner.getViewport().getExtentSize().width;
            inner.getViewport().setViewPosition(new Point(maximum, 0));
            TouchScrollSupport.scrollBy(inner.getViewport(), 40, 0);
            assertEquals(40, outer.getViewport().getViewPosition().x);
        });
    }

    private static JScrollPane scroll(Component view) {
        view.setPreferredSize(new Dimension(800, 1000));
        JScrollPane pane = new JScrollPane(view);
        pane.setSize(300, 250);
        pane.doLayout();
        pane.getViewport().setViewSize(new Dimension(800, 1000));
        return pane;
    }

    private static MouseEvent event(Component source, int id, int x, int y) {
        return new MouseEvent(source, id, System.currentTimeMillis(),
                id == MouseEvent.MOUSE_DRAGGED ? InputEvent.BUTTON1_DOWN_MASK : 0,
                x, y, x, y, 1, false,
                id == MouseEvent.MOUSE_DRAGGED ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1);
    }

    @Test void swipeScrollsBothAxesAndDoesNotActivateTheControl() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JButton button = new JButton("Action");
            JPanel form = new JPanel();
            form.add(button);
            JScrollPane pane = scroll(form);
            var gesture = new TouchScrollSupport.Gesture(() -> true);
            List<AWTEvent> delivered = new ArrayList<>();
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_PRESSED, 200, 200), delivered::add));
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_DRAGGED, 100, 60), delivered::add));
            assertEquals(new Point(100, 140), pane.getViewport().getViewPosition());
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_RELEASED, 100, 60), delivered::add));
            assertTrue(gesture.handle(event(button, MouseEvent.MOUSE_CLICKED, 100, 60), delivered::add));
            assertTrue(delivered.isEmpty());
        });
    }

    @Test void tapWithSmallMovementReplaysPressAndKeepsReleaseAndClick() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JPanel form = new JPanel();
            scroll(form);
            var gesture = new TouchScrollSupport.Gesture(() -> true);
            List<AWTEvent> delivered = new ArrayList<>();
            MouseEvent press = event(form, MouseEvent.MOUSE_PRESSED, 100, 100);
            assertTrue(gesture.handle(press, delivered::add));
            assertTrue(gesture.handle(event(form, MouseEvent.MOUSE_DRAGGED, 103, 102), delivered::add));
            assertFalse(gesture.handle(event(form, MouseEvent.MOUSE_RELEASED, 103, 102), delivered::add));
            assertEquals(List.of(press), delivered);
            assertFalse(gesture.handle(event(form, MouseEvent.MOUSE_CLICKED, 103, 102), delivered::add));
        });
    }

    @Test void ordinaryMouseAndEditingOrDrawingGesturesAreUntouched() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JPanel form = new JPanel();
            scroll(form);
            assertFalse(new TouchScrollSupport.Gesture(() -> false)
                    .handle(event(form, MouseEvent.MOUSE_PRESSED, 0, 0), ignored -> fail()));
            JTextField text = new JTextField();
            form.add(text);
            assertNull(TouchScrollSupport.findViewport(text));
            JSlider slider = new JSlider();
            form.add(slider);
            assertNull(TouchScrollSupport.findViewport(slider));
            JComponent signature = new JComponent() { };
            signature.addMouseMotionListener(new MouseMotionAdapter() { });
            form.add(signature);
            assertNull(TouchScrollSupport.findViewport(signature));
            form.putClientProperty("SmartStock.touchScroll", false);
            assertNull(TouchScrollSupport.findViewport(form));
        });
    }

    @Test void scrollingClampsAtBothEdgesAndCancelDropsPendingTap() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = new JTable(100, 4);
            JScrollPane pane = scroll(table);
            var gesture = new TouchScrollSupport.Gesture(() -> true);
            gesture.handle(event(table, MouseEvent.MOUSE_PRESSED, 100, 100), ignored -> fail());
            gesture.handle(event(table, MouseEvent.MOUSE_DRAGGED, -3000, -3000), ignored -> fail());
            Dimension extent = pane.getViewport().getExtentSize();
            assertEquals(new Point(800 - extent.width, 1000 - extent.height), pane.getViewport().getViewPosition());
            gesture.handle(event(table, MouseEvent.MOUSE_DRAGGED, 3000, 3000), ignored -> fail());
            assertEquals(new Point(), pane.getViewport().getViewPosition());
            gesture.cancel();
            assertFalse(gesture.handle(event(table, MouseEvent.MOUSE_RELEASED, 100, 100), ignored -> fail()));
        });
    }
}

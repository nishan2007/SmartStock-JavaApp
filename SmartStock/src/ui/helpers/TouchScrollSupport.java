package ui.helpers;

import javax.swing.*;
import javax.swing.table.JTableHeader;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** App-wide Windows finger scrolling. A tap is delivered only after it is distinguished from a swipe. */
public final class TouchScrollSupport {
    private static boolean installed;
    private TouchScrollSupport() { }

    public static synchronized void install() {
        if (installed || GraphicsEnvironment.isHeadless()
                || !System.getProperty("os.name", "").startsWith("Windows")) return;
        installed = true;
        TouchSearchKeyboard.Detector detector = new TouchSearchKeyboard.Detector();
        Thread worker = new Thread(detector, "smartstock-touch-scroll");
        worker.setDaemon(true);
        worker.start();
        Toolkit.getDefaultToolkit().getSystemEventQueue().push(new EventQueue() {
            private final Gesture gesture = new Gesture(detector::consumeTouch);
            private final WindowsTouchInput input = new WindowsTouchInput(gesture);
            @Override protected void dispatchEvent(AWTEvent event) {
                if (event instanceof WindowEvent window) input.windowEvent(window);
                if (event instanceof WindowEvent window
                        && (window.getID() == WindowEvent.WINDOW_DEACTIVATED
                        || window.getID() == WindowEvent.WINDOW_CLOSED)) gesture.cancel();
                if (event instanceof MouseEvent mouse && gesture.handle(mouse, super::dispatchEvent)) return;
                super.dispatchEvent(event);
            }
        });
    }

    static final class Gesture {
        private final BooleanSupplier touchPress;
        private MouseEvent press;
        private JViewport viewport;
        private Point lastPointer;
        private boolean dragging;
        private Component suppressedClick;
        private final java.util.Map<Integer, Point> contacts = new java.util.HashMap<>();
        private JViewport target;
        private Point midpoint;
        private boolean multiTouch;
        private boolean suppressMouse;

        Gesture(BooleanSupplier touchPress) { this.touchPress = touchPress; }

        // Windows may promote the primary finger to a mouse press before or after
        // the second contact arrives. Keep that stream separate from the pan.
        void down(int id, boolean primary, Component source, Point point) {
            if (primary) {
                contacts.clear();
                target = findViewport(source);
                multiTouch = false;
                midpoint = null;
            }
            if (target == null || (!primary && contacts.isEmpty())) return;
            contacts.put(id, point);
            if (contacts.size() == 2) {
                multiTouch = true;
                suppressMouse |= press != null;
                midpoint = center();
            }
        }

        private Point center() {
            var points = contacts.values().iterator();
            Point a = points.next(), b = points.next();
            return new Point(Math.floorDiv(a.x + b.x, 2), Math.floorDiv(a.y + b.y, 2));
        }

        void move(int id, Point point) {
            if (contacts.replace(id, point) == null || contacts.size() != 2) return;
            Point next = center();
            if (midpoint != null && target.getParent() instanceof JScrollPane) {
                scrollBy(target, midpoint.x - next.x, midpoint.y - next.y);
            }
            midpoint = next;
        }

        void up(int id) {
            if (contacts.remove(id) == null) return;
            midpoint = contacts.size() == 2 ? center() : null;
            if (contacts.isEmpty()) target = null;
            // Keep multiTouch until the promoted press/release or next primary down.
        }

        boolean handle(MouseEvent event, Consumer<AWTEvent> dispatch) {
            if (event.getID() == MouseEvent.MOUSE_PRESSED) {
                resetMouse();
                boolean touch = touchPress.getAsBoolean();
                if (!touch || !SwingUtilities.isLeftMouseButton(event) || event.isPopupTrigger()
                        || event.isControlDown() || event.isShiftDown() || event.isAltDown() || event.isMetaDown()) return false;
                suppressMouse = multiTouch;
                if (suppressMouse) return true;
                // Before Swing retargets a press, its source can still be the frame.
                viewport = target != null ? target : findViewport(event.getComponent());
                if (viewport == null) return false;
                press = event;
                lastPointer = new Point(event.getXOnScreen(), event.getYOnScreen());
                return true;
            }
            if (event.getID() == MouseEvent.MOUSE_CLICKED && event.getComponent() == suppressedClick) {
                suppressedClick = null;
                return true;
            }
            if (suppressMouse) {
                if (event.getID() == MouseEvent.MOUSE_DRAGGED) return true;
                if (event.getID() == MouseEvent.MOUSE_RELEASED && SwingUtilities.isLeftMouseButton(event)) {
                    resetMouse();
                    suppressedClick = event.getComponent();
                    return true;
                }
            }
            if (press == null) return false;
            if (event.getID() == MouseEvent.MOUSE_DRAGGED) {
                int dx = event.getXOnScreen() - press.getXOnScreen();
                int dy = event.getYOnScreen() - press.getYOnScreen();
                if (!dragging && Math.hypot(dx, dy) < 10) return true;
                dragging = true;
                scrollBy(viewport, lastPointer.x - event.getXOnScreen(), lastPointer.y - event.getYOnScreen());
                lastPointer = new Point(event.getXOnScreen(), event.getYOnScreen());
                return true;
            }
            if (event.getID() == MouseEvent.MOUSE_RELEASED) {
                MouseEvent pending = press;
                boolean scrolled = dragging;
                resetMouse();
                if (scrolled) {
                    suppressedClick = event.getComponent();
                    return true;
                }
                dispatch.accept(pending);
                return false;
            }
            return false;
        }

        void cancel() {
            contacts.clear();
            target = null;
            midpoint = null;
            multiTouch = false;
            resetMouse();
        }

        private void resetMouse() {
            suppressMouse = false;
            press = null;
            viewport = null;
            lastPointer = null;
            dragging = false;
            suppressedClick = null;
        }
    }

    private static int clamp(int value, int maximum) { return Math.max(0, Math.min(value, Math.max(0, maximum))); }

    /** Pass movement an inner pane cannot use to its enclosing scroll pane. */
    static void scrollBy(JViewport viewport, int dx, int dy) {
        for (JViewport current = viewport; current != null && (dx != 0 || dy != 0);
             current = findViewport(current.getParent().getParent())) {
            Point before = current.getViewPosition();
            Dimension size = current.getViewSize(), extent = current.getExtentSize();
            Point after = new Point(clamp(before.x + dx, size.width - extent.width),
                    clamp(before.y + dy, size.height - extent.height));
            current.setViewPosition(after);
            dx -= after.x - before.x;
            dy -= after.y - before.y;
        }
    }

    static JViewport findViewport(Component source) {
        for (Component current = source; current != null; current = current.getParent()) {
            if ((current instanceof JTextComponent text && text.isEditable()) || current instanceof JScrollBar
                    || current instanceof JSlider || current instanceof JComboBox<?> || current instanceof JSpinner
                    || current instanceof JTableHeader
                    || current instanceof javax.swing.plaf.basic.BasicSplitPaneDivider) return null;
            if (current instanceof JComponent component
                    && Boolean.FALSE.equals(component.getClientProperty("SmartStock.touchScroll"))) return null;
            // Custom canvases (signatures, badge/template editors) own their drag gestures.
            if (current.getMouseMotionListeners().length > 0
                    && !(current instanceof JTable) && !(current instanceof JList<?>)
                    && !(current instanceof JTree) && !(current instanceof AbstractButton)
                    && !(current instanceof JTextComponent) && !(current instanceof JScrollPane)
                    && !(current instanceof JViewport) && !(current instanceof JPanel)
                    && !(current instanceof JLabel) && !(current instanceof JSplitPane)) return null;
            if (current instanceof JTable table && table.isEditing()) return null;
            if (current instanceof JViewport view && view.getParent() instanceof JScrollPane pane
                    && pane.getViewport() == view && view.getView() != null) {
                Dimension size = view.getViewSize(), extent = view.getExtentSize();
                if (size.width > extent.width || size.height > extent.height) return view;
            }
        }
        return null;
    }
}

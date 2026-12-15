package ui.helpers;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

import javax.swing.SwingUtilities;
import java.awt.*;
import java.awt.event.WindowEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Observe client-area touch contacts on AWT's own Windows message thread.
 * Leave messages intact so Windows can still promote taps and pen input. */
final class WindowsTouchInput {
    private static final int WH_GETMESSAGE = 3, PM_REMOVE = 1, PT_TOUCH = 2;
    static final int UPDATE = 0x245, DOWN = 0x246, UP = 0x247;
    private static final int PRIMARY = 0x2000, CANCELED = 0x8000;

    interface PointerApi extends StdCallLibrary {
        boolean GetPointerType(int id, IntByReference type);
        Pointer CallNextHookEx(Pointer hook, int code, Pointer removed, Pointer message);
    }

    interface MessageHook extends WinUser.HOOKPROC {
        Pointer callback(int code, Pointer removed, Pointer message);
    }

    private final TouchScrollSupport.Gesture gesture;
    private final Map<Long, Window> windows = new ConcurrentHashMap<>();
    private final Map<Integer, WinUser.HHOOK> hooks = new HashMap<>();
    private final MessageHook callback = this::observe;
    private PointerApi api;
    private volatile boolean disabled;

    WindowsTouchInput(TouchScrollSupport.Gesture gesture) {
        this.gesture = gesture;
    }

    void windowEvent(WindowEvent event) {
        Window window = event.getWindow();
        if (event.getID() == WindowEvent.WINDOW_CLOSED) {
            windows.values().removeIf(w -> w == window);
            if (windows.isEmpty()) {
                hooks.values().removeIf(User32.INSTANCE::UnhookWindowsHookEx);
            }
            return;
        }
        if (disabled || event.getID() != WindowEvent.WINDOW_OPENED || !window.isDisplayable()) return;
        try {
            Pointer handle = Native.getWindowPointer(window);
            int thread = User32.INSTANCE.GetWindowThreadProcessId(new HWND(handle), null);
            if (thread == 0) return; // Never install a global hook.
            if (api == null) api = Native.load("user32", PointerApi.class);
            if (!hooks.containsKey(thread)) {
                WinUser.HHOOK hook = User32.INSTANCE.SetWindowsHookEx(WH_GETMESSAGE, callback, null, thread);
                if (hook == null) throw new IllegalStateException("Could not observe AWT messages");
                hooks.put(thread, hook);
            }
            windows.put(Pointer.nativeValue(handle), window);
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            System.err.println("Two-finger scrolling unavailable: " + error.getClass().getSimpleName());
        }
    }

    private Pointer observe(int code, Pointer removed, Pointer message) {
        try {
            if (!disabled && code >= 0 && Pointer.nativeValue(removed) == PM_REMOVE) {
                // MSG starts with HWND, UINT message, then pointer-aligned WPARAM and LPARAM.
                int kind = message.getInt(Native.POINTER_SIZE);
                if (kind >= UPDATE && kind <= UP) {
                    Window window = windows.get(Pointer.nativeValue(message.getPointer(0)));
                    if (window != null) {
                        int flags = message.getInt(2L * Native.POINTER_SIZE);
                        int xy = message.getInt(3L * Native.POINTER_SIZE);
                        int id = flags & 0xffff;
                        if (kind != DOWN || isTouch(id)) {
                            EventQueue.invokeLater(() -> deliver(window, kind, flags, xy));
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            EventQueue.invokeLater(gesture::cancel);
            System.err.println("Two-finger input stopped: " + error.getClass().getSimpleName());
        }
        return api.CallNextHookEx(null, code, removed, message);
    }

    private boolean isTouch(int id) {
        IntByReference type = new IntByReference();
        return api.GetPointerType(id, type) && type.getValue() == PT_TOUCH;
    }

    void deliver(Window window, int kind, int flags, int xy) {
        int id = flags & 0xffff;
        int state = flags >>> 16;
        if (!window.isShowing()) return;
        if (kind == UP || (state & CANCELED) != 0) {
            gesture.up(id);
            return;
        }
        GraphicsConfiguration config = window.getGraphicsConfiguration();
        Rectangle bounds = config.getBounds();
        var scale = config.getDefaultTransform();
        Point point = new Point(bounds.x + (int) Math.round(((short) xy - bounds.x) / scale.getScaleX()),
                bounds.y + (int) Math.round(((xy >> 16) - bounds.y) / scale.getScaleY()));
        if (kind == DOWN) {
            Point local = new Point(point);
            SwingUtilities.convertPointFromScreen(local, window);
            Component source = SwingUtilities.getDeepestComponentAt(window, local.x, local.y);
            gesture.down(id, (state & PRIMARY) != 0, source, point);
        } else {
            gesture.move(id, point);
        }
    }
}

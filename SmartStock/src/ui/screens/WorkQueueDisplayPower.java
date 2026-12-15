package ui.screens;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.LPARAM;
import com.sun.jna.platform.win32.WinDef.WPARAM;
import services.DisplayPowerSchedule;

import javax.swing.Timer;
import java.awt.Window;
import java.time.LocalTime;
import java.time.ZoneId;

/** Runs on the Swing event thread, which owns the Windows execution-state request. */
final class WorkQueueDisplayPower {
    private static final System.Logger LOG = System.getLogger(WorkQueueDisplayPower.class.getName());
    private static final int WM_SYSCOMMAND = 0x0112;
    private static final int SC_MONITORPOWER = 0xF170;
    private static final int MONITORS_ON = -1;
    private static final int MONITORS_OFF = 2;
    private static final int ES_CONTINUOUS = 0x80000000;
    private static final int ES_SYSTEM_REQUIRED = 0x00000001;
    private static final int ES_DISPLAY_REQUIRED = 0x00000002;

    private final Window window;
    private final Timer timer = new Timer(5000, e -> applySchedule());
    private DisplayPowerSchedule schedule;
    private ZoneId zone;
    private Boolean appliedOff;
    private boolean executionStateActive;
    private boolean failed;

    WorkQueueDisplayPower(Window window) {
        this.window = window;
        timer.start();
    }

    void setSchedule(DisplayPowerSchedule schedule, ZoneId zone) {
        this.schedule = schedule;
        this.zone = zone;
        applySchedule();
    }

    private void applySchedule() {
        if (!window.isShowing()) return;
        try {
            if (schedule != null) {
                boolean off = schedule.isOffAt(LocalTime.now(zone));
                if (appliedOff == null || appliedOff != off) {
                    setExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED | (off ? 0 : ES_DISPLAY_REQUIRED));
                    executionStateActive = true;
                    setMonitorsOff(off);
                    appliedOff = off;
                }
            } else {
                releasePowerRequest();
            }
            failed = false;
        } catch (RuntimeException | LinkageError ex) {
            if (!failed) LOG.log(System.Logger.Level.WARNING, "Could not apply scheduled monitor power", ex);
            failed = true;
        }
    }

    private void setMonitorsOff(boolean off) {
        HWND handle = new HWND(Native.getComponentPointer(window));
        User32.INSTANCE.DefWindowProc(handle, WM_SYSCOMMAND, new WPARAM(SC_MONITORPOWER),
                new LPARAM(off ? MONITORS_OFF : MONITORS_ON));
    }

    private static void setExecutionState(int flags) {
        if (Kernel32.INSTANCE.SetThreadExecutionState(flags) == 0) {
            throw new IllegalStateException("Windows rejected the display power request");
        }
    }

    private void releasePowerRequest() {
        if (!executionStateActive) return;
        try {
            if (Boolean.TRUE.equals(appliedOff) && window.isDisplayable()) setMonitorsOff(false);
        } finally {
            setExecutionState(ES_CONTINUOUS);
            executionStateActive = false;
            appliedOff = null;
        }
    }

    void close() {
        timer.stop();
        try {
            releasePowerRequest();
        } catch (RuntimeException | LinkageError ex) {
            LOG.log(System.Logger.Level.WARNING, "Could not release the display power request", ex);
        }
    }
}

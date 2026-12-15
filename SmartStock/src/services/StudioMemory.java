package services;

import com.sun.jna.Platform;
import com.sun.jna.platform.mac.SystemB;
import com.sun.jna.platform.unix.LibCAPI.size_t;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;

/** Native memory checks also work in older updater runtimes without jdk.management. */
final class StudioMemory {
    private StudioMemory() { }

    static long availablePhysical() {
        // HotSpot on macOS reports only free pages, even when the OS can
        // readily reclaim file cache. Use the native estimate when available.
        if (Platform.isMac()) {
            long available = nativeAvailable();
            if (available > 0) return available;
        }
        try {
            var os = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.OperatingSystemMXBean extended)
                return Math.max(0, extended.getFreeMemorySize());
        } catch (LinkageError unavailable) { /* Older packaged Java runtime. */ }
        return nativeAvailable();
    }

    static long nativeAvailable() {
        try {
            if (Platform.isMac()) return macAvailable();
            if (Platform.isWindows()) {
                var memory = new com.sun.jna.platform.win32.WinBase.MEMORYSTATUSEX();
                if (com.sun.jna.platform.win32.Kernel32.INSTANCE.GlobalMemoryStatusEx(memory))
                    return Math.max(0, memory.ullAvailPhys.longValue());
            }
        } catch (LinkageError | RuntimeException unavailable) { /* No usable native measurement. */ }
        return 0;
    }

    private static long macAvailable() {
        SystemB system = SystemB.INSTANCE;
        int host = system.mach_host_self();
        try {
            var pageSize = new LongByReference();
            var stats = new SystemB.VMStatistics64();
            var count = new IntByReference(stats.size() / Integer.BYTES);
            if (system.host_page_size(host, pageSize) != 0
                    || system.host_statistics64(host, SystemB.HOST_VM_INFO64, stats, count) != 0) return 0;
            var level = new IntByReference();
            var length = new size_t.ByReference(Integer.BYTES);
            boolean normal = system.sysctlbyname("kern.memorystatus_vm_pressure_level", level.getPointer(),
                    length, null, size_t.ZERO) == 0 && level.getValue() == 1; // DISPATCH_MEMORYPRESSURE_NORMAL
            return macAvailableBytes(pageSize.getValue(), Integer.toUnsignedLong(stats.free_count),
                    Integer.toUnsignedLong(stats.inactive_count), Integer.toUnsignedLong(stats.external_page_count),
                    Integer.toUnsignedLong(stats.speculative_count), normal);
        } finally {
            system.mach_port_deallocate(system.mach_task_self(), host);
        }
    }

    static long macAvailableBytes(long pageSize, long free, long inactive, long fileBacked,
                                  long speculative, boolean normalPressure) {
        // Speculative pages are already counted as free. Bound the cache estimate
        // by both inactive and file-backed pages, and count none under pressure.
        long cache = normalPressure ? Math.min(inactive, Math.max(0, fileBacked - speculative)) : 0;
        return (free + cache) * pageSize;
    }
}

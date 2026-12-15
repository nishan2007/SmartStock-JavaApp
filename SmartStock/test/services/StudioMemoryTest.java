package services;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StudioMemoryTest {
    @Test void macEstimateExcludesSpeculativeAndNonFileBackedPages() {
        long page = 16_384L;
        assertEquals(14 * page, StudioMemory.macAvailableBytes(page, 4, 15, 13, 3, true));
        assertEquals(9 * page, StudioMemory.macAvailableBytes(page, 4, 5, 13, 3, true));
        assertEquals(4 * page, StudioMemory.macAvailableBytes(page, 4, 15, 2, 3, true));
        assertEquals(4 * page, StudioMemory.macAvailableBytes(page, 4, 15, 13, 3, false));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.MAC)
    void macNativeEstimateFitsPhysicalMemory() {
        long available = StudioMemory.nativeAvailable();
        var os = (com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        assertTrue(available > 0 && available <= os.getTotalMemorySize());
        assertTrue(StudioMemory.availablePhysical() > 0);
    }

    @Test void memoryIsAvailableThroughWindowsWithoutTheOptionalJavaModule() {
        org.junit.jupiter.api.Assumptions.assumeTrue(com.sun.jna.Platform.isWindows());
        assertTrue(StudioMemory.nativeAvailable()>0);
        assertTrue(StudioMemory.availablePhysical()>0);
    }
}

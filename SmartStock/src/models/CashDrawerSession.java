package models;

import java.math.BigDecimal;
import java.sql.Timestamp;

public record CashDrawerSession(
        long sessionId,
        long cashDrawerId,
        int locationId,
        String deviceId,
        String drawerName,
        String deviceName,
        BigDecimal openingCash,
        BigDecimal expectedCash,
        BigDecimal countedCash,
        BigDecimal cashToRemove,
        BigDecimal variance,
        String status,
        Timestamp openedAt,
        String openedByName,
        Integer mainCashierUserId,
        String mainCashierName,
        Integer currentCashierUserId,
        String currentCashierName,
        Timestamp closedAt,
        String closedByName,
        Integer balancedByUserId,
        String balancedByName,
        String openingNotes,
        String closingNotes,
        String closingReport,
        OverseasCash overseasCash
) {
    /** Snapshot at close, independent of the register count and any later fund activity. */
    public record OverseasCash(BigDecimal expected, BigDecimal counted, String reason) {}

    public CashDrawerSession(long sessionId, long cashDrawerId, int locationId, String deviceId,
                             String drawerName, String deviceName, BigDecimal openingCash, BigDecimal expectedCash,
                             BigDecimal countedCash, BigDecimal cashToRemove, BigDecimal variance, String status,
                             Timestamp openedAt, String openedByName, Integer mainCashierUserId, String mainCashierName,
                             Integer currentCashierUserId, String currentCashierName, Timestamp closedAt, String closedByName,
                             Integer balancedByUserId, String balancedByName, String openingNotes, String closingNotes,
                             String closingReport) {
        this(sessionId, cashDrawerId, locationId, deviceId, drawerName, deviceName, openingCash, expectedCash,
                countedCash, cashToRemove, variance, status, openedAt, openedByName, mainCashierUserId, mainCashierName,
                currentCashierUserId, currentCashierName, closedAt, closedByName, balancedByUserId, balancedByName,
                openingNotes, closingNotes, closingReport, null);
    }

    public boolean isOpen() {
        return "OPEN".equalsIgnoreCase(status);
    }
}

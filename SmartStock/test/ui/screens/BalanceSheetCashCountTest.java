package ui.screens;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BalanceSheetCashCountTest {
    @Test
    void displayedGuyanaDollarsCanBePastedBackIntoACashEntry() {
        BigDecimal amount = new BigDecimal("123400");
        assertEquals(amount, BalanceSheet.parseWholeGydAmount(BalanceSheet.money(amount)));
    }

    @Test
    void distinguishesBalancedShortAndOverCounts() {
        BigDecimal difference = new BigDecimal("1000");
        String amount = "G$1,000";
        assertEquals("Cash balanced", BalanceSheet.cashVarianceText(new BigDecimal("0.00"), false));
        assertEquals("Short by " + amount, BalanceSheet.cashVarianceText(difference.negate(), false));
        assertEquals("Over by " + amount, BalanceSheet.cashVarianceText(difference, false));
    }

    @Test
    void savedSheetWithoutCountsDoesNotReportAShortageOrAMatch() {
        assertEquals("Count unavailable", BalanceSheet.cashVarianceText(new BigDecimal("-155000"), true));
        assertEquals("Count unavailable", BalanceSheet.cashVarianceText(BigDecimal.ZERO, true));
    }
}

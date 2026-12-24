package Receipt;

import org.junit.jupiter.api.Test;
import services.LanApiClient.CustomerOpenBalance;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AccountStatementFormatterTest {
    @Test void compactBillUsesStoreDatesAndOnlyCountsOutstandingAmounts() {
        long time = Instant.parse("2026-12-02T02:00:00Z").toEpochMilli();
        var items = List.of(new services.LanApiClient.StatementItem("Blue pen", 2, BigDecimal.valueOf(200), 0, null),
                new services.LanApiClient.StatementItem("Large school notebook with a green hardcover and ruled pages",
                        1, BigDecimal.valueOf(300), 0, null));
        var partial = new CustomerOpenBalance("SALE", 1L, "R1", time, BigDecimal.valueOf(500),
                BigDecimal.valueOf(200), BigDecimal.valueOf(300), false, items);
        var order = new CustomerOpenBalance("CUSTOM_ORDER", 2L, "C2", time + 86400000, BigDecimal.valueOf(150),
                BigDecimal.ZERO, BigDecimal.valueOf(150), true,
                List.of(new services.LanApiClient.StatementItem("Shirt", 1, BigDecimal.valueOf(200), 0, BigDecimal.valueOf(50))));
        var paid = new CustomerOpenBalance("SALE", 3L, "PAID-3", time, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO);
        var bill = AccountStatementFormatter.itemized("Shop", "Customer", "123", List.of(partial, order, paid),
                Instant.ofEpochMilli(time), ZoneId.of("America/Guyana"));
        assertTrue(bill.contains("2026-12-01  Sale R1"));
        assertTrue(bill.contains("2026-12-02  Delivered order C2"));
        assertTrue(bill.contains("2 x Blue pen"));
        assertTrue(bill.contains("ruled pages"));
        assertTrue(bill.contains("Paid " + utils.CurrencyFormatter.format(200)));
        assertTrue(bill.contains("Refunded"));
        assertFalse(bill.contains("PAID-3"));
        assertTrue(bill.lines().anyMatch(l -> l.startsWith("TOTAL DUE") && l.endsWith(utils.CurrencyFormatter.format(450))));
        assertTrue(bill.lines().allMatch(l -> !l.isBlank() && l.length() <= 40));
    }

    @Test void includesPartialBalancesAndExcludesSettledDocuments() {
        var partial = new CustomerOpenBalance("SALE", 1L, "REC-1", 1000,
                new BigDecimal("500"), new BigDecimal("200"), new BigDecimal("300"));
        var paid = new CustomerOpenBalance("SALE", 2L, "REC-PAID", 1000,
                new BigDecimal("500"), new BigDecimal("500"), BigDecimal.ZERO);
        String result = AccountStatementFormatter.format("Shop", "Customer", "123",
                List.of(partial, paid), Instant.EPOCH, ZoneId.of("UTC"));
        assertTrue(result.contains("REC-1"));
        assertFalse(result.contains("REC-PAID"));
        assertTrue(result.contains("TOTAL DUE: " + utils.CurrencyFormatter.format(new BigDecimal("300"))));
        assertTrue(result.contains("Open entries: 1"));
        assertTrue(result.lines().allMatch(line -> line.length() <= 40));
    }

    @Test void emptyAccountHasNoUnpaidPurchases() {
        String result = AccountStatementFormatter.format("Shop", "Customer", "123",
                List.of(), Instant.EPOCH, ZoneId.of("UTC"));
        assertTrue(result.contains("No unpaid purchases"));
        assertTrue(result.contains("No payment recorded"));
    }
}

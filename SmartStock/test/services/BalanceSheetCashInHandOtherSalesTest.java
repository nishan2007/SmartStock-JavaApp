package services;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class BalanceSheetCashInHandOtherSalesTest {
    @Test
    void otherCashSalesAreAddedToDrawerCashInHand() {
        List<ServerBalanceSheetService.SheetLine> result = ServerBalanceSheetService.includeOtherCashInDrawerCash(
                List.of(new ServerBalanceSheetService.SheetLine("POS-01 / DRAW 1 CIH", new BigDecimal("181040"))),
                List.of(new ServerBalanceSheetService.SheetLine("OTHER CASH", new BigDecimal("150780"))));

        assertEquals(2, result.size());
        assertEquals("Other cash sales", result.get(1).label());
        assertEquals(new BigDecimal("150780"), result.get(1).amount());
        assertEquals(new BigDecimal("331820"), result.stream().map(ServerBalanceSheetService.SheetLine::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Test
    void recalculationReplacesExistingOtherCashInsteadOfDoublingIt() {
        List<ServerBalanceSheetService.SheetLine> result = ServerBalanceSheetService.includeOtherCashInDrawerCash(
                List.of(new ServerBalanceSheetService.SheetLine("Other cash sales", new BigDecimal("100"))),
                List.of(new ServerBalanceSheetService.SheetLine("OTHER CASH", new BigDecimal("250"))));

        assertEquals(1, result.size());
        assertEquals(new BigDecimal("250"), result.get(0).amount());
    }

    @Test
    void balanceCfUsesCountedCashAndNetBankMovementsWithoutDeductingRegisterRefundsTwice() {
        var income = List.of(
                new ServerBalanceSheetService.SheetLine("POS CASH", new BigDecimal("100")),
                new ServerBalanceSheetService.SheetLine("ORDER CASH", new BigDecimal("200")),
                new ServerBalanceSheetService.SheetLine("INVOICE CASH", new BigDecimal("300")),
                new ServerBalanceSheetService.SheetLine("OTHER CASH", new BigDecimal("400")),
                new ServerBalanceSheetService.SheetLine("BANK_TRANSFER", new BigDecimal("25")),
                new ServerBalanceSheetService.SheetLine("ACCOUNT CHARGES", new BigDecimal("500")),
                new ServerBalanceSheetService.SheetLine("ORDER ACCOUNT", new BigDecimal("600")),
                new ServerBalanceSheetService.SheetLine("INVOICE ACCOUNT", new BigDecimal("700")),
                new ServerBalanceSheetService.SheetLine("POS CARD", new BigDecimal("800")),
                new ServerBalanceSheetService.SheetLine("ORDER CREDIT", new BigDecimal("900")),
                new ServerBalanceSheetService.SheetLine("INVOICE CREDIT", new BigDecimal("1000")),
                new ServerBalanceSheetService.SheetLine("MMG", new BigDecimal("1100")),
                new ServerBalanceSheetService.SheetLine("CHEQUES", new BigDecimal("1200")));
        var accountPayments = List.of(
                new ServerBalanceSheetService.SheetLine("POS CASH / Draw #1", new BigDecimal("75")),
                new ServerBalanceSheetService.SheetLine("BANK_TRANSFER / No draw", new BigDecimal("20")),
                new ServerBalanceSheetService.SheetLine("POS CARD / Draw #1", new BigDecimal("100")),
                new ServerBalanceSheetService.SheetLine("ACCOUNT_CREDIT / No draw", new BigDecimal("50")));
        var bankTransactions = List.of(
                new ServerBalanceSheetService.BankTransactionLine("Banked cheque", "RECEIVED", new BigDecimal("45"), "CHEQUE_DEPOSIT"),
                new ServerBalanceSheetService.BankTransactionLine("Cheque deposit - Sale #12", "RECEIVED", new BigDecimal("60"), null),
                new ServerBalanceSheetService.BankTransactionLine("Cheque deposit", "RECEIVED", new BigDecimal("15"), ""),
                new ServerBalanceSheetService.BankTransactionLine("Payroll", "PAID", new BigDecimal("30"), "PAYROLL"));
        var expenses = List.of(
                new ServerBalanceSheetService.SheetLine("Other - Supplies", new BigDecimal("20")),
                new ServerBalanceSheetService.SheetLine("SALE REFUND - R1 (CASH)", new BigDecimal("50")),
                new ServerBalanceSheetService.SheetLine("INVOICE REFUND - I1 (BANK_TRANSFER)", new BigDecimal("10")));

        assertEquals(new BigDecimal("980"), ServerBalanceSheetService.calculateBalanceCf(
                new BigDecimal("80"), new BigDecimal("900"), income, accountPayments, expenses, bankTransactions));
    }
}

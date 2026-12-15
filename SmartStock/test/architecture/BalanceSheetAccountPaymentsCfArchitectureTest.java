package architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BalanceSheetAccountPaymentsCfArchitectureTest {
    @Test
    void everyBalanceCfCalculationUsesTheSameCashAndBankRules() throws Exception {
        String source = Files.readString(Path.of("src/services/ServerBalanceSheetService.java"));

        assertTrue(source.contains("calculateBalanceCf(balanceBf, cashInHand, income, accountPayments, expenses, bankTransactions)"),
                "The standalone balance-sheet load must use the shared C/F calculation.");
        assertTrue(source.contains("calculateBalanceCf(bf, cash, income, accountPayments, expenses, bank)"),
                "The workspace balance-sheet load must use the shared C/F calculation.");
        assertTrue(source.contains("calculateBalanceCf(beforeSheet.balanceBf(), cashInHand, income, beforeSheet.accountPayments(),"),
                "A revision must use the shared C/F calculation with the captured drawer cash and account payments.");
    }
}

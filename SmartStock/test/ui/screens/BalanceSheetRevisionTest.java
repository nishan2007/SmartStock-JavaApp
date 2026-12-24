package ui.screens;

import org.junit.jupiter.api.Test;
import javax.swing.*;
import static org.junit.jupiter.api.Assertions.*;

class BalanceSheetRevisionTest {
    @Test void savingWithoutPressingEnterCommitsTheNewExpenseAmount() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable expenses = new JTable(new Object[][]{{300}, {0}}, new Object[]{"Amount"});
            assertTrue(expenses.editCellAt(1, 0));
            ((JTextField) expenses.getEditorComponent()).setText("200");
            BalanceSheet.finishRevisionEdits(expenses, new JTable());
            assertEquals("200", expenses.getValueAt(1, 0));
            assertFalse(expenses.isEditing());
        });
    }
}

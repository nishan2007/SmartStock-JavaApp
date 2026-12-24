package ui.screens;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.table.AbstractTableModel;

import static services.OverseasCashService.COUNT_DENOMINATIONS;

/** Separate store-fund cash. Only quantities are input, even at close. */
final class OverseasNoteCount extends AbstractTableModel {
    private final Object[] quantities = new Object[COUNT_DENOMINATIONS.size()];

    @Override public int getRowCount() { return quantities.length + 1; }
    @Override public int getColumnCount() { return 3; }
    @Override public String getColumnName(int col) {
        return switch (col) {
            case 0 -> "Note";
            case 1 -> "Qty";
            default -> "Line total";
        };
    }

    @Override public boolean isCellEditable(int row, int col) {
        return row < quantities.length && col == 1;
    }

    @Override public void setValueAt(Object value, int row, int col) {
        if (!isCellEditable(row, col)) return;
        quantities[row] = value;
        fireTableRowsUpdated(row, quantities.length);
    }

    void reset(boolean zero) {
        java.util.Arrays.fill(quantities, zero ? 0 : null);
        fireTableDataChanged();
    }

    Map<String, Integer> snapshot() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int row = 0; row < quantities.length; row++) {
            int qty = BalanceSheetUi.quantity(quantities[row]);
            if (qty >= 0) counts.put(COUNT_DENOMINATIONS.get(row).toString(), qty);
        }
        return Map.copyOf(counts);
    }

    void restore(Map<String, Integer> counts) {
        for (int row = 0; row < quantities.length; row++) {
            Integer qty = counts == null ? null : counts.get(COUNT_DENOMINATIONS.get(row).toString());
            quantities[row] = qty == null || qty < 0 ? null : qty;
        }
        fireTableDataChanged();
    }

    @Override public Object getValueAt(int row, int col) {
        if (row == quantities.length) {
            if (col == 0) return "TOTAL";
            if (col == 1) return "";
            BigDecimal amount = subtotal();
            return amount == null ? "Invalid" : BalanceSheet.money(amount);
        }
        int note = COUNT_DENOMINATIONS.get(row);
        if (col == 0) return BalanceSheet.money(BigDecimal.valueOf(note));
        if (col == 1) return quantities[row];
        int qty = BalanceSheetUi.quantity(quantities[row]);
        return qty < 0 ? "—" : BalanceSheet.money(BigDecimal.valueOf((long) note * qty));
    }

    BigDecimal subtotal() {
        long sum = 0;
        for (int i = 0; i < quantities.length; i++) {
            if (quantities[i] == null) continue;
            int qty = BalanceSheetUi.quantity(quantities[i]);
            if (qty < 0) return null;
            sum += (long) COUNT_DENOMINATIONS.get(i) * qty;
        }
        return BigDecimal.valueOf(sum);
    }

    BigDecimal confirmedTotal() {
        for (Object qty : quantities) if (qty == null) return null;
        return subtotal();
    }
}

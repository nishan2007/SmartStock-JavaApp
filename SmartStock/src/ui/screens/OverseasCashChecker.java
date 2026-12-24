package ui.screens;

import com.google.gson.JsonObject;
import services.OverseasCashService;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;

import static services.OverseasCashService.COUNT_DENOMINATIONS;
import static ui.screens.BalanceSheet.money;
import static ui.screens.BalanceSheetUi.*;

/** Independent of normal C/F, float and drawer counts. */
final class OverseasCashChecker extends JPanel {
    private boolean saved;
    private boolean updating;
    private BigDecimal expected = BigDecimal.ZERO;
    private final JLabel totals = label("No overseas cash balance loaded", 14, true);
    private final JTextField reason = new JTextField();
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Note", "Quantity", "Value"}, 0) {
        @Override public boolean isCellEditable(int row, int column) {
            return !saved && column == 1;
        }
    };
    private final JTable table = new JTable(model);

    JTable countTable() { return table; }
    JTextField reasonField() { return reason; }

    OverseasCashChecker() {
        super(new BorderLayout(8, 8));
        setOpaque(false);
        table.getAccessibleContext().setAccessibleName("Overseas cash count");
        add(countPane(table), BorderLayout.CENTER);
        style(reason, () -> DeckersSwing.styleField(reason));
        JLabel prompt = label("Shortage / overage reason", 13, true);
        prompt.setLabelFor(reason);
        JPanel bottom = panel();
        bottom.setLayout(new BorderLayout(10, 8));
        bottom.add(totals, BorderLayout.NORTH);
        bottom.add(prompt, BorderLayout.WEST);
        bottom.add(reason);
        add(bottom, BorderLayout.SOUTH);
        model.addTableModelListener(event -> {
            if (!updating) recalculate();
        });
    }

    void showPlaceholder(String text) {
        table.setEnabled(false);
        reason.setEditable(false);
        totals.setText(text);
        neutralBanner(totals);
    }

    void display(OverseasCashService.FundReport fund, boolean saved, boolean preserve) {
        boolean retainInput = preserve && !saved && !this.saved && model.getRowCount() > 0;
        this.saved = saved;
        expected = fund == null ? BigDecimal.ZERO : BalanceSheet.defaultZero(fund.carriedForward());
        var check = fund == null ? null : fund.verification();
        if (!retainInput) {
            updating = true;
            model.setRowCount(0);
            for (int note : COUNT_DENOMINATIONS) {
                int count = check == null ? 0 : check.denominations().getOrDefault(Integer.toString(note), 0);
                model.addRow(new Object[]{money(BigDecimal.valueOf(note)), count, ""});
            }
            reason.setText(check == null ? "" : check.reason());
            updating = false;
        }
        reason.setEditable(!saved && fund != null);
        table.setEnabled(fund != null && (!saved || check != null));
        recalculate();
        if (saved && check == null) {
            showPlaceholder("No overseas cash count saved for this submission.");
        } else if (fund == null) {
            showPlaceholder("No overseas cash balance loaded.");
        }
    }

    private BigDecimal recalculate() {
        updating = true;
        BigDecimal count = BigDecimal.ZERO;
        boolean valid = true;
        try {
            for (int row = 0; row < model.getRowCount(); row++) {
                int q = quantity(model.getValueAt(row, 1));
                if (q < 0) {
                    valid = false;
                    model.setValueAt("Invalid quantity", row, 2);
                    continue;
                }
                BigDecimal amount = BigDecimal.valueOf((long) COUNT_DENOMINATIONS.get(row) * q);
                count = count.add(amount);
                model.setValueAt(money(amount), row, 2);
            }
        } finally {
            updating = false;
        }
        BigDecimal difference = count.subtract(expected);
        banner(totals, valid && difference.signum() == 0);
        totals.setText(valid ? "<html>Counted " + money(count) + " &nbsp; · &nbsp; "
                + BalanceSheet.cashVarianceText(difference, false) + "</html>" : "Enter non-negative whole quantities.");
        return valid ? count : null;
    }

    JsonObject submission() {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
            throw new IllegalArgumentException("Finish entering the overseas cash count.");
        }
        BigDecimal count = recalculate();
        if (count == null) throw new IllegalArgumentException("Correct the overseas cash quantities.");
        if (count.compareTo(expected) != 0 && reason.getText().isBlank()) {
            throw new IllegalArgumentException("Enter a reason for the overseas cash shortage or overage.");
        }
        JsonObject input = new JsonObject();
        JsonObject counts = new JsonObject();
        for (int row = 0; row < model.getRowCount(); row++) {
            counts.addProperty(COUNT_DENOMINATIONS.get(row).toString(), quantity(model.getValueAt(row, 1)));
        }
        input.add("denominations", counts);
        input.addProperty("expected", expected);
        input.addProperty("reason", reason.getText().trim());
        return input;
    }
}

package ui.screens;

import services.OverseasCashService.DrawerCash;
import ui.components.LoadingStatePanel;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.table.TableModel;
import java.awt.*;
import java.math.BigDecimal;

import static javax.swing.BorderFactory.*;
import static ui.design.DeckersPalette.*;
import static ui.screens.BalanceSheetUi.*;

final class BalanceDrawView extends JPanel {
    final JLabel title = label("Balance Draw", 27, true);
    private final JLabel openLabel = label("Open", 13, true);
    private final JPanel state = row(openLabel);
    final JLabel statusLabel = label("Loading draw status…", 14, false);
    final JLabel drawerLabel = value(), mainCashierLabel = value(), currentCashierLabel = value(), openedLabel = value();
    final JLabel expectedLabel = value(), countedLabel = value(), floatLabel = value(), varianceLabel = value();
    final JLabel cihLabel = value(), draftStatusLabel = label(" ", 14, false);
    final JButton startButton = new JButton("Start Draw"), calculateFloatButton = button("Calculate Float");
    final JButton clearQtyButton = button("Clear Qty"), handoverButton = button("Confirm Handover");
    final JButton closeButton = new JButton("Close Draw"), editClosedButton = button("Edit Closed Draw");
    final JButton reprintCloseButton = button("Reprint Draw Close Receipt");
    final JButton refreshButton = button("Refresh"), backButton = button("Main Menu");
    final LoadingStatePanel loadingState = new LoadingStatePanel();
    final JTable denominationTable;
    final OverseasNoteCount notes = new OverseasNoteCount();
    final JTable overseasTable = new JTable(notes);
    final JTextField overseasReasonField = new JTextField();
    private final JButton zero = button("Zero all");
    private final JLabel overseasExpected = value(), overseasCounted = value(), difference = value();
    private final JLabel handOver = label("", 14, true);
    private final JPanel overseasPanel;
    private BigDecimal expected;
    private boolean spacious;

    BalanceDrawView(TableModel register) {
        super(new BorderLayout());
        denominationTable = new JTable(register);
        JPanel body = panel();
        body.setBorder(createEmptyBorder(12, 16, 12, 16));
        body.add(header(), BorderLayout.NORTH);
        JPanel counters = new JPanel(new BorderLayout(12, 0)) {
            @Override public void doLayout() {
                int width = (int) (getWidth() * .45);
                if (overseasPanel.getPreferredSize().width != width)
                    overseasPanel.setPreferredSize(new Dimension(width, 0));
                super.doLayout();
            }
        };
        counters.setOpaque(false);
        counters.add(registerPanel(), BorderLayout.CENTER);
        overseasPanel = overseasPanel();
        overseasPanel.setVisible(false);
        counters.add(overseasPanel, BorderLayout.EAST);
        body.add(counters);
        body.add(footer(), BorderLayout.SOUTH);
        add(page(body, 1120, 620));
        style(this, () -> setBackground(background()));
        notes.addTableModelListener(e -> updateOverseas());
        zero.addActionListener(e -> {
            cancelEdit(overseasTable);
            notes.reset(true);
        });
        for (JButton b : new JButton[]{startButton, closeButton}) {
            b.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            b.putClientProperty("SmartStock.preserveThemeColors", true);
            b.setUI(new javax.swing.plaf.basic.BasicButtonUI());
            b.setOpaque(true);
            Runnable paint = () -> {
                b.setBackground(b.getModel().isRollover() ? blend(PRIMARY_RED, Color.BLACK, .15) : PRIMARY_RED);
                b.setForeground(Color.WHITE);
                b.setBorder(createEmptyBorder(11, 26, 11, 26));
            };
            style(b, paint);
            b.getModel().addChangeListener(e -> paint.run());
        }
        showSession(false);
    }

    @Override public void updateUI() {
        super.updateUI();
        refreshStyles(this);
    }

    @Override public void doLayout() {
        state.setVisible(getWidth() >= 1500 && openLabel.isVisible());
        boolean large = getWidth() >= 1400 && getHeight() >= 760;
        if (large != spacious) {
            spacious = large;
            refreshStyles(this);
        }
        super.doLayout();
    }

    boolean isSpacious() { return spacious; }

    private static JLabel value() { return label("—", 16, true); }

    private static JPanel metric(String name, JLabel value) {
        JPanel item = new JPanel(new BorderLayout(0, 4));
        item.setOpaque(false);
        item.setBorder(createEmptyBorder(2, 9, 2, 9));
        item.add(label(name, 13, false), BorderLayout.NORTH);
        item.add(value);
        value.addPropertyChangeListener("text", e -> value.setToolTipText(value.getText()));
        return item;
    }

    private JPanel header() {
        JPanel top = panel();
        title.setIconTextGap(10);
        top.add(title, BorderLayout.WEST);
        JPanel details = new JPanel(new GridLayout(1, 4));
        details.setOpaque(false);
        details.add(metric("Session", drawerLabel));
        details.add(metric("Main cashier", mainCashierLabel));
        details.add(metric("Current cashier", currentCashierLabel));
        details.add(metric("Opened", openedLabel));
        JPanel session = panel();
        session.add(details);
        openLabel.setOpaque(true);
        openLabel.setBorder(createEmptyBorder(4, 9, 4, 9));
        style(openLabel, () -> {
            openLabel.setForeground(dark() ? new Color(111, 220, 126) : new Color(24, 122, 38));
            openLabel.setBackground(tileHover(new Color(34, 139, 34)));
        });
        session.add(state, BorderLayout.WEST);
        top.add(session);
        top.add(row(refreshButton, backButton), BorderLayout.EAST);
        top.add(statusLabel, BorderLayout.SOUTH);
        return top;
    }

    private JPanel counter(String heading, JTable table, JPanel actions, JPanel... metrics) {
        JPanel box = panel();
        box.setOpaque(true);
        style(box, () -> {
            box.setBackground(surface());
            box.setBorder(createCompoundBorder(createLineBorder(border()),
                    createCompoundBorder(createMatteBorder(2, 0, 0, 0, table == overseasTable ? CORAL : surface()),
                            createEmptyBorder(12, 14, 14, 14))));
        });
        JPanel top = panel();
        top.add(label(heading, 21, true), BorderLayout.NORTH);
        JPanel summary = new JPanel(new GridLayout(1, metrics.length));
        summary.setOpaque(false);
        for (JPanel metric : metrics) summary.add(metric);
        top.add(summary);
        box.add(top, BorderLayout.NORTH);
        table.putClientProperty("BalanceDraw.notes", true);
        box.add(countPane(table, false, table == overseasTable ? new int[]{1, 2} : new int[]{1, 2, 3}));
        JPanel base = panel();
        base.add(actions, BorderLayout.SOUTH);
        base.setPreferredSize(new Dimension(0, 82));
        box.add(base, BorderLayout.SOUTH);
        return box;
    }

    private JPanel registerPanel() {
        JPanel actions = panel();
        actions.add(row(clearQtyButton, calculateFloatButton), BorderLayout.WEST);
        JPanel remove = panel();
        remove.setOpaque(true);
        style(remove, () -> remove.setBackground(tileHover(CORAL)));
        remove.setBorder(createEmptyBorder(6, 10, 6, 10));
        remove.add(label("Cash to remove", 15, true), BorderLayout.WEST);
        remove.add(cihLabel, BorderLayout.EAST);
        actions.add(remove);
        return counter("Register cash", denominationTable, actions, metric("Expected", expectedLabel),
                metric("Counted", countedLabel), metric("Variance", varianceLabel), metric("Float to keep", floatLabel));
    }

    private JPanel overseasPanel() {
        JPanel actions = panel();
        JPanel line = panel();
        line.add(handOver);
        line.add(zero, BorderLayout.EAST);
        actions.add(line, BorderLayout.NORTH);
        JLabel reason = label("Reason (if different)", 14, false);
        reason.setLabelFor(overseasReasonField);
        actions.add(reason, BorderLayout.WEST);
        style(overseasReasonField, () -> DeckersSwing.styleField(overseasReasonField));
        actions.add(overseasReasonField);
        return counter("Overseas order cash", overseasTable, actions, metric("Expected", overseasExpected),
                metric("Counted", overseasCounted), metric("Difference", difference));
    }

    private JPanel footer() {
        JPanel footer = panel();
        footer.add(row(draftStatusLabel, loadingState));
        footer.add(row(reprintCloseButton, editClosedButton, startButton, handoverButton, closeButton), BorderLayout.EAST);
        return footer;
    }

    void showSession(boolean open) {
        openLabel.setVisible(open);
        startButton.setVisible(!open);
        editClosedButton.setVisible(!open);
        handoverButton.setVisible(open);
        closeButton.setVisible(open);
    }

    void setDraftLoading(boolean loading, boolean canCount, boolean canClose) {
        boolean register = !loading && canCount;
        denominationTable.setEnabled(register);
        clearQtyButton.setEnabled(register);
        calculateFloatButton.setEnabled(register);
        handoverButton.setEnabled(register);
        closeButton.setEnabled(!loading && canClose);
        overseasTable.setEnabled(!loading && canClose);
        zero.setEnabled(!loading && canClose);
    }

    static void cancelEdit(JTable table) {
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
    }

    boolean commitCounts() {
        for (JTable table : new JTable[]{denominationTable, overseasTable}) {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) return false;
        }
        return true;
    }

    void setOverseas(DrawerCash cash, boolean reset, boolean editable) {
        boolean enabled = cash != null && cash.enabled();
        expected = enabled ? cash.expected() : null;
        if (reset || !enabled || !editable) {
            cancelEdit(overseasTable);
            notes.reset(false);
            overseasReasonField.setText("");
        }
        overseasPanel.setVisible(enabled);
        overseasTable.setEnabled(editable);
        overseasReasonField.setEnabled(editable);
        zero.setEnabled(editable);
        updateOverseas();
    }

    private void updateOverseas() {
        if (expected == null) return;
        overseasExpected.setText(BalanceSheet.money(expected));
        BigDecimal amount = notes.subtotal();
        overseasCounted.setText(amount == null ? "Invalid" : BalanceSheet.money(amount));
        BigDecimal total = notes.confirmedTotal();
        if (total == null) {
            showVariance(difference, null);
            handOver.setText("Count every note. No float or change.");
        } else {
            BigDecimal delta = total.subtract(expected);
            showVariance(difference, delta);
            handOver.setText("Hand over " + BalanceSheet.money(total) + " to store fund. No float or change.");
        }
    }

    void showVariance(JLabel target, BigDecimal delta) {
        if (delta == null) {
            target.setText("—");
            style(target, () -> target.setForeground(muted()));
            return;
        }
        target.setText(BalanceSheet.money(delta));
        style(target, () -> target.setForeground(delta.signum() == 0 ? (dark() ? new Color(111, 220, 126) : new Color(24, 122, 38))
                : dark() ? CORAL : blend(CORAL, Color.BLACK, .32)));
    }
}

package ui.screens;

import services.BalanceSheetService.BankTransactionLine;
import services.BalanceSheetService.ChequeDepositOption;
import services.BalanceSheetService.SheetLine;
import services.BalanceSheetService.SubmissionOption;
import ui.components.WrappingToolbarLayout;
import ui.design.DeckersSwing;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.TableModelEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static ui.design.DeckersPalette.*;
import static ui.screens.BalanceSheetUi.*;
import static ui.screens.BalanceSheet.*;

/** The desktop workspace. Data access, authorization and posting remain in the window and services. */
final class BalanceSheetView extends JPanel {
    final JLabel title = label("Balance Sheet", 29, true);
    final JLabel statusLabel = label("Loading balance sheet…", 13, false);
    final JTextField fromField = new JTextField(8);
    final JTextField toField = new JTextField(8);
    final JComboBox<SubmissionOption> savedSheetBox = new JComboBox<>();
    final JButton refresh = button("Refresh");
    final JButton history = button("History");
    final JButton more = button("More");
    final JButton current = button("Current draft");
    final JButton drafts = button("Open drafts");
    final JButton match = button("Match drawers");
    final JButton submit = button("Submit balance sheet", ButtonStyle.PRIMARY);
    final JButton printSaved = button("Print / Export");
    final JButton addExpense = button("+ Log Expense", ButtonStyle.OUTLINE);
    final JButton deleteExpense = button("Delete");
    final JButton addIncome = button("+ Other income", ButtonStyle.OUTLINE);
    final JButton deleteIncome = button("Delete");
    final JButton addPayable = button("+ Add payable", ButtonStyle.OUTLINE);
    final JButton pay = button("Pay");
    final JButton deletePayable = button("Delete");
    final JButton deposit = button("Deposit cheque", ButtonStyle.OUTLINE);
    final JButton overseasWithdrawalButton = button("Withdraw cash", ButtonStyle.OUTLINE);
    final OverseasCashChecker overseasCashChecker = new OverseasCashChecker();

    private final DefaultTableModel incomeModel = readOnly("Type", "Charge", "Cash", "MMG", "Credit", "Cheque", "Transfer", "Total");
    private final DefaultTableModel incomeSummary = readOnly("Type", "Cash", "Non-cash", "Total");
    private final DefaultTableModel paymentModel = readOnly("Description", "Amount");
    private final DefaultTableModel receivableModel = readOnly("Description", "Amount");
    private final DefaultTableModel expenseModel = readOnly("Description", "Amount");
    private final DefaultTableModel payableModel = readOnly("Description", "Amount");
    final DefaultTableModel drawerCashModel = readOnly("Description", "Amount");
    final JTable drawerCashTable = new JTable(drawerCashModel);
    private final DefaultTableModel deviceActivityModel = readOnly("Device", "Sales", "Orders", "Payments");
    private final DefaultTableModel pendingChequeModel = readOnly("Source", "Date", "Payer / Ref", "Amount");
    private final DefaultTableModel bankTransactionModel = readOnly("Transaction", "Amount", "Direction");
    private final DefaultTableModel drawerChecksModel = readOnly("Description", "Amount");

    private final JLabel drawerChecksStatusLabel = label("Checking drawer activity…", 14, false);
    private final JButton reviewChecks = button("Review drawer differences", ButtonStyle.OUTLINE);
    private final CardLayout drawerChecksLayout = new CardLayout();
    private final JPanel drawerChecksContent = new JPanel(drawerChecksLayout);
    private final DefaultTableModel cfCheckerModel = cfCheckerTableModel();
    final JTable cfCheckerTable = new JTable(cfCheckerModel);
    final JTextArea draftNotes = new JTextArea(2, 20);

    private final DefaultTableModel overseasFundModel = readOnly("Date", "Activity", "Received", "Withdrawal");
    private final JLabel badge = label("Loading…", 13, true);
    private final JLabel opening = label("—", 15, false);
    private final JLabel cash = label("—", 15, false);
    private final JButton expenses = button("—", ButtonStyle.LINK);
    private final JLabel adjustments = label("—", 15, false);
    private final JPanel adjustmentLine = line("Transfers and adjustments", adjustments, false);
    private final JLabel closing = label("—", 20, true);
    private final JLabel cfExpectedLabel = label("Expected C/F", 15, true);
    private final JLabel cfVarianceLabel = label("Awaiting balance", 17, true);
    private final Metric income = new Metric("Income");
    private final Metric paid = new Metric("Paid expenses");
    private final Metric outstanding = new Metric("Accounts payable");
    private final Metric net = new Metric("Surplus");
    private final Metric received = new Metric("Bank receipts");
    private final Metric sent = new Metric("Bank payments");
    private final Metric bankNet = new Metric("Net bank activity");
    private final Metric pending = new Metric("Awaiting deposit");
    private final Metric overseasOpening = new Metric("Opening B/F");
    private final Metric overseasReceived = new Metric("Received");
    private final Metric overseasExpenses = new Metric("Withdrawals");
    private final Metric overseasClosing = new Metric("Closing C/F");
    private final JPanel counter = new JPanel(new CardLayout());
    private final CardLayout pages = new CardLayout();
    private final JPanel content = new JPanel(pages);
    private final List<JButton> tabs = new ArrayList<>();
    private final JLabel sync;
    private BigDecimal cfExpectedTotal = BigDecimal.ZERO;
    private boolean updatingCfChecker;
    private boolean validCount = true;
    private boolean saved;
    private boolean loading;
    private boolean spacious;

    @Override public void updateUI() {
        super.updateUI();
        refreshStyles(this);
    }

    @Override public void doLayout() {
        boolean largeDesktop = getWidth() >= 1360 && getHeight() >= 760;
        if (largeDesktop != spacious) {
            spacious = largeDesktop;
            draftNotes.setRows(spacious ? 3 : 2);
            refreshStyles(this);
        }
        // Keep labels and amounts close enough to scan on wide monitors.
        int side = Math.max(16, (getWidth() - 1700) / 2);
        if (getInsets().left != side) setBorder(new EmptyBorder(10, side, 6, side));
        super.doLayout();
    }

    boolean isSpacious() {
        return spacious;
    }

    BalanceSheetView(JLabel sync) {
        super(new BorderLayout(0, 10));
        this.sync = sync;
        setBorder(new EmptyBorder(10, 16, 6, 16));
        putClientProperty("SmartStock.preserveBackground", true);
        style(this, () -> setBackground(background()));
        content.setOpaque(false);
        add(header(), BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
        JPanel footer = panel();
        footer.add(statusLabel);
        footer.add(sync, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);
        selectPage(0);
        resetCfChecker();
        cfCheckerModel.addTableModelListener(e -> {
            if (!updatingCfChecker && e.getType() == TableModelEvent.UPDATE && e.getColumn() == 1) {
                recalculateCfChecker();
            }
        });
        showLoadingState("Loading balance sheet…");
    }

    private JPanel header() {
        title.setIconTextGap(12);
        JPanel identity = panel();
        identity.setLayout(new BorderLayout(0, 1));
        identity.add(title, BorderLayout.NORTH);
        JLabel subtitle = label("Daily cash reconciliation", 13, false);
        title.addPropertyChangeListener("icon", e -> subtitle.setBorder(new EmptyBorder(0,
                title.getIcon() == null ? 0 : title.getIcon().getIconWidth() + title.getIconTextGap(), 0, 0)));
        identity.add(subtitle, BorderLayout.CENTER);
        for (JTextField field : List.of(fromField, toField)) {
            style(field, () -> DeckersSwing.styleField(field));
            field.setToolTipText("YYYY-MM-DD · Press Enter to refresh");
            field.addActionListener(e -> refresh.doClick());
        }
        fromField.getAccessibleContext().setAccessibleName("From date");
        toField.getAccessibleContext().setAccessibleName("To date");
        badge.setOpaque(true);
        badge.setBorder(new EmptyBorder(6,10,6,10));
        style(badge, () -> {
            badge.setBackground(tileHover(CORAL));
            badge.setForeground(accent());
        });
        JPanel controls = new JPanel(new WrappingToolbarLayout());
        controls.setOpaque(false);
        ((FlowLayout)controls.getLayout()).setAlignment(FlowLayout.RIGHT);
        controls.add(badge);
        controls.add(row(label("From", 13, false), fromField, label("To", 13, false), toField));
        controls.add(refresh);
        controls.add(history);
        controls.add(more);
        controls.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { controls.revalidate(); }
        });

        JPanel top = panel();
        top.add(identity, BorderLayout.WEST);
        top.add(controls, BorderLayout.CENTER);
        JPanel nav = panel();
        JPanel strip = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        strip.setOpaque(false);
        addPage(strip, "Overview", overview(), 936, 432);
        addPage(strip, "Accounts", accounts(), 956, 424);
        addPage(strip, "Banking", banking(), 944, 360);
        addPage(strip, "Overseas Shopping", overseas(), 956, 430);
        nav.add(strip);
        nav.add(row(current, drafts), BorderLayout.EAST);
        JPanel header = panel();
        header.add(top, BorderLayout.NORTH);
        header.add(nav);
        return header;
    }

    private void addPage(JPanel nav, String name, Component body, int width, int height) {
        JButton tab = button(name);
        tab.setFont(tab.getFont().deriveFont(15f));
        int index = tabs.size();
        tab.addActionListener(e -> selectPage(index));
        tabs.add(tab);
        nav.add(tab);
        content.add(page(body, width, height), name);
    }

    void selectPage(int index) {
        if (!finishCounts()) return;
        for (int i = 0; i < tabs.size(); i++) tabs.get(i).setSelected(i == index);
        pages.show(content, tabs.get(index).getText());
    }

    boolean finishCounts() {
        for (JTable table : List.of(cfCheckerTable, overseasCashChecker.countTable())) {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing()) {
                table.requestFocusInWindow();
                return false;
            }
        }
        return true;
    }

    boolean hasValidCount() {
        return validCount;
    }

    private JPanel overview() {
        JPanel statement = new JPanel();
        statement.setOpaque(false);
        statement.setLayout(new BoxLayout(statement, BoxLayout.Y_AXIS));
        statement.add(line("Opening balance (B/F)", opening, false));
        statement.add(line("Drawer cash in hand", cash, false));
        expenses.setToolTipText("View paid expenses");
        expenses.getAccessibleContext().setAccessibleName("View paid expenses");
        expenses.setBorderPainted(false);
        expenses.setFont(opening.getFont().deriveFont(Font.BOLD));
        expenses.addActionListener(e -> {
            JScrollPane details = tablePane(new JTable(expenseModel), 1);
            details.setPreferredSize(new Dimension(620, 310));
            JOptionPane.showMessageDialog(this, details, "Paid expenses", JOptionPane.PLAIN_MESSAGE);
        });
        statement.add(line("Paid expenses", expenses, false));
        adjustmentLine.setToolTipText("Remaining change in the reported closing balance, including transfers and drawer refund adjustments.");
        statement.add(adjustmentLine);
        statement.add(line("Closing balance (C/F)", closing, true));

        JPanel left = panel();
        left.add(statement, BorderLayout.NORTH);
        JPanel drawers = panel();
        JPanel drawerHeading = panel();
        drawerHeading.add(label("Drawer sessions", 18, true), BorderLayout.WEST);
        drawerHeading.add(match, BorderLayout.EAST);
        drawers.add(drawerHeading, BorderLayout.NORTH);
        drawers.add(tablePane(drawerCashTable, 1));
        drawerCashTable.getColumnModel().getColumn(1).setMaxWidth(175);
        drawerChecksContent.setOpaque(false);
        drawerChecksStatusLabel.setHorizontalAlignment(SwingConstants.CENTER);
        drawerChecksContent.add(drawerChecksStatusLabel, "status");
        reviewChecks.addActionListener(e -> {
            JScrollPane pane = tablePane(new JTable(drawerChecksModel), 1);
            pane.setPreferredSize(new Dimension(760, 350));
            JOptionPane.showMessageDialog(this, pane, "Drawer checks", JOptionPane.PLAIN_MESSAGE);
        });
        JPanel differenceActions = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        differenceActions.setOpaque(false);
        differenceActions.add(reviewChecks);
        drawerChecksContent.add(differenceActions, "details");
        drawerHeading.add(drawerChecksContent);
        left.add(drawers);
        JPanel notes = panel();
        draftNotes.setLineWrap(true);
        draftNotes.setWrapStyleWord(true);
        draftNotes.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        draftNotes.setMargin(new Insets(4, 8, 4, 8));
        draftNotes.getAccessibleContext().setAccessibleName("Submission notes");
        notes.add(label("Submission notes", 13, true), BorderLayout.NORTH);
        notes.add(new JScrollPane(draftNotes));
        left.add(notes, BorderLayout.SOUTH);

        JPanel count = panel();
        counter.setOpaque(false);
        cfCheckerTable.getAccessibleContext().setAccessibleName("Closing cash count");
        counter.add(countPane(cfCheckerTable), "count");
        JPanel snapshot = panel();
        snapshot.add(label("No denomination count stored with this submission.", 13, false), BorderLayout.NORTH);
        JPanel deviceSales = panel();
        deviceSales.add(label("Device sales", 18, true), BorderLayout.NORTH);
        JTable devices = new JTable(deviceActivityModel);
        deviceSales.add(tablePane(devices, 1, 2, 3));
        devices.getColumnModel().getColumn(0).setPreferredWidth(115);
        snapshot.add(deviceSales);
        snapshot.add(printSaved, BorderLayout.SOUTH);
        counter.add(snapshot, "saved");
        count.add(counter);
        JPanel bottom = panel();
        bottom.add(cfVarianceLabel, BorderLayout.NORTH);
        submit.setFont(submit.getFont().deriveFont(17f));
        bottom.add(submit);
        count.add(bottom, BorderLayout.SOUTH);
        return columns(section("Expected cash", left), section("Cash count", count, cfExpectedLabel));
    }

    private static JPanel line(String caption, JComponent amount, boolean total) {
        JPanel p = panel();
        p.setOpaque(true);
        p.putClientProperty("SmartStock.preserveBackground", true);
        style(p, () -> {
            p.setBackground(total ? tileHover(CORAL) : surface());
            p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0,0,1,0,border()),
                    new EmptyBorder(0,10,0,10)));
            int height = (total ? 42 : 32) + (roomy(p) ? 12 : 0);
            p.setPreferredSize(new Dimension(1, height));
            p.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        });
        p.add(label(caption, total ? 18 : 15, total));
        p.add(amount, BorderLayout.EAST);
        return p;
    }

    private JPanel accounts() {
        JPanel page = panel();
        page.add(strip(income, paid, outstanding, net), BorderLayout.NORTH);
        JPanel grid = new JPanel(new GridLayout(2, 2, 12, 12));
        grid.setOpaque(false);
        JButton payments = button("Account payments");
        payments.addActionListener(e -> {
            JScrollPane detail = tablePane(new JTable(paymentModel), 1);
            detail.setPreferredSize(new Dimension(620, 310));
            JOptionPane.showMessageDialog(this, detail, "Account payments", JOptionPane.PLAIN_MESSAGE);
        });
        grid.add(section("Accounts receivable", tablePane(new JTable(receivableModel), 1), payments));
        deletePayable.setToolTipText("Delete an unpaid expense");
        grid.add(section("Accounts payable", tablePane(new JTable(payableModel), 1), addPayable, pay, deletePayable));
        JButton devices = button("Sales details");
        devices.setToolTipText("Payment methods and device sales");
        devices.addActionListener(e -> {
            JPanel detail = new JPanel(new GridLayout(2,1,0,10));
            detail.add(section("Payment methods", tablePane(new JTable(incomeModel), 1,2,3,4,5,6,7)));
            detail.add(section("Device sales, orders and payments", tablePane(new JTable(deviceActivityModel), 1,2,3)));
            detail.setPreferredSize(new Dimension(Math.min(1000, getWidth() - 100), Math.min(525, getHeight() - 100)));
            JOptionPane.showMessageDialog(this, detail, "Income breakdown", JOptionPane.PLAIN_MESSAGE);
        });
        JTable incomeTable = new JTable(incomeSummary);
        JScrollPane breakdown = tablePane(incomeTable, 1,2,3);
        incomeTable.getColumnModel().getColumn(0).setPreferredWidth(110);
        deleteIncome.setToolTipText("Delete other income");
        grid.add(section("Income", breakdown, devices, addIncome, deleteIncome));
        deleteExpense.setToolTipText("Delete a paid expense");
        grid.add(section("Paid expenses", tablePane(new JTable(expenseModel), 1), addExpense, deleteExpense));
        page.add(grid);
        return page;
    }

    private JPanel banking() {
        JPanel page = panel();
        page.add(strip(received, sent, bankNet, pending), BorderLayout.NORTH);
        JTable cheques = new JTable(pendingChequeModel);
        JScrollPane chequePane = tablePane(cheques, 3);
        cheques.getColumnModel().getColumn(0).setPreferredWidth(85);
        cheques.getColumnModel().getColumn(1).setMinWidth(105);
        cheques.getColumnModel().getColumn(2).setPreferredWidth(185);
        cheques.getColumnModel().getColumn(3).setMinWidth(98);
        JPanel grid = new JPanel(new GridLayout(1, 2, 12, 0));
        grid.setOpaque(false);
        grid.add(section("Bank transactions", tablePane(new JTable(bankTransactionModel), 1)));
        grid.add(section("Cheques to deposit", chequePane, deposit));
        page.add(grid);
        page.add(label("Bank activity includes cheque deposits. Depositing a cheque does not change closing cash.", 13, false), BorderLayout.SOUTH);
        return page;
    }

    private JPanel overseas() {
        JPanel page = panel();
        page.add(strip(overseasOpening, overseasReceived, overseasExpenses, overseasClosing), BorderLayout.NORTH);
        JPanel activity = panel();
        activity.add(label("Count this fund separately from the main drawers.", 14, false), BorderLayout.NORTH);
        JTable activityTable = new JTable(overseasFundModel);
        activity.add(tablePane(activityTable, 2,3));
        activityTable.getColumnModel().getColumn(0).setPreferredWidth(112);
        activityTable.getColumnModel().getColumn(1).setPreferredWidth(210);
        JButton back = button("Back to overview");
        back.addActionListener(e -> selectPage(0));
        activity.add(back, BorderLayout.SOUTH);
        page.add(columns(section("Overseas cash fund", activity, overseasWithdrawalButton),
                section("Cash count", overseasCashChecker)));
        return page;
    }

    private void setMode(boolean loading, boolean saved) {
        this.loading = loading;
        this.saved = saved;
        badge.setText(loading ? "Loading…" : saved ? "Read only" : "Current draft");
        badge.setToolTipText(saved ? "Viewing a submitted balance sheet" : null);
        boolean editable = !loading && !saved;
        for (JButton button : List.of(submit, match, drafts, addExpense, deleteExpense, addIncome,
                deleteIncome, addPayable, deletePayable, pay, deposit, overseasWithdrawalButton)) {
            button.setEnabled(editable);
            button.setVisible(!saved);
        }
        printSaved.setEnabled(saved);
        history.setEnabled(!loading);
        current.setVisible(saved);
        sync.setVisible(!saved);
        expenses.setEnabled(!loading);
        draftNotes.setEditable(editable);
        cfCheckerTable.setEnabled(editable);
        ((CardLayout) counter.getLayout()).show(counter, saved ? "saved" : "count");
        cfVarianceLabel.setVisible(!saved);
    }

    void renderSheet(services.BalanceSheetService.BalanceSheet sheet, boolean liveRefreshing) {
        setMode(false, sheet.submissionId() != null);
        if (saved) {
            resetCfChecker();
            draftNotes.setText(sheet.notes() == null ? "" : sheet.notes());
        }
        overseasFundModel.setRowCount(0);
        var fund = sheet.overseasCash();
        overseasCashChecker.display(fund, saved, liveRefreshing);
        overseasWithdrawalButton.setEnabled(!saved && fund != null);
        if (fund != null) {
            overseasOpening.showAmount(money(fund.broughtForward()));
            overseasReceived.showAmount(money(fund.received()));
            overseasExpenses.showAmount(money(fund.expenses()));
            overseasClosing.showAmount(money(fund.carriedForward()));
            for (var line : fund.lines()) {
                overseasFundModel.addRow(new Object[]{line.date(), line.description(),
                        money(line.received()), money(line.expense())});
            }
        } else {
            for (Metric m : List.of(overseasOpening, overseasReceived, overseasExpenses, overseasClosing)) m.showAmount("—");
            overseasFundModel.addRow(new Object[]{"", "No overseas cash snapshot", "", ""});
        }
        fillIncome(sheet.income(), sheet.totalIncome());
        fill(receivableModel, sheet.receivables(), sheet.totalReceivables());
        List<SheetLine> payments = sheet.accountPayments() == null ? List.of() : sheet.accountPayments();
        fill(paymentModel, payments, totalLines(payments));
        fill(expenseModel, sheet.expenses(), sheet.totalExpenses());
        fill(payableModel, sheet.payables(), sheet.totalPayables());
        fill(drawerCashModel, sheet.drawerCash(), sheet.cashInHand());
        fillDeviceActivity(sheet.deviceSales(), sheet.deviceOrders(), sheet.devicePayments());
        fillBankTransactions(sheet.bankTransactions());
        fillPendingCheques(sheet.pendingCheques());
        renderDrawerChecks(sheet.drawerChecks());

        opening.setText(money(sheet.balanceBf()));
        cash.setText(money(sheet.cashInHand()));
        expenses.setText(money(defaultZero(sheet.totalExpenses()).negate()));
        cfExpectedTotal = defaultZero(sheet.balanceCf());
        closing.setText(money(cfExpectedTotal));
        // Keep the reported C/F authoritative, including bank movements and refunds already in drawer cash.
        BigDecimal remainder = cfExpectedTotal.subtract(defaultZero(sheet.balanceBf()))
                .subtract(defaultZero(sheet.cashInHand())).add(defaultZero(sheet.totalExpenses()));
        adjustmentLine.setVisible(remainder.signum() != 0);
        adjustments.setText(money(remainder));
        income.showAmount(money(sheet.totalIncome()));
        paid.showAmount(money(sheet.totalExpenses()));
        outstanding.showAmount(money(sheet.totalPayables()));
        BigDecimal result = defaultZero(sheet.totalIncome()).subtract(defaultZero(sheet.totalExpenses()))
                .subtract(defaultZero(sheet.totalPayables()));
        net.caption.setText(result.signum() < 0 ? "Deficit" : "Surplus");
        net.showAmount(money(result.abs()));
        BigDecimal in = BigDecimal.ZERO, out = BigDecimal.ZERO, waiting = BigDecimal.ZERO;
        if (sheet.bankTransactions() != null) for (var line : sheet.bankTransactions()) {
            if ("RECEIVED".equals(line.direction())) in = in.add(defaultZero(line.amount()));
            if ("PAID".equals(line.direction())) out = out.add(defaultZero(line.amount()));
        }
        if (sheet.pendingCheques() != null) for (var cheque : sheet.pendingCheques()) {
            waiting = waiting.add(defaultZero(cheque.amount()));
        }
        received.showAmount(money(in));
        sent.showAmount(money(out));
        bankNet.showAmount(money(in.subtract(out)));
        pending.showAmount(money(waiting));
        recalculateCfChecker();
        revalidate();
        repaint();
    }

    private static void fill(DefaultTableModel model, List<SheetLine> lines, BigDecimal total) {
        model.setRowCount(0);
        for (SheetLine line : lines) {
            model.addRow(new Object[]{line.label(), money(line.amount())});
        }
        model.addRow(new Object[]{"TOTAL", money(total)});
    }

    void showLoadingState(String message) {
        showPlaceholder("Loading…", message);
    }

    void showLoadFailure(String message) {
        showPlaceholder("Unavailable", message);
        history.setEnabled(true);
    }

    private void showPlaceholder(String placeholder, String message) {
        setMode(true, false);
        badge.setText(placeholder);
        for (Metric m : List.of(income, paid, outstanding, net, received, sent, bankNet, pending,
                overseasOpening, overseasReceived, overseasExpenses, overseasClosing)) m.showAmount("—");
        for (JLabel label : List.of(opening, cash, closing, cfExpectedLabel)) label.setText("—");
        expenses.setText("—");
        adjustmentLine.setVisible(false);
        for (var model : List.of(incomeModel, incomeSummary, receivableModel, paymentModel, expenseModel,
                payableModel, drawerCashModel, deviceActivityModel, bankTransactionModel, pendingChequeModel,
                overseasFundModel)) {
            model.setRowCount(0);
            model.addRow(new Object[]{placeholder});
        }
        overseasCashChecker.showPlaceholder(placeholder);
        drawerChecksStatusLabel.setText(placeholder);
        drawerChecksLayout.show(drawerChecksContent, "status");
        cfVarianceLabel.setText(placeholder);
        neutralBanner(cfVarianceLabel);
        statusLabel.setText(message);
    }

    private void renderDrawerChecks(List<SheetLine> checks) {
        if (checks == null || checks.isEmpty()) {
            drawerChecksStatusLabel.setText("No match results");
            drawerChecksLayout.show(drawerChecksContent, "status");
            return;
        }

        if (checks.size() == 1) {
            String label = checks.get(0).label();
            if (label != null && label.startsWith("All cash sales and orders match")) {
                drawerChecksStatusLabel.setText("\u2713 Drawer activity matched");
                drawerChecksLayout.show(drawerChecksContent, "status");
                return;
            }
            if (label != null && (label.startsWith("Match a drawer session") || label.startsWith("Match a draw session"))) {
                drawerChecksStatusLabel.setText("Awaiting match");
                drawerChecksLayout.show(drawerChecksContent, "status");
                return;
            }
        }

        fill(drawerChecksModel, checks, totalLines(checks));
        reviewChecks.setText("Review differences (" + checks.size() + ")");
        drawerChecksLayout.show(drawerChecksContent, "details");
    }


    private void resetCfChecker() {
        updatingCfChecker = true;
        cfCheckerModel.setRowCount(0);
        for (int denomination : CF_DENOMINATIONS) {
            cfCheckerModel.addRow(new Object[]{money(BigDecimal.valueOf(denomination)), 0, money(BigDecimal.ZERO)});
        }
        cfCheckerModel.addRow(new Object[]{"Counted", "", money(BigDecimal.ZERO)});
        updatingCfChecker = false;
        recalculateCfChecker();
    }

    private void recalculateCfChecker() {
        updatingCfChecker = true;
        validCount = true;
        BigDecimal countedTotal = BigDecimal.ZERO;
        for (int row = 0; row < CF_DENOMINATIONS.length; row++) {
            int quantity = quantity(cfCheckerModel.getValueAt(row, 1));
            if (quantity < 0) {
                validCount = false;
                cfCheckerModel.setValueAt("Invalid quantity", row, 2);
                continue;
            }
            BigDecimal lineTotal = BigDecimal.valueOf((long) CF_DENOMINATIONS[row] * quantity);
            countedTotal = countedTotal.add(lineTotal);
            cfCheckerModel.setValueAt(money(lineTotal), row, 2);
        }
        int totalRow = CF_DENOMINATIONS.length;
        if (cfCheckerModel.getRowCount() > totalRow) {
            cfCheckerModel.setValueAt(validCount ? money(countedTotal) : "—", totalRow, 2);
        }
        BigDecimal variance = countedTotal.subtract(defaultZero(cfExpectedTotal));
        cfExpectedLabel.setText("Expected C/F: " + money(cfExpectedTotal));

        if (loading) {
            cfVarianceLabel.setText("Awaiting balance");
            neutralBanner(cfVarianceLabel);
        } else {
            cfVarianceLabel.setText(validCount ? cashVarianceText(variance, saved) : "Enter non-negative whole quantities.");
            banner(cfVarianceLabel, validCount && variance.signum() == 0);
        }
        updatingCfChecker = false;
    }

    private void fillIncome(List<SheetLine> income, BigDecimal totalIncome) {
        incomeModel.setRowCount(0);
        incomeSummary.setRowCount(0);
        IncomeBreakdown sales = new IncomeBreakdown(
                incomeAmount(income, "ACCOUNT CHARGES"),
                incomeAmount(income, "POS CASH", "CASH"),
                incomeAmount(income, "MMG"),
                incomeAmount(income, "POS CARD", "CARD", "CREDIT"),
                incomeAmount(income, "CHEQUES", "CHEQUE"),
                incomeAmount(income, "BANK_TRANSFER"));
        IncomeBreakdown orders = new IncomeBreakdown(
                incomeAmount(income, "ORDER ACCOUNT"),
                incomeAmount(income, "ORDER CASH"),
                incomeAmount(income, "ORDER MMG"),
                incomeAmount(income, "ORDER CARD", "ORDER CREDIT"),
                incomeAmount(income, "ORDER CHEQUE"),
                incomeAmount(income, "ORDER BANK_TRANSFER"));
        IncomeBreakdown invoices = new IncomeBreakdown(
                incomeAmount(income, "INVOICE ACCOUNT"),
                incomeAmount(income, "INVOICE CASH"),
                incomeAmount(income, "INVOICE MMG"),
                incomeAmount(income, "INVOICE CARD", "INVOICE CREDIT"),
                incomeAmount(income, "INVOICE CHEQUE"),
                incomeAmount(income, "INVOICE BANK_TRANSFER"));
        IncomeBreakdown other = new IncomeBreakdown(BigDecimal.ZERO,
                incomeAmount(income, "OTHER CASH"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        addIncomeRow("Sales", sales);
        addIncomeRow("Orders", orders);
        addIncomeRow("Invoices", invoices);
        addIncomeRow("Other", other);
        IncomeBreakdown known = sales.add(orders).add(invoices).add(other);
        BigDecimal unclassified = defaultZero(totalIncome).subtract(known.total());
        if (unclassified.signum() != 0) {
            incomeModel.addRow(new Object[]{"Unclassified", "", "", "", "", "", "", money(unclassified)});
            incomeSummary.addRow(new Object[]{"Unclassified", "", "", money(unclassified)});
        }
        addIncomeRow("TOTAL", known);
        incomeModel.setValueAt(money(totalIncome), incomeModel.getRowCount() - 1, 7);
        incomeSummary.setValueAt(money(totalIncome), incomeSummary.getRowCount() - 1, 3);
    }

    private void addIncomeRow(String type, IncomeBreakdown breakdown) {
        incomeSummary.addRow(new Object[]{type, money(breakdown.cash()),
                money(breakdown.total().subtract(breakdown.cash())), money(breakdown.total())});
        incomeModel.addRow(new Object[]{
                type,
                money(breakdown.charge()),
                money(breakdown.cash()),
                money(breakdown.mmg()),
                money(breakdown.credit()),
                money(breakdown.cheque()),
                money(breakdown.transfer()),
                money(breakdown.total())
        });
    }

    private static BigDecimal incomeAmount(List<SheetLine> lines, String... labels) {
        BigDecimal total = BigDecimal.ZERO;
        for (SheetLine line : lines) {
            for (String label : labels) {
                if (label.equalsIgnoreCase(line.label())) {
                    total = total.add(defaultZero(line.amount()));
                    break;
                }
            }
        }
        return total;
    }

    private void fillDeviceActivity(List<SheetLine> sales, List<SheetLine> orders, List<SheetLine> payments) {
        deviceActivityModel.setRowCount(0);
        Set<String> devices = new LinkedHashSet<>();
        collectDeviceLabels(devices, sales);
        collectDeviceLabels(devices, orders);
        collectDeviceLabels(devices, payments);
        if (devices.isEmpty()) {
            deviceActivityModel.addRow(new Object[]{"No device activity logged", money(BigDecimal.ZERO), money(BigDecimal.ZERO), money(BigDecimal.ZERO)});
        } else {
            for (String device : devices) {
                deviceActivityModel.addRow(new Object[]{
                        device,
                        money(amountForDevice(sales, device)),
                        money(amountForDevice(orders, device)),
                        money(amountForDevice(payments, device))
                });
            }
        }
        deviceActivityModel.addRow(new Object[]{
                "TOTAL",
                money(totalDeviceLines(sales)),
                money(totalDeviceLines(orders)),
                money(totalDeviceLines(payments))
        });
    }

    private static void collectDeviceLabels(Set<String> devices, List<SheetLine> lines) {
        for (SheetLine line : lines) {
            String label = line.label();
            if (label != null && !label.startsWith("No device ")) {
                devices.add(label);
            }
        }
    }

    private static BigDecimal amountForDevice(List<SheetLine> lines, String device) {
        BigDecimal total = BigDecimal.ZERO;
        for (SheetLine line : lines) {
            if (device.equals(line.label())) {
                total = total.add(defaultZero(line.amount()));
            }
        }
        return total;
    }

    private static BigDecimal totalDeviceLines(List<SheetLine> lines) {
        BigDecimal total = BigDecimal.ZERO;
        for (SheetLine line : lines) {
            if (line.label() != null && !line.label().startsWith("No device ")) {
                total = total.add(defaultZero(line.amount()));
            }
        }
        return total;
    }

    private void fillBankTransactions(List<BankTransactionLine> transactions) {
        bankTransactionModel.setRowCount(0);
        if (transactions == null || transactions.isEmpty()) {
            bankTransactionModel.addRow(new Object[]{"No bank transactions", money(BigDecimal.ZERO), ""});
            return;
        }
        for (BankTransactionLine transaction : transactions) {
            bankTransactionModel.addRow(new Object[]{
                    transaction.transaction(),
                    money(transaction.amount()),
                    transaction.direction()
            });
        }
    }

    private void fillPendingCheques(List<ChequeDepositOption> cheques) {
        pendingChequeModel.setRowCount(0);
        if (cheques == null || cheques.isEmpty()) {
            pendingChequeModel.addRow(new Object[]{"No pending cheques", "", "", money(BigDecimal.ZERO)});
            return;
        }
        BigDecimal total = BigDecimal.ZERO;
        for (ChequeDepositOption cheque : cheques) {
            total = total.add(defaultZero(cheque.amount()));
            pendingChequeModel.addRow(new Object[]{
                    cheque.sourceLabel(),
                    cheque.chequeAt() == null ? "" : cheque.chequeAt().toLocalDate().toString(),
                    cheque.reference() == null || cheque.reference().isBlank() ? safeText(cheque.payer()) : safeText(cheque.payer()) + " / " + cheque.reference(),
                    money(cheque.amount())
            });
        }
        pendingChequeModel.addRow(new Object[]{"TOTAL", "", "", money(total)});
    }

    private static BigDecimal totalLines(List<SheetLine> lines) {
        BigDecimal total = BigDecimal.ZERO;
        for (SheetLine line : lines) {
            total = total.add(line.amount() == null ? BigDecimal.ZERO : line.amount());
        }
        return total;
    }


    private static DefaultTableModel readOnly(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
    }

    private static DefaultTableModel cfCheckerTableModel() {
        return new DefaultTableModel(new Object[]{"Note", "Quantity", "Value"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 1 && row < CF_DENOMINATIONS.length;
            }

            @Override
            public Class<?> getColumnClass(int columnIndex) {
                return columnIndex == 1 ? Integer.class : String.class;
            }
        };
    }


    private record IncomeBreakdown(BigDecimal charge, BigDecimal cash, BigDecimal mmg, BigDecimal credit,
                                   BigDecimal cheque, BigDecimal transfer) {
        private IncomeBreakdown add(IncomeBreakdown other) {
            return new IncomeBreakdown(
                    defaultZero(charge).add(defaultZero(other.charge())),
                    defaultZero(cash).add(defaultZero(other.cash())),
                    defaultZero(mmg).add(defaultZero(other.mmg())),
                    defaultZero(credit).add(defaultZero(other.credit())),
                    defaultZero(cheque).add(defaultZero(other.cheque())),
                    defaultZero(transfer).add(defaultZero(other.transfer()))
            );
        }

        private BigDecimal total() {
            return defaultZero(charge)
                    .add(defaultZero(cash))
                    .add(defaultZero(mmg))
                    .add(defaultZero(credit))
                    .add(defaultZero(cheque))
                    .add(defaultZero(transfer));
        }
    }


}

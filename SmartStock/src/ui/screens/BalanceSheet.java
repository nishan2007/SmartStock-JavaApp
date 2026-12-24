package ui.screens;

import utils.CurrencyFormatter;
import services.BalanceSheetService;
import services.BalanceSheetService.ChequeDepositOption;
import services.BalanceSheetService.DrawSessionRange;
import services.BalanceSheetService.ExpenseEntry;
import services.BalanceSheetService.ExpenseOption;
import services.BalanceSheetService.OtherIncomeEntry;
import services.BalanceSheetService.OtherIncomeOption;
import services.BalanceSheetService.EditContext;
import services.BalanceSheetService.EditRequest;
import services.BalanceSheetService.EditResult;
import services.BalanceSheetService.EditableExpense;
import services.BalanceSheetService.EditableOtherIncome;
import services.BalanceSheetService.SubmissionOption;
import services.BalanceSheetExportService;
import managers.PermissionManager;
import managers.CompanyCustomizationManager;
import ui.components.AppMenuBar;
import ui.design.DeckersLogoManager;
import ui.helpers.UiTaskRunner;
import ui.components.VendorSelector;
import ui.helpers.StoreTimeZoneHelper;
import ui.helpers.ResponsiveTask;
import ui.helpers.WindowHelper;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.File;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class BalanceSheet extends JFrame {
    static final int[] CF_DENOMINATIONS = {5000, 2000, 1000, 500, 100, 50, 20};
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("MM/dd/yyyy h:mm a");
    private static final NumberFormat CURRENCY = CurrencyFormatter.create(Locale.US);

    private final BalanceSheetView view;
    private final ui.helpers.BalanceSheetDraftTracker draftTracker;
    private services.BalanceSheetService.BalanceSheet currentSheet;
    private SwingWorker<services.BalanceSheetService.BalanceSheet, Void> sheetWorker;
    private SwingWorker<List<SubmissionOption>, Void> historyWorker;
    private SwingWorker<services.BalanceSheetService.BalanceSheet, Void> savedSheetWorker;
    private List<Long> matchedDrawerSessionIds = List.of();
    private LocalDate loadedFrom, loadedTo;
    private String overseasWithdrawalKey;
    private String overseasWithdrawalFingerprint;

    public BalanceSheet() {
        super("Balance Sheet");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setJMenuBar(AppMenuBar.create(this, "BalanceSheet"));
        draftTracker = new ui.helpers.BalanceSheetDraftTracker(this, this::draftRange, this::refreshDraft);
        view = new BalanceSheetView(draftTracker.statusLabel());
        setContentPane(view);
        UiTaskRunner.submit(this, "balance-sheet.branding", () -> {
            var settings = CompanyCustomizationManager.loadReceiptSettings();
            var logo = CompanyCustomizationManager.loadCompanyLogo(settings);
            return logo == null ? null : new ImageIcon(DeckersLogoManager.scaleToFit(logo, 108, 42));
        }, view.title::setIcon, error -> view.title.setIcon(null));

        LocalDate today = StoreTimeZoneHelper.today();
        view.fromField.setText(today.toString());
        view.toField.setText(today.toString());

        view.drawerCashTable.setToolTipText("Double-click a drawer to view its count history.");
        view.drawerCashTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                int row = view.drawerCashTable.rowAtPoint(e.getPoint());
                if (e.getClickCount()==2 && row >= 0)
                    showDrawerHistory(view.drawerCashTable.convertRowIndexToModel(row));
            }
        });
        view.refresh.addActionListener(e -> loadSheet());
        view.history.addActionListener(e -> showHistory());
        view.more.addActionListener(e -> showMore());
        view.drafts.addActionListener(e -> showOpenDrafts(view.drafts));
        view.submit.addActionListener(e -> submitSheet());
        view.printSaved.addActionListener(e -> printOrExportSheet());
        view.match.addActionListener(e -> matchDrawSessionRange());
        view.current.addActionListener(e -> {
            view.selectPage(0);
            openCurrentDraft();
        });
        view.addPayable.addActionListener(e -> showPayableDialog());
        view.pay.addActionListener(e -> showPayablePaymentDialog());
        view.deletePayable.addActionListener(e -> showDeleteExpenseDialog("UNPAID", "Delete Account Payable"));
        view.addExpense.addActionListener(e -> showExpenseDialog());
        view.deleteExpense.addActionListener(e -> showDeleteExpenseDialog("PAID", "Delete Expense"));
        view.addIncome.addActionListener(e -> showOtherIncomeDialog());
        view.deleteIncome.addActionListener(e -> showDeleteOtherIncomeDialog());
        view.deposit.addActionListener(e -> showDepositChequeDialog());
        view.overseasWithdrawalButton.addActionListener(e -> showOverseasWithdrawal());
        getRootPane().putClientProperty("SmartStock.responsiveMinimumSize", new Dimension(1024, 640));
        WindowHelper.configurePosWindow(this);
        SwingUtilities.invokeLater(() -> {
            openCurrentDraft();
            loadSubmissionHistory();
        });
    }


    private com.google.gson.JsonObject draftRange() {
        var range = new com.google.gson.JsonObject();
        range.addProperty("from", view.fromField.getText().trim());
        range.addProperty("to", view.toField.getText().trim());
        range.add("cashDrawerSessionIds", services.LanJson.create().toJsonTree(List.copyOf(matchedDrawerSessionIds)));
        return range;
    }

    private void refreshDraft(com.google.gson.JsonObject updated) {
        if (currentSheet == null || currentSheet.submissionId() != null
                || (sheetWorker != null && !sheetWorker.isDone())
                || (savedSheetWorker != null && !savedSheetWorker.isDone())) return;
        currentSheet = services.LanJson.create().fromJson(updated.get("sheet"), BalanceSheetService.BalanceSheet.class);
        view.renderSheet(currentSheet, true);
    }

    private void showHistory() {
        if (!view.finishCounts()) return;
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.add(new JLabel("Previous submissions"), BorderLayout.NORTH);
        view.savedSheetBox.setPreferredSize(new Dimension(590, 32));
        panel.add(view.savedSheetBox);
        List<String> options = new ArrayList<>();
        options.add("Open Saved");
        if (PermissionManager.hasPermission("EDIT_BALANCE_SHEET")) options.add("Edit Latest Submission");
        if (PermissionManager.hasPermission("VIEW_BALANCE_SHEET_HISTORY")) {
            options.add("Revision History");
            options.add("Entry History");
        }
        options.add("Cancel");
        int answer = JOptionPane.showOptionDialog(this, panel, "Balance Sheet History",
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options.toArray(), options.get(0));
        if (answer < 0) return;
        switch (options.get(answer)) {
            case "Open Saved" -> loadSelectedSubmission();
            case "Edit Latest Submission" -> editSelectedSubmission();
            case "Revision History" -> showSelectedRevisionHistory();
            case "Entry History" -> draftTracker.showHistory();
        }
    }

    private void showMore() {
        JPopupMenu menu = new JPopupMenu();
        menu.add("Current Balance Sheet").addActionListener(e -> openCurrentDraft());
        if ("ADMIN".equalsIgnoreCase(PermissionManager.getCurrentRole()) && view.submit.isEnabled()) {
            menu.add("Set Balance B/F").addActionListener(e -> showBalanceBfDialog());
        }
        JMenuItem print = menu.add("Print / Export");
        print.setEnabled(currentSheet != null);
        print.addActionListener(e -> printOrExportSheet());
        menu.addSeparator();
        menu.add("Web App").addActionListener(e -> {
            try {
                Desktop.getDesktop().browse(java.net.URI.create(services.BalanceSheetWorkspaceService.PUBLIC_URL));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Open https://balancesheet.deckers.gy in your browser.");
            }
        });
        if (PermissionManager.hasPermission("DEVICE_MANAGEMENT")) {
            menu.add("Pair Balance Sheet Device").addActionListener(e ->
                    new EmployeeWebDialog(this, "balance-sheet").setVisible(true));
        }
        menu.show(view.more, view.more.getWidth() - menu.getPreferredSize().width, view.more.getHeight());
    }

    private void showOverseasWithdrawal() {
        if (currentSheet == null || currentSheet.submissionId() != null || currentSheet.overseasCash() == null) {
            JOptionPane.showMessageDialog(this, "Refresh the current report before entering a withdrawal.");
            return;
        }
        JTextField amount = new JTextField(16);
        JTextField reason = new JTextField(16);
        JPanel panel = new JPanel(new GridLayout(2, 2, 8, 8));
        panel.add(new JLabel("Amount removed (GYD)"));
        panel.add(amount);
        panel.add(new JLabel("Payee / purpose"));
        panel.add(reason);
        int choice = draftTracker.confirmEntry(this, panel, "Withdraw overseas cash", "OVERSEAS_WITHDRAW",
                Map.of("amount", amount, "reason", reason), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) return;
        try {
            BigDecimal value = parseGydNumber(amount.getText());
            String description = reason.getText().trim();
            if (value.signum() <= 0 || description.isBlank()) {
                throw new IllegalArgumentException("Enter a positive amount and purpose.");
            }
            String fingerprint = value.toPlainString() + "|" + description;
            if (!fingerprint.equals(overseasWithdrawalFingerprint)) {
                overseasWithdrawalFingerprint = fingerprint;
                overseasWithdrawalKey = UUID.randomUUID().toString();
            }
            String requestKey = overseasWithdrawalKey;
            Boolean saved = ResponsiveTask.await(this, "Recording overseas withdrawal…", () -> {
                draftTracker.prepareMutation();
                BalanceSheetService.withdrawOverseasCash(value, description, requestKey);
                return Boolean.TRUE;
            });
            if (saved == null) return;
            overseasWithdrawalKey = null;
            overseasWithdrawalFingerprint = null;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Overseas cash withdrawal", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showLegacyCashRecoveryDialog(){
        JComboBox<String> source=new JComboBox<>(new String[]{"SALES","CUSTOM_ORDER_PAYMENT","INVOICE_PAYMENT","CUSTOMER_ACCOUNT_TRANSACTION"});
        JTextField id=new JTextField(14),reason=new JTextField(30);JPanel form=new JPanel(new GridLayout(0,2,8,8));
        form.add(new JLabel("Source table:"));form.add(source);form.add(new JLabel("Primary ID:"));form.add(id);
        form.add(new JLabel("Audit reason:"));form.add(reason);
        int answer=draftTracker.confirm(this,form,"Attach NULL-session legacy cash to this register's open drawer",JOptionPane.OK_CANCEL_OPTION,JOptionPane.WARNING_MESSAGE);
        if(answer!=JOptionPane.OK_OPTION)return;
        long sourceId;try{sourceId=Long.parseLong(id.getText().trim());}catch(Exception ex){JOptionPane.showMessageDialog(this,"Enter a valid primary ID.","Recovery",JOptionPane.ERROR_MESSAGE);return;}
        String why=reason.getText().trim();if(why.length()<10){JOptionPane.showMessageDialog(this,"Enter an audit reason of at least 10 characters.","Recovery",JOptionPane.ERROR_MESSAGE);return;}
        String key=UUID.randomUUID().toString(),sourceType=(String)source.getSelectedItem();
        new SwingWorker<services.BalanceSheetService.LegacyCashRecovery,Void>(){
            protected services.BalanceSheetService.LegacyCashRecovery doInBackground()throws Exception{draftTracker.prepareMutation();return BalanceSheetService.recoverLegacyCash(sourceType,sourceId,why,key);}
            protected void done(){try{var r=get();JOptionPane.showMessageDialog(BalanceSheet.this,"Attached "+r.sourceType()+" #"+r.sourceId()+" to open session "+r.afterSessionId()+" ("+r.drawerName()+"). The session remains open.","Recovery complete",JOptionPane.INFORMATION_MESSAGE);loadSheet();}catch(Exception ex){JOptionPane.showMessageDialog(BalanceSheet.this,"Recovery was not applied: "+rootMessage(ex),"Recovery",JOptionPane.ERROR_MESSAGE);}}
        }.execute();
    }

    private static String rootMessage(Throwable value){Throwable current=value;while(current.getCause()!=null)current=current.getCause();return current.getMessage()==null?current.toString():current.getMessage();}

    private void printOrExportSheet() {
        if (currentSheet == null) {
            JOptionPane.showMessageDialog(this, "Load a balance sheet before printing or exporting it.", "Balance Sheet", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Object[] formats = {"PDF", "PNG Image", "Print", "Cancel"};
        int choice = JOptionPane.showOptionDialog(this, "Print or export the complete balance sheet.", "Print / Export Balance Sheet",
                JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, formats, formats[0]);
        if (choice < 0 || choice == 3) return;
        if (choice == 2) {
            try { BalanceSheetExportService.print(this, currentSheet); }
            catch (Exception ex) { JOptionPane.showMessageDialog(this, "Failed to print balance sheet: " + ex.getMessage(), "Print Error", JOptionPane.ERROR_MESSAGE); }
            return;
        }
        boolean pdf = choice == 0; String extension = pdf ? "pdf" : "png";
        LocalDate from = currentSheet.periodStart() == null ? parseDate(view.fromField.getText().trim(), "From") : currentSheet.periodStart();
        LocalDate to = currentSheet.periodEnd() == null ? parseDate(view.toField.getText().trim(), "To") : currentSheet.periodEnd();
        if (from == null || to == null) return;
        JFileChooser chooser = new JFileChooser(); chooser.setDialogTitle("Save Balance Sheet " + (pdf ? "PDF" : "Image"));
        chooser.setSelectedFile(new File("smartstock-balance-sheet-" + from + "-to-" + to + "." + extension));
        chooser.setFileFilter(new FileNameExtensionFilter(pdf ? "PDF documents (*.pdf)" : "PNG images (*.png)", extension));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File output = chooser.getSelectedFile();
        if (!output.getName().toLowerCase(Locale.ROOT).endsWith("." + extension)) output = new File(output.getParentFile(), output.getName() + "." + extension);
        if (output.exists() && draftTracker.confirm(this, "Replace the existing file?\n" + output.getAbsolutePath(), "Replace Export", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return;
        File exportOutput = output; services.BalanceSheetService.BalanceSheet sheet = currentSheet;
        try {
            ResponsiveTask.await(this, "Exporting balance sheet...", () -> { if (pdf) BalanceSheetExportService.writePdf(exportOutput, sheet); else BalanceSheetExportService.writePng(exportOutput, sheet); return exportOutput; });
            JOptionPane.showMessageDialog(this, "Balance sheet exported successfully.\n" + output.getAbsolutePath(), "Export Complete", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) { JOptionPane.showMessageDialog(this, "Failed to export balance sheet: " + ex.getMessage(), "Export Error", JOptionPane.ERROR_MESSAGE); }
    }


    private void loadSheet() {
        loadSheet(false);
    }

    private void loadSheet(boolean useDefaultRange) {
        if (!view.finishCounts()) return;
        com.google.gson.JsonObject range = new com.google.gson.JsonObject();
        if (!useDefaultRange) {
            LocalDate from = parseDate(view.fromField.getText().trim(), "From");
            LocalDate to = parseDate(view.toField.getText().trim(), "To");
            if (from == null || to == null) {
                return;
            }
            if (to.isBefore(from)) {
                JOptionPane.showMessageDialog(this, "To date must be on or after From date.", "Balance Sheet", JOptionPane.WARNING_MESSAGE);
                return;
            }
            range.addProperty("from", from.toString());
            range.addProperty("to", to.toString());
        }

        if (sheetWorker != null && !sheetWorker.isDone()) {
            sheetWorker.cancel(true);
        }
        if (savedSheetWorker != null) {
            savedSheetWorker.cancel(true);
            savedSheetWorker = null;
        }
        draftTracker.pauseSharedFields();
        currentSheet = null;
        List<Long> cashDrawerSessionIds = List.copyOf(matchedDrawerSessionIds);
        range.add("cashDrawerSessionIds", services.LanJson.create().toJsonTree(cashDrawerSessionIds));
        view.showLoadingState("Loading balance sheet...");
        sheetWorker = new SwingWorker<>() {
            private com.google.gson.JsonObject workspaceResult;
            @Override
            protected services.BalanceSheetService.BalanceSheet doInBackground() throws Exception {
                workspaceResult = draftTracker.openWorkspace(range);
                return services.LanJson.create().fromJson(workspaceResult.get("sheet"), services.BalanceSheetService.BalanceSheet.class);
            }

            @Override
            protected void done() {
                if (isCancelled() || sheetWorker != this) {
                    return;
                }
                try {
                    currentSheet = get();
                    loadedFrom = LocalDate.parse(workspaceResult.get("from").getAsString());
                    loadedTo = LocalDate.parse(workspaceResult.get("to").getAsString());
                    if (useDefaultRange) {
                        view.fromField.setText(loadedFrom.toString());
                        view.toField.setText(loadedTo.toString());
                    }
                    draftTracker.setWorkspace(workspaceResult);
                    view.renderSheet(currentSheet, false);
                    draftTracker.watchSharedFields(BalanceSheet.this::readDraftFields, BalanceSheet.this::restoreDraftFields,
                            view.cfCheckerTable, view.overseasCashChecker.countTable(), view.overseasCashChecker.reasonField(), view.draftNotes);
                    String sessionText = cashDrawerSessionIds.isEmpty() ? "" : " · " + cashDrawerSessionIds.size()
                            + (cashDrawerSessionIds.size() == 1 ? " drawer session" : " drawer sessions");
                    view.statusLabel.setText("Current draft for " + loadedFrom + " to " + loadedTo + sessionText);
                } catch (Exception ex) {
                    currentSheet = null;
                    view.showLoadFailure("Unable to load balance sheet. Refresh to retry.");
                    JOptionPane.showMessageDialog(BalanceSheet.this, "Failed to load balance sheet: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        sheetWorker.execute();
    }

    private com.google.gson.JsonObject readDraftFields() {
        var fields = new com.google.gson.JsonObject();
        for (int row = 0; row < CF_DENOMINATIONS.length; row++) {
            fields.addProperty("cf_" + CF_DENOMINATIONS[row], draftQuantity(view.cfCheckerTable, row));
            fields.addProperty("overseas_" + CF_DENOMINATIONS[row], draftQuantity(view.overseasCashChecker.countTable(), row));
        }
        fields.addProperty("overseasReason", view.overseasCashChecker.reasonField().getText());
        fields.addProperty("notes", view.draftNotes.getText());
        return fields;
    }

    private void showOpenDrafts(JButton anchor) {
        var menu = new javax.swing.JPopupMenu();
        Set<String> saved = draftTracker.openDraftKinds();
        if (saved.contains("ADD_EXPENSE") || saved.contains("Log Expense")) {
            addDraftAction(menu, "Expense", this::showExpenseDialog);
        }
        if (saved.contains("ADD_PAYABLE") || saved.contains("Log Account Payable")) {
            addDraftAction(menu, "Account payable", this::showPayableDialog);
        }
        if (saved.contains("ADD_OTHER_INCOME") || saved.contains("Log Other Cash Income")) {
            addDraftAction(menu, "Other cash income", this::showOtherIncomeDialog);
        }
        if (saved.contains("OVERSEAS_WITHDRAW") || saved.contains("Withdraw overseas cash")) {
            addDraftAction(menu, "Overseas cash withdrawal", this::showOverseasWithdrawal);
        }
        if ("ADMIN".equalsIgnoreCase(PermissionManager.getCurrentRole())
                && (saved.contains("SET_BALANCE_BF") || saved.contains("Set Balance B/F"))) {
            addDraftAction(menu, "Balance B/F", this::showBalanceBfDialog);
        }
        if (menu.getComponentCount() == 0) {
            var empty = menu.add("No open drafts");
            empty.setEnabled(false);
        }
        menu.show(anchor, 0, anchor.getHeight());
    }

    private static void addDraftAction(javax.swing.JPopupMenu menu, String label, Runnable open) {
        menu.add(label).addActionListener(event -> open.run());
    }

    private static String draftQuantity(JTable table, int row) {
        if (table.getEditingRow() == row && table.getEditingColumn() == 1
                && table.getEditorComponent() instanceof javax.swing.text.JTextComponent editor) return editor.getText();
        return java.util.Objects.toString(table.getModel().getValueAt(row, 1), "");
    }

    private void restoreDraftFields(com.google.gson.JsonObject fields) {
        for (int row = 0; row < CF_DENOMINATIONS.length; row++) {
            restoreDraftQuantity(view.cfCheckerTable, row, fields, "cf_" + CF_DENOMINATIONS[row]);
            restoreDraftQuantity(view.overseasCashChecker.countTable(), row, fields, "overseas_" + CF_DENOMINATIONS[row]);
        }
        restoreDraftText(view.draftNotes, fields, "notes");
        restoreDraftText(view.overseasCashChecker.reasonField(), fields, "overseasReason");
    }

    private static void restoreDraftQuantity(JTable table, int row, com.google.gson.JsonObject fields, String key) {
        String value = fields.has(key) ? fields.get(key).getAsString() : "0";
        if (!value.equals(draftQuantity(table, row))) table.getModel().setValueAt(value, row, 1);
    }

    private static void restoreDraftText(javax.swing.text.JTextComponent component, com.google.gson.JsonObject fields, String key) {
        String value = fields.has(key) ? fields.get(key).getAsString() : "";
        if (!value.equals(component.getText())) component.setText(value);
    }


    private void showDrawerHistory(int row){
        var sheet = currentSheet;
        if (sheet == null || row < 0 || row >= sheet.drawerCash().size()) return;
        if(!PermissionManager.hasPermission("VIEW_DRAWER_HISTORY")){JOptionPane.showMessageDialog(this,"You do not have permission to view drawer history.","Drawer History",JOptionPane.WARNING_MESSAGE);return;}
        var line = sheet.drawerCash().get(row);
        try{
            BalanceSheetService.DrawerHistoryOption option;
            if (line.drawerSessionId() != null) {
                option = new BalanceSheetService.DrawerHistoryOption(line.drawerSessionId(), line.label(), line.amount(), false);
            } else {
                LocalDate from = sheet.periodStart()!=null ? sheet.periodStart() : parseDate(view.fromField.getText().trim(),"From");
                LocalDate to = sheet.periodEnd()!=null ? sheet.periodEnd() : parseDate(view.toField.getText().trim(),"To");
                if (from == null || to == null) return;
                var options = ResponsiveTask.await(this, "Finding drawer session...", () ->
                        BalanceSheetService.drawerHistoryOptions(sheet.submissionId(), line.label(), from, to, StoreTimeZoneHelper.getStoreZoneId()));
                option = DrawerHistory.resolveLegacyRow(sheet.drawerCash(), row, options);
                if (option == null) {
                    JOptionPane.showMessageDialog(this, "No unique drawer session could be verified for this row.",
                            "Drawer History", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
            }
            List<services.LanApiClient.DrawerCountEvent> events=ResponsiveTask.await(this,"Loading drawer history...",()->services.LanApiClient.loadCashDrawerHistory(option.sessionId()));
            if(events==null)return;
            DrawerHistoryView.show(this, new DrawerHistory(option, events, StoreTimeZoneHelper.getStoreZone()), view.title.getIcon());
        }catch(Exception ex){JOptionPane.showMessageDialog(this,"Unable to load drawer history: "+ex.getMessage(),"Drawer History",JOptionPane.ERROR_MESSAGE);}
    }

    private void showBalanceBfDialog() {
        if (!"ADMIN".equalsIgnoreCase(PermissionManager.getCurrentRole())) {
            JOptionPane.showMessageDialog(this, "Only an administrator can set or edit Balance B/F.",
                    "Access Denied", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (currentSheet != null && currentSheet.submissionId() != null) {
            JOptionPane.showMessageDialog(this,
                    "Saved balance sheets are read-only. Refresh the screen to edit the current period's Balance B/F.",
                    "Balance B/F", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        LocalDate periodStart = parseDate(view.fromField.getText().trim(), "From");
        if (periodStart == null) return;

        JTextField amountField = new JTextField(
                currentSheet == null ? "0.00" : defaultZero(currentSheet.balanceBf()).toPlainString(), 14);
        JPanel panel = new JPanel(new GridLayout(0, 1, 0, 6));
        panel.add(new JLabel("Balance B/F for the period starting " + periodStart + ":"));
        panel.add(amountField);
        panel.add(new JLabel("This overrides the automatically carried-forward balance for this start date."));
        int result = draftTracker.confirmEntry(this, panel, "Set Balance B/F", "SET_BALANCE_BF",
                Map.of("amount", amountField),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (result != JOptionPane.OK_OPTION) return;

        BigDecimal amount;
        try {
            amount = new BigDecimal(amountField.getText().trim()).setScale(2);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Enter a valid amount with no more than 2 decimal places.",
                    "Balance B/F", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            BigDecimal savedAmount = amount;
            Boolean updated = ResponsiveTask.await(this, "Saving Balance B/F...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.setBalanceBf(periodStart, savedAmount);
                return Boolean.TRUE;
            });
            if (updated == null) return;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to save Balance B/F: " + ex.getMessage(),
                    "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void submitSheet() {
        if (!view.finishCounts()) return;
        if (!view.hasValidCount()) {
            JOptionPane.showMessageDialog(this, "Correct the highlighted cash quantities before submitting.",
                    "Cash count", JOptionPane.WARNING_MESSAGE);
            return;
        }
        LocalDate from = parseDate(view.fromField.getText().trim(), "From");
        LocalDate to = parseDate(view.toField.getText().trim(), "To");
        if (from == null || to == null) return;
        if (currentSheet == null || currentSheet.submissionId() != null
                || !from.equals(loadedFrom) || !to.equals(loadedTo)) {
            JOptionPane.showMessageDialog(this, "Refresh the selected dates before submitting.",
                    "Balance Sheet", JOptionPane.WARNING_MESSAGE);
            return;
        }
        com.google.gson.JsonObject overseasCheck;
        try {
            overseasCheck = view.overseasCashChecker.submission();
        } catch (IllegalArgumentException invalid) {
            view.selectPage(3);
            JOptionPane.showMessageDialog(this, invalid.getMessage(), "Overseas cash count", JOptionPane.WARNING_MESSAGE);
            return;
        }

        int confirm = draftTracker.confirm(
                this,
                "Submit this balance sheet?",
                "Submit Balance Sheet",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE
        );
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        try {
            String storeZoneId = StoreTimeZoneHelper.getStoreZoneId();
            draftTracker.captureCashChecks();
            String notes = view.draftNotes.getText();
            List<Long> drawerSessionIds = List.copyOf(matchedDrawerSessionIds);
            SubmissionResult submitted = ResponsiveTask.await(this, "Submitting balance sheet...", () -> {
                draftTracker.prepareSheetSubmission();
                long submissionId = BalanceSheetService.submitBalanceSheet(
                        from, to, storeZoneId, notes, drawerSessionIds, overseasCheck);
                services.EmailOutboxService.QueueResult emailResult;
                try {
                    emailResult = services.EmailOutboxService.queueBalanceSheetSubmission(submissionId);
                } catch (Exception emailEx) {
                    emailResult = services.EmailOutboxService.QueueResult.skipped(
                            "The email copy could not be queued: " + emailEx.getMessage());
                }
                return new SubmissionResult(submissionId, emailResult);
            });
            if (submitted == null) return;
            loadSubmissionHistory();
            openCurrentDraft();
            services.EmailOutboxService.QueueResult emailResult = submitted.emailResult();
            String message = emailResult.queued()
                    ? "Balance sheet submitted and the email copy was queued.\n\nA new draft has been started with the submitted CF as its Balance BF."
                    : "Balance sheet submitted. A new draft has been started with the submitted CF as its Balance BF.\n\nEmail copy not sent: " + emailResult.message();
            JOptionPane.showMessageDialog(this, message, "Balance Sheet", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to submit balance sheet: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private record SubmissionResult(long submissionId,
                                    services.EmailOutboxService.QueueResult emailResult) { }

    private void openCurrentDraft() {
        if (!view.finishCounts()) return;
        matchedDrawerSessionIds = List.of();
        loadSheet(true);
    }

    private void loadSubmissionHistory() {
        Object selected = view.savedSheetBox.getSelectedItem();
        Long selectedId = selected instanceof SubmissionOption option ? option.submissionId() : null;
        view.savedSheetBox.removeAllItems();
        view.savedSheetBox.setEnabled(false);
        if (historyWorker != null && !historyWorker.isDone()) {
            historyWorker.cancel(true);
        }
        historyWorker = new SwingWorker<>() {
            @Override
            protected List<SubmissionOption> doInBackground() throws Exception {
                return BalanceSheetService.listSubmissions();
            }

            @Override
            protected void done() {
                if (isCancelled() || historyWorker != this) {
                    return;
                }
                try {
                    for (SubmissionOption option : get()) {
                        view.savedSheetBox.addItem(option);
                        if (selectedId != null && option.submissionId() == selectedId) {
                            view.savedSheetBox.setSelectedItem(option);
                        }
                    }
                    view.savedSheetBox.setEnabled(true);
                } catch (Exception ex) {
                    view.savedSheetBox.setEnabled(true);
                    JOptionPane.showMessageDialog(BalanceSheet.this, "Failed to load saved balance sheets: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        historyWorker.execute();
    }

    private void loadSubmissionById(long submissionId) {
        if (sheetWorker != null) {
            sheetWorker.cancel(true);
            sheetWorker = null;
        }
        if (savedSheetWorker != null && !savedSheetWorker.isDone()) {
            savedSheetWorker.cancel(true);
        }
        draftTracker.pauseSharedFields();
        currentSheet = null;
        view.showLoadingState("Opening saved balance sheet...");
        savedSheetWorker = new SwingWorker<>() {
            @Override
            protected services.BalanceSheetService.BalanceSheet doInBackground() throws Exception {
                return BalanceSheetService.loadSubmission(submissionId);
            }

            @Override
            protected void done() {
                if (isCancelled() || savedSheetWorker != this) {
                    return;
                }
                try {
                    var submission = get();
                    currentSheet = submission;
                    matchedDrawerSessionIds = List.of();
                    view.fromField.setText(currentSheet.periodStart().toString());
                    view.toField.setText(currentSheet.periodEnd().toString());
                    view.renderSheet(currentSheet, false);
                    String time = submission.submittedAt() == null ? "" : " at " + submission.submittedAt().format(DATE_TIME_FORMAT);
                    view.statusLabel.setText("Submitted by " + safeText(submission.submittedByName()) + time);
                } catch (Exception ex) {
                    currentSheet = null;
                    view.showLoadFailure("Unable to open saved balance sheet. Choose a sheet in History to retry.");
                    JOptionPane.showMessageDialog(BalanceSheet.this, "Failed to open saved balance sheet: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        savedSheetWorker.execute();
    }

    private void loadSelectedSubmission() {
        SubmissionOption selected = (SubmissionOption) view.savedSheetBox.getSelectedItem();
        if (selected == null) {
            JOptionPane.showMessageDialog(this, "No saved balance sheet is selected.", "Balance Sheet", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        loadSubmissionById(selected.submissionId());
    }

    private void editSelectedSubmission() {
        SubmissionOption selected=(SubmissionOption)view.savedSheetBox.getSelectedItem();
        if(selected==null){JOptionPane.showMessageDialog(this,"Select a submitted Balance Sheet first.","Edit Balance Sheet",JOptionPane.INFORMATION_MESSAGE);return;}
        try{
            EditContext context=ResponsiveTask.await(this,"Checking Balance Sheet edit window...",()->BalanceSheetService.loadEditContext(selected.submissionId()));
            if(context==null)return;
            if(!context.eligibility().editable()){JOptionPane.showMessageDialog(this,context.eligibility().lockReason(),"Balance Sheet Locked",JOptionPane.WARNING_MESSAGE);return;}
            showSubmissionEditor(context);
        }catch(Exception ex){JOptionPane.showMessageDialog(this,"Unable to edit this Balance Sheet: "+ex.getMessage(),"Edit Balance Sheet",JOptionPane.ERROR_MESSAGE);}
    }

    private void showSelectedRevisionHistory(){SubmissionOption selected=(SubmissionOption)view.savedSheetBox.getSelectedItem();if(selected==null){JOptionPane.showMessageDialog(this,"Select a submitted Balance Sheet first.","Revision History",JOptionPane.INFORMATION_MESSAGE);return;}try{List<services.BalanceSheetService.RevisionAudit> rows=ResponsiveTask.await(this,"Loading revision history...",()->BalanceSheetService.loadRevisionHistory(selected.submissionId()));if(rows==null)return;EditContext display=new EditContext(selected.submissionId(),selected.periodStart(),selected.periodEnd(),"",new services.BalanceSheetService.EditEligibility(false,selected.editExpiresAt(),selected.revisionNo(),""),List.of(),List.of(),rows);JTextArea area=auditText(display);JScrollPane scroll=new JScrollPane(area);scroll.setPreferredSize(new Dimension(700,420));JOptionPane.showMessageDialog(this,scroll,"Balance Sheet Revision History",JOptionPane.INFORMATION_MESSAGE);}catch(Exception ex){JOptionPane.showMessageDialog(this,"Unable to load revision history: "+ex.getMessage(),"Revision History",JOptionPane.ERROR_MESSAGE);}}

    private void showSubmissionEditor(EditContext context) {
        DefaultTableModel expenses=new DefaultTableModel(new Object[]{"ID","Date","Category","Payee","Description","Amount","Method","Reference","Status"},0);
        for(EditableExpense e:context.expenses())expenses.addRow(new Object[]{e.expenseId(),e.expenseDate(),e.category(),e.payee(),e.description(),e.amount(),e.paymentMethod(),e.paymentReference(),e.status()});
        DefaultTableModel income=new DefaultTableModel(new Object[]{"ID","Date","Source","Description","Amount","Reference"},0);
        for(EditableOtherIncome i:context.otherIncome())income.addRow(new Object[]{i.otherIncomeId(),i.incomeDate(),i.sourceName(),i.description(),i.amount(),i.paymentReference()});
        JTable expenseTable=new JTable(expenses),incomeTable=new JTable(income);hideIdColumn(expenseTable);hideIdColumn(incomeTable);
        expenseTable.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(expenseCategorySelector()));
        JTextArea notes=new JTextArea(context.notes()==null?"":context.notes(),3,60),reason=new JTextArea(2,60);
        JTabbedPane tabs=new JTabbedPane();tabs.addTab("Expenses / Payables",editableTablePanel(expenseTable,()->expenses.addRow(new Object[]{null,context.periodStart(),"Other","","",BigDecimal.ZERO,"CASH","","PAID"})));tabs.addTab("Other Income",editableTablePanel(incomeTable,()->income.addRow(new Object[]{null,context.periodStart(),"","",BigDecimal.ONE,""})));tabs.addTab("Audit History",new JScrollPane(auditText(context)));
        JPanel panel=new JPanel(new BorderLayout(0,8));panel.setPreferredSize(new Dimension(980,560));
        JLabel window=new JLabel("Editable until "+context.eligibility().expiresAt().format(DATE_TIME_FORMAT)+"  |  Revision "+context.eligibility().currentRevision());
        panel.add(window,BorderLayout.NORTH);panel.add(tabs,BorderLayout.CENTER);
        JPanel fields=new JPanel(new GridLayout(0,1,0,4));fields.add(new JLabel("Submission notes:"));fields.add(new JScrollPane(notes));fields.add(new JLabel("Reason for changes (required):"));fields.add(new JScrollPane(reason));panel.add(fields,BorderLayout.SOUTH);
        var revisionWorkspace = draftTracker.confirmRevision(this, panel, context);
        if (revisionWorkspace == null) return;
        try{
            finishRevisionEdits(expenseTable, incomeTable);
            String why=reason.getText().trim();if(why.isEmpty())throw new IllegalArgumentException("A reason for the changes is required.");
            List<EditableExpense> expenseRows=readExpenseRows(expenses);List<EditableOtherIncome> incomeRows=readIncomeRows(income);
            EditRequest request=new EditRequest(context.submissionId(),context.eligibility().currentRevision(),notes.getText(),why,expenseRows,incomeRows);
            RevisionSave saved=ResponsiveTask.await(this,"Saving Balance Sheet revision...",()->{
                draftTracker.prepareRevision(revisionWorkspace);
                EditResult edit=BalanceSheetService.reviseSubmission(request);services.EmailOutboxService.QueueResult email;
                try{email=services.EmailOutboxService.queueRevisedBalanceSheet(edit.submissionId(),edit.revisionNo());}
                catch(Exception emailEx){email=services.EmailOutboxService.QueueResult.skipped("The revised email could not be queued: "+emailEx.getMessage());}
                return new RevisionSave(edit,email);
            });
            if (saved == null) return;
            draftTracker.pauseSharedFields();
            draftTracker.setWorkspace(revisionWorkspace);
            view.fromField.setText(context.periodStart().toString());
            view.toField.setText(context.periodEnd().toString());
            matchedDrawerSessionIds = List.of();
            currentSheet = saved.edit().sheet();
            view.renderSheet(currentSheet, false);
            loadSubmissionHistory();
            String message="Balance Sheet revision "+saved.edit().revisionNo()+" was saved."+(saved.email().queued()?"\nThe revised email was queued.":"\nEmail copy not sent: "+saved.email().message());
            view.statusLabel.setText("Revision "+saved.edit().revisionNo()+" saved by "+safeText(PermissionManager.getCurrentRole()));
            JOptionPane.showMessageDialog(this,message,"Balance Sheet Revised",JOptionPane.INFORMATION_MESSAGE);
        }catch(Exception ex){JOptionPane.showMessageDialog(this,"Failed to save the revision: "+ex.getMessage(),"Edit Balance Sheet",JOptionPane.ERROR_MESSAGE);}
    }

    static void finishRevisionEdits(JTable... tables) {
        for (JTable table : tables) {
            if (table.isEditing() && !table.getCellEditor().stopCellEditing())
                throw new IllegalArgumentException("Finish editing the selected cell before saving.");
        }
    }

    private JPanel editableTablePanel(JTable table,Runnable add){
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        JPanel p=new JPanel(new BorderLayout(0,6));p.add(new JScrollPane(table),BorderLayout.CENTER);JPanel actions=new JPanel(new FlowLayout(FlowLayout.LEFT));JButton addButton=new JButton("Add Row"),removeButton=new JButton("Remove Selected");actions.add(addButton);actions.add(removeButton);addButton.addActionListener(e->add.run());removeButton.addActionListener(e->{int row=table.getSelectedRow();if(row>=0)((DefaultTableModel)table.getModel()).removeRow(table.convertRowIndexToModel(row));});p.add(actions,BorderLayout.SOUTH);return p;
    }
    private static void hideIdColumn(JTable table){table.removeColumn(table.getColumnModel().getColumn(0));}
    private JTextArea auditText(EditContext context){StringBuilder b=new StringBuilder();if(context.auditHistory().isEmpty())b.append("No revisions have been made.");else for(var a:context.auditHistory())b.append("Revision ").append(a.revisionNo()).append(" - ").append(a.changedAt().format(DATE_TIME_FORMAT)).append("\nBy: ").append(safeText(a.changedByName())).append(a.deviceName()==null||a.deviceName().isBlank()?"":" on "+a.deviceName()).append("\nReason: ").append(a.reason()).append("\nChanges: ").append(a.changeSummary()).append("\n\n");JTextArea area=new JTextArea(b.toString());area.setEditable(false);area.setLineWrap(true);area.setWrapStyleWord(true);return area;}
    private List<EditableExpense> readExpenseRows(DefaultTableModel m){List<EditableExpense> out=new java.util.ArrayList<>();for(int r=0;r<m.getRowCount();r++)out.add(new EditableExpense(longOrNull(m.getValueAt(r,0)),dateValue(m.getValueAt(r,1)),textValue(m.getValueAt(r,2)),textValue(m.getValueAt(r,3)),textValue(m.getValueAt(r,4)),decimalValue(m.getValueAt(r,5)),textValue(m.getValueAt(r,6)),textValue(m.getValueAt(r,7)),textValue(m.getValueAt(r,8))));return out;}
    private List<EditableOtherIncome> readIncomeRows(DefaultTableModel m){List<EditableOtherIncome> out=new java.util.ArrayList<>();for(int r=0;r<m.getRowCount();r++)out.add(new EditableOtherIncome(longOrNull(m.getValueAt(r,0)),dateValue(m.getValueAt(r,1)),textValue(m.getValueAt(r,2)),textValue(m.getValueAt(r,3)),decimalValue(m.getValueAt(r,4)),textValue(m.getValueAt(r,5))));return out;}
    private static Long longOrNull(Object v){return v==null||v.toString().isBlank()?null:Long.valueOf(v.toString());}
    private static LocalDate dateValue(Object v){return v instanceof LocalDate d?d:LocalDate.parse(textValue(v));}
    private static BigDecimal decimalValue(Object value) {
        return value instanceof BigDecimal decimal ? decimal : parseGydNumber(textValue(value));
    }
    private static String textValue(Object v){return v==null?"":v.toString().trim();}
    private record RevisionSave(EditResult edit,services.EmailOutboxService.QueueResult email){}

    private void matchDrawSessionRange() {
        if (!view.finishCounts()) return;
        LocalDate selectedDate = parseDate(view.fromField.getText().trim(), "From");
        if (selectedDate == null) return;
        LocalDate toDate = parseDate(view.toField.getText().trim(), "To");
        if (toDate == null) return;
        if (toDate.isBefore(selectedDate)) {
            JOptionPane.showMessageDialog(this, "To date must be on or after From date.",
                    "Match drawers", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String storeZoneId = StoreTimeZoneHelper.getStoreZoneId();
        try {
            List<DrawSessionRange> ranges = ResponsiveTask.await(this, "Finding matching drawer sessions…",
                    () -> BalanceSheetService.findDrawSessionRanges(storeZoneId, selectedDate, toDate));
            if (ranges == null) return;
            DrawSessionSelection selection = summarizeRanges(ranges);
            if (selection == null) {
                JOptionPane.showMessageDialog(this, "No drawer session overlaps the selected dates.",
                        "Match drawers", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            matchedDrawerSessionIds = selection.sessionIds();
            view.fromField.setText(selection.from().toString());
            view.toField.setText(selection.to().toString());
            loadSheet();
            view.statusLabel.setText("Matched drawer sessions: " + selection.label());
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to match drawer sessions: " + ex.getMessage(),
                    "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static DrawSessionSelection summarizeRanges(List<DrawSessionRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return null;
        }
        LocalDate from = null;
        LocalDate to = null;
        List<Long> sessionIds = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (DrawSessionRange range : ranges) {
            sessionIds.add(range.sessionId());
            if (from == null || range.openedDate().isBefore(from)) {
                from = range.openedDate();
            }
            if (to == null || range.closedDate().isAfter(to)) {
                to = range.closedDate();
            }
            labels.add(range.label());
        }
        String label = labels.size() == 1 ? labels.get(0) : labels.size() + " drawers";
        return new DrawSessionSelection(from, to, sessionIds, label);
    }

    static JComboBox<String> expenseCategorySelector() {
        JComboBox<String> categories=new JComboBox<>(services.ExpenseCategories.OPTIONS.toArray(String[]::new));
        categories.setEditable(true);
        categories.setMaximumRowCount(12);
        categories.setToolTipText("Choose a category or type a custom category");
        return categories;
    }

    private void showExpenseDialog() {
        JTextField dateField = new JTextField(StoreTimeZoneHelper.today().toString(), 12);
        JComboBox<String> categoryField = expenseCategorySelector();
        categoryField.setSelectedIndex(-1);
        JTextField payeeField = new JTextField(18);
        JTextField amountField = new JTextField(12);
        JComboBox<String> statusBox = new JComboBox<>(new String[]{"PAID", "UNPAID"});
        JComboBox<String> methodBox = new JComboBox<>(new String[]{"CASH", "CARD", "CHEQUE", "MMG", "BANK", "OTHER"});
        JTextField referenceField = new JTextField(18);
        JTextArea descriptionArea = new JTextArea(3, 24);

        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.anchor = GridBagConstraints.WEST;
        addRow(panel, gbc, 0, "Date:", dateField);
        addRow(panel, gbc, 1, "Category:", categoryField);
        addRow(panel, gbc, 2, "Payee:", payeeField);
        addRow(panel, gbc, 3, "Amount:", amountField);
        addRow(panel, gbc, 4, "Status:", statusBox);
        addRow(panel, gbc, 5, "Method:", methodBox);
        addRow(panel, gbc, 6, "Reference:", referenceField);
        addRow(panel, gbc, 7, "Description:", new JScrollPane(descriptionArea));

        int result = draftTracker.confirmEntry(this, panel, "Log Expense", "ADD_EXPENSE",
                Map.of("date", dateField, "category", categoryField, "payee", payeeField, "amount", amountField,
                        "status", statusBox, "method", methodBox, "reference", referenceField, "description", descriptionArea),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (result != JOptionPane.OK_OPTION) {
            return;
        }

        LocalDate date = parseDate(dateField.getText().trim(), "Expense date");
        BigDecimal amount = parseMoney(amountField.getText().trim());
        String category = services.ExpenseCategories.normalize(java.util.Objects.toString(categoryField.getEditor().getItem(), ""));
        if (date == null || amount == null || category.isBlank()) {
            if (category.isBlank()) {
                JOptionPane.showMessageDialog(this, "Category is required.", "Log Expense", JOptionPane.WARNING_MESSAGE);
            }
            return;
        }

        try {
            ExpenseEntry expense = new ExpenseEntry(
                    date,
                    category,
                    blankToNull(payeeField.getText()),
                    blankToNull(descriptionArea.getText()),
                    amount,
                    String.valueOf(methodBox.getSelectedItem()),
                    blankToNull(referenceField.getText()),
                    String.valueOf(statusBox.getSelectedItem())
            );
            Boolean saved = ResponsiveTask.await(this, "Saving expense...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.addManualExpense(expense);
                return Boolean.TRUE;
            });
            if (saved == null) return;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to log expense: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showOtherIncomeDialog() {
        if (currentSheet != null && currentSheet.submissionId() != null) {
            JOptionPane.showMessageDialog(this,
                    "Saved balance sheets are read-only. Refresh the screen to work on the current draft.",
                    "Other Income", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JTextField dateField = new JTextField(StoreTimeZoneHelper.today().toString(), 12);
        JTextField sourceField = new JTextField(18);
        JTextField amountField = new JTextField(12);
        JTextField referenceField = new JTextField(18);
        JTextArea descriptionArea = new JTextArea(3, 24);

        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.anchor = GridBagConstraints.WEST;
        addRow(panel, gbc, 0, "Date:", dateField);
        addRow(panel, gbc, 1, "Source:", sourceField);
        addRow(panel, gbc, 2, "Amount:", amountField);
        addRow(panel, gbc, 3, "Reference:", referenceField);
        addRow(panel, gbc, 4, "Description:", new JScrollPane(descriptionArea));
        addRow(panel, gbc, 5, "Payment method:", new JLabel("Cash"));

        int result = draftTracker.confirmEntry(this, panel, "Log Other Cash Income", "ADD_OTHER_INCOME",
                Map.of("date", dateField, "source", sourceField, "amount", amountField, "reference", referenceField,
                        "description", descriptionArea),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (result != JOptionPane.OK_OPTION) return;

        LocalDate date = parseDate(dateField.getText().trim(), "Income date");
        BigDecimal amount = null;
        try {
            amount = parseWholeGydAmount(amountField.getText());
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Other Income", JOptionPane.WARNING_MESSAGE);
        }
        String source = sourceField.getText().trim();
        if (date == null || amount == null || source.isBlank()) {
            if (source.isBlank()) JOptionPane.showMessageDialog(this, "Income source is required.",
                    "Other Income", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            OtherIncomeEntry entry = new OtherIncomeEntry(date, source, blankToNull(descriptionArea.getText()),
                    amount, blankToNull(referenceField.getText()));
            Boolean saved = ResponsiveTask.await(this, "Saving Other income...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.addOtherIncome(entry);
                return Boolean.TRUE;
            });
            if (saved != null) loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to log Other income: " + ex.getMessage(),
                    "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showDeleteOtherIncomeDialog() {
        if (currentSheet != null && currentSheet.submissionId() != null) {
            JOptionPane.showMessageDialog(this,
                    "Saved balance sheets are read-only. Refresh the screen to work on the current draft.",
                    "Delete Other Income", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        LocalDate from = parseDate(view.fromField.getText().trim(), "From");
        LocalDate to = parseDate(view.toField.getText().trim(), "To");
        if (from == null || to == null || to.isBefore(from)) return;
        try {
            List<OtherIncomeOption> rows = ResponsiveTask.await(this, "Loading Other income...",
                    () -> BalanceSheetService.listDeletableOtherIncome(from, to));
            if (rows == null || rows.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No manual Other income was found for this balance sheet.",
                        "Delete Other Income", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            JComboBox<OtherIncomeOption> incomeBox = new JComboBox<>(rows.toArray(new OtherIncomeOption[0]));
            int result = draftTracker.confirm(this, incomeBox, "Delete Other Income",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (result != JOptionPane.OK_OPTION) return;
            OtherIncomeOption selected = (OtherIncomeOption) incomeBox.getSelectedItem();
            if (selected == null) return;
            int confirm = draftTracker.confirm(this, "Delete this Other income entry?\n\n" + selected,
                    "Delete Other Income", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) return;
            Boolean deleted = ResponsiveTask.await(this, "Deleting Other income...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.deleteOtherIncome(selected.otherIncomeId(), from, to);
                return Boolean.TRUE;
            });
            if (deleted != null) loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to delete Other income: " + ex.getMessage(),
                    "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showPayableDialog() {
        JTextField dateField = new JTextField(StoreTimeZoneHelper.today().toString(), 12);
        VendorSelector vendorSelector = new VendorSelector();
        JTextField amountField = new JTextField(12);
        JTextArea descriptionArea = new JTextArea(3, 24);

        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.anchor = GridBagConstraints.WEST;
        addRow(panel, gbc, 0, "Date:", dateField);
        addRow(panel, gbc, 1, "Account/Vendor:", vendorSelector);
        addRow(panel, gbc, 2, "Amount:", amountField);
        addRow(panel, gbc, 3, "Description:", new JScrollPane(descriptionArea));

        int result = draftTracker.confirmEntry(this, panel, "Log Account Payable", "ADD_PAYABLE",
                Map.of("date", dateField, "payee", vendorSelector, "amount", amountField, "description", descriptionArea),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (result != JOptionPane.OK_OPTION) {
            return;
        }

        LocalDate date = parseDate(dateField.getText().trim(), "Payable date");
        BigDecimal amount = parseMoney(amountField.getText().trim());
        String accountName = vendorSelector.getSelectedVendorName();
        if (date == null || amount == null || accountName.isBlank()) {
            if (accountName.isBlank()) {
                JOptionPane.showMessageDialog(this, "Account or vendor name is required.", "Log Account Payable", JOptionPane.WARNING_MESSAGE);
            }
            return;
        }

        try {
            ExpenseEntry payable = new ExpenseEntry(
                    date,
                    "Accounts Payable",
                    accountName,
                    blankToNull(descriptionArea.getText()),
                    amount,
                    "OTHER",
                    null,
                    "UNPAID"
            );
            Boolean saved = ResponsiveTask.await(this, "Saving account payable...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.addManualExpense(payable);
                return Boolean.TRUE;
            });
            if (saved == null) return;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to log account payable: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showPayablePaymentDialog() {
        LocalDate from = parseDate(view.fromField.getText().trim(), "From");
        LocalDate to = parseDate(view.toField.getText().trim(), "To");
        if (from == null || to == null || to.isBefore(from)) {
            return;
        }
        try {
            List<BalanceSheetService.PayableOption> payables = ResponsiveTask.await(this,
                    "Loading account payables...", () -> BalanceSheetService.listUnpaidPayables(from, to));
            if (payables == null) return;
            if (payables.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No unpaid account payables were found for this date range.", "Pay Account Payable", JOptionPane.INFORMATION_MESSAGE);
                return;
            }

            JComboBox<BalanceSheetService.PayableOption> payableBox = new JComboBox<>(payables.toArray(new BalanceSheetService.PayableOption[0]));
            JTextField dateField = new JTextField(StoreTimeZoneHelper.today().toString(), 12);
            JTextField amountField = new JTextField(12);
            JComboBox<String> methodBox = new JComboBox<>(new String[]{"CASH", "CARD", "CHEQUE", "MMG", "BANK", "OTHER"});
            JTextField referenceField = new JTextField(18);
            payableBox.addActionListener(e -> populatePayablePaymentAmount(payableBox, amountField));
            populatePayablePaymentAmount(payableBox, amountField);

            JPanel panel = new JPanel(new GridBagLayout());
            GridBagConstraints gbc = new GridBagConstraints();
            gbc.insets = new Insets(4, 4, 4, 4);
            gbc.anchor = GridBagConstraints.WEST;
            addRow(panel, gbc, 0, "Account payable:", payableBox);
            addRow(panel, gbc, 1, "Payment date:", dateField);
            addRow(panel, gbc, 2, "Amount:", amountField);
            addRow(panel, gbc, 3, "Method:", methodBox);
            addRow(panel, gbc, 4, "Reference:", referenceField);

            int result = draftTracker.confirm(this, panel, "Pay Account Payable", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (result != JOptionPane.OK_OPTION) {
                return;
            }

            BalanceSheetService.PayableOption selected = (BalanceSheetService.PayableOption) payableBox.getSelectedItem();
            LocalDate paymentDate = parseDate(dateField.getText().trim(), "Payment date");
            BigDecimal amount = parseMoney(amountField.getText().trim());
            if (selected == null || paymentDate == null || amount == null) {
                return;
            }
            if (amount.compareTo(selected.amount()) > 0) {
                JOptionPane.showMessageDialog(this, "Payment cannot exceed the payable balance of " + money(selected.amount()) + ".", "Pay Account Payable", JOptionPane.WARNING_MESSAGE);
                return;
            }

            String method = String.valueOf(methodBox.getSelectedItem());
            String reference = blankToNull(referenceField.getText());
            Boolean paid = ResponsiveTask.await(this, "Recording payable payment...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.recordPayablePayment(
                        selected.expenseId(), paymentDate, amount, method, reference);
                return Boolean.TRUE;
            });
            if (paid == null) return;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to pay account payable: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void populatePayablePaymentAmount(JComboBox<BalanceSheetService.PayableOption> payableBox, JTextField amountField) {
        BalanceSheetService.PayableOption selected = (BalanceSheetService.PayableOption) payableBox.getSelectedItem();
        if (selected != null) {
            amountField.setText(selected.amount().toPlainString());
        }
    }

    private void showDeleteExpenseDialog(String status, String title) {
        if (currentSheet != null && currentSheet.submissionId() != null) {
            JOptionPane.showMessageDialog(
                    this,
                    "Submitted balance sheets cannot be edited. Refresh the screen to work on the current draft.",
                    title,
                    JOptionPane.INFORMATION_MESSAGE
            );
            return;
        }

        LocalDate from = parseDate(view.fromField.getText().trim(), "From");
        LocalDate to = parseDate(view.toField.getText().trim(), "To");
        if (from == null || to == null || to.isBefore(from)) {
            return;
        }

        try {
            List<ExpenseOption> rows = ResponsiveTask.await(this, "Loading balance-sheet rows...",
                    () -> BalanceSheetService.listDeletableExpenses(from, to, status));
            if (rows == null) return;
            if (rows.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No manually entered rows were found for this balance sheet.", title, JOptionPane.INFORMATION_MESSAGE);
                return;
            }

            JComboBox<ExpenseOption> rowBox = new JComboBox<>(rows.toArray(new ExpenseOption[0]));
            JPanel panel = new JPanel(new GridBagLayout());
            GridBagConstraints gbc = new GridBagConstraints();
            gbc.insets = new Insets(4, 4, 4, 4);
            gbc.anchor = GridBagConstraints.WEST;
            addRow(panel, gbc, 0, "Row:", rowBox);

            int result = draftTracker.confirm(this, panel, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (result != JOptionPane.OK_OPTION) {
                return;
            }

            ExpenseOption selected = (ExpenseOption) rowBox.getSelectedItem();
            if (selected == null) {
                return;
            }
            int confirm = draftTracker.confirm(
                    this,
                    "Delete this row from the current balance sheet?\n\n" + selected,
                    title,
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }

            Boolean deleted = ResponsiveTask.await(this, "Deleting balance-sheet row...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.deleteManualExpense(selected.expenseId(), from, to, status);
                return Boolean.TRUE;
            });
            if (deleted == null) return;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to delete row: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void showDepositChequeDialog() {
        if (currentSheet != null && currentSheet.submissionId() != null) {
            JOptionPane.showMessageDialog(
                    this,
                    "Saved balance sheets are read-only. Refresh the screen to work on the current draft.",
                    "Deposit Cheque",
                    JOptionPane.INFORMATION_MESSAGE
            );
            return;
        }

        try {
            List<ChequeDepositOption> cheques = ResponsiveTask.await(this,
                    "Loading pending cheques...", BalanceSheetService::listPendingChequeDeposits);
            if (cheques == null) return;
            if (cheques.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No pending cheques are available to deposit.", "Deposit Cheque", JOptionPane.INFORMATION_MESSAGE);
                return;
            }

            JComboBox<ChequeDepositOption> chequeBox = new JComboBox<>(cheques.toArray(new ChequeDepositOption[0]));
            JTextArea notesArea = new JTextArea(3, 24);
            JPanel panel = new JPanel(new GridBagLayout());
            GridBagConstraints gbc = new GridBagConstraints();
            gbc.insets = new Insets(4, 4, 4, 4);
            gbc.anchor = GridBagConstraints.WEST;
            addRow(panel, gbc, 0, "Cheque:", chequeBox);
            addRow(panel, gbc, 1, "Notes:", new JScrollPane(notesArea));

            int result = draftTracker.confirm(this, panel, "Deposit Cheque", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (result != JOptionPane.OK_OPTION) {
                return;
            }

            ChequeDepositOption selected = (ChequeDepositOption) chequeBox.getSelectedItem();
            if (selected == null) {
                return;
            }
            int confirm = draftTracker.confirm(
                    this,
                    "Mark this cheque as deposited in bank?\n\n" + selected,
                    "Deposit Cheque",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.QUESTION_MESSAGE
            );
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }

            String notes = notesArea.getText();
            Boolean deposited = ResponsiveTask.await(this, "Recording cheque deposit...", () -> {
                draftTracker.prepareMutation();BalanceSheetService.markChequeDeposited(selected, notes);
                return Boolean.TRUE;
            });
            if (deposited == null) return;
            loadSheet();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to mark cheque deposited: " + ex.getMessage(), "Database Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void addRow(JPanel panel, GridBagConstraints gbc, int row, String label, Component field) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.fill = GridBagConstraints.NONE;
        gbc.weightx = 0;
        panel.add(new JLabel(label), gbc);
        gbc.gridx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1;
        panel.add(field, gbc);
    }


    static String cashVarianceText(BigDecimal variance, boolean saved) {
        if (saved) return "Count unavailable";
        if (variance.signum() == 0) return "Cash balanced";
        return (variance.signum() < 0 ? "Short by " : "Over by ") + money(variance.abs());
    }


    private LocalDate parseDate(String value, String label) {
        try {
            return LocalDate.parse(value, DATE_FORMAT);
        } catch (DateTimeParseException ex) {
            JOptionPane.showMessageDialog(this, label + " must use YYYY-MM-DD.", "Balance Sheet", JOptionPane.WARNING_MESSAGE);
            return null;
        }
    }

    private BigDecimal parseMoney(String value) {
        return parseMoney(value, "Log Expense");
    }

    private static BigDecimal parseGydNumber(String value) {
        return new BigDecimal(value.replace(",", "").replace("G$", "").replace("$", "").trim());
    }

    private BigDecimal parseMoney(String value, String title) {
        if (value == null || value.isBlank()) {
            JOptionPane.showMessageDialog(this, "Amount is required.", title, JOptionPane.WARNING_MESSAGE);
            return null;
        }
        try {
            BigDecimal amount = parseGydNumber(value);
            if (amount.compareTo(BigDecimal.ZERO) < 0) {
                JOptionPane.showMessageDialog(this, "Amount cannot be negative.", title, JOptionPane.WARNING_MESSAGE);
                return null;
            }
            return amount;
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Amount must be a valid number.", title, JOptionPane.WARNING_MESSAGE);
            return null;
        }
    }

    static BigDecimal parseWholeGydAmount(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Amount is required.");
        }
        final BigDecimal amount;
        try {
            amount = parseGydNumber(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Amount must be a valid number.");
        }
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("Income amount must be greater than zero.");
        }
        if (amount.remainder(BigDecimal.ONE).signum() != 0) {
            throw new IllegalArgumentException("Enter the income amount in whole GYD; cents are not used.");
        }
        if (amount.precision() - amount.scale() > 10) {
            throw new IllegalArgumentException("Income amount cannot exceed 10 whole digits.");
        }
        return amount.setScale(0);
    }


    static BigDecimal defaultZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    static String money(BigDecimal value) {
        BigDecimal amount = defaultZero(value);
        return (amount.signum() < 0 ? "-G" : "G") + CURRENCY.format(amount.abs());
    }

    private static String blankToNull(String value) {
        if (value == null || value.trim().isBlank()) {
            return null;
        }
        return value.trim();
    }

    static String safeText(String value) {
        return value == null || value.isBlank() ? "Unknown" : value;
    }

    private record DrawSessionSelection(LocalDate from, LocalDate to, List<Long> sessionIds, String label) {
    }


}

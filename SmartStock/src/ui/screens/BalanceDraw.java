package ui.screens;

import Receipt.CashDrawerCloseReceiptPrinter;
import managers.HardwareSettingsManager;
import managers.NavigationManager;
import managers.PermissionManager;
import managers.SessionManager;
import models.CashDrawerContext;
import models.CashDrawerHandover;
import models.CashDrawerSession;
import services.CashDrawerService;
import services.LanApiClient;
import ui.components.AppMenuBar;
import ui.helpers.CachedUiLoader;
import ui.helpers.SessionDataCache;
import ui.helpers.UiTaskRunner;
import ui.helpers.WindowHelper;

import javax.swing.*;
import javax.swing.event.TableModelEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class BalanceDraw extends JFrame {
    private static final int[] DENOMINATIONS = {5000, 2000, 1000, 500, 100, 50, 20};
    private static final int[] PREFERRED_FLOAT_DENOMINATIONS = {20, 100, 500, 1000};
    private static final int[] FLOAT_FILL_DENOMINATIONS = {1000, 500, 100, 20};
    private static final DateTimeFormatter DISPLAY_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a");
    private final BalanceDrawView view;
    private String pendingMutationKey;
    private String pendingMutationFingerprint;
    private final Timer draftTimer = new Timer(700, e -> saveServerDraft("COUNT_EDIT"));
    private int draftRevision;
    private DrawerDraftBuffer drafts;
    private final DefaultTableModel denominationModel;
    private services.OverseasCashService.DrawerCash overseasCash;
    private CashDrawerSession activeSession;
    private CashDrawerHandover pendingHandover;
    private BigDecimal expectedCash = BigDecimal.ZERO;
    private BigDecimal expectedFloatCash = BigDecimal.ZERO;
    private BigDecimal currentFloatTotal = BigDecimal.ZERO;
    private BigDecimal currentCihTotal = BigDecimal.ZERO;
    private Map<Integer, Integer> currentFloatCounts = new HashMap<>();
    private Map<Integer, Integer> configuredFloatMix = CashDrawerService.DEFAULT_FLOAT_MIX;
    private boolean floatCalculated;
    private boolean updatingTable;


    public BalanceDraw() {
        setTitle("Balance Draw");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(1280, 760);
        setExtendedState(JFrame.MAXIMIZED_BOTH);
        setJMenuBar(AppMenuBar.create(this, "BalanceDraw"));
        draftTimer.setRepeats(false);

        denominationModel = new DefaultTableModel(new Object[]{"Note", "Qty", "Float (pieces)", "Remove (pieces)"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 1 && activeSession != null && row < DENOMINATIONS.length
                        && (pendingHandover==null || !java.util.Objects.equals(activeSession.currentCashierUserId(),SessionManager.getCurrentUserId()));
            }

        };
        view = new BalanceDrawView(denominationModel);
        setContentPane(view);
        UiTaskRunner.submit(this, "balance-draw.branding", () -> {
            var settings = managers.CompanyCustomizationManager.loadReceiptSettings();
            var logo = managers.CompanyCustomizationManager.loadCompanyLogo(settings);
            return logo == null ? null : new ImageIcon(ui.design.DeckersLogoManager.scaleToFit(logo, 108, 42));
        }, view.title::setIcon, error -> view.title.setIcon(null));
        view.notes.addTableModelListener(e -> saveQuantityDraft());
        view.denominationTable.getModel().addTableModelListener(e -> {
            if (!updatingTable && e.getType() == TableModelEvent.UPDATE && e.getColumn() == 1) {
                if (allQuantityCellsReady()) {
                    currentFloatCounts = calculateFloatCountsFromDrawer();
                    floatCalculated = true;
                } else {
                    currentFloatCounts = new HashMap<>();
                    floatCalculated = false;
                }
                recalculateDenominations();
                saveQuantityDraft();
            }
        });

        view.startButton.addActionListener(e -> startDraw());
        view.calculateFloatButton.addActionListener(e -> calculateFloat());
        view.clearQtyButton.addActionListener(e -> clearQuantities());
        view.handoverButton.addActionListener(e -> confirmHandover());
        view.closeButton.addActionListener(e -> closeDraw());
        view.editClosedButton.addActionListener(e -> editClosedDraw());
        view.reprintCloseButton.addActionListener(e -> reprintClosedDraw());
        view.reprintCloseButton.setEnabled(PermissionManager.hasPermission("BALANCE_DRAWER"));
        view.refreshButton.addActionListener(e -> loadState());
        view.backButton.addActionListener(e -> NavigationManager.showMainMenu(this));

        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowOpened(java.awt.event.WindowEvent event) {
                WindowHelper.configurePosWindow(BalanceDraw.this);
                loadState();
            }
        });
    }

    private void loadState() {
        if (!PermissionManager.hasPermission("BALANCE_DRAWER")) {
                view.statusLabel.setText("You do not have permission to balance draws.");
            drafts = null;
            draftTimer.stop();
            view.setOverseas(null, true, false);
            view.startButton.setEnabled(false);
            view.calculateFloatButton.setEnabled(false);
            view.clearQtyButton.setEnabled(false);
            view.handoverButton.setEnabled(false);
            view.closeButton.setEnabled(false);
            view.editClosedButton.setEnabled(false);
            return;
        }

        CachedUiLoader.load(this, "cash-drawer:state", LanApiClient.CashDrawerRegisterState.class,
                SessionDataCache.SCREEN_TTL, view.loadingState,
                LanApiClient::loadCashDrawerRegisterState, this::applyState);
    }

    private void applyState(LanApiClient.CashDrawerRegisterState state) {
            Long previousSession=activeSession==null?null:activeSession.sessionId();
            boolean handoverChanged = !java.util.Objects.equals(pendingHandover, state.pendingHandover());
            activeSession = state.session();
            pendingHandover = state.pendingHandover();
            boolean changed = activeSession == null || !java.util.Objects.equals(previousSession, activeSession.sessionId());
            if (changed || handoverChanged) {
                draftTimer.stop();
                drafts = null;
                draftRevision = 0;
                BalanceDrawView.cancelEdit(view.denominationTable);
                view.draftStatusLabel.setText(" ");
            }
            overseasCash = activeSession == null ? null : state.overseasCash();
            view.showSession(activeSession != null);
            updatingTable = true;
            try {
                view.setOverseas(overseasCash, changed || handoverChanged, pendingHandover == null);
            } finally {
                updatingTable = false;
            }
            String device = activeSession == null ? null : activeSession.deviceName();
            view.drawerLabel.setText((device == null || device.isBlank() ? "" : device + " / ")
                    + (state.drawerName() == null ? "Unassigned" : state.drawerName()));
            view.handoverButton.setText(pendingHandover==null?"Confirm Handover":"Confirm Handover / Resume Draw");
            if (state.drawerId()==null) {
                view.openedLabel.setText("-");
                view.expectedLabel.setText("-");
                view.statusLabel.setText("This register is not assigned to an active cash drawer.");
                view.mainCashierLabel.setText("-");
                view.currentCashierLabel.setText("-");
                view.startButton.setEnabled(false);
                view.calculateFloatButton.setEnabled(false);
                view.clearQtyButton.setEnabled(false);
                view.handoverButton.setEnabled(false);
                view.closeButton.setEnabled(false);
                view.editClosedButton.setEnabled(true);
                resetTable(BigDecimal.ZERO);
                return;
            }

            if (activeSession == null) {
                view.statusLabel.setText("No draw is open. Start the draw before taking cash.");
                view.mainCashierLabel.setText("-");
                view.currentCashierLabel.setText("-");
                view.openedLabel.setText("-");
                expectedCash = BigDecimal.ZERO;
                view.expectedLabel.setText("-");
                view.startButton.setEnabled(true);
                view.calculateFloatButton.setEnabled(false);
                view.clearQtyButton.setEnabled(false);
                view.handoverButton.setEnabled(false);
                view.closeButton.setEnabled(false);
                view.editClosedButton.setEnabled(true);
                resetTable(BigDecimal.ZERO);
                return;
            }

            expectedCash = state.expectedCash();
            configuredFloatMix = state.floatMix();
            view.statusLabel.setText("Draw is open. Count cash for handover or final close.");
            view.mainCashierLabel.setText(displayName(activeSession.mainCashierName()));
            view.currentCashierLabel.setText(displayName(activeSession.currentCashierName()));
            view.openedLabel.setText(activeSession.openedAt() == null ? "" : DISPLAY_FORMAT.format(activeSession.openedAt().toLocalDateTime()));
            view.expectedLabel.setText(BalanceSheet.money(expectedCash));
            view.startButton.setEnabled(false);
            view.calculateFloatButton.setEnabled(true);
            view.clearQtyButton.setEnabled(true);
            view.handoverButton.setEnabled(true);
            view.closeButton.setEnabled(true);
            if(pendingHandover!=null) {
                view.statusLabel.setText("Awaiting takeover. The next cashier must recount and confirm to resume the draw.");
                view.handoverButton.setEnabled(!java.util.Objects.equals(activeSession.currentCashierUserId(),SessionManager.getCurrentUserId()));
                boolean incoming=!java.util.Objects.equals(activeSession.currentCashierUserId(),SessionManager.getCurrentUserId());
                view.calculateFloatButton.setEnabled(incoming);
                view.clearQtyButton.setEnabled(incoming);
                view.closeButton.setEnabled(false);
                if (handoverChanged) DrawerDraftBuffer.clear(activeSession.sessionId());
            } else {
                boolean incoming=!java.util.Objects.equals(activeSession.currentCashierUserId(),SessionManager.getCurrentUserId());
                view.handoverButton.setEnabled(true);
                view.handoverButton.setText(incoming?"Take Over Cash":"Confirm Handover");
                if(incoming)view.statusLabel.setText("Count the cash to take over if the previous cashier could not complete handover.");
            }
            view.editClosedButton.setEnabled(false);
            if (drafts != null && (draftTimer.isRunning() || drafts.writing() != null
                    || view.overseasTable.isEditing() || view.denominationTable.isEditing())) {
                recalculateDenominations();
                return;
            }
            drafts = DrawerDraftBuffer.forSession(activeSession.sessionId());
            resetTable(activeSession.openingCash());
            restoreServerDraft(activeSession.sessionId());
    }

    private void startDraw() {
        String key=mutationKey("open");
        UiTaskRunner.submit(this,"cash-drawer.open",()->LanApiClient.openCashDrawer(key),session->{activeSession=session;clearMutationKey();SessionDataCache.invalidate("cash-drawer:");loadState();},ex->JOptionPane.showMessageDialog(this,"Failed to start draw: "+ex.getMessage(),"Balance Draw",JOptionPane.ERROR_MESSAGE));
    }

    private void confirmHandover() {
        if (!view.commitCounts()) return;
        if (activeSession == null) {
            return;
        }
        if (!allQuantityCellsReady()) {
            JOptionPane.showMessageDialog(
                    this,
                    "Enter 0 or more for every bill quantity before confirming a handover.",
                    "Count Required",
                    JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        BigDecimal countedCash = countedTotal();
        BigDecimal variance = countedCash.subtract(expectedCash);
        boolean unattended=pendingHandover==null && !java.util.Objects.equals(activeSession.currentCashierUserId(),SessionManager.getCurrentUserId());
        Integer previousCashier=activeSession.currentCashierUserId();
        String takeoverReason=null;
        if(unattended) {
            takeoverReason=JOptionPane.showInputDialog(this,"Why could " + displayName(activeSession.currentCashierName())
                    + " not complete handover?","Cash Takeover",JOptionPane.QUESTION_MESSAGE);
            if(takeoverReason==null)return;
            if(takeoverReason.isBlank()) {
                JOptionPane.showMessageDialog(this,"Enter a reason for taking over without handover.","Cash Takeover",JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        final String notes=takeoverReason==null?null:takeoverReason.trim();
        String attribution = "\nPre-handover shortage/overage: " + BalanceSheet.money(variance)
                + "\nAttributed to: " + displayName(activeSession.currentCashierName())
                + "\nThe incoming cashier starts with the accepted cash count.";
        int confirm = JOptionPane.showConfirmDialog(
                this,
                unattended ? "Take over cash from " + displayName(activeSession.currentCashierName())
                        + " with " + BalanceSheet.money(countedCash) + "?\nThe previous cashier has not confirmed this count."
                        + "\nReason: " + notes + attribution
                : pendingHandover==null
                        ? "Confirm your outgoing count of " + BalanceSheet.money(countedCash) + "?\nThe draw will await the next cashier's recount and acceptance." + attribution
                        : "Accept the draw from " + displayName(activeSession.currentCashierName())
                          + " as " + displayName(SessionManager.getCurrentUserDisplayName())
                          + " with " + BalanceSheet.money(countedCash) + " and resume the draw?" + attribution,
                "Confirm Handover",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }
        boolean accepting=pendingHandover!=null;
        long sessionId=activeSession.sessionId();String key=mutationKey("handover|"+sessionId+"|"+accepting+"|"+unattended+"|"+previousCashier+"|"+notes+"|"+countedCash);
        var quantities=quantitySnapshot();var floats=floatSnapshot();var floatTotal=currentFloatTotal;var cih=currentCihTotal;
        draftTimer.stop();
        UiTaskRunner.submit(this,"cash-drawer.handover",()->LanApiClient.handoverCashDrawer(sessionId,countedCash,notes,quantities,floats,floatTotal,cih,key,accepting,unattended,previousCashier),handover->{clearMutationKey();SessionDataCache.invalidate("cash-drawer:");
            DrawerDraftBuffer.clear(sessionId);
            drafts = null;
            JOptionPane.showMessageDialog(
                    this,
                    handover.toUserName()==null ? "Outgoing count confirmed. The next cashier must sign in, recount, and confirm to resume the draw."
                    : "Draw resumed.\nFrom: " + displayName(handover.fromUserName())
                            + "\nTo: " + displayName(handover.toUserName())
                            + "\nCounted: " + BalanceSheet.money(handover.countedCash())
            );
            loadState();
        },ex->JOptionPane.showMessageDialog(this,"Failed to confirm handover: "+ex.getMessage(),"Balance Draw",JOptionPane.ERROR_MESSAGE));
    }

    private void closeDraw() {
        if (!view.commitCounts()) return;
        if (activeSession == null) {
            return;
        }
        BigDecimal countedCash = countedTotal();
        if (!floatCalculated || !allQuantityCellsReady()) {
            JOptionPane.showMessageDialog(
                    this,
                    "Enter all bill quantities, then click Calculate Float before closing the draw.",
                    "Calculate Float",
                    JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        if (countedCash.compareTo(activeSession.openingCash()) < 0) {
            JOptionPane.showMessageDialog(
                    this,
                    "Counted cash is below the required float of " + BalanceSheet.money(activeSession.openingCash()) + ".",
                    "Balance Draw",
                    JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        if (currentFloatTotal.compareTo(activeSession.openingCash()) != 0) {
            JOptionPane.showMessageDialog(
                    this,
                    "The calculated float is " + BalanceSheet.money(currentFloatTotal)
                            + ", but the required float is " + BalanceSheet.money(activeSession.openingCash()) + ".\n"
                            + "Add enough counted cash to preserve the required float before closing.",
                    "Float Cash Required",
                    JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        BigDecimal overseasCount = null;
        String overseasReason = "";
        String message = "Close this draw with register cash of " + BalanceSheet.money(countedCash) + "?";
        if (overseasCash != null && overseasCash.enabled()) {
            overseasCount = view.notes.confirmedTotal();
            if (overseasCount == null) {
                JOptionPane.showMessageDialog(this, "Enter a whole quantity for every overseas note, including zero.");
                return;
            }
            overseasReason = view.overseasReasonField.getText().trim();
            if (overseasCount.compareTo(overseasCash.expected()) != 0 && overseasReason.isBlank()) {
                JOptionPane.showMessageDialog(this, "Enter a reason for the overseas cash shortage or overage.");
                view.overseasReasonField.requestFocusInWindow();
                return;
            }
            message += "\nSeparate overseas handover to store fund: " + BalanceSheet.money(overseasCount);
        }
        if (JOptionPane.showConfirmDialog(this, message, "Close Draw", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        final String reason = overseasReason;
        final BigDecimal finalOverseasCount = overseasCount;
        var overseasNotes = overseasCount == null ? null : view.notes.snapshot();
        long sessionId=activeSession.sessionId();String key=mutationKey("close|"+sessionId+"|"+countedCash+"|"+overseasCount+"|"+overseasReason+"|"+overseasNotes);
        BigDecimal closingCih=currentCihTotal;BigDecimal closingFloat=currentFloatTotal;
        List<CashDrawerCloseReceiptPrinter.BreakdownLine> closingBreakdown=closingCashBreakdown();
        draftTimer.stop();
        Map<String,Integer> finalQuantities=quantitySnapshot(),finalFloats=floatSnapshot();
        UiTaskRunner.submit(this,"cash-drawer.close",()->{
            LanApiClient.CashDrawerCloseResult result=LanApiClient.closeCashDrawer(sessionId,countedCash,null,finalQuantities,finalFloats,closingFloat,closingCih,finalOverseasCount,reason,overseasNotes,key);
            String printError=null;
            try {
                CashDrawerCloseReceiptPrinter.print(result.session(),closingCih,closingFloat,closingBreakdown,
                        result.handlers(),result.returnedAmount(),
                        HardwareSettingsManager.getDefaultReceiptPrinter());
            } catch (Exception ex) {
                printError=ex.getMessage();
            }
            return new CloseDrawSnapshot(result,printError);
        },snapshot->{clearMutationKey();SessionDataCache.invalidate("cash-drawer:");
            DrawerDraftBuffer.clear(sessionId);
            drafts = null;
            LanApiClient.CashDrawerCloseResult result=snapshot.result();
            CashDrawerSession closed=result.session();String handlers=String.join(", ",result.handlers());
            JOptionPane.showMessageDialog(
                    this,
                    "Draw closed.\nExpected: " + BalanceSheet.money(closed.expectedCash())
                            + "\nCounted: " + BalanceSheet.money(closed.countedCash())
                            + "\nCash to remove: " + BalanceSheet.money(closed.cashToRemove())
                            + "\nVariance: " + BalanceSheet.money(closed.variance())
                            + "\nMain Cashier: " + displayName(closed.mainCashierName())
                            + "\nBalanced By: " + displayName(closed.balancedByName())
                            + "\nCash Handlers: " + (handlers.isBlank() ? "None" : handlers)
                            + (snapshot.printError()==null ? "\n\nClose receipt printed."
                            : "\n\nThe draw was closed, but the receipt did not print:\n"+snapshot.printError())
            );
            loadState();
        },ex->JOptionPane.showMessageDialog(this,"Failed to close draw: "+ex.getMessage(),"Balance Draw",JOptionPane.ERROR_MESSAGE));
    }

    private record CloseDrawSnapshot(LanApiClient.CashDrawerCloseResult result,String printError) { }

    private List<CashDrawerCloseReceiptPrinter.BreakdownLine> closingCashBreakdown() {
        List<CashDrawerCloseReceiptPrinter.BreakdownLine> lines=new ArrayList<>();
        for (int row=0;row<DENOMINATIONS.length;row++) {
            int denomination=DENOMINATIONS[row];
            int quantity=quantityAt(row,1);
            int floatQuantity=currentFloatCounts.getOrDefault(denomination,0);
            lines.add(new CashDrawerCloseReceiptPrinter.BreakdownLine(
                    denomination,quantity,floatQuantity,Math.max(quantity-floatQuantity,0)));
        }
        return List.copyOf(lines);
    }

    private void editClosedDraw() {
        if (!PermissionManager.hasPermission("BALANCE_DRAWER")) {
            JOptionPane.showMessageDialog(this, "You do not have permission to correct closed draws.", "Balance Draw", JOptionPane.WARNING_MESSAGE);
            return;
        }
        UiTaskRunner.submit(this,"cash-drawer.closed-list",()->LanApiClient.loadRecentCashDrawers()
                    .stream()
                    .filter(session -> !session.isOpen())
                    .map(ClosedDrawOption::new)
                    .toList(),this::showClosedDrawEditor,ex->JOptionPane.showMessageDialog(this,"Failed to load closed draws: "+ex.getMessage(),"Balance Draw",JOptionPane.ERROR_MESSAGE));
    }

    private void reprintClosedDraw() {
        JSpinner date=new JSpinner(new SpinnerDateModel());
        date.setEditor(new JSpinner.DateEditor(date,"yyyy-MM-dd"));
        JPanel form=new JPanel(new BorderLayout(8,8));
        form.add(new JLabel("Close date (store date):"),BorderLayout.WEST);form.add(date,BorderLayout.CENTER);
        if(JOptionPane.showConfirmDialog(this,form,"Reprint Draw Close Receipt",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
        try{date.commitEdit();}catch(java.text.ParseException ex){JOptionPane.showMessageDialog(this,"Choose a valid date.");return;}
        String selectedDate=new java.text.SimpleDateFormat("yyyy-MM-dd").format((java.util.Date)date.getValue());
        view.reprintCloseButton.setEnabled(false);
        UiTaskRunner.submit(this,"cash-drawer.reprint-list",()->LanApiClient.loadSubmittedDrawers(selectedDate),sessions->{
            view.reprintCloseButton.setEnabled(true);
            if(sessions.isEmpty()){JOptionPane.showMessageDialog(this,"No submitted draws were found for this device's assigned drawer on "+selectedDate+".");return;}
            ClosedDrawOption[] options=sessions.stream().map(ClosedDrawOption::new).toArray(ClosedDrawOption[]::new);
            ClosedDrawOption selected=(ClosedDrawOption)JOptionPane.showInputDialog(this,"Choose a submitted draw:","Reprint Draw Close Receipt",JOptionPane.PLAIN_MESSAGE,null,options,options[0]);
            if(selected==null)return;
            view.reprintCloseButton.setEnabled(false);
            UiTaskRunner.submit(this,"cash-drawer.reprint-load",()->LanApiClient.loadDrawerCloseReceipt(selectedDate,selected.session().sessionId()),receipt->{
                if(!receipt.savedBreakdown()&&JOptionPane.showConfirmDialog(this,"This draw has no saved denomination breakdown. Print the available close summary?","Reprint Draw Close Receipt",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION){view.reprintCloseButton.setEnabled(true);return;}
                UiTaskRunner.submit(this,"cash-drawer.reprint",()->{
                    List<CashDrawerCloseReceiptPrinter.BreakdownLine> lines=new ArrayList<>();
                    if(receipt.savedBreakdown())for(var entry:new java.util.TreeMap<>(receipt.denominationCounts()).entrySet()) {
                        int denomination=Integer.parseInt(entry.getKey()),quantity=entry.getValue()==null?0:entry.getValue();
                        int floats=receipt.floatCounts().getOrDefault(entry.getKey(),0);
                        lines.add(new CashDrawerCloseReceiptPrinter.BreakdownLine(denomination,quantity,floats,Math.max(quantity-floats,0)));
                    }
                    lines.sort(java.util.Comparator.comparingInt(CashDrawerCloseReceiptPrinter.BreakdownLine::denomination).reversed());
                    CashDrawerCloseReceiptPrinter.print(receipt.session(),receipt.cashInHand(),receipt.floatCash(),lines,receipt.handlers(),receipt.returnedAmount(),HardwareSettingsManager.getDefaultReceiptPrinter());
                    return true;
                },done->{view.reprintCloseButton.setEnabled(true);JOptionPane.showMessageDialog(this,"Draw close receipt sent to the printer.");},this::reprintFailed);
            },this::reprintFailed);
        },this::reprintFailed);
    }

    private void reprintFailed(Throwable failure) {
        view.reprintCloseButton.setEnabled(true);
        JOptionPane.showMessageDialog(this,"Could not reprint the draw close receipt: "+failure.getMessage(),"Reprint Draw Close Receipt",JOptionPane.ERROR_MESSAGE);
    }

    private void showClosedDrawEditor(List<ClosedDrawOption> options) {
            if (options.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No closed draw sessions were found for this store.", "Edit Closed Draw", JOptionPane.INFORMATION_MESSAGE);
                return;
            }

            JComboBox<ClosedDrawOption> sessionBox = new JComboBox<>(options.toArray(new ClosedDrawOption[0]));
            JTextField countedField = new JTextField(12);
            JTextArea notesArea = new JTextArea(3, 28);
            sessionBox.addActionListener(e -> populateClosedDrawCount(sessionBox, countedField));
            populateClosedDrawCount(sessionBox, countedField);

            JPanel form = new JPanel(new GridBagLayout());
            GridBagConstraints gbc = new GridBagConstraints();
            gbc.insets = new Insets(4, 4, 4, 4);
            gbc.anchor = GridBagConstraints.WEST;
            addDialogRow(form, gbc, 0, "Closed draw:", sessionBox);
            addDialogRow(form, gbc, 1, "Corrected count:", countedField);
            addDialogRow(form, gbc, 2, "Reason:", new JScrollPane(notesArea));

            int result = JOptionPane.showConfirmDialog(this, form, "Edit Closed Draw", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (result != JOptionPane.OK_OPTION) {
                return;
            }
            ClosedDrawOption selected = (ClosedDrawOption) sessionBox.getSelectedItem();
            BigDecimal correctedCount = parseMoney(countedField.getText().trim());
            if (selected == null || correctedCount == null) {
                return;
            }
            int confirm = JOptionPane.showConfirmDialog(
                    this,
                    "Correct " + selected + " to counted cash of " + BalanceSheet.money(correctedCount) + "?",
                    "Confirm Closed Draw Correction",
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );
            if (confirm != JOptionPane.OK_OPTION) {
                return;
            }

            long sessionId=selected.session().sessionId();String notes=notesArea.getText();String key=mutationKey("revise|"+sessionId+"|"+correctedCount+"|"+notes);
            UiTaskRunner.submit(this,"cash-drawer.revise",()->LanApiClient.reviseCashDrawer(sessionId,correctedCount,notes,key),revised->{clearMutationKey();SessionDataCache.invalidate("cash-drawer:");
            JOptionPane.showMessageDialog(
                    this,
                    "Closed draw corrected.\nExpected: " + BalanceSheet.money(revised.expectedCash())
                            + "\nCounted: " + BalanceSheet.money(revised.countedCash())
                            + "\nCash to remove: " + BalanceSheet.money(revised.cashToRemove())
                            + "\nVariance: " + BalanceSheet.money(revised.variance())
                            + "\nBalanced By: " + displayName(revised.balancedByName()),
                    "Edit Closed Draw",
                    JOptionPane.INFORMATION_MESSAGE
            );
            loadState();
            },ex->JOptionPane.showMessageDialog(this,"Failed to correct closed draw: "+ex.getMessage(),"Balance Draw",JOptionPane.ERROR_MESSAGE));
    }

    private String mutationKey(String fingerprint){if(pendingMutationKey==null||!fingerprint.equals(pendingMutationFingerprint)){
        pendingMutationKey=UUID.randomUUID().toString();pendingMutationFingerprint=fingerprint;}return pendingMutationKey;}
    private void clearMutationKey(){pendingMutationKey=null;pendingMutationFingerprint=null;}

    private void populateClosedDrawCount(JComboBox<ClosedDrawOption> sessionBox, JTextField countedField) {
        ClosedDrawOption selected = (ClosedDrawOption) sessionBox.getSelectedItem();
        if (selected != null) {
            countedField.setText(selected.session().countedCash().toPlainString());
        }
    }

    private static void addDialogRow(JPanel panel, GridBagConstraints gbc, int row, String label, Component field) {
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

    private void resetTable(BigDecimal openingCash) {
        updatingTable = true;
        expectedFloatCash = openingCash == null ? BigDecimal.ZERO : openingCash;
        currentFloatCounts = new HashMap<>();
        floatCalculated = false;
        denominationModel.setRowCount(0);
        for (int denomination : DENOMINATIONS) {
            denominationModel.addRow(new Object[]{
                    BalanceSheet.money(BigDecimal.valueOf(denomination)),
                    null,
                    0,
                    0
            });
        }
        denominationModel.addRow(new Object[]{"TOTAL", BalanceSheet.money(BigDecimal.ZERO), BalanceSheet.money(BigDecimal.ZERO), BalanceSheet.money(BigDecimal.ZERO)});
        updatingTable = false;
        recalculateDenominations();
    }

    private void recalculateDenominations() {
        updatingTable = true;
        BigDecimal counted = BigDecimal.ZERO;
        BigDecimal floatTotal = BigDecimal.ZERO;
        BigDecimal cihTotal = BigDecimal.ZERO;
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            int denomination = DENOMINATIONS[row];
            int quantity = quantityAt(row, 1);
            int floatQty = currentFloatCounts.getOrDefault(denomination, 0);
            int cihQty = Math.max(quantity - floatQty, 0);
            denominationModel.setValueAt(floatQty, row, 2);
            denominationModel.setValueAt(cihQty, row, 3);
            counted = counted.add(BigDecimal.valueOf((long) denomination * quantity));
            floatTotal = floatTotal.add(BigDecimal.valueOf((long) denomination * floatQty));
            cihTotal = cihTotal.add(BigDecimal.valueOf((long) denomination * cihQty));
        }
        view.countedLabel.setText(BalanceSheet.money(counted));
        view.floatLabel.setText(BalanceSheet.money(floatTotal));
        view.cihLabel.setText(activeSession == null ? "-" : BalanceSheet.money(cihTotal));
        if (activeSession == null) view.showVariance(view.varianceLabel, null);
        else view.showVariance(view.varianceLabel, counted.subtract(expectedCash));
        currentFloatTotal = floatTotal;
        currentCihTotal = cihTotal;
        int totalRow = DENOMINATIONS.length;
        if (denominationModel.getRowCount() > totalRow) {
            denominationModel.setValueAt("TOTAL", totalRow, 0);
            denominationModel.setValueAt(BalanceSheet.money(counted), totalRow, 1);
            denominationModel.setValueAt(BalanceSheet.money(floatTotal), totalRow, 2);
            denominationModel.setValueAt(BalanceSheet.money(cihTotal), totalRow, 3);
        }
        updatingTable = false;
    }

    private void calculateFloat() {
        if (!view.commitCounts()) return;
        if (activeSession == null) {
            return;
        }
        if (!allQuantityCellsReady()) {
            JOptionPane.showMessageDialog(
                    this,
                    "Enter 0 or more for every bill quantity before calculating the float.",
                    "Calculate Float",
                    JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        currentFloatCounts = calculateFloatCountsFromDrawer();
        floatCalculated = true;
        recalculateDenominations();
        saveServerDraft("FLOAT_CALCULATED");
    }

    private void clearQuantities() {
        BalanceDrawView.cancelEdit(view.denominationTable);

        updatingTable = true;
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            denominationModel.setValueAt(0, row, 1);
            denominationModel.setValueAt(0, row, 2);
            denominationModel.setValueAt(0, row, 3);
        }
        currentFloatCounts = new HashMap<>();
        floatCalculated = false;
        updatingTable = false;
        recalculateDenominations();
        saveServerDraft("CLEAR");
    }

    private void saveQuantityDraft() {
        if (activeSession == null || updatingTable || drafts == null) return;
        drafts.local = draftRequest("COUNT_EDIT");
        view.draftStatusLabel.setText("Saving…");
        draftTimer.restart();
    }

    @Override public void dispose() {
        if (view != null && activeSession != null && drafts != null) {
            view.commitCounts();
            if (draftTimer.isRunning()) saveServerDraft("COUNT_EDIT");
        }
        super.dispose();
    }

    private LanApiClient.DrawerDraftRequest draftRequest(String eventType) {
        var overseas = overseasCash != null && overseasCash.enabled() && pendingHandover == null
                ? view.notes.snapshot() : null;
        return new LanApiClient.DrawerDraftRequest(activeSession.sessionId(), draftRevision, eventType,
                quantitySnapshot(), floatSnapshot(), countedTotal(), currentFloatTotal, currentCihTotal,
                allQuantityCellsReady(), null, overseas);
    }

    private Map<String,Integer> quantitySnapshot() {
        Map<String,Integer> counts = new LinkedHashMap<>();
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            if (isQuantityCellReady(row)) counts.put(String.valueOf(DENOMINATIONS[row]), quantityAt(row, 1));
        }
        return counts;
    }

    private Map<String,Integer> floatSnapshot() {
        Map<String,Integer> counts = new LinkedHashMap<>();
        for (int note : DENOMINATIONS) counts.put(String.valueOf(note), currentFloatCounts.getOrDefault(note, 0));
        return counts;
    }

    private void saveServerDraft(String eventType) {
        if (activeSession == null || updatingTable || drafts == null) return;
        draftTimer.stop();
        var buffer = drafts;
        var request = draftRequest(eventType);
        String key = UUID.randomUUID().toString();
        view.draftStatusLabel.setText("Saving…");
        var task = buffer.save(request, body -> LanApiClient.saveCashDrawerDraft(body, key));
        task.whenCompleteAsync((saved, error) -> {
            if (task != buffer.writing()) return;
            buffer.finished(task);
            if (drafts != buffer || !isDisplayable()) return;
            if (error != null) {
                view.draftStatusLabel.setText("Draft not saved — local copy kept");
                if (String.valueOf(error.getMessage()).contains("another register"))
                    restoreServerDraft(request.sessionId());
                return;
            }
            draftRevision = saved.revisionNo();
            if (buffer.local == request) {
                boolean registerOnly = request.overseasDenominationCounts() != null
                        && saved.overseasDenominationCounts() == null;
                view.draftStatusLabel.setText(registerOnly ? "Overseas count saved locally only" : "Draft saved");
            }
        }, SwingUtilities::invokeLater);
    }

    private void restoreServerDraft(long sessionId) {
        var buffer = drafts;
        var previous = buffer.writing();
        var local = buffer.local;
        boolean canCount = pendingHandover == null
                || !java.util.Objects.equals(activeSession.currentCashierUserId(), SessionManager.getCurrentUserId());
        boolean canClose = pendingHandover == null;
        view.setDraftLoading(true, canCount, canClose);
        view.draftStatusLabel.setText("Loading draft…");
        if (local != null && pendingHandover == null) {
            draftRevision = local.expectedRevision();
            applyCounts(local.denominationCounts(), local.floatCounts(), local.overseasDenominationCounts());
        }
        // A rapid return must read after the save dispatched by the previous window.
        UiTaskRunner.submit(this, "cash-drawer.draft-load", () -> {
            if (previous != null) previous.handle((result, failure) -> null).join();
            return LanApiClient.loadCashDrawerDraft(sessionId);
        }, draft -> {
            if (buffer != drafts) return;
            view.setDraftLoading(false, canCount, canClose);
            if (buffer.local != local) return;
            if (draft == null) {
                draftRevision = 0;
                view.draftStatusLabel.setText(local == null ? "No saved draft" : "Local draft restored");
                return;
            }
            draftRevision = draft.revisionNo();
            if (local != null && draftRevision <= local.expectedRevision() && pendingHandover == null) {
                view.draftStatusLabel.setText("Local draft restored");
                return;
            }
            var overseas = draft.overseasDenominationCounts();
            if (overseas == null && local != null && draftRevision == local.expectedRevision() + 1
                    && draft.denominationCounts().equals(local.denominationCounts()))
                overseas = local.overseasDenominationCounts();
            applyCounts(draft.denominationCounts(), draft.floatCounts(), overseas);
            buffer.local = draftRequest("COUNT_EDIT");
            view.draftStatusLabel.setText(pendingHandover == null ? "Draft restored"
                    : "Handover count restored — check before accepting");
        }, error -> {
            if (buffer == drafts) {
                view.setDraftLoading(false, canCount, canClose);
                view.draftStatusLabel.setText("Server draft unavailable — local copy kept");
            }
        });
    }

    private void applyCounts(Map<String,Integer> quantities, Map<String,Integer> floats, Map<String,Integer> overseas) {
        updatingTable = true;
        try {
            currentFloatCounts = new HashMap<>();
            for (int row = 0; row < DENOMINATIONS.length; row++) {
                String key = String.valueOf(DENOMINATIONS[row]);
                Integer qty = quantities == null ? null : quantities.get(key);
                denominationModel.setValueAt(qty == null || qty < 0 ? null : qty, row, 1);
                if (floats != null && floats.get(key) != null)
                    currentFloatCounts.put(DENOMINATIONS[row], Math.max(0, floats.get(key)));
            }
            if (overseasCash != null && overseasCash.enabled() && pendingHandover == null)
                view.notes.restore(overseas);
            floatCalculated = currentFloatCounts.values().stream().anyMatch(v -> v > 0);
            recalculateDenominations();
        } finally {
            updatingTable = false;
        }
    }

    private BigDecimal countedTotal() {
        BigDecimal total = BigDecimal.ZERO;
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            total = total.add(BigDecimal.valueOf((long) DENOMINATIONS[row] * quantityAt(row, 1)));
        }
        return total;
    }

    private Map<Integer, Integer> calculateFloatCountsFromDrawer() {
        Map<Integer, Integer> configuredCounts = configuredFloatCountsIfAvailable();
        if (!configuredCounts.isEmpty()) {
            return configuredCounts;
        }

        Map<Integer, Integer> exactCounts = calculateExactFloatCounts();
        if (!exactCounts.isEmpty()) {
            return exactCounts;
        }

        Map<Integer, Integer> counts = new HashMap<>();
        int targetAmount = expectedFloatCash
                .setScale(0, RoundingMode.DOWN)
                .max(BigDecimal.ZERO)
                .intValue();
        int remaining = targetAmount;

        for (int denomination : PREFERRED_FLOAT_DENOMINATIONS) {
            int available = quantityForDenomination(denomination);
            int targetQty = Math.min(available, targetFloatQuantity(denomination, targetAmount));
            int qty = Math.min(targetQty, remaining / denomination);
            if (qty > 0) {
                counts.put(denomination, qty);
                remaining -= denomination * qty;
            }
        }

        for (int denomination : FLOAT_FILL_DENOMINATIONS) {
            int available = Math.max(quantityForDenomination(denomination) - counts.getOrDefault(denomination, 0), 0);
            int qty = Math.min(available, remaining / denomination);
            if (qty > 0) {
                counts.merge(denomination, qty, Integer::sum);
                remaining -= denomination * qty;
            }
        }

        return counts;
    }

    private Map<Integer, Integer> configuredFloatCountsIfAvailable() {
        if (CashDrawerService.floatMixTotal(configuredFloatMix).compareTo(expectedFloatCash) != 0) {
            return Map.of();
        }
        Map<Integer, Integer> counts = new HashMap<>();
        for (int denomination : DENOMINATIONS) {
            int targetQty = configuredFloatMix.getOrDefault(denomination, 0);
            if (targetQty <= 0) {
                continue;
            }
            if (quantityForDenomination(denomination) < targetQty) {
                return Map.of();
            }
            counts.put(denomination, targetQty);
        }
        return counts;
    }

    private Map<Integer, Integer> calculateExactFloatCounts() {
        Map<Integer, Integer> targetMix = adjustedTargetFloatMix();
        int targetAmount = expectedFloatCash
                .setScale(0, RoundingMode.DOWN)
                .max(BigDecimal.ZERO)
                .intValue();
        if (targetAmount <= 0 || targetAmount % 20 != 0) {
            return Map.of();
        }

        Map<Integer, Integer> exactCounts = calculateExactFloatCountsForDenominations(
                targetAmount,
                targetMix,
                new int[]{1000, 500, 100, 20}
        );
        if (!exactCounts.isEmpty()) {
            return exactCounts;
        }

        return calculateExactFloatCountsForDenominations(
                targetAmount,
                targetMix,
                new int[]{5000, 2000, 1000, 500, 100, 50, 20}
        );
    }

    private Map<Integer, Integer> calculateExactFloatCountsForDenominations(int targetAmount,
                                                                             Map<Integer, Integer> targetMix,
                                                                             int[] denominations) {
        return searchFloatMix(denominations, 0, targetAmount, targetMix, new HashMap<>(), null);
    }

    private Map<Integer, Integer> searchFloatMix(int[] denominations,
                                                 int index,
                                                 int remaining,
                                                 Map<Integer, Integer> targetMix,
                                                 Map<Integer, Integer> current,
                                                 FloatSearchBest best) {
        if (index >= denominations.length) {
            if (remaining != 0) {
                return best == null ? Map.of() : best.counts();
            }
            FloatSearchBest candidate = new FloatSearchBest(new HashMap<>(current), scoreFloatMix(current, targetMix));
            if (best == null || candidate.score() < best.score()) {
                return candidate.counts();
            }
            return best.counts();
        }

        int denomination = denominations[index];
        int maxQty = Math.min(quantityForDenomination(denomination), remaining / denomination);
        Map<Integer, Integer> bestCounts = best == null ? Map.of() : best.counts();
        long bestScore = best == null ? Long.MAX_VALUE : best.score();
        for (int qty = 0; qty <= maxQty; qty++) {
            if (qty > 0) {
                current.put(denomination, qty);
            } else {
                current.remove(denomination);
            }
            Map<Integer, Integer> result = searchFloatMix(
                    denominations,
                    index + 1,
                    remaining - denomination * qty,
                    targetMix,
                    current,
                    bestScore == Long.MAX_VALUE ? null : new FloatSearchBest(bestCounts, bestScore)
            );
            if (!result.isEmpty()) {
                long resultScore = scoreFloatMix(result, targetMix);
                if (resultScore < bestScore) {
                    bestCounts = result;
                    bestScore = resultScore;
                }
            }
        }
        current.remove(denomination);
        return bestCounts;
    }

    private long scoreFloatMix(Map<Integer, Integer> counts, Map<Integer, Integer> targetMix) {
        long score = 0;
        for (int denomination : DENOMINATIONS) {
            int actual = counts.getOrDefault(denomination, 0);
            int target = targetMix.getOrDefault(denomination, 0);
            score += (long) Math.abs(actual - target) * scoreWeight(denomination);
        }
        return score;
    }

    private int scoreWeight(int denomination) {
        return switch (denomination) {
            case 20 -> 1_000_000;
            case 100 -> 10_000;
            case 500 -> 100;
            case 1000 -> 1;
            case 50 -> 50_000_000;
            case 2000 -> 75_000_000;
            case 5000 -> 100_000_000;
            default -> 1;
        };
    }

    private Map<Integer, Integer> adjustedTargetFloatMix() {
        Map<Integer, Integer> target = new HashMap<>();
        int count20 = roundedAvailableTarget(20, 5);
        putPositive(target, 20, count20);

        int count100For20 = fillLowerShortfallWithDenomination(targetValueThrough(20), valueOf(target), 100);
        int count100 = count100For20 + roundedAvailableTargetAfter(100, 10, count100For20);
        putPositive(target, 100, count100);

        int count500ForLower = fillLowerShortfallWithDenomination(targetValueThrough(100), valueOf(target), 500);
        int count500 = count500ForLower + roundedAvailableTargetAfter(500, 2, count500ForLower);
        putPositive(target, 500, count500);

        int count1000ForLower = fillLowerShortfallWithDenomination(targetValueThrough(500), valueOf(target), 1000);
        int count1000 = count1000ForLower + availableTargetAfter(1000, count1000ForLower);
        putPositive(target, 1000, count1000);

        return target;
    }

    private int roundedAvailableTarget(int denomination, int groupSize) {
        int targetQty = configuredFloatMix.getOrDefault(denomination, 0);
        int availableQty = quantityForDenomination(denomination);
        return roundDown(Math.min(targetQty, availableQty), groupSize);
    }

    private int roundedAvailableTargetAfter(int denomination, int groupSize, int alreadyUsed) {
        int targetQty = Math.max(configuredFloatMix.getOrDefault(denomination, 0) - alreadyUsed, 0);
        int availableQty = Math.max(quantityForDenomination(denomination) - alreadyUsed, 0);
        return roundDown(Math.min(targetQty, availableQty), groupSize);
    }

    private int availableTargetAfter(int denomination, int alreadyUsed) {
        int targetQty = Math.max(configuredFloatMix.getOrDefault(denomination, 0) - alreadyUsed, 0);
        int availableQty = Math.max(quantityForDenomination(denomination) - alreadyUsed, 0);
        return Math.min(targetQty, availableQty);
    }

    private int fillLowerShortfallWithDenomination(int targetValue, int currentValue, int denomination) {
        int shortfall = Math.max(targetValue - currentValue, 0);
        if (shortfall < denomination) {
            return 0;
        }
        int availableQty = quantityForDenomination(denomination);
        return Math.min(availableQty, shortfall / denomination);
    }

    private int targetValueThrough(int denomination) {
        int total = 0;
        for (int current : new int[]{20, 100, 500}) {
            total += configuredFloatMix.getOrDefault(current, 0) * current;
            if (current == denomination) {
                break;
            }
        }
        return total;
    }

    private int valueOf(Map<Integer, Integer> counts) {
        int total = 0;
        for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
            total += entry.getKey() * entry.getValue();
        }
        return total;
    }

    private int roundDown(int value, int groupSize) {
        if (groupSize <= 1) {
            return Math.max(value, 0);
        }
        return Math.max(value, 0) / groupSize * groupSize;
    }

    private int targetFloatQuantity(int denomination, int targetAmount) {
        if (targetAmount <= 0) {
            return 0;
        }
        return switch (denomination) {
            case 20, 100, 500, 1000 -> configuredFloatMix.getOrDefault(denomination, targetAmount / denomination);
            default -> 0;
        };
    }

    private void putPositive(Map<Integer, Integer> counts, int denomination, int quantity) {
        if (quantity > 0) {
            counts.put(denomination, quantity);
        }
    }

    private int quantityForDenomination(int denomination) {
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            if (DENOMINATIONS[row] == denomination) {
                return quantityAt(row, 1);
            }
        }
        return 0;
    }

    private int quantityAt(int row, int column) {
        Object value = denominationModel.getValueAt(row, column);
        if (value instanceof Number number) {
            return Math.max(number.intValue(), 0);
        }
        try {
            return Math.max(Integer.parseInt(String.valueOf(value).trim()), 0);
        } catch (Exception ex) {
            return 0;
        }
    }

    private boolean allQuantityCellsReady() {
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            if (!isQuantityCellReady(row)) {
                return false;
            }
        }
        return true;
    }

    private boolean isQuantityCellReady(int row) {
        Object value = denominationModel.getValueAt(row, 1);
        if (value instanceof Number number) {
            return number.intValue() >= 0;
        }
        String text = String.valueOf(value == null ? "" : value).trim();
        if (text.isEmpty()) {
            return false;
        }
        try {
            return Integer.parseInt(text) >= 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private BigDecimal parseMoney(String value) {
        if (value == null || value.isBlank()) {
            JOptionPane.showMessageDialog(this, "Corrected count is required.", "Edit Closed Draw", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        try {
            BigDecimal amount = utils.CurrencyFormatter.normalize(new BigDecimal(value.replace(",", "").replace("$", "").trim()));
            if (amount.compareTo(BigDecimal.ZERO) < 0) {
                JOptionPane.showMessageDialog(this, "Corrected count cannot be negative.", "Edit Closed Draw", JOptionPane.WARNING_MESSAGE);
                return null;
            }
            return amount;
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Corrected count must be a valid number.", "Edit Closed Draw", JOptionPane.WARNING_MESSAGE);
            return null;
        }
    }

    private String displayName(String value) {
        return value == null || value.isBlank() ? "Unknown" : value.trim();
    }

    private record ClosedDrawOption(CashDrawerSession session) {
        @Override
        public String toString() {
            String opened = session.openedAt() == null ? "Unknown time" : DISPLAY_FORMAT.format(session.openedAt().toLocalDateTime());
            String closed = session.closedAt() == null ? "not closed" : DISPLAY_FORMAT.format(session.closedAt().toLocalDateTime());
            return "#" + session.sessionId()
                    + " / " + (session.drawerName() == null || session.drawerName().isBlank() ? "Drawer" : session.drawerName())
                    + " / " + opened + " - " + closed
                    + " / counted " + BalanceSheet.money(session.countedCash())
                    + " / variance " + BalanceSheet.money(session.variance());
        }
    }

    private record FloatSearchBest(Map<Integer, Integer> counts, long score) {
    }

}

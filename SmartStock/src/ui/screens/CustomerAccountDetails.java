package ui.screens;

import utils.CurrencyFormatter;
import managers.PermissionManager;
import managers.NavigationManager;
import services.LanApiClient;

import ui.components.CustomerTypeSelector;
import ui.components.LoadingStatePanel;
import ui.helpers.CachedUiLoader;
import ui.helpers.SessionDataCache;
import ui.helpers.StoreTimeZoneHelper;
import ui.helpers.UiTaskRunner;
import ui.helpers.WindowHelper;
import ui.helpers.CustomerCardActions;
import ui.helpers.ProductImageHelper;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

public class CustomerAccountDetails extends JFrame {
    private final int customerId;
    private final Runnable afterSave;
    private final boolean canSetCreditLimit;
    private final boolean canEditAccountNumber;
    private final NumberFormat currencyFormat = CurrencyFormatter.create();
    private final DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private JLabel titleLabel;
    private JTextField accountNumberField;
    private JTextField nameField;
    private JTextField phoneField;
    private final JTextField additionalPhone1Field = new JTextField();
    private final JTextField additionalPhone2Field = new JTextField();

    private final JTextField phoneLabelField = phoneLabelField("Main number type");
    private final JTextField additionalPhone1LabelField = phoneLabelField("Additional number 1 type");
    private final JTextField additionalPhone2LabelField = phoneLabelField("Additional number 2 type");

    private static JTextField phoneLabelField(String name) {
        JTextField field = new JTextField(8);
        field.putClientProperty("JTextField.placeholderText", "Type");
        field.setToolTipText("Optional type, e.g. Personal, Business, Home or Work");
        field.getAccessibleContext().setAccessibleName(name);
        return field;
    }

    private JPanel phoneNumbersPanel() {
        JPanel panel = new JPanel(new java.awt.GridBagLayout());
        panel.setOpaque(false);
        JTextField[] numbers = {phoneField, additionalPhone1Field, additionalPhone2Field};
        JTextField[] types = {phoneLabelField, additionalPhone1LabelField, additionalPhone2LabelField};
        String[] labels = {"Main:", "Additional 1:", "Additional 2:"};
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = new Insets(2, 3, 2, 3);
        for (int row = 0; row < numbers.length; row++) {
            constraints.gridy = row;
            constraints.gridx = 0; constraints.weightx = 0;
            panel.add(new JLabel(labels[row]), constraints);
            constraints.gridx = 1; constraints.weightx = 0.65;
            panel.add(numbers[row], constraints);
            constraints.gridx = 2; constraints.weightx = 0.35;
            panel.add(types[row], constraints);
        }
        return panel;
    }
    private JCheckBox whatsappOptInCheckBox;
    private JCheckBox requireChargeAuthorizationCheckBox;
    private JCheckBox customOrderDepositExemptBox;
    private JTextField emailField;
    private JTextField customerSinceField;
    private JTextField customerPhotoField;
    private JLabel customerPhotoPreview;
    private CustomerTypeSelector customerTypeSelector;

    private JCheckBox activeCheckBox;
    private JLabel balanceLabel;
    private JLabel availableCreditLabel;
    private JLabel minutesDueLabel,accountCreditLabel;
    private JLabel customOrderDueLabel;
    private JLabel totalDueLabel;
    private JTextField creditLimitField;
    private JLabel creditHoldLabel;
    private JButton creditHoldButton;
    private boolean creditOnHold;
    private boolean changingCreditHold;
    private String creditHoldRequestKey;
    private JTextArea notesArea;
    private JButton saveButton;
    private DefaultTableModel transactionModel;
    private JLabel transactionSummaryLabel;
    private String customerLabel = "Customer Account";
    private String pendingSaveKey;
    private String pendingFingerprint;
    private final LoadingStatePanel loadingState = new LoadingStatePanel();
    private LanApiClient.CustomerAccountRecord currentAccount;
    private java.util.List<LanApiClient.CustomerTransactionRecord> currentTransactions=java.util.List.of();

    private final JFrame accountsWindow;

    public CustomerAccountDetails(int customerId, Runnable afterSave, JFrame accountsWindow) {
        this.accountsWindow = accountsWindow;
        this.customerId = customerId;
        this.afterSave = afterSave;
        this.canSetCreditLimit = PermissionManager.hasPermission("SET_CREDIT_LIMIT");
        this.canEditAccountNumber = PermissionManager.hasPermission("EDIT_ACCOUNT_NUMBER");

        setTitle("Customer Account Details");
        setSize(1120, 720);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(12, 12));

        JPanel mainPanel = new JPanel(new BorderLayout(12, 12));
        mainPanel.setBorder(new EmptyBorder(14, 14, 14, 14));
        add(mainPanel, BorderLayout.CENTER);

        mainPanel.add(buildHeaderPanel(), BorderLayout.NORTH);
        mainPanel.add(buildContentPanel(), BorderLayout.CENTER);
        mainPanel.add(buildFooterPanel(), BorderLayout.SOUTH);

        add(loadingState, BorderLayout.SOUTH);
        WindowHelper.configurePosWindow(this);
        loadAccountSnapshot();
    }

    private void previewCompanyExpenseTransfer(){
        com.google.gson.JsonObject request=new com.google.gson.JsonObject();request.addProperty("customerId",customerId);
        UiTaskRunner.submit(this,"company-expense.preview",()->LanApiClient.stockLedger("account-preview",request,null),preview->{
            var eligible=preview.getAsJsonArray("eligible");var skipped=preview.getAsJsonArray("skipped");
            StringBuilder summary=new StringBuilder("Account: "+preview.get("accountName").getAsString()+" (#"+preview.get("accountNumber").getAsString()+")\n\n");
            for(var element:eligible){var row=element.getAsJsonObject();summary.append(row.get("receipt").getAsString()).append(" — ").append(currencyFormat.format(row.get("amount").getAsBigDecimal())).append('\n');}
            summary.append("\nEligible total: ").append(currencyFormat.format(preview.get("total").getAsBigDecimal()));
            summary.append("\nThese receipts will receive linked noncash account corrections and expense entries. Stock and drawer cash will not change.\n");
            for(var element:skipped){var row=element.getAsJsonObject();summary.append("\nSkipped ").append(row.get("receipt").getAsString()).append(": ").append(row.get("reason").getAsString());}
            boolean canBind = preview.has("canBindLegacy") && preview.get("canBindLegacy").getAsBoolean();
            var unassigned = preview.getAsJsonArray("unassignedExpenses");
            boolean hasUnassigned = unassigned != null && !unassigned.isEmpty();
            if (hasUnassigned) {
                summary.append("\n\nUnassigned Company Use expenses available for review");
                for (var element : unassigned) {
                    var expense = element.getAsJsonObject();
                    summary.append("\n#").append(expense.get("id").getAsLong()).append(" — ")
                            .append(expense.get("date").getAsString()).append(" — ")
                            .append(currencyFormat.format(expense.get("amount").getAsBigDecimal())).append(" — ")
                            .append(expense.get("description").getAsString());
                }
            }
            JTextArea text=new JTextArea(summary.toString(),18,65);text.setEditable(false);text.setLineWrap(true);text.setWrapStyleWord(true);
            if(eligible.isEmpty() && !canBind){JOptionPane.showMessageDialog(this,new JScrollPane(text),"No Eligible Purchases",JOptionPane.INFORMATION_MESSAGE);return;}
            JComboBox<String> category=new JComboBox<>(new String[]{"Company Use","Donation"});
            JPanel options = new JPanel(new GridLayout(0, 1, 0, 4));
            options.add(category);
            JTextField accountNumber = new JTextField(18);
            JCheckBox assign = new JCheckBox("Assign the reviewed unassigned expenses to Skeldon");
            if (canBind) {
                JPanel confirmation = new JPanel(new FlowLayout(FlowLayout.LEFT));
                confirmation.add(new JLabel("Enter the account number to bind this legacy account to Skeldon (admin)"));
                confirmation.add(accountNumber);
                options.add(confirmation);
                if (hasUnassigned) options.add(assign);
            }
            JPanel panel=new JPanel(new BorderLayout(8,8));panel.add(new JScrollPane(text),BorderLayout.CENTER);panel.add(options,BorderLayout.SOUTH);
            if(JOptionPane.showConfirmDialog(this,panel,"Review Company Expense Transfer",JOptionPane.OK_CANCEL_OPTION,JOptionPane.WARNING_MESSAGE)!=JOptionPane.OK_OPTION)return;
            String confirmed = accountNumber.getText().trim();
            if ((eligible.isEmpty() || assign.isSelected()) && confirmed.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Enter the legacy account number to complete this review.");
                return;
            }
            String signature=ui.helpers.CustomerChargeAuthorizationDialog.captureEmployeeSignature(this,managers.SessionManager.getCurrentUserDisplayName());if(signature==null)return;
            com.google.gson.JsonObject body=new com.google.gson.JsonObject();body.addProperty("customerId",customerId);body.addProperty("previewToken",preview.get("previewToken").getAsString());
            body.addProperty("category",(String)category.getSelectedItem());body.addProperty("signaturePngBase64",signature);
            if (!confirmed.isEmpty()) {
                body.addProperty("legacyAccountNumber", confirmed);
                body.addProperty("assignUnassignedExpenses", assign.isSelected());
            }
            postCompanyExpenseTransfer(body,UUID.randomUUID().toString());
        },failure->JOptionPane.showMessageDialog(this,failure.getMessage(),"Company Expense Transfer",JOptionPane.ERROR_MESSAGE));
    }

    private void postCompanyExpenseTransfer(com.google.gson.JsonObject body,String key){
        UiTaskRunner.submit(this,"company-expense.transfer",()->LanApiClient.stockLedger("account-transfer",body,key),result->{
            SessionDataCache.invalidate("customer-account:");SessionDataCache.invalidate("reports:");loadAccountSnapshot();if(afterSave!=null)afterSave.run();
            String legacy = result.has("legacyAccountBound") && result.get("legacyAccountBound").getAsBoolean()
                    ? "\nLegacy account bound to Skeldon. Unassigned expenses assigned: "
                        + result.get("assignedExpenses").getAsInt() : "";
            JOptionPane.showMessageDialog(this,"Transferred "+result.get("transferred").getAsInt()+" receipts to expenses.\nAmount: "+currencyFormat.format(result.get("amount").getAsBigDecimal())+
                    "\nRemaining account balance: "+currencyFormat.format(result.get("balanceAfter").getAsBigDecimal()) + legacy,"Company Expenses Transferred",JOptionPane.INFORMATION_MESSAGE);
        },failure->{
            if(failure instanceof LanApiClient.LanApiException api && !api.retryable()){
                JOptionPane.showMessageDialog(this,api.getMessage(),"Transfer Not Completed",JOptionPane.WARNING_MESSAGE);return;
            }
            if(JOptionPane.showConfirmDialog(this,"Could not confirm the transfer: "+failure.getMessage()+"\nRetry the same transfer safely?","Company Expense Transfer",JOptionPane.YES_NO_OPTION)==JOptionPane.YES_OPTION)postCompanyExpenseTransfer(body,key);
        });
    }

    private JPanel buildHeaderPanel() {
        JPanel headerPanel = new JPanel(new BorderLayout(12, 8));

        titleLabel = new JLabel("Customer Account");
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 24));

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton refreshButton = new JButton("Refresh");
        JButton paymentHistoryButton = new JButton("Payment History");
        JButton previewCardButton=new JButton("Preview Card"),printCardButton=new JButton("Print Card"),pdfCardButton=new JButton("Save Card PDF"),renewCardButton=new JButton("Renew Card");
        buttonPanel.add(refreshButton);
        buttonPanel.add(paymentHistoryButton);

        JButton loyalty=new JButton("Loyalty");loyalty.addActionListener(e->ui.helpers.LoyaltyDialog.open(this,customerId,null));buttonPanel.add(loyalty);
        buttonPanel.add(previewCardButton);buttonPanel.add(printCardButton);buttonPanel.add(pdfCardButton);buttonPanel.add(renewCardButton);

        refreshButton.addActionListener(e -> {
            SessionDataCache.invalidate("customer-account:" + customerId);
            loadAccountSnapshot();
        });
        paymentHistoryButton.addActionListener(e -> openPaymentHistory());
        previewCardButton.addActionListener(e->CustomerCardActions.run(this,currentAccount,CustomerCardActions.Action.PREVIEW));
        printCardButton.addActionListener(e->CustomerCardActions.run(this,currentAccount,CustomerCardActions.Action.PRINT));
        pdfCardButton.addActionListener(e->CustomerCardActions.run(this,currentAccount,CustomerCardActions.Action.PDF));
        renewCardButton.addActionListener(e->renewCard());

        headerPanel.add(titleLabel, BorderLayout.WEST);
        headerPanel.add(buttonPanel, BorderLayout.EAST);
        return headerPanel;
    }

    private JPanel buildContentPanel() {
        JPanel panel = new JPanel(new BorderLayout(12, 12));
        panel.add(buildAccountInfoPanel(), BorderLayout.NORTH);
        panel.add(buildTransactionPanel(), BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildAccountInfoPanel() {
        JPanel panel = new JPanel(new BorderLayout(12, 12));
        panel.setBorder(BorderFactory.createTitledBorder("Account Information"));

        JPanel grid = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(5, 8, 5, 8);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        accountNumberField = new JTextField();
        accountNumberField.setEditable(canEditAccountNumber);
        nameField = new JTextField();
        phoneField = new JTextField();
        whatsappOptInCheckBox = new JCheckBox("Customer consents to sales documents by WhatsApp");
        customOrderDepositExemptBox=new JCheckBox("Allow custom orders without a deposit");
        customOrderDepositExemptBox.setEnabled(PermissionManager.hasPermission("CUSTOM_ORDER_DEPOSIT_OVERRIDE")||PermissionManager.hasPermission("CUSTOM_ORDER_OVERRIDES"));
        requireChargeAuthorizationCheckBox=new JCheckBox("Require representative authorization for account charges");
        emailField = new JTextField();
        customerSinceField = new JTextField();
        customerPhotoField = new JTextField();customerPhotoField.setEditable(false);
        customerPhotoPreview=ProductImageHelper.createImagePreview("",140,140);
        customerTypeSelector = new CustomerTypeSelector();

        activeCheckBox = new JCheckBox("Active");
        balanceLabel = new JLabel();
        availableCreditLabel = new JLabel();minutesDueLabel=new JLabel();accountCreditLabel=new JLabel();
        customOrderDueLabel = new JLabel();
        totalDueLabel = new JLabel();
        creditLimitField = new JTextField();
        creditLimitField.setEditable(canSetCreditLimit);
        saveButton = new JButton("Save Changes");

        addInfoField(grid, gbc, 0, 0, "Account #:", accountNumberField);
        addInfoField(grid, gbc, 0, 1, "Name:", nameField);
        addInfoField(grid, gbc, 1, 0, "Customer Type:", customerTypeSelector);
        addInfoField(grid, gbc, 1, 1, "Phone numbers:", phoneNumbersPanel());
        addInfoField(grid, gbc, 6, 1, "WhatsApp:", whatsappOptInCheckBox);
        addInfoField(grid,gbc,7,1,"Account authorization:",requireChargeAuthorizationCheckBox);
        addInfoField(grid,gbc,8,0,"Custom-order deposit:",customOrderDepositExemptBox);
        creditHoldLabel = new JLabel();
        creditHoldButton = new JButton("Put Credit on Hold");
        creditHoldButton.setVisible(canSetCreditLimit);
        creditHoldButton.setEnabled(false);
        creditHoldButton.addActionListener(e -> changeCreditHold());
        JPanel creditHoldPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        creditHoldPanel.setOpaque(false);
        creditHoldPanel.add(creditHoldLabel);
        creditHoldPanel.add(creditHoldButton);
        addInfoField(grid, gbc, 8, 1, "Credit status:", creditHoldPanel);
        addInfoField(grid,gbc,9,0,"Minutes Due:",minutesDueLabel);
        addInfoField(grid,gbc,9,1,"Account Credit Available:",accountCreditLabel);
        addInfoField(grid, gbc, 2, 0, "Email:", emailField);

        addInfoField(grid, gbc, 3, 0, "Status:", activeCheckBox);
        addInfoField(grid, gbc, 3, 1, "Credit Balance (All Stores):", balanceLabel);
        addInfoField(grid, gbc, 4, 0, "Custom Order Due:", customOrderDueLabel);
        addInfoField(grid, gbc, 4, 1, "Total Due:", totalDueLabel);
        addInfoField(grid, gbc, 5, 0, "Merchandise Available Credit:", availableCreditLabel);
        addInfoField(grid, gbc, 5, 1, "Customer Since (year):", customerSinceField);
        JButton choosePhoto=new JButton("Choose Photo / Logo");choosePhoto.addActionListener(e->chooseCustomerPhoto());
        JPanel photoPanel=new JPanel(new BorderLayout(6,0));photoPanel.add(customerPhotoField,BorderLayout.CENTER);photoPanel.add(choosePhoto,BorderLayout.EAST);
        addInfoField(grid,gbc,6,0,"Photo / Logo:",photoPanel);

        gbc.gridx = 0;
        gbc.gridy = 7;
        gbc.weightx = 0;
        grid.add(new JLabel("Credit Limit:"), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1;
        grid.add(creditLimitField, gbc);

        notesArea = new JTextArea(4, 30);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);

        panel.add(grid, BorderLayout.CENTER);
        JPanel photoPreviewPanel=new JPanel(new BorderLayout());photoPreviewPanel.setBorder(BorderFactory.createTitledBorder("Customer Photo / Logo"));photoPreviewPanel.add(customerPhotoPreview,BorderLayout.CENTER);panel.add(photoPreviewPanel,BorderLayout.EAST);
        panel.add(new JScrollPane(notesArea), BorderLayout.SOUTH);

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttonPanel.add(saveButton);
        panel.add(buttonPanel, BorderLayout.EAST);
        saveButton.addActionListener(e -> saveAccountDetails());
        return panel;
    }

    private void addInfoField(JPanel panel, GridBagConstraints gbc, int row, int columnGroup, String label, JComponent valueField) {
        int baseColumn = columnGroup * 2;
        gbc.gridx = baseColumn;
        gbc.gridy = row;
        gbc.weightx = 0;
        panel.add(new JLabel(label), gbc);
        gbc.gridx = baseColumn + 1;
        gbc.weightx = 1;
        panel.add(valueField, gbc);
    }

    private JPanel buildTransactionPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createTitledBorder("Transaction History"));

        transactionModel = new DefaultTableModel(
                new Object[]{"Record", "Date", "Store", "User", "Device", "Drawer", "Activity", "Document", "Document #", "Method", "Reference", "Amount", "Payment Status", "Document Status", "Total", "Data Source", "Note"},
                0
        ) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        JTable transactionTable = new JTable(transactionModel);
        transactionTable.setRowHeight(26);
        transactionTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        transactionTable.getTableHeader().setReorderingAllowed(false);
        transactionTable.addMouseListener(new java.awt.event.MouseAdapter(){@Override public void mouseClicked(java.awt.event.MouseEvent e){if(e.getClickCount()==2){int view=transactionTable.rowAtPoint(e.getPoint());if(view>=0){int model=transactionTable.convertRowIndexToModel(view);if(model<currentTransactions.size())showAuthorization(currentTransactions.get(model).authorization());}}}});
        transactionTable.getColumnModel().getColumn(0).setPreferredWidth(100);
        transactionTable.getColumnModel().getColumn(1).setPreferredWidth(120);
        transactionTable.getColumnModel().getColumn(2).setPreferredWidth(160);
        transactionTable.getColumnModel().getColumn(3).setPreferredWidth(150);
        transactionTable.getColumnModel().getColumn(4).setPreferredWidth(100);
        transactionTable.getColumnModel().getColumn(5).setPreferredWidth(120);
        transactionTable.getColumnModel().getColumn(6).setPreferredWidth(130);
        transactionTable.getColumnModel().getColumn(7).setPreferredWidth(90);
        transactionTable.getColumnModel().getColumn(8).setPreferredWidth(150);
        transactionTable.getColumnModel().getColumn(9).setPreferredWidth(90);
        transactionTable.getColumnModel().getColumn(10).setPreferredWidth(120);
        transactionTable.getColumnModel().getColumn(11).setPreferredWidth(110);
        transactionTable.getColumnModel().getColumn(12).setPreferredWidth(100);
        transactionTable.getColumnModel().getColumn(13).setPreferredWidth(110);
        transactionTable.getColumnModel().getColumn(14).setPreferredWidth(110);
        transactionTable.getColumnModel().getColumn(15).setPreferredWidth(80);
        transactionTable.getColumnModel().getColumn(16).setPreferredWidth(260);

        transactionSummaryLabel = new JLabel("Transactions: 0");
        transactionSummaryLabel.setBorder(new EmptyBorder(4, 2, 0, 2));

        panel.add(new JScrollPane(transactionTable), BorderLayout.CENTER);
        panel.add(transactionSummaryLabel, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel buildFooterPanel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton statementButton = new JButton("Print Unpaid Purchases");
        statementButton.addActionListener(e -> {
            statementButton.setEnabled(false);
            UiTaskRunner.submit(this, "customer-account.statement", () -> {
                var account = LanApiClient.loadCustomerAccountDetails(customerId);
                var balances = LanApiClient.loadCustomerOpenBalances(customerId,true);
                return new AccountStatementPreview.Snapshot(account.name(), account.accountNumber(), balances);
            }, snapshot -> {
                statementButton.setEnabled(true);
                AccountStatementPreview.open(this, snapshot);
            }, failure -> {
                statementButton.setEnabled(true);
                JOptionPane.showMessageDialog(this, failure.getMessage(), "Unpaid Purchases", JOptionPane.ERROR_MESSAGE);
            });
        });
        panel.add(statementButton);
        JButton minutesButton = new JButton("Phone Minutes");
        minutesButton.addActionListener(e -> {
            JFrame source = accountsWindow != null && accountsWindow.isDisplayable() ? accountsWindow : this;
            NavigationManager.openPhoneMinutes(source, customerId);
            if (source != this && !source.isDisplayable()) dispose();
        });
        panel.add(minutesButton);
        if(PermissionManager.hasPermission("RECORD_STOCK_EXPENSE") && PermissionManager.hasPermission("PROCESS_RETURNS")
                && PermissionManager.hasPermission("RETURN_OVERRIDE")){
            JButton transfer=new JButton("Transfer Company Expenses");
            transfer.addActionListener(e->previewCompanyExpenseTransfer());panel.add(transfer);
        }
        JButton closeButton = new JButton("Close");
        closeButton.addActionListener(e -> dispose());
        panel.add(closeButton);
        return panel;
    }

    private void loadAccountSnapshot() {
        String cacheKey = "customer-account:" + customerId;
        CachedUiLoader.load(this, "customer-account.load", cacheKey, AccountSnapshot.class,
                SessionDataCache.SCREEN_TTL, loadingState, () -> {
                    var details = UiTaskRunner.supplyAsync(() -> LanApiClient.loadCustomerAccountDetails(customerId));
                    var transactions = UiTaskRunner.supplyAsync(() -> LanApiClient.loadCustomerTransactions(customerId));
                    return new AccountSnapshot(details.join(), transactions.join());
                }, this::applyAccountSnapshot);
    }

    private void applyAccountSnapshot(AccountSnapshot snapshot) {
                LanApiClient.CustomerAccountRecord account = snapshot.account();
                currentAccount=account;
                showCreditHold(account.creditOnHold());
                String accountNumber=text(account.accountNumber());String name=text(account.name());
                customerLabel = accountNumber.isBlank() ? name : accountNumber + " - " + name;

                titleLabel.setText(customerLabel);
                accountNumberField.setText(accountNumber);
                nameField.setText(name);
                customerTypeSelector.setSelectedCustomerType(
                        account.customerTypeId(),account.customerTypeName()
                );
                phoneField.setText(text(account.phone()));additionalPhone1Field.setText(text(account.additionalPhone1()));additionalPhone2Field.setText(text(account.additionalPhone2()));phoneLabelField.setText(text(account.phoneLabel()));additionalPhone1LabelField.setText(text(account.additionalPhone1Label()));additionalPhone2LabelField.setText(text(account.additionalPhone2Label()));emailField.setText(text(account.email()));whatsappOptInCheckBox.setSelected(account.whatsappOptIn());requireChargeAuthorizationCheckBox.setSelected(account.requireChargeAuthorization());customOrderDepositExemptBox.setSelected(account.customOrderDepositExempt());
                customerSinceField.setText(account.customerSince()==null?"":String.valueOf(account.customerSince()));
                customerPhotoField.setText(text(account.customerPhotoUrl()));
                ProductImageHelper.setPreviewImage(customerPhotoPreview,customerPhotoField.getText(),140,140);
                activeCheckBox.setSelected(account.active());balanceLabel.setText(money(account.currentBalance()));customOrderDueLabel.setText(money(account.customOrderDue()));totalDueLabel.setText(money(account.totalDue()));availableCreditLabel.setText(money(account.availableCredit()));minutesDueLabel.setText(money(account.minutesDue()));accountCreditLabel.setText(money(account.accountCreditAvailable()));
                creditLimitField.setText(stripMoney(money(account.creditLimit())));notesArea.setText(account.accountNotes());
        transactionModel.setRowCount(0);
            LanApiClient.CustomerTransactionResult result = snapshot.transactions();
            currentTransactions=result.transactions()==null?java.util.List.of():result.transactions();
            for(LanApiClient.CustomerTransactionRecord row:result.transactions())transactionModel.addRow(new Object[]{
                    formatRecord(row),formatTimestamp(row.createdAtEpochMillis()),row.storeName(),row.userName(),row.deviceName(),
                    row.cashDrawerName(),formatType(row.transactionType()),formatType(row.documentType()),row.documentNumber(),
                    row.paymentMethod(),row.paymentReference(),currencyFormat.format(defaultZero(row.amount())),formatStatus(row.paymentStatus()),
                    formatStatus(row.documentStatus()),currencyFormat.format(defaultZero(row.chargeTotal())),row.remote()?"Synced snapshot":"Live store data",row.note()});
            transactionSummaryLabel.setText("Transactions: "+result.count()+"    Charges: "+currencyFormat.format(result.totalCharges())
                    +"    Payments: "+currencyFormat.format(result.totalPayments()));
    }

    private void showAuthorization(LanApiClient.ChargeAuthorizationEvidence a){
        if(a==null){JOptionPane.showMessageDialog(this,"No representative authorization is attached to this transaction.");return;}
        JPanel panel=new JPanel(new BorderLayout(10,10));JTextArea text=new JTextArea("Representative: "+a.representativeName()+"\nCaptured: "+formatTimestamp(a.capturedAtEpochMillis())+"\nCashier: "+a.capturedByName()+"\nDevice: "+a.deviceName()+(a.unsignedReason()==null||a.unsignedReason().isBlank()?"":"\nUnsigned reason: "+a.unsignedReason()));text.setEditable(false);text.setOpaque(false);panel.add(text,BorderLayout.NORTH);
        JLabel image=new JLabel(a.imageExpired()?"Signature image expired":"No signature captured",SwingConstants.CENTER);if(a.signaturePngBase64()!=null&&!a.signaturePngBase64().isBlank())try{var raw=java.util.Base64.getDecoder().decode(a.signaturePngBase64());var source=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(raw));if(source!=null){image.setIcon(new ImageIcon(source.getScaledInstance(620,240,Image.SCALE_SMOOTH)));image.setText("");}}catch(Exception ignored){}image.setBorder(BorderFactory.createLineBorder(Color.GRAY));panel.add(image);JOptionPane.showMessageDialog(this,panel,"Account Charge Authorization",JOptionPane.PLAIN_MESSAGE);
    }

    private void showCreditHold(boolean held) {
        if (creditOnHold != held) creditHoldRequestKey = null;
        creditOnHold = held;
        creditHoldLabel.setText(held ? "Credit on hold" : "Credit enabled");
        creditHoldButton.setText(held ? "Resume Credit" : "Put Credit on Hold");
        creditHoldButton.setEnabled(canSetCreditLimit && !changingCreditHold);
    }

    private void changeCreditHold() {
        if (!canSetCreditLimit || currentAccount == null || changingCreditHold) return;
        boolean hold = !creditOnHold;
        String title = hold ? "Put Credit on Hold" : "Resume Credit";
        String message = hold
                ? "Block new credit charges for this customer? Repayments will still be accepted."
                : "Allow new credit charges for this customer under the current credit limit?";
        if (JOptionPane.showConfirmDialog(this, message, title, JOptionPane.YES_NO_OPTION)
                != JOptionPane.YES_OPTION) return;

        if (creditHoldRequestKey == null) creditHoldRequestKey = UUID.randomUUID().toString();
        String key = creditHoldRequestKey;
        changingCreditHold = true;
        creditHoldButton.setEnabled(false);
        UiTaskRunner.submit(this, "customer-account.credit-hold",
                () -> LanApiClient.setCustomerCreditHold(customerId, hold, key), held -> {
                    changingCreditHold = false;
                    creditHoldRequestKey = null;
                    SessionDataCache.invalidate("customer-account:" + customerId);
                    showCreditHold(held);
                }, failure -> {
                    changingCreditHold = false;
                    showCreditHold(creditOnHold);
                    JOptionPane.showMessageDialog(this, failure.getMessage(), title, JOptionPane.ERROR_MESSAGE);
                });
    }

    private void saveAccountDetails() {
        String accountNumber = accountNumberField.getText().trim();
        String name = nameField.getText().trim();
        String phone = phoneField.getText().trim();
        String email = emailField.getText().trim();
        String notes = notesArea.getText().trim();
        Integer customerSince=parseCustomerSince(customerSinceField.getText());if(!customerSinceField.getText().trim().isEmpty()&&customerSince==null)return;
        Integer customerTypeId = customerTypeSelector.getSelectedCustomerTypeId();
        if (customerTypeId == null && !customerTypeSelector.getSelectedCustomerTypeName().isBlank()) {
            return;
        }

        if (accountNumber.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Account number is required.");
            return;
        }
        if (name.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Customer name is required.");
            return;
        }

        BigDecimal creditLimit = null;
        if (canSetCreditLimit) {
            creditLimit = parseMoney(creditLimitField.getText().trim(), "Credit limit");
            if (creditLimit == null) {
                return;
            }
            if (creditLimit.compareTo(BigDecimal.ZERO) < 0) {
                JOptionPane.showMessageDialog(this, "Credit limit cannot be negative.");
                return;
            }
        }

        String photoInput=customerPhotoField.getText().trim();
        final BigDecimal savedCreditLimit=creditLimit;
        LanApiClient.CustomerAccountSaveRequest request=new LanApiClient.CustomerAccountSaveRequest(customerId,accountNumber,name,
                    customerTypeId,phone,email,savedCreditLimit,activeCheckBox.isSelected(),notes,customerSince,photoInput,whatsappOptInCheckBox.isSelected(),requireChargeAuthorizationCheckBox.isSelected(),currentAccount.salesDiscountEnabled(),currentAccount.salesDiscountPercent(),currentAccount.invoiceDiscountEnabled(),currentAccount.invoiceDiscountPercent(),currentAccount.customOrderDiscountEnabled(),currentAccount.customOrderDiscountPercent(),customOrderDepositExemptBox.isSelected()).withAdditionalPhones(additionalPhone1Field.getText(),additionalPhone2Field.getText()).withPhoneLabels(phoneLabelField.getText(),additionalPhone1LabelField.getText(),additionalPhone2LabelField.getText());
            String fingerprint=request.toString();if(pendingSaveKey==null||!fingerprint.equals(pendingFingerprint)){
                pendingFingerprint=fingerprint;pendingSaveKey=UUID.randomUUID().toString();}
        String saveKey = pendingSaveKey;
        saveButton.setEnabled(false);
        UiTaskRunner.submit(this, "customer-account.save", () -> {
            String uploaded=CustomerFileLibrary.existing(photoInput);
            LanApiClient.saveCustomerAccount(new LanApiClient.CustomerAccountSaveRequest(customerId,accountNumber,name,customerTypeId,phone,email,savedCreditLimit,activeCheckBox.isSelected(),notes,customerSince,uploaded,whatsappOptInCheckBox.isSelected(),requireChargeAuthorizationCheckBox.isSelected(),request.salesDiscountEnabled(),request.salesDiscountPercent(),request.invoiceDiscountEnabled(),request.invoiceDiscountPercent(),request.customOrderDiscountEnabled(),request.customOrderDiscountPercent(),request.customOrderDepositExempt()).withAdditionalPhones(request.additionalPhone1(),request.additionalPhone2()).withPhoneLabels(request.phoneLabel(),request.additionalPhone1Label(),request.additionalPhone2Label()), saveKey);
            CustomerFileLibrary.savePhoto(customerId,photoInput,saveKey);
            return null;
        }, ignored -> {
            pendingSaveKey=null;pendingFingerprint=null;
            saveButton.setEnabled(true);
            JOptionPane.showMessageDialog(this, "Customer account updated.");
            if (afterSave != null) {
                afterSave.run();
            }
            SessionDataCache.invalidate("customer-account:" + customerId);
            loadAccountSnapshot();
        }, failure -> {
            saveButton.setEnabled(true);
            loadingState.failed(failure.getMessage(), true, this::saveAccountDetails);
        });
    }

    private void chooseCustomerPhoto(){JFileChooser chooser=new JFileChooser();chooser.setDialogTitle("Choose Customer Photo or Business Logo");if(chooser.showOpenDialog(this)==JFileChooser.APPROVE_OPTION){customerPhotoField.setText(chooser.getSelectedFile().getAbsolutePath());ProductImageHelper.setPreviewImage(customerPhotoPreview,customerPhotoField.getText(),140,140);}}
    private void renewCard(){if(currentAccount==null)return;String value=JOptionPane.showInputDialog(this,"New expiry date (YYYY-MM-DD):",java.time.LocalDate.now().plusYears(2));if(value==null)return;try{LanApiClient.issueCustomerCard(customerId,java.time.LocalDate.parse(value.trim()),true);SessionDataCache.invalidate("customer-account:"+customerId);loadAccountSnapshot();JOptionPane.showMessageDialog(this,"Customer card renewed.");}catch(Exception ex){JOptionPane.showMessageDialog(this,ex.getMessage(),"Renew Customer Card",JOptionPane.ERROR_MESSAGE);}}

    private Integer parseCustomerSince(String value){String text=value==null?"":value.trim();if(text.isEmpty())return null;try{int year=Integer.parseInt(text),current=java.time.Year.now().getValue();if(text.length()!=4||year<1900||year>current)throw new NumberFormatException();return year;}catch(NumberFormatException ex){JOptionPane.showMessageDialog(this,"Customer Since must be a four-digit year from 1900 through "+java.time.Year.now().getValue()+".");return null;}}

    private void openPaymentHistory() {
        CustomerPaymentHistory paymentHistory = new CustomerPaymentHistory(customerId, customerLabel);
        WindowHelper.showPosWindow(paymentHistory, this);
    }

    private String formatTimestamp(long epochMillis) {
        if (epochMillis <= 0) {
            return "";
        }
        return java.time.Instant.ofEpochMilli(epochMillis).atZone(StoreTimeZoneHelper.getStoreZone()).format(dateTimeFormatter);
    }

    private record AccountSnapshot(LanApiClient.CustomerAccountRecord account,
                                   LanApiClient.CustomerTransactionResult transactions) { }

    private String formatType(String type) {
        if (type == null || type.isBlank()) {
            return "";
        }
        return switch (type) {
            case "SALE_CREDIT" -> "Sale Credit";
            case "SALE_PAID" -> "Sale Paid";
            case "CUSTOM_ORDER_REFUND" -> "Custom Order Refund";
            case "CUSTOM_ORDER_BALANCE" -> "Custom Order Balance";
            case "CUSTOM_ORDER_PAYMENT" -> "Custom Order Payment";
            case "MINUTES_CREDIT" -> "Minutes on Credit";
            case "MINUTES_PAID" -> "Cash Minutes";
            case "MINUTES_REVERSAL" -> "Minutes Reversal";
            case "MANUAL_CHARGE" -> "Manual Charge";
            case "PAYMENT" -> "Payment";
            default -> type.replace('_', ' ');
        };
    }

    private String formatRecord(LanApiClient.CustomerTransactionRecord row){
        String event=row.eventId()==null?"":row.eventId();int last=event.lastIndexOf(':');String id=last>=0?event.substring(last+1):event;
        String kind=event.contains("LEDGER:")?"Account entry":event.contains("CUSTOM_ORDER:")?"Custom order":
                event.contains("QUOTATION:")?"Quotation":event.contains("INVOICE:")?"Invoice":event.contains("SALE:")?"Sale":"Record";
        return id.isBlank()?kind:kind+" #"+id;
    }

    private String formatStatus(String status) {
        if (status == null || status.isBlank()) {
            return "";
        }
        return switch (status.toUpperCase()) {
            case "PAID" -> "Paid";
            case "PARTIAL" -> "Partial Paid";
            case "UNPAID" -> "Unpaid";
            default -> status.substring(0, 1).toUpperCase() + status.substring(1).toLowerCase();
        };
    }

    private String text(String value) {
        return value == null ? "" : value;
    }

    private String stripMoney(String value) {
        return value == null ? "" : value.replace("$", "").replace(",", "").trim();
    }

    private String money(BigDecimal value) {
        value = defaultZero(value);
        return utils.CurrencyFormatter.format(value);
    }

    private BigDecimal defaultZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private BigDecimal parseMoney(String value, String fieldName) {
        try {
            return new BigDecimal(value.replace("$", "").replace(",", "").trim());
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, fieldName + " must be a valid amount.");
            return null;
        }
    }

}

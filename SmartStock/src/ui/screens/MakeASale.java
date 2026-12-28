package ui.screens;

import ui.helpers.ScanChoice;

import Receipt.EpsonReceiptPrintService;
import Receipt.ReceiptBuilder;
import Receipt.ReceiptData;
import Receipt.ReceiptPrinter;
import managers.CompanyCustomizationManager;
import managers.HardwareSettingsManager;
import managers.PermissionManager;
import managers.SessionManager;
import services.ManagerApprovalService;
import services.LanApiClient;
import services.ProductSearchHelper;
import services.InventoryCatalogCache;
import ui.helpers.StoreTimeZoneHelper;
import ui.helpers.WindowHelper;
import ui.components.AppMenuBar;
import ui.components.LoadingStatePanel;
import ui.helpers.CachedUiLoader;
import ui.helpers.SessionDataCache;
import ui.helpers.UiTaskRunner;
import ui.helpers.PerformanceDiagnostics;
import ui.design.DeckersLogoManager;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import utils.ImageCacheManager;


import javax.swing.*;
import javax.swing.border.AbstractBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumnModel;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EventObject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;


public class MakeASale extends JFrame {
    private static final String CUSTOMER_SEARCH_PROMPT = "Search name, account or phone";
    private static final int CART_COL_ID = 0;
    private static final int CART_COL_NAME = 1;
    private static final int CART_COL_SIZE = 2;
    private static final int CART_COL_DESCRIPTION = 3;
    private static final int CART_COL_SKU = 4;
    private static final int CART_COL_PRICE = 5;
    private static final int CART_COL_QTY = 6;
    private static final int CART_COL_ITEM_DISCOUNT = 7;
    private static final int CART_COL_LINE_TOTAL = 8;
    private static final int CART_COL_ORIGINAL_PRICE = 9;
    private static final int CART_COL_PRODUCT_TYPE = 10;
    private static final int CART_COL_DEPARTMENT_ID = 11;
    private static final int CART_COL_MISC = 12;
    private static final String APPLY_SALE_DISCOUNT_PERMISSION = "APPLY_SALE_DISCOUNT";
    private static final String CHANGE_SALE_ITEM_PRICE_PERMISSION = "CHANGE_SALE_ITEM_PRICE";
    private static final String SALE_DISCOUNT_OVERRIDE_PERMISSION = "SALE_DISCOUNT_OVERRIDE";
    private static final String MAKE_SALE_PERMISSION = "MAKE_SALE";
    private static final String ADD_MISC_SALE_ITEM_PERMISSION = "ADD_MISC_SALE_ITEM";
    private static final String HOLD_CART_PERMISSION = "MAKE_SALE";
    private static final String RESUME_HOLD_PERMISSION = "MAKE_SALE";
    private static final int SEARCH_CONTROL_HEIGHT = 28;
    private static final Color[] ITEM_TYPE_BUTTON_ACCENTS = {
            DeckersPalette.ORANGE, DeckersPalette.PURPLE, DeckersPalette.LIME,
            DeckersPalette.MAGENTA, DeckersPalette.YELLOW, DeckersPalette.CORAL
    };

    private JTextField searchField;
    private JTable cartTable;
    private final ui.helpers.SaleItemAccess itemAccess=new ui.helpers.SaleItemAccess();

    private void refreshItemAccess(boolean restore) {
        var selected=getSelectedCustomerAccount();
        Integer id=selected==null || selected.expenseStoreId!=null ? null : selected.customerId;
        itemAccess.load(this,id,restore,changed->{
            if(!changed)return;
            var removed=new java.util.LinkedHashSet<String>();
            updatingCart=true;
            try {
                for(int row=cartModel.getRowCount()-1;row>=0;row--) {
                    int product=parseIntOrDefault(cartModel.getValueAt(row,CART_COL_ID),-1);
                    if(itemAccess.product(product)) continue;
                    removed.add(String.valueOf(cartModel.getValueAt(row,CART_COL_NAME)));
                    pendingPriceOverrideApprovals.remove(product);
                    pendingItemDiscountApprovals.remove(product);
                    cartModel.removeRow(row);
                }
            } finally {updatingCart=false;}
            if(removed.isEmpty())return;
            if(cartModel.getRowCount()==0 && transactionOverride!=null){clearRemoteEdits();leaveOverrideCart();}
            updateLineTotals();
            JOptionPane.showMessageDialog(this,"Removed for this customer: "+String.join(", ",removed));
        });
        if(itemAccess.current()==null) {
            productSearchGeneration++;
            identifierLookupGeneration++;
            pendingIdentifierLookup="";
            closeSearchPopup();
        }
    }

    private DefaultTableModel cartModel;
    private boolean updatingCart = false;
    private JLabel totalLabel;
    private JLabel subtotalLabel;
    private JLabel discountAmountLabel;
    private JLabel vatAmountLabel;
    private JTextField discountPercentField;
    private JCheckBox applyCustomerDiscountBox;
    private ButtonGroup paymentMethodGroup;
    private JToggleButton cashPaymentButton;
    private JToggleButton cardPaymentButton;
    private JToggleButton chequePaymentButton;
    private JToggleButton mmgPaymentButton;
    private JToggleButton accountPaymentButton;
    private JButton loyaltyButton;
    private JTextField paymentReferenceField;
    private String selectedPaymentMethod;
    private JComboBox<CustomerAccountOption> customerAccountBox;
    private long loyaltyPoints;
    private BigDecimal loyaltyPreviewTotal;
    private BigDecimal loyaltyPreviewDiscount=BigDecimal.ZERO;
    private String loyaltyFingerprint;
    private JButton addCustomerAccountButton;
    private JButton checkoutBtn;
    private JButton checkoutPrintBtn;
    private JButton holdCartBtn;
    private JButton resumeHeldCartBtn;
    private JButton quickPickItemsBtn;
    private JButton addMiscItemBtn;
    private JButton removeCartItemBtn;
    private JPanel itemTypeLauncher;
    private JLabel overrideStatusLabel;
    private JButton remoteOverrideButton;
    private UUID overrideDraft = UUID.randomUUID();
    private LanApiClient.TransactionOverride transactionOverride;
    private JLabel selectedStoreLabel;
    private JLabel currentUserLabel;
    private JLabel companyNameLabel;
    private JLabel screenTitleLabel;
    private JLabel companyLogoLabel;
    private JLabel appLogoLabel;
    private JButton productDropdownButton;
    private JButton editItemBtn;
    private JButton newItemBtn;
    private JButton storeStockBtn;
    private JLabel currentDateLabel;
    private JLabel currentTimeLabel;
    private String lastShownDate;
    private JPopupMenu searchPopup;
    private ui.helpers.GroupedProductRows variantRows;
    private JTable searchResultsTable;
    private JScrollPane searchResultsScrollPane;
    private javax.swing.Timer searchDebounceTimer;
    private SwingWorker<java.util.List<Object[]>, Void> searchWorker;
    private long latestSearchRequestId = 0L;
    private long productSearchGeneration;
    private long identifierLookupGeneration;
    private String pendingIdentifierLookup = "";
    private String searchResultsQuery = "";
    private boolean productSearchSelectionNavigated;
    private boolean resettingProductSearch;
    private javax.swing.Timer imagePreviewHoverTimer;
    private SwingWorker<ImageIcon, Void> imagePreviewWorker;
    private JWindow imagePreviewWindow;
    private JLabel imagePreviewLabel;
    private int imagePreviewHoveredRow = -1;
    private long imagePreviewGeneration;
    private boolean suppressDiscountFieldEvents = false;
    private record PendingPriceApproval(BigDecimal approvedPrice, ManagerApprovalService.ApprovalResult approval) {}
    private record PendingDiscountApproval(BigDecimal approvedDiscountPercent, ManagerApprovalService.ApprovalResult approval) {}
    private record PendingSaleDiscountApproval(String permission,
                                               ManagerApprovalService.ApprovalResult approval) {}
    private record VatCalculation(BigDecimal amount, BigDecimal ratePercent, String mode) {
        private VatCalculation {
            amount = utils.CurrencyFormatter.normalize(amount);
            ratePercent = ratePercent == null ? BigDecimal.ZERO : ratePercent.setScale(2, RoundingMode.HALF_UP);
            mode = mode == null ? "" : mode;
        }
    }
    private final java.util.Map<Integer, PendingPriceApproval> pendingPriceOverrideApprovals = new java.util.HashMap<>();
    private final java.util.Map<Integer, PendingDiscountApproval> pendingItemDiscountApprovals = new java.util.HashMap<>();
    private PendingSaleDiscountApproval pendingSaleDiscountApproval;
    private String lastAcceptedSaleDiscountText = "0";
    private java.util.List<CustomerAccountOption> customerAccountOptions = new java.util.ArrayList<>();
    private boolean updatingCustomerAccountFilter = false;
    private LanApiClient.SalesSettings salesSettings = new LanApiClient.SalesSettings(
            false, false, BigDecimal.ZERO, BigDecimal.valueOf(5), true, null,java.util.List.of());
    private boolean salesSettingsLoaded;
    private boolean alwaysPrintSaleReceipt;
    private String pendingCheckoutKey;
    private PendingExpenseCheckout pendingExpenseCheckout;
    private String pendingCheckoutFingerprint;
    private String pendingHoldKey;
    private String pendingHoldFingerprint;
    private Integer pendingResumeHeldCartId;
    private String pendingResumeKey;
    private final LoadingStatePanel loadingState = new LoadingStatePanel();
    private boolean saleUiInitialized;

   public MakeASale() {
       InventoryCatalogCache.invalidate();
       InventoryCatalogCache.refreshAfterMutation().exceptionally(failure -> null);

       //Window Setup
       setTitle("Make a Sale");
      // setDefaultCloseOperation(DISPOSE_ON_CLOSE);
      // setExtendedState(JFrame.MAXIMIZED_BOTH);
       setSize(1000, 600);
       setLocationRelativeTo(null);
       setDefaultCloseOperation(DISPOSE_ON_CLOSE);
       setJMenuBar(AppMenuBar.create(this, "MakeASale", loadingState));

       JPanel initialShell = new JPanel(new BorderLayout());
       JLabel initialStatus = new JLabel("Preparing point of sale...", SwingConstants.CENTER);
       initialStatus.setFont(new Font("SansSerif", Font.PLAIN, 16));
       initialShell.add(initialStatus, BorderLayout.CENTER);
       add(initialShell);
       WindowHelper.configurePosWindow(this);
       addWindowListener(new java.awt.event.WindowAdapter() {
           @Override
           public void windowOpened(java.awt.event.WindowEvent event) {
               if (saleUiInitialized) return;
               javax.swing.Timer buildTimer = new javax.swing.Timer(50, ignored -> {
                   if (!isDisplayable() || saleUiInitialized) return;
                   saleUiInitialized = true;
                   remove(initialShell);

       // Main container
       JPanel panel = new JPanel(new BorderLayout(16, 16));
       panel.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));
       panel.setBackground(DeckersPalette.background());

       // Search and register header
       JPanel searchPanel = new JPanel(new BorderLayout(0, 14));
       searchPanel.setOpaque(false);

       companyLogoLabel = new JLabel("Logo", SwingConstants.CENTER);
       companyLogoLabel.setOpaque(false);
       companyLogoLabel.setForeground(DeckersPalette.muted());
       companyLogoLabel.setBorder(BorderFactory.createEmptyBorder());
       companyLogoLabel.setPreferredSize(new Dimension(320, 104));

       companyNameLabel = new JLabel("SmartStock");
       companyNameLabel.setFont(new Font("SansSerif", Font.BOLD, 28));
       companyNameLabel.setForeground(DeckersPalette.text());
       companyNameLabel.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);

       screenTitleLabel = new JLabel("Point of Sale");
       screenTitleLabel.setFont(new Font("SansSerif", Font.PLAIN, 15));
       screenTitleLabel.setForeground(DeckersPalette.muted());
       screenTitleLabel.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);

       JPanel brandTextPanel = new JPanel();
       brandTextPanel.setOpaque(false);
       brandTextPanel.setLayout(new BoxLayout(brandTextPanel, BoxLayout.Y_AXIS));
       brandTextPanel.add(companyNameLabel);
       brandTextPanel.add(Box.createVerticalStrut(4));
       brandTextPanel.add(screenTitleLabel);

       JPanel brandPanel = new JPanel(new BorderLayout(14, 0));
       brandPanel.setOpaque(false);
       brandPanel.add(companyLogoLabel, BorderLayout.WEST);
       brandPanel.add(brandTextPanel, BorderLayout.CENTER);

       appLogoLabel = new JLabel("SmartStock", SwingConstants.CENTER);
       appLogoLabel.setForeground(DeckersPalette.muted());
       appLogoLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
       appLogoLabel.setPreferredSize(new Dimension(210, 96));

       newItemBtn = createUtilityButton("New Item", DeckersPalette.LIME);
       searchField = new PromptTextField("Scan or enter item information");
       ui.helpers.TouchSearchKeyboard.install(MakeASale.this, searchField);
       DeckersSwing.styleField(searchField);
       setFixedControlHeight(searchField, 0);
       searchField.putClientProperty("JTextField.placeholderText", "Scan or enter item information");
       productDropdownButton = createProductDropdownButton();
       selectedStoreLabel = createMetaLabel("Store: Not selected");
       currentUserLabel = createMetaLabel("No User currently logged in");
       editItemBtn = createUtilityButton("Edit Item", DeckersPalette.PURPLE);
       storeStockBtn = createUtilityButton("Store Stock", DeckersPalette.MAGENTA);
       currentDateLabel = createMetaLabel("No date yet");
       currentTimeLabel = createMetaLabel("No time yet");

       JPanel rightSidePanel = new JPanel();
       rightSidePanel.setOpaque(false);
       rightSidePanel.setLayout(new BoxLayout(rightSidePanel, BoxLayout.Y_AXIS));
       selectedStoreLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
       currentUserLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
       currentDateLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
       currentTimeLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);

       updateCurrentDateLabel();
       updateCurrentTimeLabel();
       updateSalesGreeting();
       startDateRefreshTimer();

       rightSidePanel.add(currentDateLabel);
       rightSidePanel.add(Box.createVerticalStrut(5));
       rightSidePanel.add(currentTimeLabel);
       rightSidePanel.add(Box.createVerticalStrut(8));
       rightSidePanel.add(selectedStoreLabel);
       rightSidePanel.add(Box.createVerticalStrut(8));
       rightSidePanel.add(currentUserLabel);


       JPanel leftSidePanel = new JPanel(new GridLayout(0, 1, 0, 8));
       leftSidePanel.setOpaque(false);
       leftSidePanel.add(newItemBtn);
       leftSidePanel.add(editItemBtn);
       leftSidePanel.add(storeStockBtn);

       JPanel centerSection = new JPanel(new BorderLayout(20, 0));
       centerSection.setOpaque(true);
       DeckersSwing.styleBand(centerSection, DeckersPalette.ORANGE, new Insets(16, 16, 16, 16));
       centerSection.add(brandPanel, BorderLayout.CENTER);
       centerSection.add(leftSidePanel, BorderLayout.WEST);
       JPanel rightHeaderPanel = new JPanel(new BorderLayout(14, 0));
       rightHeaderPanel.setOpaque(false);
       rightHeaderPanel.add(appLogoLabel, BorderLayout.WEST);
       rightHeaderPanel.add(rightSidePanel, BorderLayout.EAST);
       centerSection.add(rightHeaderPanel, BorderLayout.EAST);

        // Search row (THIS is the important part)
       JPanel searchRow = new JPanel(new BorderLayout(12, 0));
       searchRow.setOpaque(true);
       DeckersSwing.styleBand(searchRow, DeckersPalette.MAGENTA, new Insets(7, 14, 7, 14));
       JPanel productSearchPanel = new JPanel(new BorderLayout(0, 0));
       productSearchPanel.setOpaque(false);
       productSearchPanel.add(searchField, BorderLayout.CENTER);
       productSearchPanel.add(productDropdownButton, BorderLayout.EAST);
       searchRow.add(productSearchPanel, BorderLayout.CENTER);

       searchPanel.add(centerSection, BorderLayout.NORTH);
       searchPanel.add(searchRow, BorderLayout.SOUTH);

	       // Cart table
	       cartModel = new DefaultTableModel(
	               new Object[]{"ID", "Name", "Size / Color / Flavor", "Description", "SKU", "Price", "Qty", "Item Disc %", "Line Total", "Original Price", "Product Type", "Department ID", "Misc"},
	               0
	       ) {
	           @Override
	           public boolean isCellEditable(int row, int column) {
	               return (column == CART_COL_PRICE)
	                       || column == CART_COL_QTY
	                       || (column == CART_COL_ITEM_DISCOUNT);
	           }
       };
       cartTable = new JTable(cartModel) {
           @Override
           protected void paintComponent(Graphics graphics) {
               graphics.setColor(getBackground());
               graphics.fillRect(0, 0, getWidth(), getHeight());
               super.paintComponent(graphics);
           }
       };
       cartTable.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
       cartTable.setFillsViewportHeight(true);
       DeckersSwing.styleTable(cartTable, DeckersPalette.LIME);
       JScrollPane cartScrollPane = new JScrollPane(cartTable);
       cartScrollPane.putClientProperty("SmartStock.preserveBackground", Boolean.TRUE);
       cartScrollPane.setBorder(BorderFactory.createEmptyBorder());
       cartScrollPane.setBackground(DeckersPalette.tableBody(DeckersPalette.LIME));
       cartScrollPane.getViewport().putClientProperty("SmartStock.preserveBackground", Boolean.TRUE);
       cartScrollPane.getViewport().setBackground(DeckersPalette.tableBody(DeckersPalette.LIME));
	       cartTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
	       cartTable.getColumnModel().getColumn(CART_COL_PRICE).setCellEditor(
                   createApprovalAwareCartEditor(CART_COL_PRICE));
	       cartTable.getColumnModel().getColumn(CART_COL_QTY).setCellEditor(new DefaultCellEditor(new JTextField()));
	       cartTable.getColumnModel().getColumn(CART_COL_ITEM_DISCOUNT).setCellEditor(
                   createApprovalAwareCartEditor(CART_COL_ITEM_DISCOUNT));
       cartTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
               .put(KeyStroke.getKeyStroke("DELETE"), "remove-selected-cart-items");
       cartTable.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
               .put(KeyStroke.getKeyStroke("BACK_SPACE"), "remove-selected-cart-items");
       cartTable.getActionMap().put("remove-selected-cart-items", new AbstractAction() {
           @Override
           public void actionPerformed(ActionEvent event) {
               removeSelectedCartItems();
           }
       });
       configureCartTableColumns();

       JPanel cartSection = new JPanel(new BorderLayout());
       DeckersSwing.styleBand(cartSection, DeckersPalette.LIME, new Insets(6, 6, 6, 6));
       cartSection.add(cartScrollPane, BorderLayout.CENTER);

       itemTypeLauncher = new JPanel(new BorderLayout());
       itemTypeLauncher.setOpaque(false);
       itemTypeLauncher.setPreferredSize(new Dimension(224, 0));
       itemTypeLauncher.setVisible(false);
       JPanel cartAndLauncher = new JPanel(new BorderLayout(10, 0));
       cartAndLauncher.setOpaque(false);
       cartAndLauncher.add(itemTypeLauncher, BorderLayout.WEST);
       cartAndLauncher.add(cartSection, BorderLayout.CENTER);

       panel.add(searchPanel, BorderLayout.NORTH);
       panel.add(cartAndLauncher, BorderLayout.CENTER);

       customerAccountBox = new JComboBox<>();
       customerAccountBox.setEditable(true);
       customerAccountBox.setEditor(new PromptComboBoxEditor(CUSTOMER_SEARCH_PROMPT));
       customerAccountBox.setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
       customerAccountBox.setBackground(DeckersPalette.fieldBackground());
       customerAccountBox.setForeground(DeckersPalette.text());
       customerAccountBox.setFont(new Font("SansSerif", Font.PLAIN, 14));
       customerAccountBox.setPrototypeDisplayValue(new CustomerAccountOption(0, null, "0000000000",
               CUSTOMER_SEARCH_PROMPT, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "", false, false,
               BigDecimal.ZERO, List.of()));
       setFixedControlHeight(customerAccountBox, 360);
       customerAccountBox.setRenderer(new CustomerAccountRenderer());
       addCustomerAccountButton = createUtilityButton("New Customer", DeckersPalette.MAGENTA);
       paymentMethodGroup = new ButtonGroup();
       cashPaymentButton = createPaymentMethodButton("Cash", "CASH");
       cardPaymentButton = createPaymentMethodButton("Card", "CARD");
       chequePaymentButton = createPaymentMethodButton("Cheque", "CHEQUE");
       mmgPaymentButton = createPaymentMethodButton("MMG", "MMG");
       accountPaymentButton = createPaymentMethodButton("Account", "ACCOUNT");
       paymentReferenceField = new JTextField(14);
       paymentReferenceField.setToolTipText("Required for card, cheque, and MMG payments.");
       paymentReferenceField.setEnabled(false);
       DeckersSwing.styleField(paymentReferenceField);
       setFixedControlHeight(paymentReferenceField, 170);
	       discountPercentField = new JTextField("0", 5);
       DeckersSwing.styleField(discountPercentField);
	       if (!canApplySaleDiscount()) {
	           discountPercentField.setToolTipText("A manager approval is required to apply a sale discount.");
	       }
       setFixedControlHeight(discountPercentField, 70);
       applyCustomerDiscountBox=new JCheckBox("Apply customer discount");applyCustomerDiscountBox.setOpaque(false);applyCustomerDiscountBox.setVisible(false);

       JPanel customerControlsPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
       customerControlsPanel.setOpaque(false);
       customerControlsPanel.add(customerAccountBox);
       customerControlsPanel.add(addCustomerAccountButton);
       loyaltyButton=new JButton("Loyalty points");
       loyaltyButton.addActionListener(e->chooseLoyalty());
       customerControlsPanel.add(loyaltyButton);
       searchRow.add(customerControlsPanel, BorderLayout.EAST);

       JPanel bottomPanel = new JPanel(new BorderLayout(14, 10));
       bottomPanel.setOpaque(true);
       DeckersSwing.styleBand(bottomPanel, DeckersPalette.CORAL, new Insets(14, 14, 14, 14));

       JPanel totalsPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 14, 6));
       totalsPanel.setOpaque(false);
       JPanel transactionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 6));
       transactionPanel.setOpaque(false);
       transactionPanel.add(cashPaymentButton);
       transactionPanel.add(cardPaymentButton);
       transactionPanel.add(chequePaymentButton);
       transactionPanel.add(mmgPaymentButton);
       transactionPanel.add(accountPaymentButton);
       transactionPanel.add(buildLabeledControl("Reference", paymentReferenceField));
       totalsPanel.add(buildLabeledControl("Discount %", discountPercentField));
       totalsPanel.add(applyCustomerDiscountBox);
	       subtotalLabel = createTotalLabel("Subtotal: $0", false);
	       totalsPanel.add(subtotalLabel);
	       discountAmountLabel = createTotalLabel("Discount: $0", false);
	       totalsPanel.add(discountAmountLabel);
	       vatAmountLabel = createTotalLabel("VAT: $0", false);
	       totalsPanel.add(vatAmountLabel);
	       totalLabel = createTotalLabel("Overall Total: $0", true);
	       totalsPanel.add(totalLabel);

       JPanel actionPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 4));
       actionPanel.setOpaque(false);
       checkoutBtn = createCheckoutButton("Checkout");
       checkoutPrintBtn = createCheckoutButton("Checkout & Print");
       holdCartBtn = createActionUtilityButton("Hold Cart");
       resumeHeldCartBtn = createActionUtilityButton("Resume Hold");
       quickPickItemsBtn = createActionUtilityButton("Quick Pick Items");
       addMiscItemBtn = createActionUtilityButton("Add Misc Item");
       removeCartItemBtn = createActionUtilityButton("Remove Item");
       removeCartItemBtn.setToolTipText("Remove the selected cart item. You can also press Delete.");
       removeCartItemBtn.setEnabled(false);
       actionPanel.add(quickPickItemsBtn);
       actionPanel.add(addMiscItemBtn);
       actionPanel.add(removeCartItemBtn);
       actionPanel.add(holdCartBtn);
       actionPanel.add(resumeHeldCartBtn);
       actionPanel.add(checkoutBtn);
       actionPanel.add(checkoutPrintBtn);

       overrideStatusLabel = new JLabel("No active override approvals");
       overrideStatusLabel.setForeground(DeckersPalette.muted());
       overrideStatusLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
       remoteOverrideButton = createActionUtilityButton("Enter Override Code");
       remoteOverrideButton.addActionListener(e -> editRemoteOverride());
       JPanel approvalsPanel = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
       approvalsPanel.setOpaque(false);
       approvalsPanel.add(remoteOverrideButton);
       approvalsPanel.add(overrideStatusLabel);
       addWindowListener(new java.awt.event.WindowAdapter() {
           @Override public void windowClosed(java.awt.event.WindowEvent event) {
               leaveOverrideCart();
           }
       });

       JPanel bottomTopPanel = new JPanel(new BorderLayout(8, 4));
       bottomTopPanel.setOpaque(false);
       bottomTopPanel.add(transactionPanel, BorderLayout.WEST);
       bottomTopPanel.add(totalsPanel, BorderLayout.EAST);
       JPanel footerPanel = new JPanel(new BorderLayout(8, 6));
       footerPanel.setOpaque(false);
       footerPanel.add(approvalsPanel, BorderLayout.WEST);
       footerPanel.add(actionPanel, BorderLayout.EAST);
       bottomPanel.add(bottomTopPanel, BorderLayout.CENTER);
       bottomPanel.add(footerPanel, BorderLayout.SOUTH);

       panel.add(bottomPanel, BorderLayout.SOUTH);

       //Add panel to frame
       add(panel);
       refreshPermissionButtons();
       warmProductSearchCacheInBackground();
       loadConfiguredItemTypeLauncher();

       //Action Listeners
       newItemBtn.addActionListener(new ActionListener() {
           public void actionPerformed(ActionEvent e) {
               if (!PermissionManager.requirePermission("NEW_ITEM", MakeASale.this, "New Item")) {
                   refreshPermissionButtons();
                   return;
               }
               if (SessionManager.getCurrentLocationId() == null) {
                   JOptionPane.showMessageDialog(MakeASale.this, "No store is selected for this session.");
                   return;
               }
               if (WindowHelper.focusIfAlreadyOpen(
                       NewItem.class)) {
                   return;
               }
               WindowHelper.showPosWindow(new NewItem(SessionManager.getCurrentLocationId()), MakeASale.this);
           }
       });
       quickPickItemsBtn.addActionListener(e -> showServiceQuickPick());
       addMiscItemBtn.addActionListener(e -> addMiscItem());
       editItemBtn.addActionListener(new ActionListener() {
           public void actionPerformed(ActionEvent e) {
               if (!PermissionManager.requirePermission("EDIT_ITEM", MakeASale.this, "Edit Item")) {
                   refreshPermissionButtons();
                   return;
               }
               if (WindowHelper.focusIfAlreadyOpen(EditItem.class)) {
                   return;
               }
               EditItem screen = new EditItem();
               WindowHelper.showPosWindow(screen, MakeASale.this);
           }
       });
       storeStockBtn.addActionListener(e -> {
           if (!PermissionManager.hasPermission("VIEW_INVENTORY")
                   || !PermissionManager.hasPermission("VIEW_MULTI_STORE_STOCK")) {
               JOptionPane.showMessageDialog(MakeASale.this,
                       "You do not have permission to view store inventory.");
               refreshPermissionButtons();
               return;
           }
           if (WindowHelper.focusIfAlreadyOpen(CrossStoreInventory.class)) return;
           WindowHelper.showPosWindow(new CrossStoreInventory(), MakeASale.this);
       });
       searchField.addActionListener(new ActionListener() {
           public void actionPerformed(ActionEvent e) {
               handleProductSearchEnter();
           }
       });
       searchField.getDocument().addDocumentListener(new DocumentListener() {
           private void restartSearchDebounce() {
                if (resettingProductSearch) {
                    return;
                }
                if (!pendingIdentifierLookup.isEmpty()) {
                    if (searchField.getText().trim().equals(pendingIdentifierLookup)) {
                        return;
                    }
                    pendingIdentifierLookup = "";
                }
               hideImagePreview();
               if (searchDebounceTimer == null) {
                   searchDebounceTimer = new javax.swing.Timer(300, e -> searchProducts(false));
                   searchDebounceTimer.setRepeats(false);
               }

               searchDebounceTimer.restart();
           }

           @Override
           public void insertUpdate(DocumentEvent e) {
               if (!resettingProductSearch) SwingUtilities.invokeLater(this::restartSearchDebounce);
           }

           @Override
           public void removeUpdate(DocumentEvent e) {
               if (!resettingProductSearch) SwingUtilities.invokeLater(this::restartSearchDebounce);
           }

           @Override
           public void changedUpdate(DocumentEvent e) {
               if (!resettingProductSearch) SwingUtilities.invokeLater(this::restartSearchDebounce);
           }
       });
       searchField.addKeyListener(new java.awt.event.KeyAdapter() {
           @Override
           public void keyPressed(java.awt.event.KeyEvent e) {
               if (searchResultsTable == null || searchResultsTable.getRowCount() == 0) {
                   return;
               }

               int selectedRow = searchResultsTable.getSelectedRow();

               if (variantRows!=null&&variantRows.groupAt(selectedRow)!=null
                       &&(e.getKeyCode()==java.awt.event.KeyEvent.VK_RIGHT||e.getKeyCode()==java.awt.event.KeyEvent.VK_LEFT)){
                   String action=e.getKeyCode()==java.awt.event.KeyEvent.VK_RIGHT?"variants-expand":"variants-collapse";
                   searchResultsTable.getActionMap().get(action).actionPerformed(new java.awt.event.ActionEvent(searchResultsTable,0,action));
                   productSearchSelectionNavigated=true;e.consume();return;
               }
               if (e.getKeyCode() == java.awt.event.KeyEvent.VK_DOWN) {
                   int nextRow = Math.min(selectedRow + 1, searchResultsTable.getRowCount() - 1);
                   if (nextRow >= 0) {
                       searchResultsTable.setRowSelectionInterval(nextRow, nextRow);
                       searchResultsTable.scrollRectToVisible(searchResultsTable.getCellRect(nextRow, 0, true));
                       productSearchSelectionNavigated = true;
                   }
                   e.consume();
               } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_UP) {
                   int nextRow = Math.max(selectedRow - 1, 0);
                   if (nextRow >= 0) {
                       searchResultsTable.setRowSelectionInterval(nextRow, nextRow);
                       searchResultsTable.scrollRectToVisible(searchResultsTable.getCellRect(nextRow, 0, true));
                       productSearchSelectionNavigated = true;
                   }
                   e.consume();
               } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ENTER
                       && productSearchSelectionNavigated
                       && searchResultsTable.getSelectedRow() >= 0) {
                   addSelectedSearchResultToCart();
                   e.consume();
               } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE) {
                   closeSearchPopup();
               }
           }
       });
       searchField.addFocusListener(new java.awt.event.FocusAdapter() {
           @Override
           public void focusGained(java.awt.event.FocusEvent e) {
               searchProducts(false);
           }
       });
       searchField.addMouseListener(new java.awt.event.MouseAdapter() {
           @Override
           public void mouseClicked(java.awt.event.MouseEvent e) {
               searchProducts(false);
           }
       });
       productDropdownButton.addActionListener(e -> {
           searchField.requestFocusInWindow();
           searchProducts(false);
       });
       configureCustomerAccountSearch();
	       cartModel.addTableModelListener(e -> {
	           if (updatingCart) {
	               return;
	           }
               if (e.getColumn() == CART_COL_PRICE) {
                   handlePriceEditOverrideAtCart(e.getFirstRow());
               }
               if (e.getColumn() == CART_COL_ITEM_DISCOUNT) {
                   handleItemDiscountEditOverrideAtCart(e.getFirstRow());
               }
		           if (e.getColumn() == CART_COL_PRICE
		                   || e.getColumn() == CART_COL_QTY
		                   || e.getColumn() == CART_COL_ITEM_DISCOUNT
		                   || e.getColumn() == javax.swing.event.TableModelEvent.ALL_COLUMNS) {
		               updateLineTotals();
	           }
	       });
       checkoutBtn.addActionListener(new ActionListener() {
           public void actionPerformed(ActionEvent e) {
               checkout(false);
           }
       });
       checkoutPrintBtn.addActionListener(e -> checkout(true));
       holdCartBtn.addActionListener(e -> holdCurrentCart());
       resumeHeldCartBtn.addActionListener(e -> resumeHeldCart());
       removeCartItemBtn.addActionListener(e -> removeSelectedCartItems());
       cartTable.getSelectionModel().addListSelectionListener(e -> {
           if (!e.getValueIsAdjusting()) {
               removeCartItemBtn.setEnabled(cartTable.getSelectedRowCount() > 0);
           }
       });
	       addCustomerAccountButton.addActionListener(e -> openQuickCustomerAccount());
	       customerAccountBox.addActionListener(e->{
               refreshCustomerDiscount();
               if(!updatingCustomerAccountFilter) SwingUtilities.invokeLater(()->refreshItemAccess(false));
           });
           refreshItemAccess(true);
	       applyCustomerDiscountBox.addActionListener(e->updateOverallTotal());
	       discountPercentField.getDocument().addDocumentListener(new DocumentListener() {
	           private void refreshTotals() {
                   if (suppressDiscountFieldEvents) {
                       return;
                   }
	               SwingUtilities.invokeLater(() -> {
                       if (suppressDiscountFieldEvents) {
                           return;
                       }
                       handleSaleDiscountEditOverride();
	                   updateOverallTotal();
	               });
	           }

	           @Override
	           public void insertUpdate(DocumentEvent e) {
	               refreshTotals();
	           }

	           @Override
	           public void removeUpdate(DocumentEvent e) {
	               refreshTotals();
	           }

	           @Override
	           public void changedUpdate(DocumentEvent e) {
	               refreshTotals();
	           }
	       });
	       addWindowFocusListener(new java.awt.event.WindowAdapter() {
           @Override
           public void windowGainedFocus(java.awt.event.WindowEvent e) {
               refreshPermissionButtons();
           }
       });
       updateSelectedStoreLabel(); //displays the current store
       updateCurrentUserLabel(); //displays the current user
	       loadStartupData();
	       updateCustomerAccountEnabled();
       loadCompanyBranding();
	       revalidate();
	       repaint();
	       focusProductSearch();
	       javax.swing.Timer themeTimer = new javax.swing.Timer(100, themeEvent -> {
	           if (isShowing()) WindowHelper.configurePosWindow(MakeASale.this);
	       });
	       themeTimer.setRepeats(false);
	       themeTimer.start();
	       });
	       buildTimer.setRepeats(false);
	       buildTimer.start();
	   }
	   });
	   }

    private void loadStartupData() {
        CachedUiLoader.load(this,"make-sale:startup",SalesStartupSnapshot.class,SessionDataCache.SCREEN_TTL,
                loadingState,()->{var settings=UiTaskRunner.supplyAsync(LanApiClient::loadSalesSettings);var customers=UiTaskRunner.supplyAsync(LanApiClient::loadSaleAccounts);var receipt=UiTaskRunner.supplyAsync(CompanyCustomizationManager::loadReceiptSettings);return new SalesStartupSnapshot(settings.join(),customers.join(),receipt.join().alwaysPrintSaleReceipt());},snapshot->{salesSettings=snapshot.settings();salesSettingsLoaded=true;alwaysPrintSaleReceipt=snapshot.alwaysPrintSaleReceipt();applyRequiredPrintPreference();applyCustomerAccounts(snapshot.customers());updateOverallTotal();updateCustomerAccountEnabled();});
    }

    private void applyRequiredPrintPreference() {
        if (checkoutBtn != null) {
            var customer = getSelectedCustomerAccount();
            checkoutBtn.setVisible(!alwaysPrintSaleReceipt && (customer == null || customer.expenseStoreId == null));
        }
    }

    private void applyCustomerAccounts(LanApiClient.SaleAccounts accounts) {
        CustomerAccountOption selectedBeforeReload = getSelectedCustomerAccount();
        customerAccountOptions = new java.util.ArrayList<>();
        customerAccountBox.removeAllItems();
        if (accounts.expenseAccount() != null) {
            customerAccountOptions.add(new CustomerAccountOption(accounts.expenseAccount()));
        }
        for (LanApiClient.CustomerAccount account : accounts.customers()) {
            customerAccountOptions.add(new CustomerAccountOption(account));
        }
        applyCustomerAccountFilter("", false);
        if (selectedBeforeReload != null) selectCustomerById(selectedBeforeReload.customerId);
    }

    private record SalesStartupSnapshot(LanApiClient.SalesSettings settings,
                                        LanApiClient.SaleAccounts customers,
                                        boolean alwaysPrintSaleReceipt) { }
    private record PendingExpenseCheckout(LanApiClient.ExpenseCheckoutRequest request, String key) {}

    private record CheckoutSnapshot(LanApiClient.CheckoutResult result, ReceiptData receipt,
                                    String receiptError, String printError, String printMessage,
                                    String drawerError) { }

    private JButton createPrimaryButton(String text) {
        // Standard blue command button: text color, fill color, border color, and internal padding live here.
        JButton button = new RoundedFillButton(text);
        button.setFont(new Font("SansSerif", Font.BOLD, 14));
        button.setFocusPainted(false);
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tileFill(DeckersPalette.CORAL));
        button.setOpaque(true);
        button.setContentAreaFilled(true);
        button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(DeckersPalette.sectionBorder(DeckersPalette.CORAL)),
                BorderFactory.createEmptyBorder(8, 16, 8, 16)
        ));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }

    private JButton createCheckoutButton(String text) {
        // Bottom-right checkout buttons: change red fill, text color, rounded border, padding, and size here.
        JButton button = new RoundedFillButton(text);
        button.setFont(new Font("SansSerif", Font.BOLD, 16));
        button.setFocusPainted(false);
        button.setForeground(new Color(255, 255, 255));
        button.putClientProperty("Button.disabledText", DeckersPalette.muted());
        button.setBackground(DeckersPalette.CHECKOUT_RED);
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setBorderPainted(true);
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setBorder(new OutsideRoundedBorder(DeckersPalette.background(), 4, 12, new Insets(12, 24, 12, 24)));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setToolTipText("Select a payment method before checkout.");
        button.setPreferredSize(new Dimension("Checkout & Print".equals(text) ? 205 : 150, 56));
        return button;
    }

    private JToggleButton createPaymentMethodButton(String label, String method) {
        // Payment method buttons: base size, blue fill, text color, rounded border, and padding live here.
        JToggleButton button = new RoundedFillToggleButton(label);
        button.setFont(new Font("SansSerif", Font.BOLD, 16));
        button.setFocusPainted(false);
        button.setActionCommand(method);
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tileFill(paymentAccent(method)));
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setBorder(new OutsideRoundedBorder(DeckersPalette.sectionBorder(paymentAccent(method)), 4, 12, new Insets(12, 22, 12, 22)));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setPreferredSize(new Dimension("ACCOUNT".equals(method) ? 155 : 125, 56));
        button.setMinimumSize(button.getPreferredSize());
        button.setUI(new javax.swing.plaf.basic.BasicToggleButtonUI());
        button.addActionListener(e -> selectPaymentMethod(method));
        paymentMethodGroup.add(button);
        return button;
    }

    private void selectPaymentMethod(String method) {
        selectedPaymentMethod = method;
        if ("CASH".equals(method) && cashPaymentButton != null) {
            cashPaymentButton.setSelected(true);
        } else if ("CARD".equals(method) && cardPaymentButton != null) {
            cardPaymentButton.setSelected(true);
        } else if ("CHEQUE".equals(method) && chequePaymentButton != null) {
            chequePaymentButton.setSelected(true);
        } else if ("MMG".equals(method) && mmgPaymentButton != null) {
            mmgPaymentButton.setSelected(true);
        } else if ("ACCOUNT".equals(method) && accountPaymentButton != null) {
            accountPaymentButton.setSelected(true);
        }
        updatePaymentReferenceEnabled();
        updatePaymentButtonStyles();
        updateCheckoutAvailability();
        updateCustomerAccountEnabled();
    }

    private void updatePaymentButtonStyles() {
        stylePaymentButton(cashPaymentButton, "CASH".equals(selectedPaymentMethod));
        stylePaymentButton(cardPaymentButton, "CARD".equals(selectedPaymentMethod));
        stylePaymentButton(chequePaymentButton, "CHEQUE".equals(selectedPaymentMethod));
        stylePaymentButton(mmgPaymentButton, "MMG".equals(selectedPaymentMethod));
        stylePaymentButton(accountPaymentButton, "ACCOUNT".equals(selectedPaymentMethod));
    }

    private void updatePaymentReferenceEnabled() {
        if (paymentReferenceField == null) {
            return;
        }
        boolean enabled = requiresPaymentReference(selectedPaymentMethod);
        paymentReferenceField.setEnabled(enabled);
        if (!enabled) {
            paymentReferenceField.setText("");
        }
    }

    private void stylePaymentButton(JToggleButton button, boolean selected) {
        // Selected/unselected payment button colors and border thickness are controlled here.
        if (button == null) {
            return;
        }
        Color accent = selected ? DeckersPalette.LIME : DeckersPalette.ORANGE;
        button.setBackground(selected ? DeckersPalette.tilePressed(accent) : DeckersPalette.tileFill(accent));
        button.setBorder(new OutsideRoundedBorder(
                DeckersPalette.sectionBorder(accent),
                4,
                12,
                new Insets(12, 22, 12, 22)
        ));
    }

    private void updateCheckoutAvailability() {
        boolean hasPaymentMethod = selectedPaymentMethod != null && !selectedPaymentMethod.isBlank();
        if (checkoutBtn != null) {
            checkoutBtn.setToolTipText(hasPaymentMethod ? null : "Select a payment method before checkout.");
        }
        if (checkoutPrintBtn != null) {
            checkoutPrintBtn.setToolTipText(hasPaymentMethod ? null : "Select a payment method before checkout.");
        }
    }

    static boolean requiresPaymentReference(String paymentMethod) {
        return "CARD".equals(paymentMethod)
                || "CHEQUE".equals(paymentMethod)
                || "MMG".equals(paymentMethod);
    }

    private Color paymentAccent(String method) {
        return DeckersPalette.ORANGE;
    }

    private JButton createUtilityButton(String text, Color accent) {
        // Small utility buttons like New Item/New Customer: text color, fill, border, and padding live here.
        JButton button = new JButton(text);
        DeckersSwing.styleUtilityButton(button, accent);
        return button;
    }

    private JButton createActionUtilityButton(String text) {
        // Bottom-right Hold/Resume buttons: larger size plus thick rounded border settings live here.
        JButton button = new RoundedFillButton(text);
        button.setFont(new Font("SansSerif", Font.BOLD, 15));
        button.setFocusPainted(false);
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tileFill(DeckersPalette.YELLOW));
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setBorder(new OutsideRoundedBorder(DeckersPalette.sectionBorder(DeckersPalette.YELLOW), 4, 12, new Insets(12, 22, 12, 22)));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setPreferredSize(new Dimension(150, 56));
        return button;
    }

    private void loadConfiguredItemTypeLauncher() {
        UiTaskRunner.submit(this, "make-sale.item-type-launcher", () -> {
            var settings = CompanyCustomizationManager.loadItemTypeQuickPickSettings();
            var catalog = InventoryCatalogCache.warmIfNeeded().get();
            return new ItemTypeLauncherData(settings, catalog.products());
        }, this::showConfiguredItemTypeLauncher, failure -> {
            itemTypeLauncher.setVisible(false);
            itemTypeLauncher.getParent().revalidate();
        });
    }

    private void showConfiguredItemTypeLauncher(ItemTypeLauncherData data) {
        Map<Integer,CompanyCustomizationManager.ItemTypeOption> options = new java.util.HashMap<>();
        for (var option : data.settings().availableItemTypes()) options.put(option.itemTypeId(), option);
        Map<Integer,java.util.List<LanApiClient.CatalogProduct>> products = data.products().stream().filter(p->itemAccess.product(p.productId()))
                .filter(product -> product.itemTypeId() != null)
                .collect(java.util.stream.Collectors.groupingBy(LanApiClient.CatalogProduct::itemTypeId));
        JPanel buttons = new JPanel();
        buttons.setOpaque(true);
        buttons.setBackground(DeckersPalette.sectionFill(DeckersPalette.ORANGE));
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.Y_AXIS));
        int buttonIndex = 0;
        for (Integer id : data.settings().selectedItemTypeIds()) {
            var option = options.get(id); var matching = products.get(id);
            if (option == null || matching == null || matching.isEmpty()) continue;
            JButton button = createLauncherItemTypeButton(option.name(), matching.size(), buttonIndex++);
            boolean separateBySize = data.settings().separateBySizeItemTypeIds().contains(id);
            boolean showPhotos = data.settings().showPhotosItemTypeIds().contains(id);
            button.addActionListener(e -> showConfiguredItemTypeProducts(option, matching, separateBySize, showPhotos));
            buttons.add(button); buttons.add(Box.createVerticalStrut(8));
        }
        itemTypeLauncher.removeAll();
        if (buttons.getComponentCount() == 0) {
            itemTypeLauncher.setVisible(false);
        } else {
            JScrollPane scroll = new JScrollPane(buttons);
            scroll.setBorder(BorderFactory.createLineBorder(DeckersPalette.ORANGE, 2));
            scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.getVerticalScrollBar().setUnitIncrement(24);
            scroll.getViewport().setBackground(DeckersPalette.sectionFill(DeckersPalette.ORANGE));
            itemTypeLauncher.add(scroll, BorderLayout.CENTER);
            itemTypeLauncher.setVisible(true);
        }
        itemTypeLauncher.getParent().revalidate(); itemTypeLauncher.getParent().repaint();
    }

    private JButton createLauncherItemTypeButton(String name, int count, int index) {
        JButton button = createQuickPickTypeButton(name, count);
        Color accent = ITEM_TYPE_BUTTON_ACCENTS[Math.floorMod(index, ITEM_TYPE_BUTTON_ACCENTS.length)];
        button.setBackground(DeckersPalette.tilePressed(accent));
        button.setBorder(new OutsideRoundedBorder(accent, 4, 14, new Insets(5, 12, 5, 12)));
        button.setAlignmentX(Component.CENTER_ALIGNMENT);
        button.setMaximumSize(new Dimension(210, 52));
        button.setPreferredSize(new Dimension(210, 52));
        return button;
    }

    private void showConfiguredItemTypeProducts(CompanyCustomizationManager.ItemTypeOption option,
                                                java.util.List<LanApiClient.CatalogProduct> products,
                                                boolean separateBySize,boolean showPhotos) {
        JDialog dialog = new JDialog(this, option.name(), true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setMinimumSize(new Dimension(560, 420)); dialog.setSize(820, 620); dialog.setLocationRelativeTo(this);
        JPanel content = new JPanel(new BorderLayout(12,12));
        content.setBackground(DeckersPalette.background()); content.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));
        JLabel heading = new JLabel(option.toString()); heading.setFont(new Font("SansSerif",Font.BOLD,22));
        heading.setForeground(DeckersPalette.text()); content.add(heading,BorderLayout.NORTH);
        JPanel center=new JPanel(new BorderLayout());center.setOpaque(false);content.add(center,BorderLayout.CENTER);
        QuickPickPhotoPreview photoPreview=showPhotos?new QuickPickPhotoPreview(dialog):null;
        if(separateBySize) showConfiguredItemTypeSizes(center,heading,option,products,showPhotos,photoPreview);
        else showConfiguredItemTypeSizeProducts(center,heading,option,products,null,showPhotos,photoPreview);
        JButton done=createActionUtilityButton("Done"); done.addActionListener(e->dialog.dispose());
        JPanel footer=new JPanel(new FlowLayout(FlowLayout.RIGHT,0,0));footer.setOpaque(false);footer.add(done);content.add(footer,BorderLayout.SOUTH);
        dialog.setContentPane(content); dialog.setVisible(true);
    }

    private void showConfiguredItemTypeSizes(JPanel center,JLabel heading,
                                             CompanyCustomizationManager.ItemTypeOption option,
                                             java.util.List<LanApiClient.CatalogProduct> products,
                                             boolean showPhotos,QuickPickPhotoPreview photoPreview) {
        heading.setText(option.toString() + " — Choose Size");
        center.removeAll();
        java.util.Map<String,java.util.List<LanApiClient.CatalogProduct>> sizes=products.stream()
                .collect(java.util.stream.Collectors.groupingBy(product -> quickPickSizeName(product.size()),
                        () -> new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER),
                        java.util.stream.Collectors.toList()));
        JPanel grid=createQuickPickGrid();
        sizes.forEach((size,matching) -> {
            JButton button=createQuickPickTypeButton(size,matching.size());
            button.addActionListener(e -> showConfiguredItemTypeSizeProducts(center,heading,option,products,size,showPhotos,photoPreview));
            grid.add(button);
        });
        center.add(createQuickPickScrollPane(grid),BorderLayout.CENTER);
        center.revalidate();center.repaint();
    }

    private void showConfiguredItemTypeSizeProducts(JPanel center,JLabel heading,
                                                    CompanyCustomizationManager.ItemTypeOption option,
                                                    java.util.List<LanApiClient.CatalogProduct> products,String selectedSize,
                                                    boolean showPhotos,QuickPickPhotoPreview photoPreview) {
        heading.setText(selectedSize==null?option.toString():option.toString()+" — "+selectedSize);
        center.removeAll();
        JPanel grid=createQuickPickGrid();
        java.util.List<LanApiClient.CatalogProduct> matching=products.stream().filter(product -> selectedSize==null
                || selectedSize.equalsIgnoreCase(quickPickSizeName(product.size())))
                .toList();
        if(showPhotos) addPhotoQuickPickCards(grid,center,heading,option,matching,products,selectedSize,photoPreview);
        else matching.forEach(product -> grid.add(createServiceQuickPickButton(product)));
        if(selectedSize!=null) {
            JButton back=createActionUtilityButton("Back to Sizes");
            back.addActionListener(e -> showConfiguredItemTypeSizes(center,heading,option,products,showPhotos,photoPreview));
            JPanel navigation=new JPanel(new FlowLayout(FlowLayout.LEFT,0,0));navigation.setOpaque(false);
            navigation.setBorder(BorderFactory.createEmptyBorder(0,0,10,0));navigation.add(back);
            center.add(navigation,BorderLayout.NORTH);
        }
        center.add(createQuickPickScrollPane(grid),BorderLayout.CENTER);
        center.revalidate();center.repaint();
    }

    static String quickPickSizeName(String size) {
        return size==null||size.isBlank()?"No Size":size.trim();
    }

    private void addPhotoQuickPickCards(JPanel grid,JPanel center,JLabel heading,
                                        CompanyCustomizationManager.ItemTypeOption option,
                                        java.util.List<LanApiClient.CatalogProduct> matching,
                                        java.util.List<LanApiClient.CatalogProduct> allProducts,
                                        String selectedSize,QuickPickPhotoPreview preview) {
        java.util.Map<String,java.util.List<LanApiClient.CatalogProduct>> groups=new java.util.LinkedHashMap<>();
        for(var product:matching) {
            groups.computeIfAbsent(quickPickPhotoGroupKey(product),ignored->new java.util.ArrayList<>()).add(product);
        }
        for(var members:groups.values()) {
            var first=members.get(0);
            if(members.size()>1) {
                String groupName=first.variant()==null?first.name():first.variant().groupName();
                JButton card=createPhotoQuickPickCard(first.imageUrl(),groupName,
                        members.size()+" variants · Choose variant",preview);
                card.addActionListener(e -> showPhotoQuickPickVariants(center,heading,option,members,
                        allProducts,selectedSize,preview));
                grid.add(card);
            } else {
                grid.add(createPhotoQuickPickProductCard(first,preview));
            }
        }
    }

    private void showPhotoQuickPickVariants(JPanel center,JLabel heading,
                                            CompanyCustomizationManager.ItemTypeOption option,
                                            java.util.List<LanApiClient.CatalogProduct> members,
                                            java.util.List<LanApiClient.CatalogProduct> allProducts,
                                            String selectedSize,QuickPickPhotoPreview preview) {
        String groupName=members.get(0).variant()==null?members.get(0).name():members.get(0).variant().groupName();
        heading.setText(groupName+" — Choose Variant");
        center.removeAll();
        JButton back=createActionUtilityButton("Back to Items");
        back.addActionListener(e -> showConfiguredItemTypeSizeProducts(center,heading,option,allProducts,selectedSize,true,preview));
        JPanel navigation=new JPanel(new FlowLayout(FlowLayout.LEFT,0,0));navigation.setOpaque(false);
        navigation.setBorder(BorderFactory.createEmptyBorder(0,0,10,0));navigation.add(back);
        center.add(navigation,BorderLayout.NORTH);
        JPanel grid=createQuickPickGrid();
        members.forEach(product -> grid.add(createPhotoQuickPickProductCard(product,preview)));
        center.add(createQuickPickScrollPane(grid),BorderLayout.CENTER);
        center.revalidate();center.repaint();
    }

    private JButton createPhotoQuickPickProductCard(LanApiClient.CatalogProduct product,QuickPickPhotoPreview preview) {
        String variantLabel=quickPickVariantLabel(product);
        String name=(variantLabel.isBlank()?product.name():variantLabel+" · "+product.name());
        String subtitle=utils.CurrencyFormatter.format(product.price())+" · Add to cart";
        JButton card=createPhotoQuickPickCard(product.imageUrl(),name,subtitle,preview);
        card.addActionListener(e -> {
            card.setEnabled(false);
            addCatalogProductToCart(product,1);
            card.setText(photoQuickPickText(name,"Added"));
            javax.swing.Timer timer=new javax.swing.Timer(550,ignored -> {
                card.setText(photoQuickPickText(name,subtitle));card.setEnabled(true);
            });
            timer.setRepeats(false);timer.start();
        });
        return card;
    }

    static String quickPickPhotoGroupKey(LanApiClient.CatalogProduct product) {
        String groupId=product.variant()==null?null:product.variant().groupId();
        return groupId==null||groupId.isBlank()?"item:"+product.productId():"group:"+groupId;
    }

    static String quickPickVariantLabel(LanApiClient.CatalogProduct product) {
        if(product.variant()!=null&&product.variant().optionNames()!=null&&product.variant().options()!=null) {
            String label=product.variant().label();
            if(label!=null&&!label.isBlank())return label.trim();
        }
        return product.color()==null?"":product.color().trim();
    }

    private JButton createPhotoQuickPickCard(String imageUrl,String name,String detail,QuickPickPhotoPreview preview) {
        JButton button=new RoundedFillButton(photoQuickPickText(name,detail));
        button.setFont(new Font("SansSerif",Font.BOLD,15));
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tileFill(DeckersPalette.LIME));
        button.setOpaque(false);button.setContentAreaFilled(false);button.setFocusPainted(false);
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setBorder(new OutsideRoundedBorder(DeckersPalette.sectionBorder(DeckersPalette.LIME),4,14,new Insets(12,8,12,8)));
        button.setHorizontalTextPosition(SwingConstants.CENTER);
        button.setVerticalTextPosition(SwingConstants.BOTTOM);
        button.setPreferredSize(new Dimension(220,210));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setToolTipText(imageUrl==null||imageUrl.isBlank()?"No product photo — check the name and color":"Hover to enlarge the photo");
        if(imageUrl!=null&&!imageUrl.isBlank()) {
            new SwingWorker<ImageIcon,Void>() {
                @Override protected ImageIcon doInBackground() { return quickPickImage(imageUrl,170,125); }
                @Override protected void done() {
                    try {
                        ImageIcon icon=get();
                        if(icon==null)button.setText(photoQuickPickText(name,detail+" · Photo unavailable"));
                        else button.setIcon(icon);
                    } catch(Exception ignored) { button.setText(photoQuickPickText(name,detail+" · Photo unavailable")); }
                }
            }.execute();
            if(preview!=null)preview.attach(button,imageUrl,name);
        } else button.setText(photoQuickPickText(name,detail+" · No photo"));
        return button;
    }

    private String photoQuickPickText(String name,String detail) {
        return "<html><center>"+escapeHtml(name)+"<br><font size='3'>"+escapeHtml(detail)+"</font></center></html>";
    }

    private static ImageIcon quickPickImage(String url,int maxWidth,int maxHeight) {
        Image source=ImageCacheManager.loadImage(url);
        if(source==null||source.getWidth(null)<=0||source.getHeight(null)<=0)return null;
        double scale=Math.min((double)maxWidth/source.getWidth(null),(double)maxHeight/source.getHeight(null));
        return new ImageIcon(source.getScaledInstance(Math.max(1,(int)Math.round(source.getWidth(null)*scale)),
                Math.max(1,(int)Math.round(source.getHeight(null)*scale)),Image.SCALE_SMOOTH));
    }

    private static final class QuickPickPhotoPreview {
        private final JWindow window;
        private final JLabel image=new JLabel("",SwingConstants.CENTER);
        private javax.swing.Timer timer;
        private SwingWorker<ImageIcon,Void> worker;
        private long generation;

        QuickPickPhotoPreview(JDialog owner) {
            window=new JWindow(owner);window.setFocusableWindowState(false);
            image.setPreferredSize(new Dimension(520,520));image.setOpaque(true);
            image.setBackground(DeckersPalette.surface());
            image.setForeground(DeckersPalette.text());
            image.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(DeckersPalette.sectionBorder(DeckersPalette.LIME),2),
                    BorderFactory.createEmptyBorder(10,10,10,10)));
            window.setContentPane(image);
            owner.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override public void windowClosed(java.awt.event.WindowEvent e) { hide();window.dispose(); }
            });
        }

        void attach(JButton button,String url,String label) {
            button.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseEntered(java.awt.event.MouseEvent e) {
                    hide();long expected=generation;
                    timer=new javax.swing.Timer(250,ignored -> {
                        if(!button.isShowing()||expected!=generation)return;
                        Point anchor=button.getLocationOnScreen();
                        worker=new SwingWorker<>() {
                            @Override protected ImageIcon doInBackground() { return quickPickImage(url,500,500); }
                            @Override protected void done() {
                                if(expected!=generation||!button.isShowing())return;
                                try { image.setIcon(get()); } catch(Exception ignored) { image.setIcon(null); }
                                image.setText(image.getIcon()==null?"Photo unavailable — "+label:"");
                                window.pack();
                                Rectangle screen=button.getGraphicsConfiguration().getBounds();
                                int right=anchor.x+button.getWidth()+12;
                                int left=anchor.x-window.getWidth()-12;
                                int x=right+window.getWidth()<=screen.x+screen.width?right
                                        :left>=screen.x?left:Math.max(screen.x,screen.x+screen.width-window.getWidth());
                                int y=Math.max(screen.y,Math.min(anchor.y,screen.y+screen.height-window.getHeight()));
                                window.setLocation(Math.max(screen.x,x),y);window.setVisible(true);
                            }
                        };worker.execute();
                    });timer.setRepeats(false);timer.start();
                }
                @Override public void mouseExited(java.awt.event.MouseEvent e) { hide(); }
            });
        }

        private void hide() {
            generation++;
            if(timer!=null)timer.stop();
            if(worker!=null)worker.cancel(true);
            window.setVisible(false);
        }
    }

    private record ItemTypeLauncherData(CompanyCustomizationManager.ItemTypeQuickPickSettings settings,
                                        java.util.List<LanApiClient.CatalogProduct> products) { }

    private void showServiceQuickPick() {
        if (SessionManager.getCurrentLocationId() == null) {
            JOptionPane.showMessageDialog(this, "No store is selected for this session.");
            return;
        }

        JDialog dialog = new JDialog(this, "Quick Pick Items", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setMinimumSize(new Dimension(560, 420));
        dialog.setSize(820, 620);
        dialog.setLocationRelativeTo(this);

        JPanel content = new JPanel(new BorderLayout(12, 12));
        content.setBackground(DeckersPalette.background());
        content.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        JLabel heading = new JLabel("Quick Pick Item Types");
        heading.setFont(new Font("SansSerif", Font.BOLD, 22));
        heading.setForeground(DeckersPalette.text());
        heading.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);
        content.add(heading, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout());
        center.setOpaque(false);
        content.add(center, BorderLayout.CENTER);

        JButton doneButton = createActionUtilityButton("Done");
        doneButton.addActionListener(e -> dialog.dispose());
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        footer.setOpaque(false);
        footer.add(doneButton);
        content.add(footer, BorderLayout.SOUTH);

        dialog.setContentPane(content);
        loadServiceQuickPickItems(dialog, center, heading);
        dialog.setVisible(true);
    }

    private void loadServiceQuickPickItems(JDialog dialog, JPanel center, JLabel heading) {
        var cached = InventoryCatalogCache.current();
        if (cached.isPresent()) {
            showServiceQuickPickGroups(center, heading, serviceQuickPickProducts(cached.get()));
            return;
        }
        center.removeAll();
        JLabel loading = new JLabel("Loading service items...", SwingConstants.CENTER);
        loading.setFont(new Font("SansSerif", Font.PLAIN, 16));
        loading.setForeground(DeckersPalette.muted());
        center.add(loading, BorderLayout.CENTER);
        center.revalidate();
        center.repaint();

        UiTaskRunner.submit(dialog, "make-sale.quick-pick-services",
                () -> serviceQuickPickProducts(InventoryCatalogCache.warmIfNeeded().get()),
                products -> {
                    if (!dialog.isDisplayable()) return;
                    showServiceQuickPickGroups(center, heading, products);
                },
                failure -> {
                    if (!dialog.isDisplayable()) return;
                    showServiceQuickPickError(dialog, center, heading, failure);
                });
    }

    private java.util.List<LanApiClient.CatalogProduct> serviceQuickPickProducts(InventoryCatalogCache.Snapshot snapshot) {
        return snapshot.products().stream().filter(p->itemAccess.product(p.productId()))
                .filter(product -> "SERVICE".equalsIgnoreCase(product.productType()))
                .toList();
    }

    private void showServiceQuickPickGroups(JPanel center, JLabel heading,
                                            java.util.List<LanApiClient.CatalogProduct> products) {
        heading.setText("Quick Pick Item Types");
        java.util.Map<String, java.util.List<LanApiClient.CatalogProduct>> groups = products.stream()
                .collect(java.util.stream.Collectors.groupingBy(this::quickPickItemTypeName,
                        java.util.TreeMap::new, java.util.stream.Collectors.toList()));
        center.removeAll();
        if (groups.isEmpty()) {
            showServiceQuickPickItems(center, heading, products, null);
            return;
        }

        JPanel grid = createQuickPickGrid();
        groups.forEach((itemType, items) -> {
            JButton button = createQuickPickTypeButton(itemType, items.size());
            button.addActionListener(e -> showServiceQuickPickItems(center, heading, products, itemType));
            grid.add(button);
        });
        center.add(createQuickPickScrollPane(grid), BorderLayout.CENTER);
        center.revalidate();
        center.repaint();
    }

    private String quickPickItemTypeName(LanApiClient.CatalogProduct product) {
        String itemType = product.itemTypeName();
        return itemType == null || itemType.isBlank() ? "Other" : itemType.trim();
    }

    private void showServiceQuickPickItems(JPanel center,
                                           JLabel heading,
                                           java.util.List<LanApiClient.CatalogProduct> allProducts,
                                           String selectedItemType) {
        java.util.List<LanApiClient.CatalogProduct> products = selectedItemType == null ? allProducts
                : allProducts.stream().filter(product -> selectedItemType.equals(quickPickItemTypeName(product))).toList();
        heading.setText(selectedItemType == null ? "Quick Pick Items" : selectedItemType);
        center.removeAll();
        if (products.isEmpty()) {
            JLabel empty = new JLabel("No service items are available for this store.", SwingConstants.CENTER);
            empty.setFont(new Font("SansSerif", Font.PLAIN, 16));
            empty.setForeground(DeckersPalette.muted());
            center.add(empty, BorderLayout.CENTER);
        } else {
            JPanel grid = createQuickPickGrid();
            for (LanApiClient.CatalogProduct product : products) {
                grid.add(createServiceQuickPickButton(product));
            }
            if (selectedItemType != null) {
                JButton back = createActionUtilityButton("Back to Item Types");
                back.addActionListener(e -> showServiceQuickPickGroups(center, heading, allProducts));
                JPanel navigation = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
                navigation.setOpaque(false);
                navigation.setBorder(BorderFactory.createEmptyBorder(0, 0, 10, 0));
                navigation.add(back);
                center.add(navigation, BorderLayout.NORTH);
            }
            center.add(createQuickPickScrollPane(grid), BorderLayout.CENTER);
        }
        center.revalidate();
        center.repaint();
    }

    private JPanel createQuickPickGrid() {
        JPanel grid = new JPanel(new GridLayout(0, 3, 12, 12));
        grid.setBackground(DeckersPalette.background());
        grid.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        return grid;
    }

    private JScrollPane createQuickPickScrollPane(JPanel grid) {
        JScrollPane scrollPane = new JScrollPane(grid);
        scrollPane.setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
        scrollPane.getVerticalScrollBar().setUnitIncrement(24);
        scrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.getViewport().setBackground(DeckersPalette.background());
        scrollPane.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent event) {
                int columns = Math.max(1, scrollPane.getViewport().getWidth() / 230);
                GridLayout layout = (GridLayout) grid.getLayout();
                if (layout.getColumns() != columns) {
                    layout.setColumns(columns);
                    grid.revalidate();
                }
            }
        });
        return scrollPane;
    }

    private JButton createQuickPickTypeButton(String itemType, int itemCount) {
        JButton button = new RoundedFillButton("<html><center>" + escapeHtml(itemType)
                + "<br><font size='3'>" + itemCount + (itemCount == 1 ? " item" : " items")
                + "</font></center></html>");
        button.setFont(new Font("SansSerif", Font.BOLD, 17));
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tileFill(DeckersPalette.YELLOW));
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setFocusPainted(false);
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setBorder(new OutsideRoundedBorder(DeckersPalette.sectionBorder(DeckersPalette.YELLOW),
                4, 14, new Insets(16, 12, 16, 12)));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setPreferredSize(new Dimension(210, 104));
        button.setToolTipText("Show " + itemType + " items");
        return button;
    }

    private JButton createServiceQuickPickButton(LanApiClient.CatalogProduct product) {
        String displayName = displayNameWithSize(product.name(), product.size());
        String normalText = quickPickButtonText(displayName, product.price(), false);
        JButton button = new RoundedFillButton(normalText);
        button.setFont(new Font("SansSerif", Font.BOLD, 16));
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tileFill(DeckersPalette.LIME));
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setFocusPainted(false);
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setBorder(new OutsideRoundedBorder(DeckersPalette.sectionBorder(DeckersPalette.LIME),
                4, 14, new Insets(16, 12, 16, 12)));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setPreferredSize(new Dimension(210, 104));
        button.setToolTipText("Add one " + displayName);
        button.addActionListener(e -> {
            button.setEnabled(false);
            addCatalogProductToCart(product, 1);
            button.setText(quickPickButtonText(displayName, product.price(), true));
            javax.swing.Timer confirmationTimer = new javax.swing.Timer(450, ignored -> {
                button.setText(normalText);
                button.setEnabled(true);
            });
            confirmationTimer.setRepeats(false);
            confirmationTimer.start();
        });
        return button;
    }

    private String quickPickButtonText(String name, BigDecimal price, boolean added) {
        String status = added ? "<br><font size='3'>Added</font>" : "";
        return "<html><center>" + escapeHtml(name) + "<br><font size='4'>"
                + escapeHtml(utils.CurrencyFormatter.format(price)) + "</font>" + status + "</center></html>";
    }

    private String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private void showServiceQuickPickError(JDialog dialog, JPanel center, JLabel heading, Throwable failure) {
        center.removeAll();
        JPanel errorPanel = new JPanel();
        errorPanel.setOpaque(false);
        errorPanel.setLayout(new BoxLayout(errorPanel, BoxLayout.Y_AXIS));
        JLabel message = new JLabel("Unable to load service items: "
                + (failure.getMessage() == null ? "Unknown error" : failure.getMessage()),
                SwingConstants.CENTER);
        message.setAlignmentX(Component.CENTER_ALIGNMENT);
        message.setForeground(DeckersPalette.text());
        JButton retry = createActionUtilityButton("Retry");
        retry.setAlignmentX(Component.CENTER_ALIGNMENT);
        retry.addActionListener(e -> loadServiceQuickPickItems(dialog, center, heading));
        errorPanel.add(Box.createVerticalGlue());
        errorPanel.add(message);
        errorPanel.add(Box.createVerticalStrut(14));
        errorPanel.add(retry);
        errorPanel.add(Box.createVerticalGlue());
        center.add(errorPanel, BorderLayout.CENTER);
        center.revalidate();
        center.repaint();
    }

    private JButton createProductDropdownButton() {
        // Green arrow section on the product search field: width, height, fill, text, and border live here.
        JButton button = new JButton("▼");
        button.setFont(new Font("SansSerif", Font.BOLD, 11));
        button.setForeground(DeckersPalette.text());
        button.setBackground(DeckersPalette.tilePressed(DeckersPalette.LIME));
        button.setOpaque(true);
        button.setContentAreaFilled(true);
        button.setFocusPainted(false);
        button.setBorder(BorderFactory.createLineBorder(DeckersPalette.sectionBorder(DeckersPalette.LIME)));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        Dimension size = new Dimension(38, SEARCH_CONTROL_HEIGHT);
        button.setPreferredSize(size);
        button.setMinimumSize(size);
        button.setMaximumSize(size);
        button.setToolTipText("Show product list");
        return button;
    }

    private JLabel createMetaLabel(String text) {
        return DeckersSwing.metaLabel(text);
    }

    private JLabel createTotalLabel(String text, boolean prominent) {
        // Totals row label sizes and colors are controlled here.
        return DeckersSwing.totalLabel(text, prominent);
    }

    private void setFixedControlHeight(JComponent component, int width) {
        // Shared control sizing for search fields, dropdowns, payment combo replacements, and discount input.
        int controlWidth = Math.max(width, 0);
        Dimension preferred = new Dimension(controlWidth, SEARCH_CONTROL_HEIGHT);
        Dimension minimum = new Dimension(controlWidth, SEARCH_CONTROL_HEIGHT);
        Dimension maximum = new Dimension(controlWidth == 0 ? Integer.MAX_VALUE : controlWidth, SEARCH_CONTROL_HEIGHT);
        component.setPreferredSize(preferred);
        component.setMinimumSize(minimum);
        component.setMaximumSize(maximum);
    }

    private static class CustomerAccountRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            label.setFont(new Font("SansSerif", Font.PLAIN, 14));
            label.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
            label.setForeground(isSelected ? DeckersPalette.text() : DeckersPalette.text());
            label.setBackground(isSelected ? DeckersPalette.tileHover(DeckersPalette.MAGENTA) : DeckersPalette.fieldBackground());
            if (value == null) {
                label.setText("");
            }
            if (index == -1) {
                label.setPreferredSize(new Dimension(label.getPreferredSize().width, SEARCH_CONTROL_HEIGHT - 2));
            }
            return label;
        }
    }

    private static class RoundedFillButton extends JButton {
        private RoundedFillButton(String text) {
            super(text);
            putClientProperty("SmartStock.customPaintedButton", Boolean.TRUE);
            setOpaque(false);
            setContentAreaFilled(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            // Paints a rounded fill before Swing draws the button text.
            paintRoundedButtonFill(this, graphics);
            setContentAreaFilled(false);
            super.paintComponent(graphics);
        }
    }

    private static class RoundedFillToggleButton extends JToggleButton {
        private RoundedFillToggleButton(String text) {
            super(text);
            putClientProperty("SmartStock.customPaintedButton", Boolean.TRUE);
            setOpaque(false);
            setContentAreaFilled(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            // Paints a rounded fill before Swing draws the toggle button text.
            paintRoundedButtonFill(this, graphics);
            setContentAreaFilled(false);
            super.paintComponent(graphics);
        }
    }

    private static void paintRoundedButtonFill(AbstractButton button, Graphics graphics) {
        int strokeWidth = 0;
        int radius = 12;
        if (button.getBorder() instanceof OutsideRoundedBorder roundedBorder) {
            strokeWidth = roundedBorder.getThickness();
            radius = roundedBorder.getRadius();
        }

        int inset = Math.max(strokeWidth - 1, 1);
        int arc = Math.max(radius - strokeWidth, 4);
        int width = Math.max(0, button.getWidth() - (inset * 2) - 1);
        int height = Math.max(0, button.getHeight() - (inset * 2) - 1);

        Graphics2D g2 = (Graphics2D) graphics.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(button.getBackground());
        g2.fillRoundRect(inset, inset, width, height, arc, arc);
        g2.dispose();
    }

    private static class OutsideRoundedBorder extends AbstractBorder {
        // Reusable thick rounded border. Padding controls the content inset; thickness/radius control the outline.
        private final Color color;
        private final int thickness;
        private final int radius;
        private final Insets padding;

        private OutsideRoundedBorder(Color color, int thickness, int radius, Insets padding) {
            this.color = color;
            this.thickness = thickness;
            this.radius = radius;
            this.padding = padding;
        }

        private int getThickness() {
            return thickness;
        }

        private int getRadius() {
            return radius;
        }

        @Override
        public void paintBorder(Component component, Graphics graphics, int x, int y, int width, int height) {
            Graphics2D g2 = (Graphics2D) graphics.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int inset = Math.max(thickness / 2, 1);
            g2.setColor(color);
            g2.setStroke(new BasicStroke(thickness));
            g2.drawRoundRect(
                    x + inset,
                    y + inset,
                    width - (inset * 2) - 1,
                    height - (inset * 2) - 1,
                    radius,
                    radius
            );
            g2.dispose();
        }

        @Override
        public Insets getBorderInsets(Component component) {
            return getBorderInsets(component, new Insets(0, 0, 0, 0));
        }

        @Override
        public Insets getBorderInsets(Component component, Insets insets) {
            insets.top = padding.top;
            insets.left = padding.left;
            insets.bottom = padding.bottom;
            insets.right = padding.right;
            return insets;
        }
    }

    private JPanel buildLabeledControl(String label, JComponent control) {
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setOpaque(false);
        JLabel title = new JLabel(label);
        title.setFont(new Font("SansSerif", Font.BOLD, 11));
        title.setForeground(DeckersPalette.muted());
        title.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);
        panel.add(title, BorderLayout.NORTH);
        panel.add(control, BorderLayout.CENTER);
        return panel;
    }

    private void loadCompanyBranding() {
        if (companyNameLabel == null || companyLogoLabel == null) {
            return;
        }

        updateSalesGreeting();
        loadBrandingAssets();
    }

    private void loadBrandingAssets() {
        UiTaskRunner.submit(this, "make-sale.branding", () -> {
            ImageIcon deckers = DeckersLogoManager.loadDeckersLogoIcon(getClass());
            ImageIcon smartStock = DeckersLogoManager.loadSmartStockLogoIcon(getClass());
            ImageIcon scaledDeckers = deckers == null || deckers.getIconWidth() <= 0 ? null
                    : new ImageIcon(DeckersLogoManager.scaleToFit(deckers.getImage(), 300, 96));
            ImageIcon scaledSmartStock = smartStock == null || smartStock.getIconWidth() <= 0 ? null
                    : new ImageIcon(DeckersLogoManager.scaleToFit(smartStock.getImage(), 196, 88));
            return new BrandingAssets(scaledDeckers, scaledSmartStock);
        }, assets -> {
            applyDeckersCompanyLogo(assets.deckers());
            applySmartStockAppLogo(assets.smartStock());
        }, ignored -> {
            applyDeckersCompanyLogo(null);
            applySmartStockAppLogo(null);
        });
    }

    private void updateSalesGreeting() {
        if (companyNameLabel == null || screenTitleLabel == null) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(StoreTimeZoneHelper.getStoreZone());
        int hour = now.getHour();
        int variant = (now.getMinute() / 10) % 3;
        if (hour < 5) {
            companyNameLabel.setText("Late Shift Sales");
            screenTitleLabel.setText(variant == 0
                    ? "Keep checkout smooth and every order accurate."
                    : variant == 1
                    ? "Quiet hours, clean totals, steady sales."
                    : "One more careful sale at a time.");
        } else if (hour < 12) {
            companyNameLabel.setText(variant == 2 ? "Morning Momentum" : "Good Morning");
            screenTitleLabel.setText(variant == 0
                    ? "Start strong and make the first sales count."
                    : variant == 1
                    ? "Coffee loaded, scanner ready."
                    : "Fresh day, fresh carts, fresh wins.");
        } else if (hour == 12) {
            companyNameLabel.setText(variant == 0
                    ? "What's for Lunch? 🍽"
                    : variant == 1
                    ? "Lunch Time Already? 🥪"
                    : "Ready for Lunch? ☀");
            screenTitleLabel.setText(variant == 0
                    ? "Serve the lunch rush, then enjoy yours."
                    : variant == 1
                    ? "Great service first, good lunch after."
                    : "Smooth scans, happy customers, well-earned lunch.");
        } else if (hour < 15) {
            companyNameLabel.setText(variant == 1 ? "Midday Hustle" : "Midday Momentum");
            screenTitleLabel.setText(variant == 0
                    ? "Keep the line moving and the basket growing."
                    : variant == 1
                    ? "Halfway there, sales still count double in spirit."
                    : "A smooth checkout keeps the day on track.");
        } else if (hour == 16) {
            companyNameLabel.setText("Waiting for 5 PM?");
            screenTitleLabel.setText(variant == 0
                    ? "One strong final hour can still move the needle."
                    : variant == 1
                    ? "Close time is calling, but the register is too."
                    : "Finish clean, finish sharp, finish smiling.");
        } else if (hour < 18) {
            companyNameLabel.setText(variant == 2 ? "Final Stretch" : "Good Afternoon");
            screenTitleLabel.setText(variant == 0
                    ? "Finish the day strong with confident service."
                    : variant == 1
                    ? "Last stretch, best service."
                    : "Every checkout is one more good impression.");
        } else {
            companyNameLabel.setText(variant == 1 ? "Evening Sales" : "Good Evening");
            screenTitleLabel.setText(variant == 0
                    ? "Close out sales with care and a great final impression."
                    : variant == 1
                    ? "Evening pace, steady hands, clean totals."
                    : "Make the last carts feel like the first.");
        }
    }

    private void applyDeckersCompanyLogo(ImageIcon deckersLogoIcon) {
        if (deckersLogoIcon != null && deckersLogoIcon.getIconWidth() > 0) {
            companyLogoLabel.setText("");
            companyLogoLabel.setIcon(deckersLogoIcon);
            return;
        }

        companyLogoLabel.setIcon(null);
        companyLogoLabel.setText("Deckers");
        companyLogoLabel.setFont(new Font("SansSerif", Font.BOLD, 26));
    }

    private void applySmartStockAppLogo(ImageIcon centerLogoIcon) {
        if (appLogoLabel == null) {
            return;
        }
        if (centerLogoIcon != null && centerLogoIcon.getIconWidth() > 0) {
            appLogoLabel.setText("");
            appLogoLabel.setIcon(centerLogoIcon);
            return;
        }

        appLogoLabel.setIcon(null);
        appLogoLabel.setText("SmartStock");
    }

    private record BrandingAssets(ImageIcon deckers, ImageIcon smartStock) { }

    private void refreshPermissionButtons() {
        if (newItemBtn != null) {
            newItemBtn.setEnabled(PermissionManager.hasPermission("NEW_ITEM"));
        }
        if (editItemBtn != null) {
            editItemBtn.setEnabled(PermissionManager.hasPermission("EDIT_ITEM"));
        }
        if (storeStockBtn != null) {
            storeStockBtn.setEnabled(PermissionManager.hasPermission("VIEW_INVENTORY")
                    && PermissionManager.hasPermission("VIEW_MULTI_STORE_STOCK"));
        }
        if(addMiscItemBtn!=null){
            boolean allowed=PermissionManager.hasPermission(ADD_MISC_SALE_ITEM_PERMISSION);
            addMiscItemBtn.setVisible(allowed);addMiscItemBtn.setEnabled(allowed);
        }
	        if (discountPercentField != null) {
                discountPercentField.setEnabled(true);
                discountPercentField.setToolTipText(canApplySaleDiscount()
                        ? null
                        : "A manager approval is required to apply a sale discount.");
	        }
	    }

    private boolean canApplySaleDiscount() {
        return PermissionManager.hasPermission(APPLY_SALE_DISCOUNT_PERMISSION);
    }

    private boolean canChangeSaleItemPrice() {
        return PermissionManager.hasPermission(CHANGE_SALE_ITEM_PRICE_PERMISSION);
    }

    private boolean canOverrideSaleDiscount() {
        return PermissionManager.hasPermission(SALE_DISCOUNT_OVERRIDE_PERMISSION);
    }

    private DefaultCellEditor createApprovalAwareCartEditor(int column) {
        return new DefaultCellEditor(new JTextField()) {
            @Override
            public boolean isCellEditable(EventObject event) {
                if (!super.isCellEditable(event)) {
                    return false;
                }
                int row = cartTable == null ? -1 : cartTable.getSelectedRow();
                if (event instanceof java.awt.event.MouseEvent mouseEvent
                        && mouseEvent.getSource() == cartTable) {
                    row = cartTable.rowAtPoint(mouseEvent.getPoint());
                }
                if (row >= 0 && cartTable != null) {
                    row = cartTable.convertRowIndexToModel(row);
                }
                return authorizeCartValueEdit(row, column);
            }
        };
    }

    private boolean authorizeCartValueEdit(int row, int column) {
        if (row < 0 || row >= cartModel.getRowCount()) {
            return false;
        }
        if (column == CART_COL_PRICE && (isMiscRow(row) || canChangeSaleItemPrice())) {
            return true;
        }
        if (column == CART_COL_ITEM_DISCOUNT && canApplySaleDiscount()) {
            return true;
        }

        int productId = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
        if (productId <= 0) {
            return false;
        }
        String productName = String.valueOf(cartModel.getValueAt(row, CART_COL_NAME));
        String permission = column == CART_COL_PRICE
                ? CHANGE_SALE_ITEM_PRICE_PERMISSION : APPLY_SALE_DISCOUNT_PERMISSION;
        String action = column == CART_COL_PRICE ? "Price Override" : "Item Discount Override";
        String prompt = column == CART_COL_PRICE
                ? "Reason for price override on " + productName + ":"
                : "Reason for item discount on " + productName + ":";
        ManagerApprovalService.ApprovalResult approval = requestManagerApproval(
                permission, action, prompt);
        if (approval == null) {
            return false;
        }
        if (column == CART_COL_PRICE) {
            pendingPriceOverrideApprovals.put(productId, new PendingPriceApproval(null, approval));
            showOverrideStatus("Price override approved by: " + approval.approvedByName());
        } else {
            pendingItemDiscountApprovals.put(productId, new PendingDiscountApproval(null, approval));
            showOverrideStatus("Item discount approved by: " + approval.approvedByName());
        }
        return true;
    }

    private ManagerApprovalService.ApprovalResult requestManagerApproval(
            String permission, String action, String prompt) {
        if (transactionOverride != null && transactionOverride.permissions().contains(permission)) {
            return new ManagerApprovalService.ApprovalResult(0, transactionOverride.issuerName(),
                    transactionOverride.reason(), "REMOTE_OVERRIDE");
        }
        try {
            return ManagerApprovalService.requestApproval(this, permission, action, prompt);
        } catch (RuntimeException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(),
                    "Manager Approval", JOptionPane.ERROR_MESSAGE);
            return null;
        }
    }

    private void editRemoteOverride() {
        if (transactionOverride != null) {
            UUID id = transactionOverride.id();
            remoteOverrideButton.setEnabled(false);
            UiTaskRunner.submit(this, "sale.override.end", () -> {
                LanApiClient.endOverrideCode(id);
                return id;
            }, ended -> {
                clearRemoteEdits();
                resetOverrideCart();
            }, this::overrideError);
            return;
        }
        if (cartModel.getRowCount() == 0) {
            showOverrideStatus("Add an item before entering a code.");
            return;
        }
        String code = JOptionPane.showInputDialog(this, "Enter the code from Deckers.",
                "Enter Override Code", JOptionPane.PLAIN_MESSAGE);
        if (code == null || code.isBlank()) return;
        UUID draft = overrideDraft;
        remoteOverrideButton.setEnabled(false);
        UiTaskRunner.submit(this, "sale.override.attach",
                () -> LanApiClient.attachOverrideCode(code.trim(), "SALE", draft.toString()),
                grant -> {
                    if (!draft.equals(overrideDraft)) {
                        endOverrideInBackground(grant.id());
                        return;
                    }
                    transactionOverride = grant;
                    remoteOverrideButton.setText("End Override");
                    remoteOverrideButton.setEnabled(true);
                    remoteOverrideButton.setToolTipText("Active until " + java.time.format.DateTimeFormatter
                            .ofLocalizedTime(java.time.format.FormatStyle.SHORT)
                            .withZone(ui.helpers.StoreTimeZoneHelper.getStoreZone())
                            .format(Instant.parse(grant.activeUntil())));
                    showOverrideStatus("Override active · " + grant.issuerName());
                }, this::overrideError);
    }

    private void overrideError(Throwable failure) {
        remoteOverrideButton.setEnabled(true);
        JOptionPane.showMessageDialog(this, failure.getMessage(), "Override Code", JOptionPane.WARNING_MESSAGE);
    }

    private static boolean usesRemoteCode(ManagerApprovalService.ApprovalResult approval) {
        return "REMOTE_OVERRIDE".equals(approval.lanApprovalToken());
    }

    private void clearRemoteEdits() {
        updatingCart = true;
        try {
            for (int row = 0; row < cartModel.getRowCount(); row++) {
                int id = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
                var price = pendingPriceOverrideApprovals.get(id);
                var discount = pendingItemDiscountApprovals.get(id);
                if (price != null && usesRemoteCode(price.approval())) {
                    cartModel.setValueAt(cartModel.getValueAt(row, CART_COL_ORIGINAL_PRICE), row, CART_COL_PRICE);
                }
                if (discount != null && usesRemoteCode(discount.approval())) {
                    cartModel.setValueAt(BigDecimal.ZERO, row, CART_COL_ITEM_DISCOUNT);
                }
            }
            pendingPriceOverrideApprovals.values().removeIf(price -> usesRemoteCode(price.approval()));
            pendingItemDiscountApprovals.values().removeIf(discount -> usesRemoteCode(discount.approval()));
            if (pendingSaleDiscountApproval != null && usesRemoteCode(pendingSaleDiscountApproval.approval())) {
                pendingSaleDiscountApproval = null;
                lastAcceptedSaleDiscountText = "0";
                setDiscountFieldValue("0");
            }
        } finally {
            updatingCart = false;
        }
        updateLineTotals();
    }

    private void resetOverrideCart() {
        transactionOverride = null;
        overrideDraft = UUID.randomUUID();
        remoteOverrideButton.setText("Enter Override Code");
        remoteOverrideButton.setEnabled(true);
        remoteOverrideButton.setToolTipText(null);
        showOverrideStatus("No active override approvals");
    }

    private void leaveOverrideCart() {
        UUID grant = activeOverrideId();
        resetOverrideCart();
        if (grant != null) endOverrideInBackground(grant);
    }

    private static void endOverrideInBackground(UUID grant) {
        UiTaskRunner.supplyAsync(() -> {
            LanApiClient.endOverrideCode(grant);
            return null;
        });
    }

    private UUID activeOverrideId() {
        return transactionOverride == null ? null : transactionOverride.id();
    }

    private void showOverrideStatus(String message) {
        if (overrideStatusLabel != null) {
            overrideStatusLabel.setText(message);
        }
    }

    private void configureCartTableColumns() {
        if (cartTable == null || cartTable.getColumnModel().getColumnCount() < 12) {
            return;
        }

        TableColumnModel columnModel = cartTable.getColumnModel();

        int idWidth = fitColumnWidth(cartTable, CART_COL_ID, 45);
        int nameWidth = fitColumnWidth(cartTable, CART_COL_NAME, 120);
        int sizeWidth = fitColumnWidth(cartTable, CART_COL_SIZE, 130);
        int skuWidth = fitColumnWidth(cartTable, CART_COL_SKU, 100);
        int priceWidth = fitColumnWidth(cartTable, CART_COL_PRICE, 75);
        int qtyWidth = fitColumnWidth(cartTable, CART_COL_QTY, 55);
        int itemDiscountWidth = fitColumnWidth(cartTable, CART_COL_ITEM_DISCOUNT, 90);
        int lineTotalWidth = fitColumnWidth(cartTable, CART_COL_LINE_TOTAL, 95);

        columnModel.getColumn(CART_COL_ID).setMinWidth(40);
        columnModel.getColumn(CART_COL_ID).setMaxWidth(70);
        columnModel.getColumn(CART_COL_ID).setPreferredWidth(idWidth);

        columnModel.getColumn(CART_COL_NAME).setMinWidth(90);
        columnModel.getColumn(CART_COL_NAME).setMaxWidth(200);
        columnModel.getColumn(CART_COL_NAME).setPreferredWidth(nameWidth);

        columnModel.getColumn(CART_COL_SIZE).setMinWidth(120);
        columnModel.getColumn(CART_COL_SIZE).setMaxWidth(240);
        columnModel.getColumn(CART_COL_SIZE).setPreferredWidth(sizeWidth);

        columnModel.getColumn(CART_COL_DESCRIPTION).setMinWidth(220);
        columnModel.getColumn(CART_COL_DESCRIPTION).setPreferredWidth(320);
        columnModel.getColumn(CART_COL_DESCRIPTION).setCellRenderer(new MultiLineTableCellRenderer());

        columnModel.getColumn(CART_COL_SKU).setMinWidth(90);
        columnModel.getColumn(CART_COL_SKU).setPreferredWidth(skuWidth);

        columnModel.getColumn(CART_COL_PRICE).setMinWidth(70);
        columnModel.getColumn(CART_COL_PRICE).setMaxWidth(95);
        columnModel.getColumn(CART_COL_PRICE).setPreferredWidth(priceWidth);

        columnModel.getColumn(CART_COL_QTY).setMinWidth(50);
        columnModel.getColumn(CART_COL_QTY).setMaxWidth(70);
        columnModel.getColumn(CART_COL_QTY).setPreferredWidth(qtyWidth);

        columnModel.getColumn(CART_COL_ITEM_DISCOUNT).setMinWidth(80);
        columnModel.getColumn(CART_COL_ITEM_DISCOUNT).setMaxWidth(115);
        columnModel.getColumn(CART_COL_ITEM_DISCOUNT).setPreferredWidth(itemDiscountWidth);

        columnModel.getColumn(CART_COL_LINE_TOTAL).setMinWidth(90);
        columnModel.getColumn(CART_COL_LINE_TOTAL).setMaxWidth(120);
        columnModel.getColumn(CART_COL_LINE_TOTAL).setPreferredWidth(lineTotalWidth);

        columnModel.getColumn(CART_COL_ORIGINAL_PRICE).setMinWidth(0);
        columnModel.getColumn(CART_COL_ORIGINAL_PRICE).setMaxWidth(0);
        columnModel.getColumn(CART_COL_ORIGINAL_PRICE).setPreferredWidth(0);

        columnModel.getColumn(CART_COL_PRODUCT_TYPE).setMinWidth(0);
        columnModel.getColumn(CART_COL_PRODUCT_TYPE).setMaxWidth(0);
        columnModel.getColumn(CART_COL_PRODUCT_TYPE).setPreferredWidth(0);

        columnModel.getColumn(CART_COL_DEPARTMENT_ID).setMinWidth(0);
        columnModel.getColumn(CART_COL_DEPARTMENT_ID).setMaxWidth(0);
        columnModel.getColumn(CART_COL_DEPARTMENT_ID).setPreferredWidth(0);
        columnModel.getColumn(CART_COL_MISC).setMinWidth(0);
        columnModel.getColumn(CART_COL_MISC).setMaxWidth(0);
        columnModel.getColumn(CART_COL_MISC).setPreferredWidth(0);

        updateDescriptionRowHeights();
    }

    private int fitColumnWidth(JTable table, int columnIndex, int minWidth) {
        int width = minWidth;
        TableColumnModel columnModel = table.getColumnModel();

        TableCellRenderer headerRenderer = table.getTableHeader().getDefaultRenderer();
        Component headerComponent = headerRenderer.getTableCellRendererComponent(
                table,
                columnModel.getColumn(columnIndex).getHeaderValue(),
                false,
                false,
                0,
                columnIndex
        );
        width = Math.max(width, headerComponent.getPreferredSize().width + 16);

        for (int row = 0; row < table.getRowCount(); row++) {
            TableCellRenderer renderer = table.getCellRenderer(row, columnIndex);
            Component component = table.prepareRenderer(renderer, row, columnIndex);
            width = Math.max(width, component.getPreferredSize().width + 16);
        }

        return width;
    }

    private void updateDescriptionRowHeights() {
        if (cartTable == null || cartTable.getRowCount() == 0) {
            return;
        }

        for (int row = 0; row < cartTable.getRowCount(); row++) {
            int rowHeight = 24;
            Object value = cartTable.getValueAt(row, 2);
            String text = value == null ? "" : value.toString();

            TableCellRenderer renderer = cartTable.getCellRenderer(row, 2);
            Component component = renderer.getTableCellRendererComponent(cartTable, text, false, false, row, 2);

            if (component instanceof JTextArea textArea) {
                int columnWidth = cartTable.getColumnModel().getColumn(CART_COL_DESCRIPTION).getWidth();
                textArea.setSize(columnWidth, Short.MAX_VALUE);
                rowHeight = Math.max(rowHeight, textArea.getPreferredSize().height + 4);
            }

            cartTable.setRowHeight(row, rowHeight);
        }
    }

    private static class MultiLineTableCellRenderer extends JTextArea implements TableCellRenderer {
        public MultiLineTableCellRenderer() {
            setLineWrap(true);
            setWrapStyleWord(true);
            setOpaque(true);
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            setText(value == null ? "" : value.toString());
            setFont(table.getFont());

            if (isSelected) {
                setForeground(table.getSelectionForeground());
                setBackground(table.getSelectionBackground());
            } else {
                setForeground(table.getForeground());
                setBackground(table.getBackground());
            }

            setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
            return this;
        }
    }

    private void searchProducts() {
        searchProducts(true);
    }

    private void searchProducts(boolean showMessages) {
        final String searchText = searchField.getText().trim();
        final long searchGeneration = ++productSearchGeneration;

        if (SessionManager.getCurrentLocationId() == null) {
            JOptionPane.showMessageDialog(this, "No store is selected for this session.");
            return;
        }

        final int locationId = SessionManager.getCurrentLocationId();
        warmProductSearchCacheInBackground();
        UiTaskRunner.submit(this,"make-sale.search",()->{
                java.util.List<Object[]> cachedRows = tryFilterCachedProducts(locationId, searchText);
                if (cachedRows != null && !cachedRows.isEmpty()) {
                    return cachedRows;
                }
                java.util.List<Object[]> rows = new java.util.ArrayList<>();
                for (LanApiClient.CatalogProduct product : LanApiClient.searchCatalog(searchText)) {
                    rows.add(catalogRow(product));
                }
                return rows;
            },rows->{
                    if (searchGeneration != productSearchGeneration
                            || !searchText.equals(searchField.getText().trim())) {
                        return;
                    }
                    rows=rows.stream().filter(row->itemAccess.product(((Number)row[0]).longValue())).toList();
                    if (rows.isEmpty()) {
                        closeSearchPopup();
                        if (showMessages) {
                            JOptionPane.showMessageDialog(MakeASale.this,
                                    searchText.isEmpty() ? "No products found for this store." : "No matching products found.");
                        }
                        return;
                    }
                    showSearchResultsPopup(rows, searchText);
            }, failure -> {
                if (searchGeneration != productSearchGeneration
                        || !searchText.equals(searchField.getText().trim())) {
                    return;
                }
                closeSearchPopup();
                loadingState.failed("Product search: " + failure.getMessage(), false,
                        () -> searchProducts(false));
                if (showMessages) {
                    JOptionPane.showMessageDialog(MakeASale.this, "Product search failed: " + failure.getMessage());
                }
            });
    }

    private java.util.List<Object[]> tryFilterCachedProducts(int locationId, String searchText) {
        java.util.Optional<InventoryCatalogCache.Snapshot> cached = InventoryCatalogCache.current();
        if (cached.isEmpty() || !java.util.Objects.equals(cached.get().scope().locationId(), locationId)) {
            return null;
        }
        return filterCachedProducts(cached.get().products(), searchText);
    }

    static java.util.List<Object[]> filterCachedProducts(
            java.util.List<LanApiClient.CatalogProduct> products, String searchText) {
        java.util.List<Object[]> rows = new java.util.ArrayList<>();
        for (LanApiClient.CatalogProduct product : products) {
            if (rows.size() >= 250) {
                break;
            }
            // Older servers may omit the search index. Ask the store instead of
            // treating an incomplete cache as an authoritative no-match result.
            if (!searchText.isBlank()
                    && (product.searchableText() == null || product.searchableText().isBlank())) {
                return null;
            }
            Object[] row = catalogRow(product);
            if (ProductSearchHelper.textMatches(product.searchableText(), searchText)) {
                rows.add(row);
            }
        }
        return rows;
    }

    private String rowValue(Object[] row, int index) {
        if (row == null || index < 0 || index >= row.length || row[index] == null) {
            return "";
        }
        return String.valueOf(row[index]).toLowerCase();
    }

    private void warmProductSearchCacheInBackground() {
        InventoryCatalogCache.warmIfNeeded().exceptionally(failure -> null);
    }

    private static Object[] catalogRow(LanApiClient.CatalogProduct product) {
        return new Object[]{product.productId(), product.name(), product.size(), product.description(),
                product.sku(), product.price(), product.productType(), product.categoryId(),
                product.quantityOnHand(), product.brandName(), product.imageUrl(), product.color(), product.flavor()};
    }

    static String searchItemAttributes(Object size, Object color, Object flavor) {
        return java.util.stream.Stream.of(size, color, flavor)
                .filter(java.util.Objects::nonNull)
                .map(value -> value.toString().trim())
                .filter(value -> !value.isEmpty())
                .collect(java.util.stream.Collectors.joining(" / "));
    }


    private void showSearchResultsPopup(java.util.List<Object[]> rows, String searchText) {
        if (searchPopup == null) {
            searchPopup = new JPopupMenu();
            searchPopup.setBorder(BorderFactory.createLineBorder(DeckersPalette.sectionBorder(DeckersPalette.MAGENTA)));
            searchPopup.setFocusable(false);
            searchPopup.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
                @Override public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) { }
                @Override public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) { hideImagePreview(); }
                @Override public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) { hideImagePreview(); }
            });

            String[] columns = {"ID", "Name", "Size", "Description", "SKU", "Price", "Type", "Department ID", "Stock", "Brand", "Image", "Color", "Flavor"};
            DefaultTableModel resultsModel = new DefaultTableModel(columns, 0) {
                @Override
                public boolean isCellEditable(int row, int column) {
                    return false;
                }
            };

            searchResultsTable = new JTable(resultsModel);
            DeckersSwing.styleTable(searchResultsTable);
            searchResultsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            searchResultsTable.setAutoCreateRowSorter(false);
            variantRows=new ui.helpers.GroupedProductRows(searchResultsTable,0,1,5,8);
            ui.helpers.TableImageHoverPreview.install(this,searchResultsTable,row->{
                var pictures=variantRows.pictures(row);
                if(!pictures.isEmpty())return pictures;
                Object url=searchResultsTable.getModel().getValueAt(searchResultsTable.convertRowIndexToModel(row),10);
                return java.util.List.of(new ui.helpers.TableImageHoverPreview.Picture(url==null?"":url.toString(),""));
            },DeckersPalette.MAGENTA);
            searchResultsTable.setRowHeight(24);
            JTableHeader header = searchResultsTable.getTableHeader();
            header.setReorderingAllowed(false);
            header.setPreferredSize(new Dimension(0, 0));
            header.setMinimumSize(new Dimension(0, 0));
            header.setMaximumSize(new Dimension(0, 0));
            header.setVisible(false);
            java.awt.event.MouseAdapter searchMouseHandler = new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (e.getClickCount() == 2) {
                        addSelectedSearchResultToCart();
                    }
                }

                @Override
                public void mouseMoved(java.awt.event.MouseEvent e) {
                    // Shared hover handles single pictures and group grids.
                }

                @Override
                public void mouseExited(java.awt.event.MouseEvent e) {
                    hideImagePreview();
                }
            };
            searchResultsTable.addMouseListener(searchMouseHandler);
            searchResultsTable.addMouseMotionListener(searchMouseHandler);

            searchResultsScrollPane = new JScrollPane(searchResultsTable);
            searchResultsScrollPane.setBorder(BorderFactory.createEmptyBorder());
            searchResultsScrollPane.getViewport().setBackground(DeckersPalette.surface());
            searchResultsScrollPane.setColumnHeaderView(null);
            searchResultsScrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

            searchPopup.setLayout(new BorderLayout());
            searchPopup.add(searchResultsScrollPane, BorderLayout.CENTER);
        }

        DefaultTableModel model = (DefaultTableModel) searchResultsTable.getModel();
        model.setRowCount(0);
        for (Object[] row : rows) {
            model.addRow(row);
        }
        variantRows.capture(LanApiClient.cachedProductGroups(),searchText);
        searchResultsQuery = searchText == null ? "" : searchText.trim();
        productSearchSelectionNavigated = false;

        if (searchResultsTable.getRowCount() > 0) {
            searchResultsTable.setRowSelectionInterval(0, 0);
        }

        Point fieldInWindow = SwingUtilities.convertPoint(searchField, 0, 0, getRootPane());
        int availableRightWidth = Math.max(0, getRootPane().getWidth() - fieldInWindow.x);
        searchResultsScrollPane.setPreferredSize(new Dimension(
                Math.max(searchField.getWidth(), availableRightWidth), 220));

        setSearchResultColumnWidth(0, 0, 0, 0);
        setSearchResultColumnWidth(1, 50, Integer.MAX_VALUE, 140);
        setSearchResultColumnWidth(2, 30, Integer.MAX_VALUE, 150);
        setSearchResultColumnWidth(3, 50, Integer.MAX_VALUE, 220);
        setSearchResultColumnWidth(4, 40, Integer.MAX_VALUE, 80);
        setSearchResultColumnWidth(5, 50, Integer.MAX_VALUE, 100);
        setSearchResultColumnWidth(6, 40, Integer.MAX_VALUE, 70);
        setSearchResultColumnWidth(7, 0, 0, 0);
        setSearchResultColumnWidth(8, 40, Integer.MAX_VALUE, 70);
        setSearchResultColumnWidth(9, 60, Integer.MAX_VALUE, 140);
        setSearchResultColumnWidth(10, 0, 0, 0);
        setSearchResultColumnWidth(11, 0, 0, 0);
        setSearchResultColumnWidth(12, 0, 0, 0);

        int attributesViewColumn = searchResultsTable.convertColumnIndexToView(2);
        TableCellRenderer attributesRenderer = searchResultsTable.getDefaultRenderer(Object.class);
        searchResultsTable.getColumnModel().getColumn(attributesViewColumn).setCellRenderer(
                (table, value, selected, focus, row, column) -> {
                    int modelRow = table.convertRowIndexToModel(row);
                    String attributes = searchItemAttributes(value,
                            table.getModel().getValueAt(modelRow, 11),
                            table.getModel().getValueAt(modelRow, 12));
                    return attributesRenderer.getTableCellRendererComponent(
                            table, attributes, selected, focus, row, column);
                });

        int priceViewColumn = searchResultsTable.convertColumnIndexToView(5);
        searchResultsTable.getColumnModel().getColumn(priceViewColumn).setCellRenderer(
                new javax.swing.table.DefaultTableCellRenderer() {
                    @Override
                    protected void setValue(Object value) {
                        setText(value instanceof Number number
                                ? utils.CurrencyFormatter.format(number)
                                : String.valueOf(value));
                    }
                });

        int brandViewColumn = searchResultsTable.convertColumnIndexToView(9);
        if (brandViewColumn > 0) {
            searchResultsTable.moveColumn(brandViewColumn, 0);
        }

        if (searchPopup.isVisible()) {
            searchPopup.setVisible(false);
        }

        searchPopup.show(searchField, 0, searchField.getHeight());
    }

    private void setSearchResultColumnWidth(int modelColumn, int minimumWidth,
                                            int maximumWidth, int preferredWidth) {
        int viewColumn = searchResultsTable.convertColumnIndexToView(modelColumn);
        javax.swing.table.TableColumn column = searchResultsTable.getColumnModel().getColumn(viewColumn);
        column.setMinWidth(minimumWidth);
        column.setMaxWidth(maximumWidth);
        column.setPreferredWidth(preferredWidth);
    }

    private void handleProductSearchEnter() {
        String identifier = searchField.getText().trim();
        if (identifier.isEmpty()) {
            return;
        }
        if (identifier.equals(pendingIdentifierLookup)) {
            return;
        }
        if (searchDebounceTimer != null) {
            searchDebounceTimer.stop();
        }
        productSearchGeneration++;
        final long lookupGeneration = ++identifierLookupGeneration;
        pendingIdentifierLookup = identifier;
        UiTaskRunner.submit(this, "make-sale.identifier-lookup",
                () -> LanApiClient.lookupCatalogIdentifier(identifier),
                lookup -> {
                    if (lookupGeneration != identifierLookupGeneration) {
                        return;
                    }
                    pendingIdentifierLookup = "";
                    if (!identifier.equals(searchField.getText().trim())) {
                        return;
                    }
                    lookup=new LanApiClient.CatalogIdentifierLookup(lookup.status(),lookup.normalizedIdentifier(),
                            lookup.products().stream().filter(p->itemAccess.product(p.productId())).toList());
                    if ("MATCH".equals(lookup.status()) && lookup.products().isEmpty()) {
                        closeSearchPopup();
                        JOptionPane.showMessageDialog(this,"No eligible item for this code.");
                        return;
                    }
                    if ("VARIANT_CHOICES".equals(lookup.status())) {
                        closeSearchPopup();
                        if(lookup.products().isEmpty()) {
                            JOptionPane.showMessageDialog(this,"This main item has no active variants to sell.");
                            return;
                        }
                        chooseScannedVariant(lookup.products());
                    } else if ("MATCH".equals(lookup.status()) && lookup.products().size() == 1 && !services.BarcodeNormalizer.reusedLabel(identifier)) {
                        addCatalogProductToCart(lookup.products().get(0), 1);
                        resetProductSearchAfterAdd();
                    } else if ("AMBIGUOUS".equals(lookup.status()) || services.BarcodeNormalizer.reusedLabel(identifier)) {
                        closeSearchPopup();
                        if (lookup.products().isEmpty()) JOptionPane.showMessageDialog(this,"No eligible item for this code.");
                        else chooseScannedVariant(lookup.products());
                    } else if (identifier.equals(searchResultsQuery)
                            && searchPopup != null && searchPopup.isVisible()
                            && searchResultsTable != null && searchResultsTable.getSelectedRow() >= 0) {
                        addSelectedSearchResultToCart();
                    } else {
                        searchProducts(false);
                    }
                },
                failure -> {
                    if (lookupGeneration != identifierLookupGeneration) return;
                    pendingIdentifierLookup = "";
                    focusProductSearch();
                    JOptionPane.showMessageDialog(this,
                            "Unable to look up item barcode: " + failure.getMessage());
                });
    }

    private void addCatalogProductToCart(LanApiClient.CatalogProduct product, int quantity) {
        addToCart(product.productId(), product.variant()==null||product.name().endsWith(product.variant().label())?product.name():product.name()+" — "+product.variant().label(),
                searchItemAttributes(product.size(), product.color(), product.flavor()), product.description(),
                product.sku(), product.price().doubleValue(), quantity,
                normalizeProductType(product.productType()), product.categoryId());
    }

    private void chooseScannedVariant(java.util.List<LanApiClient.CatalogProduct> products) {
        var selected=ScanChoice.select(this,searchField.getText().trim(),products,ScanChoice.Row::product);
        if(selected!=null) {
            addCatalogProductToCart(selected,1);
            resetProductSearchAfterAdd();
        } else SwingUtilities.invokeLater(searchField::requestFocusInWindow);
    }

    private void addSelectedSearchResultToCart() {
        if (searchResultsTable == null || searchResultsTable.getSelectedRow() == -1) {
            if (searchPopup != null && searchPopup.isVisible()) {
                JOptionPane.showMessageDialog(this, "Please select a product.");
            }
            return;
        }

        if(variantRows!=null&&variantRows.expandSelected())return;
        int selectedRow = searchResultsTable.convertRowIndexToModel(searchResultsTable.getSelectedRow());

        int productId = ((Number) searchResultsTable.getModel().getValueAt(selectedRow, 0)).intValue();
        if(productId==0)return;
        String name = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 1)).trim();
        name=variantRows.displayName(productId,name);
        String size = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 2));
        String color = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 11));
        String flavor = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 12));
        String description = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 3));
        String sku = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 4));
        double price = ((Number) searchResultsTable.getModel().getValueAt(selectedRow, 5)).doubleValue();
        String productType = normalizeProductType(String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 6)));
        Integer departmentId = parseNullableInt(searchResultsTable.getModel().getValueAt(selectedRow, 7));

        String qtyText = JOptionPane.showInputDialog(this, "Enter quantity:", "1");
        if (qtyText == null) {
            return;
        }

        int qty;
        try {
            qty = Integer.parseInt(qtyText);
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Please enter a valid number.");
            return;
        }

        addToCart(productId, name, searchItemAttributes(size, color, flavor), description, sku, price, qty, productType, departmentId);
        resetProductSearchAfterAdd();
    }

    private void resetProductSearchAfterAdd() {
        productSearchGeneration++;
        identifierLookupGeneration++;
        pendingIdentifierLookup = "";
        UiTaskRunner.cancel(this, "make-sale.identifier-lookup");
        if (searchDebounceTimer != null) {
            searchDebounceTimer.stop();
        }
        resettingProductSearch = true;
        try {
            searchField.setText("");
        } finally {
            resettingProductSearch = false;
        }
        closeSearchPopup();
        if (searchResultsTable != null) {
            ((DefaultTableModel) searchResultsTable.getModel()).setRowCount(0);
        }
        searchResultsQuery = "";
        productSearchSelectionNavigated = false;
        SwingUtilities.invokeLater(searchField::requestFocusInWindow);
    }

    /** Returns keyboard wedges and barcode scanners to the primary POS input. */
    private void focusProductSearch() {
        SwingUtilities.invokeLater(() -> {
            if (searchField != null && searchField.isShowing() && searchField.isEnabled()) {
                searchField.requestFocusInWindow();
            }
        });
    }

    private void closeSearchPopup() {
        hideImagePreview();
        if (searchPopup != null) {
            searchPopup.setVisible(false);
        }
        searchResultsQuery = "";
    }

    private void updateImagePreviewHover(int viewRow, Point mouseOnScreen) {
        if (viewRow < 0 || searchResultsTable == null || viewRow >= searchResultsTable.getRowCount()) {
            hideImagePreview();
            return;
        }
        int modelRow = searchResultsTable.convertRowIndexToModel(viewRow);
        if (modelRow == imagePreviewHoveredRow) {
            return;
        }
        hideImagePreview();
        imagePreviewHoveredRow = modelRow;
        long generation = imagePreviewGeneration;
        Point anchor = new Point(mouseOnScreen);
        imagePreviewHoverTimer = new javax.swing.Timer(300,
                e -> loadImagePreview(modelRow, anchor, generation));
        imagePreviewHoverTimer.setRepeats(false);
        imagePreviewHoverTimer.start();
    }

    private void loadImagePreview(int modelRow, Point anchor, long generation) {
        if (!isCurrentImagePreview(modelRow, generation)) {
            return;
        }
        Object value = searchResultsTable.getModel().getValueAt(modelRow, 10);
        String imageUrl = value == null ? "" : String.valueOf(value).trim();
        if (imageUrl.isBlank()) {
            showImagePreview(null, "No Image", anchor, modelRow, generation);
            return;
        }
        imagePreviewWorker = new SwingWorker<>() {
            @Override
            protected ImageIcon doInBackground() {
                Image source = ImageCacheManager.loadImage(imageUrl);
                if (source == null) return null;
                int sourceWidth = source.getWidth(null);
                int sourceHeight = source.getHeight(null);
                if (sourceWidth <= 0 || sourceHeight <= 0) return null;
                double scale = Math.min(200d / sourceWidth, 200d / sourceHeight);
                int width = Math.max(1, (int) Math.round(sourceWidth * scale));
                int height = Math.max(1, (int) Math.round(sourceHeight * scale));
                return new ImageIcon(source.getScaledInstance(width, height, Image.SCALE_SMOOTH));
            }

            @Override
            protected void done() {
                if (!isCurrentImagePreview(modelRow, generation)) return;
                ImageIcon icon = null;
                try {
                    if (!isCancelled()) icon = get();
                } catch (Exception ignored) {
                    // A failed hover preview must never interrupt the sale workflow.
                }
                showImagePreview(icon, icon == null ? "Image unavailable" : "", anchor, modelRow, generation);
            }
        };
        imagePreviewWorker.execute();
    }

    private boolean isCurrentImagePreview(int modelRow, long generation) {
        return generation == imagePreviewGeneration
                && modelRow == imagePreviewHoveredRow
                && searchPopup != null && searchPopup.isVisible()
                && searchResultsTable != null && modelRow < searchResultsTable.getModel().getRowCount();
    }

    private void showImagePreview(ImageIcon icon, String message, Point anchor,
                                  int modelRow, long generation) {
        if (!isCurrentImagePreview(modelRow, generation)) return;
        if (imagePreviewWindow == null) {
            imagePreviewWindow = new JWindow(this);
            imagePreviewWindow.setFocusableWindowState(false);
            imagePreviewLabel = new JLabel("", SwingConstants.CENTER);
            imagePreviewLabel.setPreferredSize(new Dimension(210, 210));
            imagePreviewLabel.setOpaque(true);
            imagePreviewLabel.setBackground(DeckersPalette.surface());
            imagePreviewLabel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(DeckersPalette.sectionBorder(DeckersPalette.MAGENTA)),
                    BorderFactory.createEmptyBorder(5, 5, 5, 5)));
            imagePreviewWindow.setContentPane(imagePreviewLabel);
        }
        imagePreviewLabel.setIcon(icon);
        imagePreviewLabel.setText(icon == null ? message : "");
        imagePreviewLabel.setForeground(icon == null ? DeckersPalette.muted() : searchResultsTable.getForeground());
        imagePreviewWindow.pack();
        positionImagePreview(anchor);
        imagePreviewWindow.setVisible(true);
    }

    private void positionImagePreview(Point anchor) {
        Rectangle screen = searchResultsTable.getGraphicsConfiguration().getBounds();
        int width = imagePreviewWindow.getWidth();
        int height = imagePreviewWindow.getHeight();
        int x = anchor.x + 18;
        if (x + width > screen.x + screen.width) x = anchor.x - width - 18;
        x = Math.max(screen.x, Math.min(x, screen.x + screen.width - width));
        int y = anchor.y - height / 2;
        y = Math.max(screen.y, Math.min(y, screen.y + screen.height - height));
        imagePreviewWindow.setLocation(x, y);
    }

    private void hideImagePreview() {
        imagePreviewGeneration++;
        imagePreviewHoveredRow = -1;
        if (imagePreviewHoverTimer != null) {
            imagePreviewHoverTimer.stop();
            imagePreviewHoverTimer = null;
        }
        if (imagePreviewWorker != null) {
            imagePreviewWorker.cancel(true);
            imagePreviewWorker = null;
        }
        if (imagePreviewWindow != null) imagePreviewWindow.setVisible(false);
    }

    private String displayNameWithSize(String name, String size) {
        if (size == null || size.isBlank()) {
            return name;
        }
        return name + " (" + size + ")";
    }

    private void addToCart(int productId, String name, String size, String description, String sku,
                           double price, int qty, String productType, Integer departmentId) {
        if(!itemAccess.product(productId)){
            JOptionPane.showMessageDialog(this,"Item unavailable for this customer.");
            return;
        }
        for (int i = 0; i < cartModel.getRowCount(); i++) {
            int existingProductId = Integer.parseInt(cartModel.getValueAt(i, CART_COL_ID).toString());

            if (existingProductId == productId) {
                int existingQty = Integer.parseInt(cartModel.getValueAt(i, CART_COL_QTY).toString());
                int newQty = existingQty + qty;

                cartModel.setValueAt(newQty, i, CART_COL_QTY);
                updateLineTotals();
                return;
            }
        }

        cartModel.addRow(new Object[]{
                productId,
                name,
                size,
                description,
                sku,
                price,
                qty,
                BigDecimal.ZERO,
                price * qty,
                utils.CurrencyFormatter.normalize(BigDecimal.valueOf(price)),
                normalizeProductType(productType),
                departmentId,
                false
        });
        updateLineTotals();
        configureCartTableColumns();
    }

    private Integer parseNullableInt(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isBlank() || "null".equalsIgnoreCase(text)) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void addMiscItem() {
        if (!PermissionManager.requirePermission(ADD_MISC_SALE_ITEM_PERMISSION,this,"Add Misc Item")) return;
        if (salesSettings == null || salesSettings.miscProductId() == null) {
            JOptionPane.showMessageDialog(this,"The misc item is not configured on the store server.","Add Misc Item",JOptionPane.ERROR_MESSAGE); return;
        }
        JTextField nameField=new JTextField(24),priceField=new JTextField(10),quantityField=new JTextField("1",8);
        DeckersSwing.styleField(nameField);DeckersSwing.styleField(priceField);DeckersSwing.styleField(quantityField);
        JPanel form=new JPanel(new GridLayout(0,2,8,8));
        form.add(new JLabel("Item name"));form.add(nameField);form.add(new JLabel("Unit price"));form.add(priceField);
        form.add(new JLabel("Quantity"));form.add(quantityField);
        while(JOptionPane.showConfirmDialog(this,form,"Add Misc Item",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION){
            String name=nameField.getText().trim();BigDecimal price;int quantity;
            try{price=new BigDecimal(priceField.getText().trim()).setScale(2,RoundingMode.HALF_UP);quantity=Integer.parseInt(quantityField.getText().trim());}
            catch(Exception ex){JOptionPane.showMessageDialog(this,"Enter a valid price and whole-number quantity.");continue;}
            if(name.isEmpty()||name.length()>200||price.signum()<=0||quantity<1||quantity>100000){
                JOptionPane.showMessageDialog(this,"Name must be 1–200 characters, price must be greater than zero, and quantity must be 1–100,000.");continue;
            }
            cartModel.addRow(new Object[]{salesSettings.miscProductId(),name,"","Miscellaneous sale item","SMARTSTOCK-MISC",
                    price,quantity,BigDecimal.ZERO,price.multiply(BigDecimal.valueOf(quantity)),price,"NON_INVENTORY",null,true});
            updateLineTotals();configureCartTableColumns();return;
        }
    }

    private String normalizeProductType(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase().replace(' ', '_');
        if ("SERVICE".equals(normalized) || "NON_INVENTORY".equals(normalized)) {
            return normalized;
        }
        return "INVENTORY";
    }

    private boolean isInventoryProduct(String productType) {
        return "INVENTORY".equals(normalizeProductType(productType));
    }

    private boolean isMiscRow(int row) {
        return row >= 0 && row < cartModel.getRowCount()
                && Boolean.parseBoolean(String.valueOf(cartModel.getValueAt(row, CART_COL_MISC)));
    }

    private void handlePriceEditOverrideAtCart(int row) {
        if (row < 0 || row >= cartModel.getRowCount()) {
            return;
        }
        int productId = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
        if (productId == 0) {
            return;
        }
        if (isMiscRow(row)) { pendingPriceOverrideApprovals.remove(productId); return; }

        BigDecimal enteredPrice = parseMoneyOrZero(cartModel.getValueAt(row, CART_COL_PRICE));
        BigDecimal catalogPrice = parseMoneyOrZero(cartModel.getValueAt(row, CART_COL_ORIGINAL_PRICE));
        if (enteredPrice.compareTo(catalogPrice) == 0) {
            pendingPriceOverrideApprovals.remove(productId);
            return;
        }
        if (canChangeSaleItemPrice()) {
            pendingPriceOverrideApprovals.remove(productId);
            return;
        }
        PendingPriceApproval existingApproval = pendingPriceOverrideApprovals.get(productId);
        if (existingApproval != null && (existingApproval.approvedPrice() == null
                || existingApproval.approvedPrice().compareTo(enteredPrice) == 0)) {
            if (existingApproval.approvedPrice() == null) {
                pendingPriceOverrideApprovals.put(productId,
                        new PendingPriceApproval(enteredPrice, existingApproval.approval()));
            }
            return;
        }

        String productName = String.valueOf(cartModel.getValueAt(row, CART_COL_NAME));
        ManagerApprovalService.ApprovalResult approval = requestManagerApproval(
                CHANGE_SALE_ITEM_PRICE_PERMISSION,
                "Price Override",
                "Reason for price override on " + productName + ":"
        );
        if (approval == null) {
            updatingCart = true;
            try {
                cartModel.setValueAt(catalogPrice, row, CART_COL_PRICE);
            } finally {
                updatingCart = false;
            }
            pendingPriceOverrideApprovals.remove(productId);
            updateLineTotals();
            return;
        }

        pendingPriceOverrideApprovals.put(productId, new PendingPriceApproval(enteredPrice, approval));
        if (overrideStatusLabel != null) {
            overrideStatusLabel.setText("Price override approved by: " + approval.approvedByName());
        }
    }

    private void handleItemDiscountEditOverrideAtCart(int row) {
        if (row < 0 || row >= cartModel.getRowCount()) {
            return;
        }
        int productId = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
        if (productId <= 0) {
            return;
        }
        BigDecimal discountPercent = parsePercentOrZero(cartModel.getValueAt(row, CART_COL_ITEM_DISCOUNT));
        if (discountPercent.compareTo(BigDecimal.ZERO) <= 0) {
            pendingItemDiscountApprovals.remove(productId);
            return;
        }
        if (canApplySaleDiscount()) {
            pendingItemDiscountApprovals.remove(productId);
            return;
        }
        PendingDiscountApproval existingApproval = pendingItemDiscountApprovals.get(productId);
        if (existingApproval != null && (existingApproval.approvedDiscountPercent() == null
                || existingApproval.approvedDiscountPercent().compareTo(discountPercent) == 0)) {
            if (existingApproval.approvedDiscountPercent() == null) {
                pendingItemDiscountApprovals.put(productId,
                        new PendingDiscountApproval(discountPercent, existingApproval.approval()));
            }
            return;
        }

        String productName = String.valueOf(cartModel.getValueAt(row, CART_COL_NAME));
        ManagerApprovalService.ApprovalResult approval = requestManagerApproval(
                APPLY_SALE_DISCOUNT_PERMISSION,
                "Item Discount Override",
                "Reason for item discount on " + productName + ":"
        );
        if (approval == null) {
            updatingCart = true;
            try {
                cartModel.setValueAt(BigDecimal.ZERO, row, CART_COL_ITEM_DISCOUNT);
            } finally {
                updatingCart = false;
            }
            pendingItemDiscountApprovals.remove(productId);
            updateLineTotals();
            return;
        }

        pendingItemDiscountApprovals.put(productId, new PendingDiscountApproval(discountPercent, approval));
        if (overrideStatusLabel != null) {
            overrideStatusLabel.setText("Item discount approved by: " + approval.approvedByName());
        }
    }

    private void handleSaleDiscountEditOverride() {
        if (discountPercentField == null || suppressDiscountFieldEvents) {
            return;
        }
        String currentText = discountPercentField.getText() == null
                ? "" : discountPercentField.getText().trim();
        if (currentText.isBlank()) {
            return;
        }

        BigDecimal discountPercent;
        try {
            discountPercent = new BigDecimal(currentText);
        } catch (NumberFormatException ignored) {
            return;
        }
        if (discountPercent.signum() <= 0) {
            pendingSaleDiscountApproval = null;
            lastAcceptedSaleDiscountText = currentText;
            return;
        }

        BigDecimal discountLimit = salesSettings == null || salesSettings.discountLimit() == null
                ? BigDecimal.valueOf(5) : salesSettings.discountLimit();
        String requiredPermission = null;
        String action = null;
        String prompt = null;
        if (discountPercent.compareTo(discountLimit) > 0) {
            if (!canOverrideSaleDiscount()) {
                requiredPermission = SALE_DISCOUNT_OVERRIDE_PERMISSION;
                action = "Sale Discount Override";
                prompt = "Reason for discount override:";
            }
        } else if (!canApplySaleDiscount()) {
            requiredPermission = APPLY_SALE_DISCOUNT_PERMISSION;
            action = "Sale Discount Approval";
            prompt = "Reason for applying this sale discount:";
        }

        if (requiredPermission == null) {
            pendingSaleDiscountApproval = null;
            lastAcceptedSaleDiscountText = currentText;
            return;
        }
        if (pendingSaleDiscountApproval != null
                && requiredPermission.equals(pendingSaleDiscountApproval.permission())) {
            lastAcceptedSaleDiscountText = currentText;
            return;
        }

        ManagerApprovalService.ApprovalResult approval = requestManagerApproval(
                requiredPermission, action, prompt);
        if (approval == null) {
            setDiscountFieldValue(lastAcceptedSaleDiscountText);
            return;
        }
        pendingSaleDiscountApproval = new PendingSaleDiscountApproval(requiredPermission, approval);
        lastAcceptedSaleDiscountText = currentText;
        showOverrideStatus("Sale discount approved by: " + approval.approvedByName());
    }

    private String requiredSaleDiscountApprovalPermission(BigDecimal discountPercent,
                                                           BigDecimal discountLimit) {
        if (discountPercent == null || discountPercent.signum() <= 0) {
            return null;
        }
        BigDecimal limit = discountLimit == null ? BigDecimal.valueOf(5) : discountLimit;
        if (discountPercent.compareTo(limit) > 0) {
            return canOverrideSaleDiscount() ? null : SALE_DISCOUNT_OVERRIDE_PERMISSION;
        }
        if (!canApplySaleDiscount()) {
            return APPLY_SALE_DISCOUNT_PERMISSION;
        }
        return null;
    }

    private boolean commitCurrentCartEdit() {
        if (cartTable == null || !cartTable.isEditing()) {
            return true;
        }
        if (cartTable.getCellEditor() != null && cartTable.getCellEditor().stopCellEditing()) {
            return true;
        }
        JOptionPane.showMessageDialog(this,
                "Finish or cancel the current cart edit before continuing.");
        return false;
    }

    private void removeSelectedCartItems() {
        if (cartTable == null || cartModel == null) return;
        if (!commitCurrentCartEdit()) return;

        int[] selectedViewRows = cartTable.getSelectedRows();
        if (selectedViewRows.length == 0) {
            JOptionPane.showMessageDialog(this, "Select an item in the cart to remove.");
            return;
        }

        int[] selectedModelRows = new int[selectedViewRows.length];
        for (int i = 0; i < selectedViewRows.length; i++) {
            selectedModelRows[i] = cartTable.convertRowIndexToModel(selectedViewRows[i]);
        }
        java.util.Arrays.sort(selectedModelRows);

        updatingCart = true;
        try {
            for (int i = selectedModelRows.length - 1; i >= 0; i--) {
                int row = selectedModelRows[i];
                int productId = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
                pendingPriceOverrideApprovals.remove(productId);
                pendingItemDiscountApprovals.remove(productId);
                cartModel.removeRow(row);
            }
        } finally {
            updatingCart = false;
        }

        if (cartModel.getRowCount() == 0 && transactionOverride != null) {
            clearRemoteEdits();
            leaveOverrideCart();
        }
        updateLineTotals();
        if (cartModel.getRowCount() > 0) {
            int nextModelRow = Math.min(selectedModelRows[0], cartModel.getRowCount() - 1);
            int nextViewRow = cartTable.convertRowIndexToView(nextModelRow);
            if (nextViewRow >= 0) {
                cartTable.setRowSelectionInterval(nextViewRow, nextViewRow);
            }
        } else {
            removeCartItemBtn.setEnabled(false);
        }
    }

    private void clearPendingManagerApprovals() {
        pendingPriceOverrideApprovals.clear();
        pendingItemDiscountApprovals.clear();
        pendingSaleDiscountApproval = null;
        lastAcceptedSaleDiscountText = "0";
    }

    private String getCartProductType(int row) {
        if (cartModel.getColumnCount() <= CART_COL_PRODUCT_TYPE) {
            return "INVENTORY";
        }
        return normalizeProductType(String.valueOf(cartModel.getValueAt(row, CART_COL_PRODUCT_TYPE)));
    }

    private void updateLineTotals() {
        updatingCart = true;
        try {
            for (int i = 0; i < cartModel.getRowCount(); i++) {
                Object priceValue = cartModel.getValueAt(i, CART_COL_PRICE);
                Object qtyValue = cartModel.getValueAt(i, CART_COL_QTY);
                Object itemDiscountValue = cartModel.getValueAt(i, CART_COL_ITEM_DISCOUNT);

                int qty;
                BigDecimal price;
                BigDecimal itemDiscountPercent;

                try {
                    qty = Integer.parseInt(qtyValue.toString());
                } catch (NumberFormatException ex) {
                    qty = 1;
                }

                try {
                    price = utils.CurrencyFormatter.normalize(new BigDecimal(priceValue.toString()));
                } catch (NumberFormatException ex) {
                    price = BigDecimal.ZERO;
                }

                itemDiscountPercent = parsePercentOrZero(itemDiscountValue);
                int productId = parseIntOrDefault(cartModel.getValueAt(i, CART_COL_ID), -1);
                PendingDiscountApproval pendingDiscountApproval = pendingItemDiscountApprovals.get(productId);
                if (!canApplySaleDiscount()
                        && itemDiscountPercent.compareTo(BigDecimal.ZERO) > 0
                        && (pendingDiscountApproval == null
                        || pendingDiscountApproval.approvedDiscountPercent().compareTo(itemDiscountPercent) != 0)) {
                    itemDiscountPercent = BigDecimal.ZERO;
                }

                BigDecimal lineGross = utils.CurrencyFormatter.normalize(price.multiply(BigDecimal.valueOf(qty)));
                BigDecimal lineDiscount = utils.CurrencyFormatter.normalize(lineGross.multiply(itemDiscountPercent)
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
                BigDecimal lineTotal = utils.CurrencyFormatter.normalize(lineGross.subtract(lineDiscount).max(BigDecimal.ZERO));

                cartModel.setValueAt(price, i, CART_COL_PRICE);
                cartModel.setValueAt(qty, i, CART_COL_QTY);
                cartModel.setValueAt(itemDiscountPercent, i, CART_COL_ITEM_DISCOUNT);
                cartModel.setValueAt(lineTotal, i, CART_COL_LINE_TOTAL);
            }
            updateOverallTotal();
            updateDescriptionRowHeights();
            configureCartTableColumns();
        } finally {
            updatingCart = false;
        }
    }

    private double getCartSubtotal() {
        double total = 0.0;

        for (int i = 0; i < cartModel.getRowCount(); i++) {
            Object lineTotalValue = cartModel.getValueAt(i, CART_COL_LINE_TOTAL);
            try {
                total += Double.parseDouble(lineTotalValue.toString());
            } catch (NumberFormatException ex) {
                // ignore invalid values
            }
        }

        return total;
    }

    private BigDecimal getCartGrossSubtotal() {
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < cartModel.getRowCount(); i++) {
            BigDecimal price = parseMoneyOrZero(cartModel.getValueAt(i, CART_COL_PRICE));
            int qty = parseIntOrDefault(cartModel.getValueAt(i, CART_COL_QTY), 0);
            total = total.add(price.multiply(BigDecimal.valueOf(qty)));
        }
        return utils.CurrencyFormatter.normalize(total);
    }

    private BigDecimal getItemDiscountTotal() {
        return utils.CurrencyFormatter.normalize(getCartGrossSubtotal()
                .subtract(BigDecimal.valueOf(getCartSubtotal()))
                .max(BigDecimal.ZERO));
    }

    private double getOverallTotal() {
        return getFinalTotalAmount().doubleValue();
    }

    private BigDecimal getFinalTotalAmount() {
        if(loyaltyPoints>0&&loyaltyPreviewTotal!=null&&java.util.Objects.equals(loyaltyFingerprint,loyaltyCartFingerprint()))return loyaltyPreviewTotal;
        BigDecimal discountPercent = getDiscountPercent();
        BigDecimal preVatTotal = getPreVatSaleTotal(discountPercent);
        BigDecimal total = utils.CurrencyFormatter.normalize(
                preVatTotal.add(calculateVat(discountPercent).amount()));
        return salesSettings == null || salesSettings.roundToNearestTwenty()
                ? utils.CurrencyFormatter.roundToNearestTwenty(total) : total;
    }

    private BigDecimal getPreVatSaleTotal(BigDecimal discountPercent) {
        BigDecimal subtotal = BigDecimal.valueOf(getCartSubtotal()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal cleanDiscountPercent = discountPercent == null ? BigDecimal.ZERO : discountPercent;
        BigDecimal discountAmount = subtotal.multiply(cleanDiscountPercent)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        return utils.CurrencyFormatter.normalize(subtotal.subtract(discountAmount).max(BigDecimal.ZERO));
    }

    private VatCalculation calculateVat(BigDecimal saleDiscountPercent) {
        LanApiClient.SalesSettings settings = salesSettings;
        if (settings == null || !settings.vatEnabled()) {
            return new VatCalculation(BigDecimal.ZERO, BigDecimal.ZERO, "");
        }
        BigDecimal preVatTotal = getPreVatSaleTotal(saleDiscountPercent);
        if (preVatTotal.compareTo(BigDecimal.ZERO) <= 0) {
            return new VatCalculation(BigDecimal.ZERO, BigDecimal.ZERO,
                    settings.departmentVat() ? "DEPARTMENT" : "FIXED");
        }
        if (!settings.departmentVat()) {
            BigDecimal rate = settings.fixedVatRate() == null ? BigDecimal.ZERO : settings.fixedVatRate();
            BigDecimal saleMultiplier=BigDecimal.ONE.subtract((saleDiscountPercent==null?BigDecimal.ZERO:saleDiscountPercent)
                    .divide(BigDecimal.valueOf(100),6,RoundingMode.HALF_UP));
            BigDecimal taxable=BigDecimal.ZERO;
            for(int row=0;row<cartModel.getRowCount();row++)if(!isMiscRow(row))
                taxable=taxable.add(parseMoneyOrZero(cartModel.getValueAt(row,CART_COL_LINE_TOTAL)).multiply(saleMultiplier));
            BigDecimal amount = taxable.multiply(rate)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            return new VatCalculation(amount, rate, "FIXED");
        }

        Map<Integer, BigDecimal> departmentRates = new java.util.HashMap<>();
        if (settings.departmentRates() != null) {
            for (LanApiClient.DepartmentVatRate rate : settings.departmentRates()) {
                departmentRates.put(rate.categoryId(),
                        rate.ratePercent() == null ? BigDecimal.ZERO : rate.ratePercent());
            }
        }
        BigDecimal saleDiscountMultiplier = BigDecimal.ONE.subtract(
                (saleDiscountPercent == null ? BigDecimal.ZERO : saleDiscountPercent)
                        .divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
        BigDecimal vatAmount = BigDecimal.ZERO;
        for (int i = 0; i < cartModel.getRowCount(); i++) {
            Integer departmentId = parseNullableInt(cartModel.getValueAt(i, CART_COL_DEPARTMENT_ID));
            BigDecimal rate = departmentId == null ? BigDecimal.ZERO
                    : departmentRates.getOrDefault(departmentId, BigDecimal.ZERO);
            if (rate.compareTo(BigDecimal.ZERO) <= 0) continue;
            BigDecimal taxableLine = utils.CurrencyFormatter.normalize(
                    parseMoneyOrZero(cartModel.getValueAt(i, CART_COL_LINE_TOTAL))
                            .multiply(saleDiscountMultiplier).max(BigDecimal.ZERO));
            vatAmount = vatAmount.add(taxableLine.multiply(rate)
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        }
        BigDecimal effectiveRate = vatAmount.multiply(BigDecimal.valueOf(100))
                .divide(preVatTotal, 2, RoundingMode.HALF_UP);
        return new VatCalculation(vatAmount, effectiveRate, "DEPARTMENT");
    }

    private BigDecimal getDiscountPercent() {
        if (discountPercentField == null) {
            return BigDecimal.ZERO;
        }

        String text = discountPercentField.getText().trim();
        if (text.isEmpty()) {
            return BigDecimal.ZERO;
        }

        try {
            BigDecimal percent = new BigDecimal(text);
            if (percent.compareTo(BigDecimal.ZERO) < 0) {
                return BigDecimal.ZERO;
            }
            if (percent.compareTo(BigDecimal.valueOf(100)) > 0) {
                return BigDecimal.valueOf(100);
            }
            CustomerAccountOption customer=getSelectedCustomerAccount();
            BigDecimal automatic=applyCustomerDiscountBox!=null&&applyCustomerDiscountBox.isSelected()&&customer!=null&&customer.salesDiscountEnabled?customer.salesDiscountPercent:BigDecimal.ZERO;
            return percent.max(automatic);
        } catch (NumberFormatException ex) {
            return BigDecimal.ZERO;
        }
    }

    private void setDiscountFieldValue(String value) {
        if (discountPercentField == null) {
            return;
        }
        String next = value == null ? "" : value;
        String current = discountPercentField.getText();
        if (next.equals(current)) {
            return;
        }
        suppressDiscountFieldEvents = true;
        try {
            discountPercentField.setText(next);
        } finally {
            suppressDiscountFieldEvents = false;
        }
    }

    private BigDecimal parseDiscountPercentOrShowError() {
        String text = discountPercentField.getText().trim();
        if (text.isEmpty()) {
            return BigDecimal.ZERO;
        }

        try {
            BigDecimal percent = new BigDecimal(text).setScale(2, RoundingMode.HALF_UP);
            if (percent.compareTo(BigDecimal.ZERO) < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
                JOptionPane.showMessageDialog(this, "Discount percent must be between 0 and 100.");
                return null;
            }
            return percent;
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Discount percent must be a valid number.");
            return null;
        }
    }

    private BigDecimal getDiscountAmount(BigDecimal subtotal) {
        BigDecimal discountPercent = getDiscountPercent();
        return subtotal.multiply(discountPercent)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    private BigDecimal parsePercentOrZero(Object value) {
        BigDecimal percent = parseMoneyOrZero(value);
        if (percent.compareTo(BigDecimal.ZERO) < 0) {
            return BigDecimal.ZERO;
        }
        if (percent.compareTo(BigDecimal.valueOf(100)) > 0) {
            return BigDecimal.valueOf(100);
        }
        return percent.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal parseMoneyOrZero(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        try {
            return utils.CurrencyFormatter.normalize(new BigDecimal(String.valueOf(value).trim()));
        } catch (NumberFormatException ex) {
            return BigDecimal.ZERO;
        }
    }

    private int parseIntOrDefault(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private void updateCurrentDateLabel() {
        if (currentDateLabel == null) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(StoreTimeZoneHelper.getStoreZone());
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("MM/dd/yyyy");
        lastShownDate = now.format(formatter);
        currentDateLabel.setText("Date: " + lastShownDate);
    }
    private void updateCurrentTimeLabel() {
        if (currentTimeLabel == null) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(StoreTimeZoneHelper.getStoreZone());
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("hh:mm a");
        currentTimeLabel.setText("Time: " + now.format(formatter));
        updateSalesGreeting();
    }

    private void startDateRefreshTimer() {
        javax.swing.Timer dateTimer = new javax.swing.Timer(1000, e -> {
            updateCurrentTimeLabel();
            String today = LocalDateTime.now(StoreTimeZoneHelper.getStoreZone()).format(DateTimeFormatter.ofPattern("MM/dd/yyyy"));
            if (!today.equals(lastShownDate)) {
                updateCurrentDateLabel();
            }
        });
        dateTimer.setInitialDelay(0);
        dateTimer.start();
    }
    private void updateCurrentUserLabel() {
       if(currentUserLabel == null){
           return;
       }
       if(SessionManager.getCurrentUserId() == null || SessionManager.getCurrentUsername() == null){
           currentUserLabel.setText("No User currently loged in");
       }
       else{
           currentUserLabel.setText("Current Cashier: " + SessionManager.getCurrentUserDisplayName());
       }
    }
    private void updateSelectedStoreLabel() {
        if (selectedStoreLabel == null) {
            return;
        }

        if (SessionManager.getCurrentLocationId() == null || SessionManager.getCurrentLocationName() == null) {
            selectedStoreLabel.setText("Store: Not selected");
        } else {
            selectedStoreLabel.setText("Store: " + SessionManager.getCurrentLocationName() + " (ID: " + SessionManager.getCurrentLocationId() + ")");
        }
    }

    private void loadCustomerAccounts() {
        if (customerAccountBox == null) {
            return;
        }
        UiTaskRunner.submit(this, "sale.customer-accounts", LanApiClient::loadSaleAccounts,
                this::applyCustomerAccounts,
                failure -> loadingState.failed(failure.getMessage(), true, this::loadCustomerAccounts));
    }

    private void openQuickCustomerAccount() {
        QuickCustomerAccount screen = new QuickCustomerAccount(this::loadCustomerAccounts);
        screen.setLocationRelativeTo(this);
        screen.setVisible(true);
    }

    private void updateCustomerAccountEnabled() {
        customerAccountBox.setEnabled(true);
    }

    private void configureCustomerAccountSearch() {
        if (customerAccountBox == null || customerAccountBox.getEditor() == null) {
            return;
        }

        Component editorComponent = customerAccountBox.getEditor().getEditorComponent();
        if (!(editorComponent instanceof JTextField editorField)) {
            return;
        }

        editorField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(),
                BorderFactory.createEmptyBorder(0, 8, 0, 8)
        ));
        editorField.setFont(new Font("SansSerif", Font.PLAIN, 14));
        editorField.setForeground(DeckersPalette.text());
        editorField.setCaretColor(DeckersPalette.text());
        editorField.setBackground(DeckersPalette.fieldBackground());
        setFixedControlHeight(editorField, 0);
        if (editorField instanceof PromptTextField promptTextField) {
            promptTextField.setPrompt(CUSTOMER_SEARCH_PROMPT);
        }
        editorField.putClientProperty("JTextField.placeholderText", CUSTOMER_SEARCH_PROMPT);
        editorField.getDocument().addDocumentListener(new DocumentListener() {
            private void filter() {
                if (updatingCustomerAccountFilter) {
                    return;
                }
                SwingUtilities.invokeLater(() -> applyCustomerAccountFilter(editorField.getText(), true));
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                filter();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                filter();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                filter();
            }
        });
        editorField.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyPressed(java.awt.event.KeyEvent event) {
                if (event.getKeyCode() == java.awt.event.KeyEvent.VK_DOWN) {
                    navigateCustomerAccountResults(editorField, 1);
                    event.consume();
                } else if (event.getKeyCode() == java.awt.event.KeyEvent.VK_UP) {
                    navigateCustomerAccountResults(editorField, -1);
                    event.consume();
                } else if (event.getKeyCode() == java.awt.event.KeyEvent.VK_ENTER) {
                    if (customerAccountBox.getSelectedItem() instanceof CustomerAccountOption option) {
                        updatingCustomerAccountFilter = true;
                        try {
                            customerAccountBox.setSelectedItem(option);
                            customerAccountBox.getEditor().setItem(option);
                            customerAccountBox.setPopupVisible(false);
                            refreshItemAccess(false);
                        } finally {
                            updatingCustomerAccountFilter = false;
                        }
                        event.consume();
                    }
                } else if (event.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE
                        && customerAccountBox.isPopupVisible()) {
                    customerAccountBox.setPopupVisible(false);
                    event.consume();
                }
            }
        });
    }

    private void navigateCustomerAccountResults(JTextField editorField, int direction) {
        if (customerAccountBox == null) return;
        String filterText = editorField.getText();
        if (!customerAccountBox.isPopupVisible()) {
            applyCustomerAccountFilter(filterText, true);
        }
        if (customerAccountBox.getItemCount() <= 1) return;

        int currentIndex = customerAccountBox.getSelectedIndex();
        int nextIndex;
        if (direction > 0) {
            nextIndex = currentIndex < 1 ? 1
                    : Math.min(currentIndex + 1, customerAccountBox.getItemCount() - 1);
        } else {
            nextIndex = currentIndex <= 1 ? 1 : currentIndex - 1;
        }

        updatingCustomerAccountFilter = true;
        try {
            customerAccountBox.setSelectedIndex(nextIndex);
            editorField.setText(filterText);
            editorField.setCaretPosition(editorField.getText().length());
            customerAccountBox.setPopupVisible(true);
        } finally {
            updatingCustomerAccountFilter = false;
        }
    }

    private void applyCustomerAccountFilter(String text, boolean showPopup) {
        if (customerAccountBox == null) {
            return;
        }

        String editorText = text == null ? "" : text;
        updatingCustomerAccountFilter = true;
        try {
            DefaultComboBoxModel<CustomerAccountOption> model = new DefaultComboBoxModel<>();
            model.addElement(null);
            matchingCustomerAccounts(customerAccountOptions, editorText).forEach(model::addElement);
            customerAccountBox.setModel(model);
            customerAccountBox.setSelectedItem(editorText);
            customerAccountBox.getEditor().setItem(editorText);
        } finally {
            updatingCustomerAccountFilter = false;
        }

        if(showPopup && (editorText.isBlank() || getSelectedCustomerAccount()!=null)) refreshItemAccess(false);
        if (showPopup && customerAccountBox.isShowing()) {
            customerAccountBox.setPopupVisible(customerAccountBox.getItemCount() > 1);
        }
    }

    private CustomerAccountOption getSelectedCustomerAccount() {
        Object selected = customerAccountBox == null ? null : customerAccountBox.getSelectedItem();
        if (selected instanceof CustomerAccountOption option) {
            return option;
        }

        if (customerAccountBox != null && customerAccountBox.getEditor() != null) {
            Object editorItem = customerAccountBox.getEditor().getItem();
            String text = editorItem == null ? "" : editorItem.toString().trim();
            if (!text.isBlank()) {
                for (CustomerAccountOption option : customerAccountOptions) {
                    if (option.matchesExact(text)) {
                        return option;
                    }
                }
            }
        }
        return null;
    }

    private void refreshCustomerDiscount(){
        if(applyCustomerDiscountBox==null)return;
        CustomerAccountOption customer=getSelectedCustomerAccount();
        boolean available=customer!=null&&customer.salesDiscountEnabled&&customer.salesDiscountPercent.signum()>0;
        boolean expense = customer != null && customer.expenseStoreId != null;
        accountPaymentButton.setText(expense ? "Charge to Account" : "Account");
        loyaltyButton.setEnabled(!expense);
        checkoutPrintBtn.setText(expense ? "Post Expense" : "Checkout & Print");
        applyRequiredPrintPreference();
        if (expense && !updatingCustomerAccountFilter) selectPaymentMethod("ACCOUNT");
        applyCustomerDiscountBox.setVisible(available);
        applyCustomerDiscountBox.setSelected(available);
        applyCustomerDiscountBox.setText(available?"Apply customer discount ("+customer.salesDiscountPercent.stripTrailingZeros().toPlainString()+"%)":"Apply customer discount");
        updateOverallTotal();
    }

    private void checkout(boolean showReceiptPreview) {
        if(loyaltyPoints>0&&!java.util.Objects.equals(loyaltyFingerprint,loyaltyCartFingerprint())){loyaltyPoints=0;loyaltyPreviewTotal=null;loyaltyFingerprint=null;updateOverallTotal();}
        if (!commitCurrentCartEdit()) {
            return;
        }
        if (!PermissionManager.requirePermission(MAKE_SALE_PERMISSION, this, "Checkout")) {
            refreshPermissionButtons();
            return;
        }
        if (cartModel.getRowCount() == 0) {
            JOptionPane.showMessageDialog(this, "Cart is empty.");
            return;
        }
        if (pendingExpenseCheckout != null) return;
        CustomerAccountOption selectedAccount = getSelectedCustomerAccount();
        if (selectedAccount != null && selectedAccount.expenseStoreId != null) {
            if (!"ACCOUNT".equals(selectedPaymentMethod)) {
                JOptionPane.showMessageDialog(this, "Choose Charge to Account to post this expense.");
                return;
            }
            startExpenseCheckout(selectedAccount);
            return;
        }
        if (!salesSettingsLoaded) {
            loadingState.loading(false, java.time.Instant.now());
            UiTaskRunner.submit(this, "sale.settings-retry", LanApiClient::loadSalesSettings, settings -> {
                salesSettings = settings;
                salesSettingsLoaded = true;
                loadingState.ready(java.time.Instant.now());
                checkout(showReceiptPreview);
            }, failure -> loadingState.failed(failure.getMessage(), false,
                    () -> checkout(showReceiptPreview)));
            return;
        }

        handleSaleDiscountEditOverride();
        BigDecimal discountPercent = parseDiscountPercentOrShowError();
        if (discountPercent == null) {
            return;
        }
        BigDecimal discountLimit = salesSettings == null || salesSettings.discountLimit() == null
                ? BigDecimal.valueOf(5)
                : salesSettings.discountLimit();
        String saleDiscountOverrideReason = null;
        String saleDiscountApprovalToken = null;
        String requiredSaleApproval = requiredSaleDiscountApprovalPermission(
                discountPercent, discountLimit);
        if (requiredSaleApproval != null) {
            if (pendingSaleDiscountApproval == null
                    || !requiredSaleApproval.equals(pendingSaleDiscountApproval.permission())) {
                JOptionPane.showMessageDialog(this,
                        "Manager approval is required before this discount can be checked out.",
                        "Manager Approval", JOptionPane.WARNING_MESSAGE);
                return;
            }
            saleDiscountOverrideReason = pendingSaleDiscountApproval.approval().reason();
            saleDiscountApprovalToken = pendingSaleDiscountApproval.approval().lanApprovalToken();
        }

        String paymentMethod = selectedPaymentMethod;
        if (paymentMethod == null || paymentMethod.isBlank()) {
            JOptionPane.showMessageDialog(this, "Select a payment method before checkout.");
            updateCheckoutAvailability();
            return;
        }
        CustomerAccountOption selectedCustomer = getSelectedCustomerAccount();

        boolean chargeCustomerAccount = "ACCOUNT".equals(paymentMethod);
        boolean cashPayment = "CASH".equals(paymentMethod);
        String paymentReference = paymentReferenceField == null ? "" : paymentReferenceField.getText().trim();

        if (chargeCustomerAccount && selectedCustomer == null) {
            JOptionPane.showMessageDialog(this, "Select a customer account for account payment.");
            return;
        }
        if (requiresPaymentReference(paymentMethod) && paymentReference.isBlank()) {
            JOptionPane.showMessageDialog(this,
                    "Enter the card, cheque, or MMG reference number.");
            return;
        }

        BigDecimal cashCollected = BigDecimal.ZERO;
        if (cashPayment) {
            cashCollected = promptForCashCollected(getFinalTotalAmount());
            if (cashCollected == null) {
                return;
            }
        }

        LanApiClient.ChargeAuthorization authorization=null;
        if(chargeCustomerAccount&&selectedCustomer.requireChargeAuthorization){
            authorization=ui.helpers.CustomerChargeAuthorizationDialog.capture(this,selectedCustomer.name);
            if(authorization==null)return;
        }
        checkoutThroughLanApi(showReceiptPreview, paymentMethod, paymentReference, selectedCustomer,
                discountPercent, cashCollected, saleDiscountApprovalToken, saleDiscountOverrideReason,authorization);
    }

    private void startExpenseCheckout(CustomerAccountOption account) {
        var lines = buildCheckoutLines();
        if (lines.stream().anyMatch(LanApiClient.CheckoutLine::miscItem)) {
            JOptionPane.showMessageDialog(this, "Remove miscellaneous items before posting a stock expense.");
            return;
        }
        var authorization = ui.helpers.CustomerChargeAuthorizationDialog.captureExpense(
                this, account.name, SessionManager.getCurrentUserDisplayName());
        if (authorization == null) return;
        var request = new LanApiClient.ExpenseCheckoutRequest(account.expenseStoreId, authorization.representativeName(),
                authorization.signaturePngBase64(), lines.stream().map(line ->
                        new LanApiClient.ExpenseCheckoutLine(line.productId(), line.quantity())).toList());
        pendingExpenseCheckout = new PendingExpenseCheckout(request, UUID.randomUUID().toString());
        submitExpenseCheckout();
    }

    private void submitExpenseCheckout() {
        PendingExpenseCheckout pending = pendingExpenseCheckout;
        checkoutBtn.setEnabled(false);
        checkoutPrintBtn.setEnabled(false);
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this, "sale.expense-checkout",
                () -> LanApiClient.checkoutExpense(pending.request(), pending.key()), result -> {
            pendingExpenseCheckout = null;
            InventoryCatalogCache.refreshAfterMutation().exceptionally(failure -> null);
            SessionDataCache.invalidate("reports:");
            var cart = buildCheckoutLines().stream().map(line ->
                    new LanApiClient.ExpenseCheckoutLine(line.productId(), line.quantity())).toList();
            if (cart.equals(pending.request().lines())) {
                leaveOverrideCart();
                cartModel.setRowCount(0);
                clearPendingManagerApprovals();
                setDiscountFieldValue("0");
                clearHeldCartSelection();
                searchField.setText("");
                updateOverallTotal();
            }
            checkoutBtn.setEnabled(true);
            checkoutPrintBtn.setEnabled(true);
            loadingState.ready(java.time.Instant.now());
            JOptionPane.showMessageDialog(this, result.accountName() + " recorded."
                    + "\nExpense value: " + utils.CurrencyFormatter.format(result.total())
                    + "\nReference: " + result.checkoutId());
            focusProductSearch();
        }, failure -> {
            if (failure instanceof LanApiClient.LanApiException api && !api.retryable()) {
                pendingExpenseCheckout = null;
                checkoutBtn.setEnabled(true);
                checkoutPrintBtn.setEnabled(true);
                loadingState.ready(java.time.Instant.now());
                JOptionPane.showMessageDialog(this, api.getMessage(), "Expense Not Posted", JOptionPane.WARNING_MESSAGE);
                return;
            }
            loadingState.actionFailed("Expense checkout", "Retry the signed checkout to confirm the result.",
                    this::submitExpenseCheckout);
        });
    }

    private java.util.List<LanApiClient.CheckoutLine> buildCheckoutLines(){
        java.util.List<LanApiClient.CheckoutLine> lines = new java.util.ArrayList<>();
        for (int row = 0; row < cartModel.getRowCount(); row++) {
            int productId = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
            PendingPriceApproval priceApproval = pendingPriceOverrideApprovals.get(productId);
            PendingDiscountApproval discountApproval = pendingItemDiscountApprovals.get(productId);
            lines.add(new LanApiClient.CheckoutLine(
                    productId,
                    parseIntOrDefault(cartModel.getValueAt(row, CART_COL_QTY), 0),
                    parseMoneyOrZero(cartModel.getValueAt(row, CART_COL_PRICE)),
                    parsePercentOrZero(cartModel.getValueAt(row, CART_COL_ITEM_DISCOUNT)),
                    priceApproval == null ? null : priceApproval.approval().lanApprovalToken(),
                    priceApproval == null ? null : priceApproval.approval().reason(),
                    discountApproval == null ? null : discountApproval.approval().lanApprovalToken(),
                    discountApproval == null ? null : discountApproval.approval().reason(),
                    isMiscRow(row)?String.valueOf(cartModel.getValueAt(row,CART_COL_NAME)):null,
                    isMiscRow(row)
            ));
        }
        return lines;
    }
    private String loyaltyCartFingerprint(){var customer=getSelectedCustomerAccount();return (customer==null?"":customer.customerId)+":"+getDiscountPercent()+":"+(applyCustomerDiscountBox!=null&&applyCustomerDiscountBox.isSelected())+":"+buildCheckoutLines();}
    private void chooseLoyalty(){
        if(!commitCurrentCartEdit())return;var customer=getSelectedCustomerAccount();if(customer==null || customer.expenseStoreId!=null){JOptionPane.showMessageDialog(this,"Select a customer account first.");return;}
        ui.helpers.LoyaltyDialog.open(this,customer.customerId,points->{
            var current=getSelectedCustomerAccount();if(current==null||current.customerId!=customer.customerId)return;
            if(points==0){loyaltyPoints=0;loyaltyPreviewTotal=null;loyaltyFingerprint=null;updateOverallTotal();return;}
            String fingerprint=loyaltyCartFingerprint();
            var request=new LanApiClient.CheckoutRequest("CARD","PREVIEW",customer.customerId,getDiscountPercent(),BigDecimal.ZERO,pendingSaleDiscountApproval==null?null:pendingSaleDiscountApproval.approval().lanApprovalToken(),pendingSaleDiscountApproval==null?null:pendingSaleDiscountApproval.approval().reason(),buildCheckoutLines(),null,applyCustomerDiscountBox!=null&&applyCustomerDiscountBox.isSelected(),points);
            UUID grant = activeOverrideId();
            String draft = overrideDraft.toString();
            new javax.swing.SwingWorker<com.google.gson.JsonObject,Void>(){
                protected com.google.gson.JsonObject doInBackground()throws Exception{return LanApiClient.loyaltySalePreview(request,grant,draft);}
                protected void done(){try{var result=get();if(!fingerprint.equals(loyaltyCartFingerprint()))return;loyaltyPoints=points;loyaltyFingerprint=fingerprint;loyaltyPreviewTotal=result.get("total").getAsBigDecimal();loyaltyPreviewDiscount=result.get("discount").getAsBigDecimal();updateOverallTotal();JOptionPane.showMessageDialog(MakeASale.this,points+" points = "+utils.CurrencyFormatter.format(loyaltyPreviewDiscount)+" off. New total: "+utils.CurrencyFormatter.format(loyaltyPreviewTotal));}catch(Exception e){ui.helpers.LoyaltyDialog.error(MakeASale.this,e);}}
            }.execute();
        });
    }

    private void checkoutThroughLanApi(boolean showReceiptPreview, String paymentMethod,
                                       String paymentReference, CustomerAccountOption customer,
                                       BigDecimal saleDiscountPercent, BigDecimal cashCollected,
                                       String saleApprovalToken, String saleApprovalReason,
                                       LanApiClient.ChargeAuthorization authorization) {
        var lines=buildCheckoutLines();
        LanApiClient.CheckoutRequest request = new LanApiClient.CheckoutRequest(
                paymentMethod, paymentReference, customer == null ? null : customer.customerId,
                saleDiscountPercent, cashCollected, saleApprovalToken, saleApprovalReason, lines,authorization,
                applyCustomerDiscountBox!=null&&applyCustomerDiscountBox.isSelected(),loyaltyPoints);
        UUID grant = activeOverrideId();
        String draft = overrideDraft.toString();
        String requestFingerprint = request + "|" + grant;
        if (pendingCheckoutKey == null || !requestFingerprint.equals(pendingCheckoutFingerprint)) {
            pendingCheckoutKey = UUID.randomUUID().toString();
            pendingCheckoutFingerprint = requestFingerprint;
        }
        String checkoutKey = pendingCheckoutKey;
        checkoutBtn.setEnabled(false);
        checkoutPrintBtn.setEnabled(false);
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this, "sale.checkout", () -> {
            long checkoutStarted = System.nanoTime();
            LanApiClient.CheckoutResult result;
            try {
                result = LanApiClient.checkout(request, checkoutKey, grant, draft);
                PerformanceDiagnostics.recordAlways("checkout", "server-commit", checkoutStarted,
                        true, lines.size());
            } catch (Exception ex) {
                PerformanceDiagnostics.recordAlways("checkout", "server-commit", checkoutStarted,
                        false, lines.size());
                throw ex;
            }
            ReceiptData receipt = null;
            String receiptError = null;
            String printError = null;
            String printMessage = null;
            String drawerError = null;
            if ("CASH".equals(paymentMethod)) {
                long drawerStarted = System.nanoTime();
                HardwareSettingsManager.PosPrinter printer = HardwareSettingsManager.getDefaultReceiptPrinter();
                EpsonReceiptPrintService.PrintResult drawerResult = EpsonReceiptPrintService.openDrawer(printer);
                PerformanceDiagnostics.recordAlways("checkout", "drawer-command", drawerStarted,
                        drawerResult.successful(), -1);
                if (!drawerResult.successful()) drawerError = drawerResult.message();
            }
            boolean receiptPreviewRequired = showReceiptPreview || !result.autoPrintSaleReceipt();
            if (receiptPreviewRequired) {
                long receiptStarted = System.nanoTime();
                try {
                    receipt = ReceiptBuilder.loadSaleReceipt(result.saleId(),
                            "CASH".equals(paymentMethod) ? result.cashCollected() : null,
                            "CASH".equals(paymentMethod) ? result.changeDue() : null);
                    if (showReceiptPreview && result.autoPrintSaleReceipt()) {
                        HardwareSettingsManager.PosPrinter printer = HardwareSettingsManager.getDefaultReceiptPrinter();
                        printMessage = ReceiptPrinter.printToPosPrinter(receipt, printer, false, false).message();
                    }
                    PerformanceDiagnostics.recordAlways("checkout", "receipt-load-print", receiptStarted,
                            true, -1);
                } catch (Exception ex) {
                    PerformanceDiagnostics.recordAlways("checkout", "receipt-load-print", receiptStarted,
                            false, -1);
                    if (receipt == null) {
                        receiptError = ex.getMessage();
                    } else {
                        printError = ex.getMessage();
                    }
                }
            }
            PerformanceDiagnostics.recordAlways("checkout", "cashier-wait", checkoutStarted,
                    true, lines.size());
            return new CheckoutSnapshot(result, receipt, receiptError, printError, printMessage, drawerError);
        }, snapshot -> {
            LanApiClient.CheckoutResult result = snapshot.result();
            InventoryCatalogCache.refreshAfterMutation().exceptionally(failure -> null);
            pendingCheckoutKey = null;
            pendingCheckoutFingerprint = null;
            String message = "Sale completed successfully.\nReceipt #: " + result.receiptNumber()
                    + "\nSale ID: " + result.saleId();
            if (result.cashDrawerName() != null && !result.cashDrawerName().isBlank()) {
                message += "\nCash Drawer: " + result.cashDrawerName();
            }
            if ("CASH".equals(paymentMethod)) {
                message += "\nCash Collected: " + utils.CurrencyFormatter.format(result.cashCollected())
                        + "\nChange Due: " + utils.CurrencyFormatter.format(result.changeDue());
            }
            if (snapshot.receipt() != null) {
                WindowHelper.showPosWindow(new ReceiptPreview(snapshot.receipt()), this);
            } else if (snapshot.receiptError() != null) {
                message += "\n\nReceipt preview failed: " + snapshot.receiptError();
            }
            if (snapshot.printError() != null) {
                message += "\n\nReceipt printing failed: " + snapshot.printError();
            } else if (showReceiptPreview && result.autoPrintSaleReceipt()) {
                message += "\n\n" + (snapshot.printMessage() == null
                        ? "Receipt printing completed." : snapshot.printMessage());
            } else if (!result.autoPrintSaleReceipt()) {
                message += "\n\nReceipt preview opened for manual letter-size printing.";
            }
            if (snapshot.drawerError() != null) {
                message += "\n\nCash drawer did not open: " + snapshot.drawerError();
            }
            JOptionPane.showMessageDialog(this, message);
            resetOverrideCart();
            cartModel.setRowCount(0);
            clearPendingManagerApprovals();
            setDiscountFieldValue("0");
            clearHeldCartSelection();
            if (paymentReferenceField != null) paymentReferenceField.setText("");
            configureCartTableColumns();
            searchField.setText("");
            loadCustomerAccounts();
            updateOverallTotal();
            checkoutBtn.setEnabled(true);
            checkoutPrintBtn.setEnabled(true);
            loadingState.ready(java.time.Instant.now());
            focusProductSearch();
        }, failure -> {
            checkoutBtn.setEnabled(true);
            checkoutPrintBtn.setEnabled(true);
            loadingState.actionFailed("Sale", failure.getMessage(),
                    () -> checkoutThroughLanApi(showReceiptPreview, paymentMethod, paymentReference,
                            customer, saleDiscountPercent, cashCollected, saleApprovalToken, saleApprovalReason,authorization));
        });
    }

    private void holdCurrentCart() {
        if (!commitCurrentCartEdit()) {
            return;
        }
        if (!PermissionManager.requirePermission(HOLD_CART_PERMISSION, this, "Hold Cart")) {
            refreshPermissionButtons();
            return;
        }
        if (cartModel.getRowCount() == 0) {
            JOptionPane.showMessageDialog(this, "Cart is empty.");
            return;
        }
        CustomerAccountOption selected = getSelectedCustomerAccount();
        if (selected != null && selected.expenseStoreId != null) {
            JOptionPane.showMessageDialog(this, "Select the store expense account after resuming a held cart.");
            return;
        }
        String holdName = JOptionPane.showInputDialog(this, "Hold name / note:", "Hold Cart",
                JOptionPane.PLAIN_MESSAGE);
        if (holdName == null) return;
        CustomerAccountOption customer = getSelectedCustomerAccount();
        handleSaleDiscountEditOverride();
        BigDecimal saleDiscount = parseDiscountPercentOrShowError();
        if (saleDiscount == null) return;
        BigDecimal discountLimit = salesSettings == null || salesSettings.discountLimit() == null
                ? BigDecimal.valueOf(5) : salesSettings.discountLimit();
        String requiredSaleApproval = requiredSaleDiscountApprovalPermission(
                saleDiscount, discountLimit);
        ManagerApprovalService.ApprovalResult saleApproval = null;
        if (requiredSaleApproval != null) {
            if (pendingSaleDiscountApproval == null
                    || !requiredSaleApproval.equals(pendingSaleDiscountApproval.permission())) {
                JOptionPane.showMessageDialog(this,
                        "Manager approval is required before this discounted cart can be held.",
                        "Manager Approval", JOptionPane.WARNING_MESSAGE);
                return;
            }
            saleApproval = pendingSaleDiscountApproval.approval();
        }

        java.util.List<LanApiClient.HeldCartCreateLine> lines = new java.util.ArrayList<>();
        for (int row = 0; row < cartModel.getRowCount(); row++) {
            int productId = parseIntOrDefault(cartModel.getValueAt(row, CART_COL_ID), -1);
            PendingPriceApproval priceApproval = pendingPriceOverrideApprovals.get(productId);
            PendingDiscountApproval discountApproval = pendingItemDiscountApprovals.get(productId);
            lines.add(new LanApiClient.HeldCartCreateLine(
                    productId,
                    parseIntOrDefault(cartModel.getValueAt(row, CART_COL_QTY), 0),
                    parseMoneyOrZero(cartModel.getValueAt(row, CART_COL_PRICE)),
                    parsePercentOrZero(cartModel.getValueAt(row, CART_COL_ITEM_DISCOUNT)),
                    priceApproval == null ? null : priceApproval.approval().lanApprovalToken(),
                    priceApproval == null ? null : priceApproval.approval().reason(),
                    discountApproval == null ? null : discountApproval.approval().lanApprovalToken(),
                    discountApproval == null ? null : discountApproval.approval().reason(),
                    isMiscRow(row)?String.valueOf(cartModel.getValueAt(row,CART_COL_NAME)):null,
                    isMiscRow(row)));
        }
        LanApiClient.HeldCartCreateRequest request = new LanApiClient.HeldCartCreateRequest(
                holdName.trim(), selectedPaymentMethod, customer == null ? null : customer.customerId,
                saleDiscount,
                saleApproval == null ? null : saleApproval.lanApprovalToken(),
                saleApproval == null ? null : saleApproval.reason(),
                lines,applyCustomerDiscountBox!=null&&applyCustomerDiscountBox.isSelected());
        UUID grant = activeOverrideId();
        String fingerprint = request + "|" + grant;
        if (pendingHoldKey == null || !fingerprint.equals(pendingHoldFingerprint)) {
            pendingHoldKey = UUID.randomUUID().toString();
            pendingHoldFingerprint = fingerprint;
        }
        try {
            LanApiClient.HeldCartCreated result = LanApiClient.createHeldCart(request, pendingHoldKey, grant,
                    overrideDraft.toString());
            pendingHoldKey = null;
            pendingHoldFingerprint = null;
            JOptionPane.showMessageDialog(this,
                    "Cart held successfully. Hold ID: " + result.heldCartId());
            resetOverrideCart();
            cartModel.setRowCount(0);
            clearPendingManagerApprovals();
            clearHeldCartSelection();
            configureCartTableColumns();
            updateOverallTotal();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to hold cart: " + ex.getMessage(),
                    "Hold Cart", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void resumeHeldCart() {
        if (!PermissionManager.requirePermission(RESUME_HOLD_PERMISSION, this, "Resume Held Cart")) {
            refreshPermissionButtons();
            return;
        }
        if (cartModel.getRowCount() > 0) {
            int result = JOptionPane.showConfirmDialog(this,
                    "Replace the current cart with a held cart?", "Resume Held Cart",
                    JOptionPane.YES_NO_OPTION);
            if (result != JOptionPane.YES_OPTION) return;
        }
        HeldCartOption selected = pendingResumeHeldCartId == null
                ? selectHeldCart() : new HeldCartOption(pendingResumeHeldCartId);
        if (selected == null) return;
        if (pendingResumeHeldCartId == null || pendingResumeHeldCartId != selected.heldCartId()) {
            pendingResumeHeldCartId = selected.heldCartId();
            pendingResumeKey = UUID.randomUUID().toString();
        }
        try {
            LanApiClient.HeldCartPayload held = LanApiClient.resumeHeldCart(
                    selected.heldCartId(), pendingResumeKey);
            loadHeldCartIntoCurrentCart(held);
            pendingResumeHeldCartId = null;
            pendingResumeKey = null;
            JOptionPane.showMessageDialog(this, "Held cart resumed.");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to resume held cart: " + ex.getMessage(),
                    "Resume Held Cart", JOptionPane.ERROR_MESSAGE);
        }
    }

    private HeldCartOption selectHeldCart() {
        DefaultTableModel model = new DefaultTableModel(
                new Object[]{"Hold ID", "Held At", "Hold Name", "Cashier", "Customer", "Items", "Total"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        try {
            for (LanApiClient.HeldCartSummary held : LanApiClient.listHeldCarts()) {
                String heldAt = Instant.ofEpochMilli(held.createdAtEpochMillis())
                        .atZone(StoreTimeZoneHelper.getStoreZone())
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd hh:mm a"));
                model.addRow(new Object[]{held.heldCartId(), heldAt, held.holdName(), held.userName(),
                        held.customerName(), held.itemCount(), utils.CurrencyFormatter.format(held.total())});
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to load held carts: " + ex.getMessage(),
                    "LAN Service", JOptionPane.ERROR_MESSAGE);
            return null;
        }
        if (model.getRowCount() == 0) {
            JOptionPane.showMessageDialog(this, "There are no held carts for this store.");
            return null;
        }
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowSelectionInterval(0, 0);
        JScrollPane scrollPane = new JScrollPane(table);
        scrollPane.setPreferredSize(new Dimension(780, 280));
        int result = JOptionPane.showConfirmDialog(this, scrollPane, "Select Held Cart",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (result != JOptionPane.OK_OPTION || table.getSelectedRow() < 0) return null;
        int row = table.convertRowIndexToModel(table.getSelectedRow());
        return new HeldCartOption(Integer.parseInt(String.valueOf(model.getValueAt(row, 0))));
    }

    private void loadHeldCartIntoCurrentCart(LanApiClient.HeldCartPayload held) {
        leaveOverrideCart();
        clearPendingManagerApprovals();
        updatingCart = true;
        try {
            cartModel.setRowCount(0);
            for (LanApiClient.HeldCartItem item : held.items()) {
                BigDecimal price = utils.CurrencyFormatter.normalize(item.unitPrice());
                BigDecimal catalogPrice = utils.CurrencyFormatter.normalize(
                        item.catalogPrice() == null ? item.unitPrice() : item.catalogPrice());
                BigDecimal discount = item.discountPercent() == null
                        ? BigDecimal.ZERO : item.discountPercent();
                BigDecimal gross = price.multiply(BigDecimal.valueOf(item.quantity()));
                BigDecimal lineTotal = gross.subtract(gross.multiply(discount)
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)).max(BigDecimal.ZERO);
                cartModel.addRow(new Object[]{item.productId(), item.productName(),
                        searchItemAttributes(item.size(), item.color(), item.flavor()), item.description(), item.sku(),
                        price, item.quantity(), discount, lineTotal, catalogPrice,
                        normalizeProductType(item.productType()), item.categoryId(),item.miscItem()});
            }
        } finally {
            updatingCart = false;
        }
        if (held.paymentMethod() != null && !held.paymentMethod().isBlank()) {
            selectPaymentMethod(held.paymentMethod());
        }
        setDiscountFieldValue(held.saleDiscountPercent() != null
                ? held.saleDiscountPercent().stripTrailingZeros().toPlainString() : "0");
        lastAcceptedSaleDiscountText = "0";
        for (int row = 0; row < cartModel.getRowCount(); row++) {
            handlePriceEditOverrideAtCart(row);
            handleItemDiscountEditOverrideAtCart(row);
        }
        handleSaleDiscountEditOverride();
        selectCustomerById(held.customerId());
        refreshItemAccess(true);
        if(applyCustomerDiscountBox!=null)applyCustomerDiscountBox.setSelected(held.applyCustomerDiscount());
        configureCartTableColumns();
        updateLineTotals();
    }

    private void selectCustomerById(Integer customerId) {
        if (customerId == null) {
            customerAccountBox.setSelectedItem("");
            if (customerAccountBox.getEditor() != null) {
                customerAccountBox.getEditor().setItem("");
            }
            return;
        }
        applyCustomerAccountFilter("", false);
        for (int i = 0; i < customerAccountOptions.size(); i++) {
            CustomerAccountOption option = customerAccountOptions.get(i);
            if (option.customerId == customerId) {
                customerAccountBox.setSelectedItem(option);
                return;
            }
        }
    }

    private void clearHeldCartSelection() {
        clearPendingManagerApprovals();
        applyCustomerAccountFilter("", false);
        customerAccountBox.setSelectedItem("");
        if (customerAccountBox.getEditor() != null) {
            customerAccountBox.getEditor().setItem("");
        }
        selectedPaymentMethod = null;
        if (paymentMethodGroup != null) {
            paymentMethodGroup.clearSelection();
        }
        updatePaymentReferenceEnabled();
        updatePaymentButtonStyles();
        updateCheckoutAvailability();
        if (discountPercentField != null) {
            setDiscountFieldValue("0");
        }
    }

    private void updateOverallTotal() {
        var account = getSelectedCustomerAccount();
        boolean expense = account != null && account.expenseStoreId != null;
        if (subtotalLabel != null) subtotalLabel.setVisible(!expense);
        if (discountAmountLabel != null) discountAmountLabel.setVisible(!expense);
        if (vatAmountLabel != null) vatAmountLabel.setVisible(!expense);
        if (expense) {
            totalLabel.setText("Expense value confirmed on posting");
            return;
        }
        if(loyaltyPoints>0&&!java.util.Objects.equals(loyaltyFingerprint,loyaltyCartFingerprint())){loyaltyPoints=0;loyaltyPreviewTotal=null;loyaltyFingerprint=null;}
        BigDecimal subtotal = getCartGrossSubtotal();
        BigDecimal afterItemDiscounts = utils.CurrencyFormatter.normalize(BigDecimal.valueOf(getCartSubtotal()));
        BigDecimal itemDiscountAmount = getItemDiscountTotal();
        BigDecimal saleDiscountAmount = getDiscountAmount(afterItemDiscounts);
        BigDecimal discountAmount = utils.CurrencyFormatter.normalize(itemDiscountAmount.add(saleDiscountAmount));
        VatCalculation vat = calculateVat(getDiscountPercent());
        BigDecimal vatAmount = vat.amount();
        BigDecimal total = utils.CurrencyFormatter.normalize(
                subtotal.subtract(discountAmount).max(BigDecimal.ZERO).add(vatAmount));
        if (salesSettings == null || salesSettings.roundToNearestTwenty()) {
            total = utils.CurrencyFormatter.roundToNearestTwenty(total);
        }

        if (subtotalLabel != null) {
            subtotalLabel.setText("Subtotal: " + utils.CurrencyFormatter.format(subtotal));
        }
        if (discountAmountLabel != null) {
            discountAmountLabel.setText("Discount: " + utils.CurrencyFormatter.format(discountAmount));
        }
        if (vatAmountLabel != null) {
            vatAmountLabel.setText("VAT: " + utils.CurrencyFormatter.format(vatAmount));
        }
        if(loyaltyPoints>0&&loyaltyPreviewTotal!=null)total=loyaltyPreviewTotal;
        totalLabel.setText("Overall Total: " + utils.CurrencyFormatter.format(total));
        if(loyaltyPoints>0)discountAmountLabel.setText("Discount: "+utils.CurrencyFormatter.format(discountAmount)+" + loyalty "+utils.CurrencyFormatter.format(loyaltyPreviewDiscount));
    }

    private BigDecimal promptForCashCollected(BigDecimal amountDue) {
        BigDecimal due = utils.CurrencyFormatter.normalize(amountDue);

        JDialog dialog = new JDialog(this, "Cash Checkout", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        JPanel content = new JPanel(new BorderLayout(14, 14));
        content.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));

        JPanel fieldsPanel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(6, 6, 6, 6);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;

        JLabel amountDueValue = new JLabel("$" + due.toPlainString());
        amountDueValue.setFont(amountDueValue.getFont().deriveFont(Font.BOLD, 18f));
        JTextField collectedField = new JTextField(due.toPlainString(), 12);
        JLabel changeLabel = new JLabel("Change: $0");
        changeLabel.setFont(changeLabel.getFont().deriveFont(Font.BOLD, 16f));

        gbc.gridx = 0;
        gbc.gridy = 0;
        fieldsPanel.add(new JLabel("Amount Due:"), gbc);
        gbc.gridx = 1;
        fieldsPanel.add(amountDueValue, gbc);

        gbc.gridx = 0;
        gbc.gridy = 1;
        fieldsPanel.add(new JLabel("Cash Collected:"), gbc);
        gbc.gridx = 1;
        fieldsPanel.add(collectedField, gbc);

        gbc.gridx = 0;
        gbc.gridy = 2;
        fieldsPanel.add(new JLabel("Result:"), gbc);
        gbc.gridx = 1;
        fieldsPanel.add(changeLabel, gbc);

        JButton doneButton = new JButton("Done");
        JButton cancelButton = new JButton("Cancel");
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttonPanel.add(cancelButton);
        buttonPanel.add(doneButton);

        content.add(fieldsPanel, BorderLayout.CENTER);
        content.add(buttonPanel, BorderLayout.SOUTH);
        dialog.setContentPane(content);

        final BigDecimal[] result = new BigDecimal[1];

        Runnable updateChange = () -> {
            try {
                String text = collectedField.getText().trim();
                BigDecimal collected = text.isEmpty()
                        ? BigDecimal.ZERO
                        : utils.CurrencyFormatter.normalize(new BigDecimal(text));
                if (collected.compareTo(BigDecimal.ZERO) < 0) {
                    changeLabel.setText("Cash collected cannot be negative.");
                    doneButton.setEnabled(false);
                    return;
                }

                BigDecimal difference = collected.subtract(due).setScale(2, RoundingMode.HALF_UP);
                if (difference.compareTo(BigDecimal.ZERO) < 0) {
                    changeLabel.setText("Short: $" + difference.abs().toPlainString());
                    doneButton.setEnabled(false);
                } else {
                    changeLabel.setText("Change: $" + difference.toPlainString());
                    doneButton.setEnabled(true);
                }
            } catch (NumberFormatException ex) {
                changeLabel.setText("Enter a valid cash amount.");
                doneButton.setEnabled(false);
            }
        };

        collectedField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                SwingUtilities.invokeLater(updateChange);
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                SwingUtilities.invokeLater(updateChange);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                SwingUtilities.invokeLater(updateChange);
            }
        });

        doneButton.addActionListener(e -> {
            try {
                result[0] = utils.CurrencyFormatter.normalize(new BigDecimal(collectedField.getText().trim()));
                dialog.dispose();
            } catch (NumberFormatException ex) {
                changeLabel.setText("Enter a valid cash amount.");
                doneButton.setEnabled(false);
            }
        });
        cancelButton.addActionListener(e -> dialog.dispose());
        dialog.getRootPane().setDefaultButton(doneButton);

        updateChange.run();
        dialog.pack();
        dialog.setMinimumSize(new Dimension(360, dialog.getHeight()));
        dialog.setLocationRelativeTo(this);
        SwingUtilities.invokeLater(() -> {
            collectedField.requestFocusInWindow();
            collectedField.selectAll();
        });
        dialog.setVisible(true);
        return result[0];
    }

    private static class PromptTextField extends JTextField {
        private String prompt;

        private PromptTextField(String prompt) {
            this.prompt = prompt == null ? "" : prompt;
        }

        private void setPrompt(String prompt) {
            this.prompt = prompt == null ? "" : prompt;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (!getText().isEmpty() || prompt.isBlank()) {
                return;
            }

            Graphics2D g2 = (Graphics2D) graphics.create();
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(DeckersPalette.muted());
            g2.setFont(getFont());
            Insets insets = getInsets();
            FontMetrics metrics = g2.getFontMetrics();
            int y = ((getHeight() - metrics.getHeight()) / 2) + metrics.getAscent();
            g2.drawString(prompt, insets.left, y);
            g2.dispose();
        }
    }

    private static class PromptComboBoxEditor extends javax.swing.plaf.basic.BasicComboBoxEditor {
        private final PromptTextField promptField;

        private PromptComboBoxEditor(String prompt) {
            promptField = new PromptTextField(prompt);
            editor = promptField;
        }

        @Override
        public Component getEditorComponent() {
            return promptField;
        }
    }

    static List<CustomerAccountOption> matchingCustomerAccounts(List<CustomerAccountOption> options, String text) {
        String filter = text.trim();
        if (filter.isBlank()) return options;
        String phoneDigits = phoneSearchDigits(filter);
        return options.stream().filter(option -> option.matches(filter, phoneDigits)).toList();
    }

    private static String phoneSearchDigits(String text) {
        if (text == null) return "";
        String compact = text.replaceAll("[\\s\\p{Z}().-]", "");
        if (!compact.matches("\\+?[0-9]+")) return "";
        if (compact.startsWith("+")) return compact.substring(1);
        return compact.startsWith("00") ? compact.substring(2) : compact;
    }

    static final class CustomerAccountOption {
        private final int customerId;
        private final Integer expenseStoreId;
        private final String accountNumber;
        private final String name;
        private final List<String> phoneNumbers;
        private final BigDecimal creditLimit;
        private final BigDecimal currentBalance;
        private final BigDecimal availableCredit;

        private final String customerTypeName;
        private final boolean requireChargeAuthorization;
        private final boolean salesDiscountEnabled;private final BigDecimal salesDiscountPercent;

        CustomerAccountOption(LanApiClient.CustomerAccount account) {
            this(account.customerId(), null, account.accountNumber(), account.customerName(), account.creditLimit(),
                    account.currentBalance(), account.availableCredit(), account.customerTypeName(),
                    account.requireChargeAuthorization(), account.salesDiscountEnabled(), account.salesDiscountPercent(),
                    Stream.of(account.phone(), account.additionalPhone1(), account.additionalPhone2())
                            .map(MakeASale::phoneSearchDigits)
                            .filter(digits -> !digits.isEmpty())
                            .map(digits -> digits.length() == 7 ? "592" + digits : digits)
                            .toList());
        }

        CustomerAccountOption(LanApiClient.StoreExpenseAccount expense) {
            this(0, expense.storeId(), "", expense.name(), null, null, null, "", true, false, null, List.of());
        }

        private CustomerAccountOption(int customerId, Integer expenseStoreId, String accountNumber, String name,
                                      BigDecimal creditLimit, BigDecimal currentBalance, BigDecimal availableCredit,
                                      String customerTypeName, boolean requireChargeAuthorization,
                                      boolean salesDiscountEnabled, BigDecimal salesDiscountPercent,
                                      List<String> phoneNumbers) {
            this.customerId = customerId;
            this.expenseStoreId = expenseStoreId;
            this.accountNumber = accountNumber == null ? "" : accountNumber;
            this.name = name == null ? "" : name;
            this.phoneNumbers = phoneNumbers;
            this.creditLimit = creditLimit == null ? BigDecimal.ZERO : creditLimit;
            this.currentBalance = currentBalance == null ? BigDecimal.ZERO : currentBalance;
            this.availableCredit = availableCredit == null ? BigDecimal.ZERO : availableCredit;

            this.customerTypeName = customerTypeName == null ? "" : customerTypeName;
            this.requireChargeAuthorization=requireChargeAuthorization;
            this.salesDiscountEnabled=salesDiscountEnabled;this.salesDiscountPercent=salesDiscountPercent==null?BigDecimal.ZERO:salesDiscountPercent;
        }

        @Override
        public String toString() {
            if (expenseStoreId != null) return name;
            String accountLabel = accountNumber.isBlank() ? "" : accountNumber + " - ";
            String typeLabel = utils.CustomerAccountTypes.isBusiness(customerTypeName) ? "Business" : "Personal";
            String customerTypeLabel = customerTypeName.isBlank() ? "" : " / " + customerTypeName;
            return accountLabel + name + " [" + typeLabel + customerTypeLabel + "] (Available: $" + availableCredit + ")";
        }

        private boolean matches(String filter, String phoneDigits) {
            String normalized = filter.toLowerCase();
            return accountNumber.toLowerCase().contains(normalized)
                    || name.toLowerCase().contains(normalized)
                    || (expenseStoreId != null && "deckers expense".contains(normalized))
                    || toString().toLowerCase().contains(normalized)
                    || (!phoneDigits.isEmpty() && phoneNumbers.stream().anyMatch(phone -> phone.contains(phoneDigits)));
        }

        private boolean matchesExact(String value) {
            String normalized = value == null ? "" : value.trim();
            return normalized.equalsIgnoreCase(toString())
                    || normalized.equalsIgnoreCase(accountNumber)
                    || normalized.equalsIgnoreCase(name);
        }
    }

    private record HeldCartOption(int heldCartId) {
    }

}

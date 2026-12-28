package ui.screens.customorders;

import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.PrintMaterialOption;
import services.CustomOrderDataService.PrintSizePresetOption;
import services.CustomOrderDataService.VariantOption;

import javax.swing.*;
import ui.design.DeckersPalette;
import ui.helpers.ThemeManager;
import ui.helpers.StoreTimeZoneHelper;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

class CustomOrdersNewOrderTabPanel extends JPanel {
    private final JLabel cartCount=new JLabel(),cartAmount=new JLabel();
    private final JLabel cartBase=new JLabel(),cartPrint=new JLabel(),paymentBase=new JLabel(),paymentPrint=new JLabel();
    private final JLabel paymentItemCount=new JLabel("Items"),adjustment=new JLabel();
    private final JPanel adjustmentRow=paymentRow(new JLabel("Discounts & rounding"),adjustment);
    private final JPanel cartTools=new JPanel(new FlowLayout(FlowLayout.TRAILING,5,0));
    private final JPanel amountsFooter=new JPanel(new BorderLayout(14,0));
    private OrderPieceTable pieces;
    private OrderPrintPanel printing;
    private OrderCartScan cartScan;
    final DefaultListModel<String> quantitySummaryModel=new DefaultListModel<>();
    final JList<String> quantitySummaryList=new JList<>(quantitySummaryModel);
    final JToggleButton cartExpansionButton=new JToggleButton("Show individual cart lines ▸");
    private final Color BG = DeckersPalette.background();
    private final Color PANEL = DeckersPalette.surface();
    private final Color PANEL_ALT = DeckersPalette.tableStripe();
    private final Color FIELD_BG = DeckersPalette.fieldBackground();
    private final Color BORDER = DeckersPalette.border();
    private final Color TEXT = DeckersPalette.text();
    private final Color MUTED = DeckersPalette.muted();
    private static final Color ACCENT = new Color(37, 99, 235);
    private static final Color ACCENT_DARK = new Color(29, 78, 216);
    private static final Color TEAL = new Color(20, 184, 166);
    private static final Color AMBER = new Color(245, 158, 11);
    private static final Color DANGER = new Color(185, 28, 28);

    final JCheckBox pricePendingBox = new JCheckBox("Price pending — calculate after production");
    final CustomerInfoPanel customerInfoPanel;
    private final JButton accountShortcut=new JButton("Select account…");
    final JCheckBox storeExpenseBox = new JCheckBox();
    private final JPanel paymentFields = new JPanel(new GridBagLayout());
    final JLabel paymentTotalLabel = new JLabel();
    final JButton depositButton=new JButton("Deposit"), fullButton=new JButton("Full");
    private final JLabel referenceLabel=new JLabel("Payment reference"),reasonLabel=new JLabel("Deposit override reason");
    private final JButton previousButton=new JButton("Back"),nextButton=new JButton("Review order");
    final JCheckBox dueDateEnabledBox;
    final DatePickerField dueDateField;
    final JTextArea orderNotesArea;
    final JTextField itemLookupField;
    private CustomOrderItemSearch itemSearch;
    final JComboBox<CustomItemOption> orderItemBox;
    final JButton inventoryItemButton = new JButton("Add from Inventory...");
    private List<JComponent> singleItemSelectors = List.of();
    private boolean itemBatchActive;
    private boolean customerBatchActive;
    final JButton customerItemButton = new JButton("Customer Item");
    final JButton editCustomerItemButton = new JButton("Edit Details");
    final JLabel customerItemSummary = new JLabel(" ");
    final JComboBox<VariantOption> variantBox;
    final JTextField linePriceField;
    final JLabel priceRateUnitLabel;
    final JComboBox<PrintMaterialOption> printMaterialBox;
    final JComboBox<PrintSizePresetOption> printSizePresetBox;
    final JTextField printChargeField;
    final JTextField printLineCountField;
    final JTextField printDescriptionField;
    final JTextField printColorField = new JTextField();
    final CustomOrderPrintLines printLines = new CustomOrderPrintLines(this::styleInput);
    final JCheckBox individualPrintTextBox = new JCheckBox("Different names / text per shirt (optional)");
    final JLabel printAddonSummaryLabel;
    DefaultTableModel printAddonModel;
    JTable printAddonTable;
    final JTextField lineQuantityField;
    final CustomOrderItemPictures itemPictures = new CustomOrderItemPictures();
    final CustomOrderSizeSetEditor sizeSetEditor = new CustomOrderSizeSetEditor();
    final JTextField lineDiscountPercentField;
    final JTextField lineDiscountReasonField;
    final JTextField priceOverrideReasonField;
    final JComboBox<String> designOrientationBox = new JComboBox<>(new String[]{"Select orientation", "Portrait", "Landscape"});
    final JTextField widthField;
    final JTextField lengthField;
    final JLabel areaCalculationLabel;
    final JComboBox<String> designPlacementBox;
    final JTextField designPlacementField;
    final JTextArea lineNotesArea;
    final DefaultTableModel orderLineModel;
    final JTable orderLineTable;
    final JButton addLineButton;
    final JButton cancelLineEditButton = new JButton("Cancel Edit");
    final JLabel fileSummaryLabel = new JLabel("No files attached.");
    final JLabel lineCountLabel;
    final JLabel orderTotalLabel;
    final JLabel minimumDepositLabel;
    final JLabel reviewLineCountLabel;
    final JLabel reviewOrderTotalLabel;
    final JLabel reviewMinimumDepositLabel;
    record ReviewRow(String item,String total,String details) {}
    final DefaultListModel<ReviewRow> reviewLineModel;
    final JLabel customerSummaryLabel;
    final JLabel paymentMinimumDepositLabel;
    final JLabel depositOverrideNoticeLabel;
    final JTextField depositOverrideReasonField;
    final ButtonGroup paymentMethodGroup;
    final JToggleButton cashPaymentButton;
    final JToggleButton cardPaymentButton;
    final JToggleButton chequePaymentButton;
    final JToggleButton mmgPaymentButton;
    final JToggleButton accountPaymentButton;
    final JTextField paymentReferenceField;
    final JTextField upfrontPaymentField;
    final JLabel balanceDueLabel;
    final List<JComponent> areaLineComponents = new ArrayList<>();

    private final CardLayout stepLayout = new CardLayout();
    private final JPanel stepCards = new JPanel(stepLayout);
    private final List<JToggleButton> stepButtons = new ArrayList<>();
    private JButton saveOrderButton;
    private JButton saveAndPrintOrderButton;
    private boolean alwaysPrintOrderSlip;
    private int currentStep;

    CustomOrdersNewOrderTabPanel(Handler handler) {
        super(new BorderLayout(8, 8));
        // This workflow owns a complete high-contrast palette. The global theme
        // pass otherwise replaces only some of these colors, producing dark text
        // on dark tiles/buttons (most visibly with the Windows light theme).
        putClientProperty("SmartStock.preserveThemeColors", Boolean.TRUE);
        setBorder(new EmptyBorder(8, 8, 8, 8));
        setBackground(BG);
        stepCards.setBackground(BG);

        dueDateEnabledBox = new JCheckBox("Due date");
        dueDateField = new DatePickerField();
        dueDateField.setEnabled(false);
        dueDateEnabledBox.addActionListener(e -> dueDateField.setEnabled(dueDateEnabledBox.isSelected()));
        orderNotesArea = new JTextArea(4, 30);
        orderNotesArea.setLineWrap(true);
        orderNotesArea.setWrapStyleWord(true);

        orderItemBox = new JComboBox<>();
        itemLookupField = new JTextField();
        itemLookupField.setToolTipText(
                "Search by item name, department, item type, brand, variant, SKU, or barcode. Words can be entered in any order.");
        JButton itemLookupButton = new JButton("Lookup");
        variantBox = new JComboBox<>();
        linePriceField = new JTextField();
        priceRateUnitLabel = new JLabel(" ");
        printMaterialBox = new JComboBox<>();
        printSizePresetBox = new JComboBox<>();
        printChargeField = new JTextField("0");
        printLineCountField = new JTextField("1");
        printDescriptionField = new JTextField();
        printAddonSummaryLabel = new JLabel("No print add-ons added.");
        printAddonSummaryLabel.setForeground(MUTED);
        lineQuantityField = new JTextField("1", 6);
        lineDiscountPercentField = new JTextField("0", 6);
        lineDiscountReasonField = new JTextField();
        priceOverrideReasonField = new JTextField();
        widthField = new JTextField();
        lengthField = new JTextField();
        areaCalculationLabel = new JLabel(" ");
        designPlacementBox = new JComboBox<>();
        designPlacementField = new JTextField();
        lineNotesArea = new JTextArea(5, 24);
        lineNotesArea.setLineWrap(true);
        lineNotesArea.setWrapStyleWord(true);
        addLineButton = new JButton("Add Line");

        lineCountLabel = summaryTile("Lines", "0", TEAL);
        orderTotalLabel = summaryTile("Order Total", "$0", ACCENT);
        minimumDepositLabel = summaryTile("Minimum Deposit", "$0", AMBER);

        orderLineModel = new DefaultTableModel(new Object[]{"Item ID", "Variant ID", "Item", "Size / Variant", "Pricing", "Total", "Details", "Notes", "Width", "Length", "Dimension Unit", "Area", "Area Unit", "Area Price", "Print Material ID", "Print Material", "Print Preset ID", "Print Size", "Print Charge", "Base Price", "Print Lines", "Print Add Ons", "Print Add On Data", "Original Total", "Discount %", "Discount Amount", "Discount Reason", "Min Deposit %", "Original Base Price", "Override Price", "Override Reason", "Files", "Size", "Colour", "Shirt #"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        orderLineTable = new JTable(orderLineModel);
        orderLineTable.setRowHeight(30);
        orderLineTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        hideColumn(orderLineTable, 0);
        hideColumn(orderLineTable, 1);
        for (int hiddenColumn = 8; hiddenColumn <= 20; hiddenColumn++) {
            hideColumn(orderLineTable, hiddenColumn);
        }
        hideColumn(orderLineTable, 22);
        hideColumn(orderLineTable, 23);
        for (int hiddenColumn = 24; hiddenColumn <= 30; hiddenColumn++) {
            hideColumn(orderLineTable, hiddenColumn);
        }
        orderLineTable.moveColumn(orderLineTable.getColumnModel().getColumnIndex("Size"), 4);
        orderLineTable.moveColumn(orderLineTable.getColumnModel().getColumnIndex("Colour"), 5);
        orderLineTable.moveColumn(orderLineTable.getColumnModel().getColumnIndex("Shirt #"), 6);
        orderLineTable.getColumn("Shirt #").setPreferredWidth(65);
        orderLineTable.getColumn("Size").setPreferredWidth(100);
        orderLineTable.getColumn("Colour").setPreferredWidth(110);
        orderLineTable.getColumn("Item").setPreferredWidth(220);
        orderLineTable.getColumn("Size / Variant").setPreferredWidth(160);
        orderLineTable.getColumn("Pricing").setPreferredWidth(90);
        orderLineTable.getColumn("Total").setPreferredWidth(90);
        orderLineTable.getColumn("Details").setPreferredWidth(360);
        orderLineTable.getColumn("Notes").setPreferredWidth(320);
        orderLineTable.getColumn("Print Add Ons").setPreferredWidth(260);
        styleTable(orderLineTable);

        reviewLineCountLabel = new JLabel("Lines: 0");
        reviewOrderTotalLabel = new JLabel("Order Total: $0");
        reviewMinimumDepositLabel = new JLabel("Minimum Deposit Required: $0");
        reviewLineModel = new DefaultListModel<>();
        customerInfoPanel = new CustomerInfoPanel();
        customerSummaryLabel = new JLabel("Customer details will appear here before payment.");
        paymentMinimumDepositLabel = new JLabel("Minimum Deposit Required: $0");
        depositOverrideNoticeLabel = new JLabel(" ");
        depositOverrideReasonField = new JTextField();
        paymentMethodGroup = new ButtonGroup();
        cashPaymentButton = createPaymentMethodButton("Cash", "CASH", handler);
        cardPaymentButton = createPaymentMethodButton("Card", "CARD", handler);
        chequePaymentButton = createPaymentMethodButton("Cheque", "CHEQUE", handler);
        mmgPaymentButton = createPaymentMethodButton("MMG", "MMG", handler);
        accountPaymentButton = createPaymentMethodButton("Account", "ACCOUNT", handler);
        paymentReferenceField = new JTextField();
        upfrontPaymentField = new JTextField("0", 10);
        balanceDueLabel = new JLabel("Balance Due: $0");
        styleFormControls();

        // Initialize shared controls without mounting the retired editor.
        buildLinesStep(handler,itemLookupButton);
        stepCards.add(buildCart(handler),"Lines");
        stepCards.add(buildReviewStep(), "Review");
        stepCards.add(buildConfirmation(handler), "Confirm");

        add(buildStepper(handler), BorderLayout.NORTH);
        add(stepCards, BorderLayout.CENTER);
        add(buildNavigation(handler), BorderLayout.SOUTH);

        wire(handler, itemLookupButton);
        updateStepButtons();
    }

    private JPanel buildLinesStep(Handler handler, JButton itemLookupButton) {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBackground(BG);
        panel.add(buildSummaryTiles(), BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBackground(PANEL);
        form.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                new EmptyBorder(8, 8, 8, 8)
        ));
        GridBagConstraints gbc = formGbc();
        JButton addPlacementButton = new JButton("Add Placement");
        JButton printSheetButton = new JButton("Print Add-ons...");
        JButton quickPickButton = new JButton("Quick Picks");
        styleButton(quickPickButton, PANEL_ALT);
        quickPickButton.addActionListener(e -> handler.quickPicks());
        JButton discountButton = new JButton("Discount...");
        JButton removeLineButton = new JButton("Delete Line");
        styleButton(itemLookupButton, ACCENT_DARK);
        styleButton(addPlacementButton, ACCENT_DARK);
        styleButton(printSheetButton, PANEL_ALT);
        styleButton(addLineButton, TEAL);
        styleButton(sizeSetEditor.button, PANEL_ALT);
        styleButton(discountButton, AMBER);
        styleButton(removeLineButton, DANGER);

        JPanel leftColumn = new JPanel(new GridBagLayout());
        leftColumn.setOpaque(false);
        JPanel rightColumn = new JPanel(new GridBagLayout());
        rightColumn.setOpaque(false);
        GridBagConstraints leftGbc = formGbc();
        GridBagConstraints rightGbc = formGbc();

        JPanel topFields = new JPanel(new GridBagLayout());
        topFields.setOpaque(false);
        GridBagConstraints topGbc = formGbc();
        addField(topFields, topGbc, 0, "Search / Scan:", buildLookupPanel(itemLookupButton,quickPickButton));
        JPanel itemSelection = new JPanel(new BorderLayout(8, 0));
        itemSelection.setOpaque(false);
        itemSelection.add(orderItemBox, BorderLayout.CENTER);
        JPanel customerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        customerActions.setOpaque(false);
        styleButton(customerItemButton, ACCENT_DARK);
        styleButton(editCustomerItemButton, ACCENT_DARK);
        JButton manual = new JButton("Manual Item...");
        styleButton(manual, ACCENT_DARK);
        manual.setVisible(managers.PermissionManager.hasPermission("MANUAL_CUSTOM_ORDER_ENTRY"));
        singleItemSelectors = List.of(itemLookupField, itemLookupButton, quickPickButton, orderItemBox,
                customerItemButton, manual, sizeSetEditor.button);
        manual.addActionListener(e -> handler.manualEntry(false));
        customerActions.add(manual);
        styleButton(inventoryItemButton, ACCENT_DARK);
        customerActions.add(inventoryItemButton);
        inventoryItemButton.addActionListener(e -> handler.inventoryItem());
        customerActions.add(customerItemButton);
        customerActions.add(editCustomerItemButton);
        editCustomerItemButton.setVisible(false);
        customerItemButton.addActionListener(e -> handler.customerItem());
        editCustomerItemButton.addActionListener(e -> handler.customerItem());
        itemSelection.add(customerActions, BorderLayout.EAST);
        itemSelection.add(customerItemSummary, BorderLayout.SOUTH);
        addField(topFields, topGbc, 1, "Item:", itemSelection);
        addField(topFields, topGbc, 2, "Variant:", variantBox);
        pricePendingBox.setOpaque(false);pricePendingBox.setForeground(TEXT);
        pricePendingBox.setToolTipText("Requires permission or a manager override when saving. Optional deposits are accepted.");
        pricePendingBox.addActionListener(e -> handler.pendingPricingChanged());
        pricePendingBox.setText("Price pending");
        addField(topFields, topGbc, 4, "Sizes:", sizeSetEditor);

        addField(leftColumn, leftGbc, 0, "Price / Rate:", buildPriceRatePanel());
        addField(leftColumn, leftGbc, 1, "Price Reason:", priceOverrideReasonField);
        addTrackedField(areaLineComponents, leftColumn, leftGbc, 2, "Width:", widthField);
        addTrackedField(areaLineComponents, leftColumn, leftGbc, 3, "Length:", lengthField);
        leftGbc.gridx = 1;
        addTrackedField(areaLineComponents, leftColumn, leftGbc, 4, "Design orientation:", designOrientationBox);
        leftGbc.gridy = 5;
        leftColumn.add(areaCalculationLabel, leftGbc);
        areaLineComponents.add(areaCalculationLabel);
        leftGbc.gridx=0;leftGbc.gridy=6;leftGbc.gridwidth=2;
        leftGbc.weightx=1;leftGbc.weighty=1;leftGbc.fill=GridBagConstraints.BOTH;
        leftColumn.add(itemPictures,leftGbc);

        addField(rightColumn, rightGbc, 0, "Design Placement:", buildDesignPlacementPanel(addPlacementButton));
        JScrollPane notesScroll = new JScrollPane(lineNotesArea);
        notesScroll.setPreferredSize(new Dimension(360, 96));
        addField(rightColumn, rightGbc, 1, "Description / notes", notesScroll);
        addField(rightColumn, rightGbc, 2, "Quantity:", lineQuantityField);
        JPanel lineButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        lineButtons.setOpaque(false);
        lineButtons.add(printSheetButton);

        JButton attachFilesButton = new JButton("Attach Files...");
        styleButton(attachFilesButton, PANEL_ALT);
        lineButtons.add(attachFilesButton);
        lineButtons.add(fileSummaryLabel);
        lineButtons.add(addLineButton);
        JButton editLineButton = new JButton("Edit Line");
        styleButton(editLineButton, PANEL_ALT);
        editLineButton.addActionListener(e -> handler.editOrderLine());
        JButton editSetButton = new JButton("Edit Set");
        styleButton(editSetButton, PANEL_ALT);
        editSetButton.addActionListener(e -> handler.editOrderSet());
        JButton removeSetButton = new JButton("Remove Set");
        styleButton(removeSetButton, DANGER);
        removeSetButton.addActionListener(e -> handler.removeOrderSet());
        styleButton(cancelLineEditButton, PANEL_ALT);
        cancelLineEditButton.setVisible(false);
        lineButtons.add(cancelLineEditButton);
        cancelLineEditButton.addActionListener(e -> handler.cancelLineEdit());
        JButton editFilesButton = new JButton("Edit Cart Files...");
        styleButton(editFilesButton, PANEL_ALT);
        editFilesButton.addActionListener(e -> handler.editLineFiles());
        lineButtons.add(discountButton);
        JLabel quantityNote = new JLabel("Show cart lines to see every shirt and its print text.");
        quantityNote.setForeground(MUTED);
        lineButtons.add(quantityNote);
        rightGbc.gridx = 1;
        rightGbc.gridy = 3;
        rightColumn.add(lineButtons, rightGbc);
        rightGbc.gridy = 4;
        rightGbc.insets = new Insets(6, 4, 4, 4);
        rightColumn.add(printAddonSummaryLabel, rightGbc);
        addColumnBottomGlue(rightColumn, rightGbc, 5);

        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.gridwidth = 2;
        gbc.weightx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        form.add(topFields, gbc);
        gbc.gridwidth = 1;
        gbc.gridx = 0;
        gbc.gridy = 1;
        gbc.weightx = 0.48;
        gbc.weighty = 0;
        gbc.anchor = GridBagConstraints.NORTH;
        gbc.fill = GridBagConstraints.BOTH;
        form.add(leftColumn, gbc);
        gbc.gridx = 1;
        gbc.weightx = 0.52;
        form.add(rightColumn, gbc);

        gbc.gridx = 0;
        gbc.gridy = 2;
        gbc.gridwidth = 2;
        gbc.weightx = 1;
        gbc.weighty = 1;
        gbc.fill = GridBagConstraints.BOTH;
        form.add(Box.createVerticalGlue(), gbc);
        gbc.gridwidth = 1;
        gbc.weighty = 0;

        JPanel hiddenPrintPanel = buildPrintAddonsPanel(new JPanel());
        hiddenPrintPanel.setVisible(false);
        form.add(hiddenPrintPanel, gbc);

        JScrollPane cartScroll = new JScrollPane(orderLineTable);
        cartScroll.setPreferredSize(new Dimension(0, 210));
        cartScroll.getViewport().setBackground(PANEL);
        cartScroll.setBorder(BorderFactory.createLineBorder(BORDER));
        JPanel cartPanel = new JPanel(new BorderLayout(4, 4));
        cartPanel.setBackground(BG);
        cartPanel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(BORDER),
                "Cart Lines",
                javax.swing.border.TitledBorder.LEFT,
                javax.swing.border.TitledBorder.TOP,
                getFont().deriveFont(Font.BOLD),
                TEXT
        ));
        JPanel cartContents=new JPanel(new BorderLayout(4,4));
        JList<String> quantitySummary=quantitySummaryList;
        quantitySummary.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane summaryScroll=new JScrollPane(quantitySummary);
        summaryScroll.setPreferredSize(new Dimension(0,150));
        JToggleButton expandCart=cartExpansionButton;
        JPanel cartViews=new JPanel(new CardLayout());
        cartViews.add(summaryScroll,"groups");cartViews.add(cartScroll,"lines");
        cartContents.add(expandCart,BorderLayout.NORTH);cartContents.add(cartViews,BorderLayout.CENTER);
        cartPanel.add(cartContents, BorderLayout.CENTER);
        JPanel cartActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        cartActions.setOpaque(false);
        cartActions.add(editLineButton);
        cartActions.add(editFilesButton);
        cartActions.add(removeLineButton);
        cartActions.add(editSetButton);
        cartActions.add(removeSetButton);
        Runnable updateCartActions = () -> {
            boolean expanded = expandCart.isSelected();
            boolean setSelected = handler.cartSetSelected();
            editLineButton.setVisible(expanded && !setSelected);
            removeLineButton.setVisible(expanded && !setSelected);
            editFilesButton.setVisible(expanded);
            editSetButton.setVisible(!expanded || setSelected);
            removeSetButton.setVisible(!expanded || setSelected);
            editSetButton.setEnabled(setSelected);
            removeSetButton.setEnabled(setSelected);
        };
        quantitySummary.addListSelectionListener(e -> updateCartActions.run());
        orderLineTable.getSelectionModel().addListSelectionListener(e -> updateCartActions.run());
        expandCart.addActionListener(e->{
            ((CardLayout)cartViews.getLayout()).show(cartViews,expandCart.isSelected()?"lines":"groups");
            expandCart.setText(expandCart.isSelected()?"Hide individual cart lines ▾":"Show individual cart lines ▸");
            updateCartActions.run();
        });
        updateCartActions.run();
        cartPanel.add(cartActions, BorderLayout.SOUTH);

        panel.add(new JScrollPane(form), BorderLayout.CENTER);
        panel.add(cartPanel, BorderLayout.SOUTH);

        addPlacementButton.addActionListener(e -> handler.addPlacement());
        printSheetButton.addActionListener(e -> openPrintAddonSheet(handler));
        addLineButton.addActionListener(e -> handler.addOrderLine());
        attachFilesButton.addActionListener(e -> handler.selectLineFiles());
        discountButton.addActionListener(e -> handler.editLineDiscount());
        removeLineButton.addActionListener(e -> handler.removeOrderLine());
        return panel;
    }

    boolean hasUnappliedPrint(){return printing.unfinished();}

    void cartCatalog(List<PrintMaterialOption> materials,List<String> placements) {
        printing.catalog(materials,placements,managers.PermissionManager.hasPermission("MANUAL_CUSTOM_ORDER_ENTRY"));
    }

    void cartContents(List<CustomOrders.CartLine> lines,boolean pending,java.math.BigDecimal total) {
        int n=lines.stream().mapToInt(OrderPieces::quantity).sum();
        cartCount.setText(n+(n==1?" piece":" pieces"));
        var fees=lines.stream().map(l->l.request().printCharge()).filter(java.util.Objects::nonNull)
                .reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add);
        var base=lines.stream().map(l->{
            var r=l.request();
            return java.util.Objects.requireNonNullElse(r.originalLineTotal(),r.unitPrice())
                    .subtract(java.util.Objects.requireNonNullElse(r.printCharge(),java.math.BigDecimal.ZERO));
        }).reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add);
        cartAmount.setText(pending?"Pending":currency(total));
        cartBase.setText(pending?"Pending":currency(base));
        cartPrint.setText(pending?"Pending":currency(fees));
        paymentItemCount.setText("Items · "+cartCount.getText());
        paymentBase.setText(cartBase.getText());
        paymentPrint.setText(cartPrint.getText());
        var difference=total.subtract(base.add(fees));
        adjustmentRow.setVisible(!pending&&difference.signum()!=0);
        adjustment.setText((difference.signum()<0?"−":"+")+currency(difference.abs()));
        if(stepButtons.size()>1)stepButtons.get(1).setText("Review ("+n+")");
        printing.refresh(lines,pending);
        pieces.refresh(lines,pending);
    }

    private JComponent buildCart(Handler handler) {
        pieces=new OrderPieceTable(selection->printing.selected(selection),handler::resize,handler::editPiece);
        printing=new OrderPrintPanel(handler::replaceCart,pieces::choose);
        JPanel tools=new JPanel(new GridLayout(1,0,6,0));tools.setOpaque(false);
        for(String text:List.of("Custom","Inventory","Manual","Customer","Quick Picks")){
            if(text.equals("Manual")&&!managers.PermissionManager.hasPermission("MANUAL_CUSTOM_ORDER_ENTRY"))continue;
            JButton b=shortcut(text,text.equals("Quick Picks")?handler::quickPicks:()->handler.chooseItems(text));
            Color tint=switch(text){
                case "Customer" -> ACCENT;
                case "Manual" -> DeckersPalette.ORANGE;
                case "Inventory" -> TEAL;
                default -> DeckersPalette.PURPLE;
            };
            b.setIcon(OrdersIcons.icon("plus",tint,16));
            b.setIconTextGap(3);
            b.setMargin(new Insets(2,2,2,2));
            b.setPreferredSize(new Dimension(115,38));
            b.setForeground(TEXT);
            b.setBorder(BorderFactory.createLineBorder(DeckersPalette.sectionBorder(tint)));
            tools.add(b);
        }
        JPanel actions=new JPanel(new GridLayout(1,0,6,0));actions.setOpaque(false);
        actions.add(shortcut("Edit",()->handler.editPiece(pieces.highlighted())));
        actions.add(shortcut("Pricing",()->handler.piecePricing(pieces.highlighted())));
        actions.add(shortcut("Files",()->handler.pieceFiles(pieces.highlighted())));
        actions.add(shortcut("Remove checked",()->handler.deletePieces(pieces.checked())));
        for(Component c:actions.getComponents())((JButton)c).setBorder(new EmptyBorder(7,2,7,2));
        cartCount.setForeground(MUTED);
        cartAmount.setFont(cartAmount.getFont().deriveFont(Font.BOLD,17f));
        cartAmount.setForeground(DeckersPalette.dark()?TEXT:DeckersPalette.PURPLE);
        JPanel left=OrderWorkspaceLayout.section("Order items",tools,OrderWorkspaceLayout.grow(pieces),actions);
        var header=(JLabel)((BorderLayout)left.getLayout()).getLayoutComponent(BorderLayout.NORTH);
        cartScan=new OrderCartScan(handler::lookupScan,handler::addScan,handler::scanCatalog);
        JPanel title=new JPanel(new BorderLayout(14,0));
        title.setOpaque(false);
        title.add(header,BorderLayout.WEST);
        title.add(cartScan);
        var accountTools=new JPanel(new FlowLayout(FlowLayout.TRAILING,6,0));
        accountTools.setOpaque(false);
        styleButton(accountShortcut,PANEL_ALT);
        accountShortcut.addActionListener(event->{
            // Searching for a replacement must not clear the current customer's cart.
            var picker=new CustomerInfoPanel();
            if(customerInfoPanel.getSelectedCustomer()!=null || !customerInfoPanel.getCustomerName().isBlank())
                picker.restoreDraft(customerInfoPanel.draft());
            int result=JOptionPane.showOptionDialog(this,picker,"Customer information",
                    JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,
                    new String[]{"Use customer","Clear account","Cancel"},"Use customer");
            if(result==0)customerInfoPanel.restoreDraft(picker.draft());
            else if(result==1)customerInfoPanel.clear();
        });
        accountTools.add(accountShortcut);
        accountTools.add(cartCount);
        title.add(accountTools,BorderLayout.EAST);
        left.add(title,BorderLayout.NORTH);
        return new OrderWorkspaceLayout(left,printing,.61,950).scrolling();
    }

    private static String currency(java.math.BigDecimal amount) {
        return String.format(java.util.Locale.US,"G$%,.0f",amount);
    }

    private JPanel buildReviewStep() {
        JPanel panel = new JPanel(new BorderLayout(12, 12));
        panel.setBackground(BG);
        JPanel header = new JPanel(new BorderLayout(10,0));
        header.setOpaque(false);
        reviewLineCountLabel.setFont(getFont().deriveFont(Font.BOLD,17f));
        reviewLineCountLabel.setForeground(TEXT);
        reviewMinimumDepositLabel.setForeground(MUTED);
        header.setBorder(new EmptyBorder(8,8,0,8));
        header.add(reviewLineCountLabel,BorderLayout.WEST);
        header.add(reviewMinimumDepositLabel,BorderLayout.EAST);
        panel.add(header, BorderLayout.NORTH);

        JPanel body = new JPanel(new BorderLayout(10, 10));
        body.setBackground(PANEL);
        body.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(BORDER), new EmptyBorder(10, 10, 10, 10)));
        body.add(orderSummary(), BorderLayout.CENTER);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JScrollPane orderSummary(){
        JList<ReviewRow> reviewList = new JList<>(reviewLineModel);
        reviewList.getAccessibleContext().setAccessibleName("Order items and print instructions");
        reviewList.setBackground(PANEL);
        reviewList.setForeground(TEXT);
        reviewList.setCellRenderer((list,value,index,selected,focus) -> {
            JTextArea row = new JTextArea(value.details());
            row.setFont(list.getFont());
            row.setLineWrap(true);
            row.setWrapStyleWord(true);
            row.setEditable(false);
            row.setForeground(TEXT);
            row.setOpaque(false);
            row.setSize(Math.max(240,list.getWidth()-24),Short.MAX_VALUE);
            JPanel entry=new JPanel(new BorderLayout(8,5)){
                // CellRendererPane validates without a native peer during print/preview.
                @Override public void validate(){
                    super.validate();
                    doLayout();
                    getComponent(0).doLayout();
                }
            };
            entry.setBackground(selected ? DeckersPalette.tileFill(DeckersPalette.PURPLE) : index%2==0 ? PANEL : PANEL_ALT);
            entry.setBorder(new EmptyBorder(12,12,12,12));
            JLabel name=new JLabel(value.item());
            JLabel total=new JLabel(value.total());
            name.setFont(list.getFont().deriveFont(Font.BOLD,15f));
            name.setForeground(TEXT);total.setForeground(TEXT);
            entry.add(paymentRow(name,total),BorderLayout.NORTH);
            entry.add(row);
            return entry;
        });
        reviewList.addComponentListener(new java.awt.event.ComponentAdapter(){
            @Override public void componentResized(java.awt.event.ComponentEvent e){
                reviewList.setFixedCellWidth(Math.max(1,reviewList.getWidth()));
            }
        });
        return new JScrollPane(reviewList);
    }

    private JButton shortcut(String text,Runnable run) {
        JButton button = new JButton(text);
        styleButton(button,PANEL_ALT);
        button.addActionListener(e -> run.run());
        return button;
    }

    private void setDueIn(int days) {
        dueDateEnabledBox.setSelected(days>0);
        dueDateField.setEnabled(days>0);
        if(days>0) dueDateField.setSelectedDate(java.time.LocalDate.now(StoreTimeZoneHelper.getStoreZone()).plusDays(days));
        else dueDateField.clearDate();
    }

    private JComponent buildConfirmation(Handler handler) {
        storeExpenseBox.setVisible(false);
        JPanel customer=OrderWorkspaceLayout.section("Customer information",storeExpenseBox,customerInfoPanel);
        JPanel dates=new JPanel(new FlowLayout(FlowLayout.LEADING,6,0));
        dates.setOpaque(false);
        dates.add(dueDateEnabledBox);
        dates.add(dueDateField);
        dates.add(shortcut("Tomorrow",()->setDueIn(1)));
        dates.add(shortcut("In 7 days",()->setDueIn(7)));
        dates.add(shortcut("Clear",()->setDueIn(0)));
        orderNotesArea.setRows(3);
        JPanel schedule=OrderWorkspaceLayout.section("Due date & notes",dates,new JLabel("Order notes"),
                OrderWorkspaceLayout.grow(new JScrollPane(orderNotesArea)));

        JPanel methods=new JPanel(new GridLayout(1,5,5,0));
        methods.setOpaque(false);
        for (JToggleButton button : List.of(cashPaymentButton,cardPaymentButton,chequePaymentButton,mmgPaymentButton,accountPaymentButton))
            methods.add(button);
        JPanel amounts=new JPanel(new GridLayout(1,3,6,0));
        amounts.setOpaque(false);
        amounts.add(depositButton);
        amounts.add(fullButton);
        JButton custom=shortcut("Custom",()->{upfrontPaymentField.requestFocusInWindow();upfrontPaymentField.selectAll();});
        amounts.add(custom);
        for (JButton b:List.of(depositButton,fullButton))styleButton(b,PANEL_ALT);
        depositButton.addActionListener(e -> handler.fillPayment(false));
        fullButton.addActionListener(e -> handler.fillPayment(true));
        paymentFields.setLayout(new BorderLayout());
        paymentFields.setOpaque(false);
        paymentFields.add(OrderWorkspaceLayout.stack(new JLabel("Payment method"),methods,amounts,
                new JLabel("Upfront amount (G$)"),upfrontPaymentField,referenceLabel,paymentReferenceField,
                depositOverrideNoticeLabel,reasonLabel,depositOverrideReasonField));
        balanceDueLabel.setFont(balanceDueLabel.getFont().deriveFont(Font.BOLD,17f));
        balanceDueLabel.setBorder(new EmptyBorder(10,10,10,10));
        balanceDueLabel.setOpaque(true);
        balanceDueLabel.setBackground(DeckersPalette.tileFill(DeckersPalette.PURPLE));
        balanceDueLabel.setForeground(TEXT);
        customerSummaryLabel.setVisible(false);
        // Use surplus height for the review rows without pushing payment off smaller screens.
        JScrollPane summary=orderSummary();
        summary.setBorder(BorderFactory.createLineBorder(BORDER));
        JPanel preview=new JPanel(new BorderLayout()){
            @Override public Dimension getPreferredSize(){return new Dimension(0,0);}
            @Override public void doLayout(){
                summary.setVisible(getHeight()>=88);
                super.doLayout();
            }
        };
        preview.setOpaque(false);
        preview.add(summary);
        JPanel payment=OrderWorkspaceLayout.section("Payment",customerSummaryLabel,OrderWorkspaceLayout.grow(preview),
                paymentRow(paymentItemCount,paymentBase),
                paymentRow(new JLabel("Print add-ons"),paymentPrint),adjustmentRow,
                paymentTotalLabel,paymentMinimumDepositLabel,paymentFields,balanceDueLabel);
        upfrontPaymentField.getDocument().addDocumentListener(simpleDocumentListener(handler.upfrontChanged()));
        customerInfoPanel.onCustomerChanged(()->{
            var account=customerInfoPanel.getSelectedCustomer();
            accountShortcut.setText(account==null?"Select account…":"Change account…");
            accountShortcut.setToolTipText(account==null?null:account.name());
            handler.customerChanged();
        });
        return new OrderWorkspaceLayout(OrderWorkspaceLayout.stack(customer,OrderWorkspaceLayout.grow(schedule)),
                payment,.53,970).scrolling();
    }

    void paymentOptions(boolean reference,boolean belowDeposit,boolean amountEnabled,boolean priced) {
        referenceLabel.setVisible(reference);
        paymentReferenceField.setVisible(reference);
        reasonLabel.setVisible(belowDeposit);
        depositOverrideReasonField.setVisible(belowDeposit);
        upfrontPaymentField.setEnabled(amountEnabled);
        depositButton.setEnabled(amountEnabled && priced);
        fullButton.setEnabled(amountEnabled && priced);
    }

    void setStoreExpenseSelected(boolean selected) {
        customerSummaryLabel.setVisible(selected);
        customerInfoPanel.setVisible(!selected);
        accountShortcut.setEnabled(!selected);
        paymentFields.setVisible(!selected);
    }

    private JPanel buildStepper(Handler handler) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        panel.setBackground(BG);
        String[] names = {"New order", "Review", "Confirm order"};
        ButtonGroup group = new ButtonGroup();
        for (int i = 0; i < names.length; i++) {
            int step = i;
            JToggleButton button = new JToggleButton(names[i]);
            button.setUI(new javax.swing.plaf.basic.BasicToggleButtonUI());
            button.setFocusPainted(false);
            button.setOpaque(true);
            button.setBorder(new EmptyBorder(8, 12, 8, 12));
            button.addActionListener(e -> moveToStep(step, handler));
            group.add(button);
            stepButtons.add(button);
            panel.add(button);
        }
        JPanel top=new JPanel(new BorderLayout());
        top.setOpaque(false);
        cartTools.setOpaque(false);
        top.add(panel);
        top.add(cartTools,BorderLayout.EAST);
        return top;
    }

    private JPanel buildNavigation(Handler handler) {
        saveOrderButton = new JButton("Confirm order");
        saveAndPrintOrderButton = new JButton("Confirm & print slip");
        JButton clearOrderButton = new JButton("Clear Order");
        JButton holdCartButton = new JButton("Hold Cart");
        JButton resumeCartButton = new JButton("Resume Held Cart");
        styleButton(holdCartButton, PANEL_ALT);
        styleButton(resumeCartButton, PANEL_ALT);
        holdCartButton.addActionListener(e -> handler.holdCart());
        resumeCartButton.addActionListener(e -> handler.resumeCart());
        styleButton(previousButton, PANEL_ALT);
        OrdersDesign.style(nextButton,true);
        styleButton(saveOrderButton, DeckersPalette.PURPLE);
        styleButton(saveAndPrintOrderButton, DeckersPalette.PURPLE);
        styleButton(clearOrderButton, PANEL_ALT);
        previousButton.addActionListener(e -> moveToStep(currentStep - 1, handler));
        nextButton.addActionListener(e -> moveToStep(currentStep + 1, handler));
        saveOrderButton.addActionListener(e -> handler.saveOrder(false));
        saveAndPrintOrderButton.addActionListener(e -> handler.saveOrder(true));
        saveOrderButton.setVisible(false);
        saveAndPrintOrderButton.setVisible(false);
        clearOrderButton.addActionListener(e -> handler.clearOrder());

        JPanel panel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        panel.setBackground(PANEL);
        cartTools.add(pricePendingBox);
        cartTools.add(clearOrderButton);
        cartTools.add(holdCartButton);
        cartTools.add(resumeCartButton);
        panel.add(previousButton);
        panel.add(nextButton);
        panel.add(saveOrderButton);
        panel.add(saveAndPrintOrderButton);
        amountsFooter.setOpaque(false);
        amountsFooter.setBorder(new EmptyBorder(0,14,0,14));
        amountsFooter.add(metric("Items",cartBase),BorderLayout.WEST);
        amountsFooter.add(metric("Printing",cartPrint),BorderLayout.CENTER);
        amountsFooter.add(metric("Order total",cartAmount),BorderLayout.EAST);
        JPanel footer=new JPanel(new BorderLayout());
        footer.setBackground(PANEL);
        footer.setBorder(new EmptyBorder(8,4,8,4));
        footer.add(amountsFooter);
        footer.add(panel,BorderLayout.EAST);
        return footer;
    }

    private JPanel metric(String name,JLabel amount){
        JPanel metric=new JPanel(new BorderLayout(0,2));metric.setOpaque(false);
        JLabel label=new JLabel(name);label.setForeground(MUTED);
        metric.add(label,BorderLayout.NORTH);
        if(amount!=cartAmount)amount.setFont(amount.getFont().deriveFont(Font.BOLD,15f));
        metric.add(amount);
        return metric;
    }

    private static JPanel paymentRow(JLabel label,JLabel value) {
        JPanel row=new JPanel(new BorderLayout(10,0));row.setOpaque(false);
        row.add(label);row.add(value,BorderLayout.EAST);
        return row;
    }

    private void wire(Handler handler, JButton itemLookupButton) {
        orderItemBox.addActionListener(e -> handler.orderItemChanged());
        itemSearch = new CustomOrderItemSearch(itemLookupField, handler::orderItemSelected, handler::orderLookup);
        itemLookupButton.addActionListener(e -> itemSearch.lookup());
        variantBox.addActionListener(e -> handler.variantChanged());
        printMaterialBox.addActionListener(e -> handler.printMaterialChanged());
        printSizePresetBox.addActionListener(e -> handler.printPresetChanged());
        printLineCountField.getDocument().addDocumentListener(simpleDocumentListener(handler.printLineCountChanged()));
        linePriceField.getDocument().addDocumentListener(simpleDocumentListener(handler.areaChanged()));
        widthField.getDocument().addDocumentListener(simpleDocumentListener(handler.areaChanged()));
        lengthField.getDocument().addDocumentListener(simpleDocumentListener(handler.areaChanged()));
        orderLineTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                handler.cartSelectionChanged();
            }
        });
    }

    private void moveToStep(int targetStep, Handler handler) {
        if (targetStep < 0 || targetStep > 2 || targetStep == currentStep) {
            updateStepButtons();
            return;
        }
        if (handler != null && targetStep > currentStep && !handler.canLeaveStep(currentStep)) {
            updateStepButtons();
            return;
        }
        if (handler != null) {
            handler.enterStep(targetStep);
        }
        currentStep = targetStep;
        stepLayout.show(stepCards, switch (currentStep) {
            case 1 -> "Review";
            case 2 -> "Confirm";
            default -> "Lines";
        });
        updateStepButtons();
    }

    private boolean amending;

    void configureAmendment(String title, JLabel balance, Runnable details, Runnable save, Runnable close) {
        amending = true;
        BorderLayout layout = (BorderLayout)getLayout();
        remove(layout.getLayoutComponent(BorderLayout.NORTH));
        remove(layout.getLayoutComponent(BorderLayout.SOUTH));
        pricePendingBox.setVisible(false);
        storeExpenseBox.setVisible(false);
        minimumDepositLabel.setVisible(false);
        JLabel heading = new JLabel(title);
        heading.setForeground(TEXT);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD,18f));
        add(heading,BorderLayout.NORTH);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.setOpaque(false);
        JButton cancel = new JButton("Close");
        JButton editDetails = new JButton("Due Date & Notes");
        JButton commit = new JButton("Save Changes");
        styleButton(cancel,PANEL_ALT);
        styleButton(editDetails,PANEL_ALT);
        styleButton(commit,TEAL);
        balance.setForeground(TEXT);
        actions.add(balance);
        actions.add(editDetails);
        actions.add(cancel);
        actions.add(commit);
        cancel.addActionListener(e -> close.run());
        editDetails.addActionListener(e -> details.run());
        commit.addActionListener(e -> save.run());
        add(actions,BorderLayout.SOUTH);
    }

    void showCustomerConflict() {
        moveToStep(2, null);
        customerInfoPanel.refreshConflictingPhone();
    }

    void resetItemSearch(){
        if(cartScan!=null)cartScan.reset();
        if(itemSearch!=null)itemSearch.dismiss();
    }
    boolean scanPending(){return cartScan.pending();}

    void showLinesStep() {
        cartScan.reset();
        currentStep = 0;
        stepLayout.show(stepCards, "Lines");
        updateStepButtons();
    }

    private void updateStepButtons() {
        for (int i = 0; i < stepButtons.size(); i++) {
            JToggleButton button = stepButtons.get(i);
            boolean selected = i == currentStep;
            button.setSelected(selected);
            button.setBackground(selected ? DeckersPalette.tileFill(DeckersPalette.PURPLE) : BG);
            button.setForeground(selected && !DeckersPalette.dark() ? DeckersPalette.PURPLE : TEXT);
            button.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0,0,3,0,selected ? DeckersPalette.PURPLE : BG),
                    new EmptyBorder(8, 12, 8, 12)
            ));
        }
        if (saveOrderButton != null) {
            saveOrderButton.setVisible(currentStep == 2 && !alwaysPrintOrderSlip);
            previousButton.setVisible(currentStep>0);
            amountsFooter.setVisible(currentStep!=2);
            nextButton.setText(currentStep==0?"Review order":"Continue to confirmation");
            nextButton.setVisible(currentStep<2);
        }
        if (saveAndPrintOrderButton != null) {
            saveAndPrintOrderButton.setVisible(currentStep == 2);
        }
    }

    void setAlwaysPrintOrderSlip(boolean required) {
        alwaysPrintOrderSlip = required;
        updateStepButtons();
    }

    String printAddonDescription() {
        String description = printDescriptionField.getText().trim();
        String colour = printColorField.getText().trim();
        String notes = colour.isEmpty() ? description
            : (description.isEmpty() ? "" : description + " | ") + "Colour: " + colour;
        return printLines.describe(notes);
    }

    private void openPrintAddonSheet(Handler handler) {
        if (handler.fixedQuickPick()) {
            JOptionPane.showMessageDialog(this,printAddonSummaryLabel.getText(),"Included Print Add-ons",JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = owner instanceof Frame frame
                ? new JDialog(frame, "Print Add-ons", true)
                : new JDialog((Frame) null, "Print Add-ons", true);
        dialog.setLayout(new BorderLayout(10, 10));
        dialog.setSize(720, 560);
        dialog.setLocationRelativeTo(this);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBackground(PANEL);
        form.setBorder(new EmptyBorder(10, 10, 10, 10));
        GridBagConstraints gbc = formGbc();
        JButton addPrintAddonButton = new JButton("Add Print Add-on");
        JButton editPrintAddonButton = new JButton("Edit Selected...");
        JButton removePrintAddonButton = new JButton("Remove Selected");
        styleButton(addPrintAddonButton, TEAL);
        styleButton(editPrintAddonButton, PANEL_ALT);
        styleButton(removePrintAddonButton, DANGER);
        addField(form, gbc, 0, "Material:", printMaterialBox);
        addField(form, gbc, 1, "Size Preset:", printSizePresetBox);
        addField(form, gbc, 2, customerBatchActive ? "Price per piece:" : "Price:", printChargeField);
        addField(form, gbc, 3, "Print Lines:", printLineCountField);
        addField(form, gbc, 4, "", printLines);
        addField(form, gbc, 5, "Description:", printDescriptionField);
        printColorField.setToolTipText("Print colour, for example White, Gold, or Red and Blue.");
        addField(form, gbc, 6, "Colour:", printColorField);
        individualPrintTextBox.setText(itemBatchActive ? "Different names / text per piece (optional)" : "Different names / text per shirt (optional)");
        individualPrintTextBox.setOpaque(false);individualPrintTextBox.setForeground(TEXT);
        addField(form, gbc, 7, "Individual text:", individualPrintTextBox);
        JPanel buttons = new JPanel(new GridLayout(0, 2, 8, 4));
        buttons.setOpaque(false);
        JButton manual = new JButton("Manual Add-on...");
        styleButton(manual, TEAL);
        manual.setVisible(managers.PermissionManager.hasPermission("MANUAL_CUSTOM_ORDER_ENTRY"));
        manual.addActionListener(e -> handler.manualEntry(true));
        buttons.add(manual);
        buttons.add(addPrintAddonButton);
        buttons.add(editPrintAddonButton);
        buttons.add(removePrintAddonButton);
        JButton shirtText = new JButton(itemBatchActive ? "Names / per-item text…" : "Names / per-shirt text…");
        styleButton(shirtText, PANEL_ALT);
        shirtText.setToolTipText("Select an add-on to enter optional text for each "
                + (itemBatchActive ? "piece." : "shirt."));
        shirtText.addActionListener(e -> handler.editPrintAddonText());
        buttons.add(shirtText);
        JPanel addOnsPanel = buildPrintAddonsPanel(buttons);
        addField(form, gbc, 8, "Add-ons:", addOnsPanel);
        gbc.gridx = 1;
        gbc.gridy = 8;
        gbc.weightx = 1;
        gbc.weighty = 1;
        gbc.fill = GridBagConstraints.BOTH;
        ((GridBagLayout) form.getLayout()).setConstraints(addOnsPanel, gbc);

        JButton doneButton = new JButton("Done");
        styleButton(doneButton, ACCENT_DARK);
        doneButton.addActionListener(e -> dialog.dispose());
        addPrintAddonButton.addActionListener(e -> handler.addPrintAddon());
        editPrintAddonButton.addActionListener(e -> handler.editPrintAddon());
        removePrintAddonButton.addActionListener(e -> handler.removePrintAddon());
        Runnable updateSelection = () -> {
            boolean selected = printAddonTable.getSelectedRow() >= 0;
            editPrintAddonButton.setEnabled(selected);
            removePrintAddonButton.setEnabled(selected);
            shirtText.setEnabled(selected);
        };
        javax.swing.event.ListSelectionListener selection = e -> updateSelection.run();
        updateSelection.run();
        printAddonTable.getSelectionModel().addListSelectionListener(selection);
        dialog.add(form, BorderLayout.CENTER);
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        footer.setBackground(BG);
        footer.add(doneButton);
        dialog.add(footer, BorderLayout.SOUTH);
        try {
            dialog.setVisible(true);
        } finally {
            printAddonTable.getSelectionModel().removeListSelectionListener(selection);
            dialog.dispose();
        }
    }

    private JLabel summaryTile(String title, String value, Color accent) {
        JLabel label = new JLabel("<html><b>" + title + "</b><br>" + value + "</html>", SwingConstants.CENTER);
        label.setOpaque(true);
        label.setBackground(PANEL);
        label.setForeground(TEXT);
        label.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0, accent), new EmptyBorder(10, 10, 10, 10)));
        return label;
    }

    private JPanel buildSummaryTiles() {
        JPanel panel = new JPanel(new GridLayout(1, 3, 10, 0));
        panel.setBackground(BG);
        panel.add(lineCountLabel);
        panel.add(orderTotalLabel);
        panel.add(minimumDepositLabel);
        return panel;
    }

    private JToggleButton createPaymentMethodButton(String label, String method, Handler handler) {
        JToggleButton button = new JToggleButton(label);
        button.setUI(new BasicButtonUI());
        button.setFocusPainted(false);
        button.setOpaque(true);
        button.setBackground(PANEL_ALT);
        button.setForeground(TEXT);
        button.setBorder(BorderFactory.createLineBorder(BORDER));
        button.setPreferredSize(new Dimension("ACCOUNT".equals(method) ? 110 : 92, 38));
        button.setActionCommand(method);
        button.addItemListener(e -> {
            boolean selected = button.isSelected();
            button.setBackground(selected ? ACCENT_DARK : PANEL_ALT);
            button.setForeground(selected ? Color.WHITE : TEXT);
            button.setBorder(BorderFactory.createLineBorder(selected ? ACCENT : BORDER, selected ? 2 : 1));
            if (selected) {
                handler.selectPaymentMethod(method);
            }
        });
        paymentMethodGroup.add(button);
        return button;
    }

    private JPanel buildDesignPlacementPanel(JButton addPlacementButton) {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        panel.setOpaque(false);
        panel.add(designPlacementBox, BorderLayout.WEST);
        panel.add(designPlacementField, BorderLayout.CENTER);
        panel.add(addPlacementButton, BorderLayout.EAST);
        return panel;
    }

    private JPanel buildLookupPanel(JButton lookupButton,JButton quickPickButton) {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        panel.setOpaque(false);
        panel.add(itemLookupField, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT,4,0));
        buttons.setOpaque(false);
        buttons.add(lookupButton);
        buttons.add(quickPickButton);
        panel.add(buttons, BorderLayout.EAST);
        return panel;
    }

    private JPanel buildPriceRatePanel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        panel.setOpaque(false);
        panel.add(linePriceField);
        priceRateUnitLabel.setForeground(MUTED);
        panel.add(priceRateUnitLabel);
        return panel;
    }

    private JPanel buildPrintAddonsPanel(JPanel buttons) {
        if (printAddonModel == null) {
            printAddonModel = new DefaultTableModel(new Object[]{"Material ID", "Material", "Preset ID", "Size", "Pricing", "Description", "Lines", "Price", "Shirt text data", "Per-shirt text"}, 0) {
                @Override public boolean isCellEditable(int row, int column) { return false; }
            };
            printAddonTable = new JTable(printAddonModel);
            printAddonTable.setRowHeight(24);
            printAddonTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            printAddonTable.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
            styleTable(printAddonTable);
            hideColumn(printAddonTable, 0);
            hideColumn(printAddonTable, 2);
            hideColumn(printAddonTable, 4);
            hideColumn(printAddonTable, 8);
            printAddonTable.getColumn("Material").setPreferredWidth(125);
            printAddonTable.getColumn("Size").setPreferredWidth(105);
            printAddonTable.getColumn("Description").setPreferredWidth(185);
            printAddonTable.getColumn("Lines").setPreferredWidth(50);
            printAddonTable.getColumn("Price").setPreferredWidth(70);
        }

        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.setOpaque(false);
        JScrollPane scrollPane = new JScrollPane(printAddonTable);
        scrollPane.setPreferredSize(new Dimension(440, 140));
        scrollPane.setMinimumSize(new Dimension(320, 110));
        scrollPane.getViewport().setBackground(PANEL);
        scrollPane.setBorder(BorderFactory.createLineBorder(BORDER));
        panel.add(scrollPane, BorderLayout.CENTER);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private void hideColumn(JTable table, int column) {
        table.getColumnModel().getColumn(column).setMinWidth(0);
        table.getColumnModel().getColumn(column).setMaxWidth(0);
        table.getColumnModel().getColumn(column).setPreferredWidth(0);
    }

    private JLabel addField(JPanel panel, GridBagConstraints gbc, int row, String label, JComponent field) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.weightx = 0;
        gbc.weighty = 0;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        JLabel labelComponent = new JLabel(label);
        labelComponent.setForeground(TEXT);
        panel.add(labelComponent, gbc);
        gbc.gridx = 1;
        gbc.weightx = 1;
        gbc.fill = field instanceof JScrollPane ? GridBagConstraints.BOTH : GridBagConstraints.HORIZONTAL;
        panel.add(field, gbc);
        return labelComponent;
    }

    private void styleFormControls() {
        styleInput(itemLookupField);
        styleInput(linePriceField);
        styleInput(printChargeField);
        styleInput(printLineCountField);
        styleInput(printDescriptionField);
        styleInput(printColorField);
        styleInput(lineQuantityField);
        styleInput(lineDiscountPercentField);
        styleInput(lineDiscountReasonField);
        styleInput(priceOverrideReasonField);
        styleInput(widthField);
        styleInput(lengthField);
        styleInput(designPlacementField);
        styleInput(orderNotesArea);
        styleInput(lineNotesArea);
        styleInput(paymentReferenceField);
        styleInput(upfrontPaymentField);
        styleInput(depositOverrideReasonField);
        setFixedWidth(linePriceField, 120);
        setFixedWidth(widthField, 110);
        setFixedWidth(lengthField, 110);
        setFixedWidth(lineQuantityField, 72);
        setFixedWidth(upfrontPaymentField, 120);
        setFixedWidth(printChargeField, 120);
        setFixedWidth(printLineCountField, 72);
        styleCombo(designOrientationBox);
        styleCombo(orderItemBox);
        styleCombo(variantBox);
        styleCombo(printMaterialBox);
        styleCombo(printSizePresetBox);
        styleCombo(designPlacementBox);
        dueDateEnabledBox.setForeground(TEXT);
        dueDateEnabledBox.setBackground(PANEL);
        areaCalculationLabel.setForeground(MUTED);
        priceRateUnitLabel.setForeground(MUTED);
        customerSummaryLabel.setForeground(TEXT);
        paymentMinimumDepositLabel.setForeground(MUTED);
        depositOverrideNoticeLabel.setForeground(AMBER);
        balanceDueLabel.setForeground(TEXT);
    }

    void styleInput(JComponent component) {
        component.setBackground(FIELD_BG);
        component.setForeground(TEXT);
        component.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(BORDER), new EmptyBorder(3, 6, 3, 6)));
        if (component instanceof JTextArea textArea) {
            textArea.setCaretColor(TEXT);
        } else if (component instanceof JTextField textField) {
            textField.setCaretColor(TEXT);
        }
    }

    private void styleCombo(JComboBox<?> comboBox) {
        comboBox.setUI(new BasicComboBoxUI());
        comboBox.setBackground(FIELD_BG);
        comboBox.setForeground(TEXT);
        comboBox.setOpaque(true);
        comboBox.setBorder(BorderFactory.createLineBorder(BORDER));
        comboBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                Component component = super.getListCellRendererComponent(
                        list, value, index, isSelected, cellHasFocus);
                component.setBackground(isSelected ? ACCENT_DARK : FIELD_BG);
                component.setForeground(isSelected ? Color.WHITE : TEXT);
                if (component instanceof JComponent rendered) {
                    rendered.setBorder(new EmptyBorder(3, 6, 3, 6));
                    rendered.setOpaque(true);
                }
                list.setBackground(FIELD_BG);
                list.setForeground(TEXT);
                list.setSelectionBackground(ACCENT_DARK);
                list.setSelectionForeground(Color.WHITE);
                return component;
            }
        });
    }

    private void setFixedWidth(JComponent component, int width) {
        Dimension preferred = component.getPreferredSize();
        Dimension size = new Dimension(width, Math.max(preferred.height, 26));
        component.setPreferredSize(size);
        component.setMaximumSize(size);
    }

    private void styleButton(AbstractButton button, Color color) {
        // Windows' native button delegate can ignore an explicit background
        // while still honoring the white foreground, leaving white-on-white
        // labels. Use Swing's basic delegate for these palette-owned buttons.
        button.setUI(new BasicButtonUI());
        button.setFocusPainted(false);
        button.setOpaque(true);
        button.setContentAreaFilled(true);
        button.setBackground(color);
        button.setForeground(Color.WHITE);
        ThemeManager.ensureReadableButtonColors(button);
        button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(color.brighter()), new EmptyBorder(5, 14, 5, 14)));
    }

    private void styleTable(JTable table) {
        table.setBackground(PANEL);
        table.setForeground(TEXT);
        table.setGridColor(BORDER);
        table.setSelectionBackground(ACCENT_DARK);
        table.setSelectionForeground(Color.WHITE);
        table.getTableHeader().setBackground(PANEL_ALT);
        table.getTableHeader().setForeground(TEXT);
        table.getTableHeader().setBorder(BorderFactory.createLineBorder(BORDER));
    }

    private void styleInfoLabel(JLabel label, Color accent) {
        label.setOpaque(true);
        label.setBackground(PANEL);
        label.setForeground(TEXT);
        label.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0, accent), new EmptyBorder(10, 10, 10, 10)));
    }

    private void addTrackedField(List<JComponent> trackedComponents, JPanel panel, GridBagConstraints gbc, int row, String label, JComponent field) {
        trackedComponents.add(addField(panel, gbc, row, label, field));
        trackedComponents.add(field);
    }

    private void addColumnBottomGlue(JPanel panel, GridBagConstraints gbc, int row) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.gridwidth = 2;
        gbc.weightx = 1;
        gbc.weighty = 1;
        gbc.fill = GridBagConstraints.BOTH;
        panel.add(Box.createVerticalGlue(), gbc);
        gbc.gridwidth = 1;
        gbc.weighty = 0;
        gbc.fill = GridBagConstraints.HORIZONTAL;
    }

    private GridBagConstraints formGbc() {
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;
        return gbc;
    }

    private javax.swing.event.DocumentListener simpleDocumentListener(Runnable callback) {
        return new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { callback.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { callback.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { callback.run(); }
        };
    }

    void showCartLines(){if(!cartExpansionButton.isSelected())cartExpansionButton.doClick();}

    void setEditingLine(boolean editing) {
        addLineButton.setText(editing ? "Update Line" : "Add Line");
        cancelLineEditButton.setText("Cancel Edit");
        cancelLineEditButton.setVisible(editing);
        lineQuantityField.setEnabled(!editing || amending);
        lineQuantityField.setText("1");
    }

    void setInventoryBatch(boolean active) {
        setItemBatch(active, false);
    }

    void setItemBatch(boolean inventory, boolean customer) {
        itemBatchActive = inventory || customer;
        customerBatchActive = customer;
        singleItemSelectors.forEach(component -> component.setEnabled(!itemBatchActive));
        inventoryItemButton.setEnabled(!customer);
        inventoryItemButton.setText(inventory ? "Edit Inventory Selection..." : "Add from Inventory...");
        editCustomerItemButton.setText(customer ? "Edit Customer Items..." : "Edit Details");
        if (itemBatchActive) {
            addLineButton.setText("Add Items");
            cancelLineEditButton.setText("Cancel Items");
            cancelLineEditButton.setVisible(true);
            lineQuantityField.setEnabled(false);
        }
    }

    void setEditingSet() {
        setEditingLine(true);
        lineQuantityField.setEnabled(false);
        addLineButton.setText("Update Set");
    }
    interface Handler {
        default void chooseItems(String source){}
        default java.util.List<services.CustomOrderDataService.CustomItemOption> scanCatalog(){return java.util.List.of();}
        default OrderCartScan.Result lookupScan(String code)throws Exception{throw new UnsupportedOperationException();}
        default void addScan(OrderCartScan.Match match){throw new UnsupportedOperationException();}
        default void editPiece(List<CustomOrders.CartLine> lines){}
        default void piecePricing(List<CustomOrders.CartLine> lines){}
        default void pieceFiles(List<CustomOrders.CartLine> lines){}
        default void deletePieces(List<CustomOrders.CartLine> lines){}
        default void replaceCart(List<CustomOrders.CartLine> lines){}
        default void resize(List<CustomOrders.CartLine> lines,int count){}
        default void fillPayment(boolean full) {}
        default void customerChanged() {}
        default void editPrintAddonText() {}
        default void holdCart() {}
        default void resumeCart() {}
        default void pendingPricingChanged() {}
        default void editOrderLine() { }
        default void editOrderSet() { }
        default void removeOrderSet() { }
        default boolean cartSetSelected() { return false; }
        default void cancelLineEdit() { }
        default void quickPicks() { }
        default boolean fixedQuickPick() { return false; }
        default void inventoryItem() { }
        default void customerItem() { }
        default void manualEntry(boolean addon) { }
        void orderItemChanged();
        void orderLookup();
        default void orderItemSelected(services.CustomOrderDataService.ItemSearchOption option) { }
        void variantChanged();
        void printMaterialChanged();
        void printPresetChanged();
        Runnable printLineCountChanged();
        void addPrintAddon();
        default void editPrintAddon() {}
        void removePrintAddon();
        Runnable areaChanged();
        void addPlacement();
        void addOrderLine();
        void removeOrderLine();
        void editLineDiscount();
        void cartSelectionChanged();
        void selectPaymentMethod(String method);
        Runnable upfrontChanged();
        boolean canLeaveStep(int step);
        void enterStep(int step);
        void saveOrder(boolean printOrderSlip);
        default void selectLineFiles() { }
        default void editLineFiles() { }
        void clearOrder();
    }
}

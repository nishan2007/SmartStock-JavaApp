package ui.screens;

import ui.helpers.ScanChoice;

import managers.PermissionManager;
import managers.SessionManager;
import services.LanApiClient;
import services.InventoryCatalogCache;
import services.ManagerApprovalService;
import services.PriceTagPrintService.PriceTagItem;
import ui.components.AppMenuBar;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.helpers.StoreTimeZoneHelper;
import ui.helpers.WindowHelper;
import ui.helpers.UiTaskRunner;
import ui.helpers.SessionDataCache;
import ui.helpers.TableImageHoverPreview;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumnModel;
import java.awt.*;
import java.net.URL;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class EnterInventory extends JFrame {
    private static final int SEARCH_LABEL_ITEM = 13;
    private static final int RECEIVING_LABEL_ITEM = 12;
    private JTextField searchField;
    private JTable inventoryTable;
    private DefaultTableModel inventoryModel;
    private boolean updatingInventoryRows = false;
    private JLabel selectedStoreLabel;
    private JLabel currentUserLabel;
    private JLabel currentDateLabel;
    private JLabel currentTimeLabel;
    private JLabel totalUnitsLabel;
    private String lastShownDate;
    private JPopupMenu searchPopup;
    private JTable searchResultsTable;
    private JScrollPane searchResultsScrollPane;
    private javax.swing.Timer searchDebounceTimer;
    private String displayedSearchText;
    private String pendingReceiveKey;
    private String pendingReceiveFingerprint;
    private boolean receiving;
    private List<JComponent> receivingControls;

    public EnterInventory() {
        setTitle("Receiving Inventory");
        setSize(1000, 600);
        setLocationRelativeTo(null);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setJMenuBar(AppMenuBar.create(this, "EnterInventory"));

        JPanel panel = new JPanel(new BorderLayout(16, 16));
        panel.setBorder(BorderFactory.createEmptyBorder(18, 18, 18, 18));
        panel.setBackground(DeckersPalette.background());

        JPanel searchPanel = new JPanel(new BorderLayout(0, 14));
        searchPanel.setOpaque(false);

        JLabel logoLabel = new JLabel();
        logoLabel.setHorizontalAlignment(SwingConstants.CENTER);
        logoLabel.setText("SmartStock");
        logoLabel.setForeground(DeckersPalette.muted());
        logoLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        logoLabel.setPreferredSize(new Dimension(210, 88));

        JLabel titleLabel = new JLabel("Receiving Inventory");
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 28));
        titleLabel.setForeground(DeckersPalette.text());
        titleLabel.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);
        JLabel subtitleLabel = new JLabel("Count stock and receive new units");
        subtitleLabel.setFont(new Font("SansSerif", Font.PLAIN, 15));
        subtitleLabel.setForeground(DeckersPalette.muted());
        subtitleLabel.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);
        JPanel titlePanel = new JPanel();
        titlePanel.setOpaque(false);
        titlePanel.setLayout(new BoxLayout(titlePanel, BoxLayout.Y_AXIS));
        titlePanel.add(titleLabel);
        titlePanel.add(Box.createVerticalStrut(4));
        titlePanel.add(subtitleLabel);

        selectedStoreLabel = DeckersSwing.metaLabel("Store: Not selected");
        currentUserLabel = DeckersSwing.metaLabel("No User currently logged in");
        currentDateLabel = DeckersSwing.metaLabel("No date yet");
        currentTimeLabel = DeckersSwing.metaLabel("No time yet");

        JPanel rightSidePanel = new JPanel();
        rightSidePanel.setLayout(new BoxLayout(rightSidePanel, BoxLayout.Y_AXIS));
        selectedStoreLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
        currentUserLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
        currentDateLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
        currentTimeLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);

        updateCurrentDateLabel();
        updateCurrentTimeLabel();
        startDateRefreshTimer();

        rightSidePanel.add(currentDateLabel);
        rightSidePanel.add(Box.createVerticalStrut(5));
        rightSidePanel.add(currentTimeLabel);
        rightSidePanel.add(Box.createVerticalStrut(10));
        rightSidePanel.add(selectedStoreLabel);
        rightSidePanel.add(Box.createVerticalStrut(10));
        rightSidePanel.add(currentUserLabel);

        JPanel headerBand = new JPanel(new BorderLayout(20, 0));
        DeckersSwing.styleBand(headerBand, DeckersPalette.ORANGE, new Insets(16, 16, 16, 16));
        headerBand.add(titlePanel, BorderLayout.WEST);
        headerBand.add(logoLabel, BorderLayout.CENTER);
        headerBand.add(rightSidePanel, BorderLayout.EAST);

        JPanel searchRow = new JPanel(new BorderLayout(10, 10));
        DeckersSwing.styleBand(searchRow, DeckersPalette.MAGENTA, new Insets(7, 14, 7, 14));
        JLabel searchLabel = DeckersSwing.metaLabel("Search Product or Custom Item");
        searchField = new JTextField();
        JButton searchBtn = new JButton("Search");
        DeckersSwing.styleField(searchField);
        DeckersSwing.styleUtilityButton(searchBtn, DeckersPalette.MAGENTA);
        searchField.putClientProperty("JTextField.placeholderText", "Scan or enter a name, SKU, barcode, or item type");
        searchRow.add(searchLabel, BorderLayout.WEST);
        searchRow.add(searchField, BorderLayout.CENTER);
        searchRow.add(searchBtn, BorderLayout.EAST);
        searchPanel.add(headerBand, BorderLayout.NORTH);
        searchPanel.add(searchRow, BorderLayout.SOUTH);

        inventoryModel = new DefaultTableModel(
                new Object[]{"Type", "ID", "Name", "Size / Color / Flavor", "Description", "SKU / Code", "System Stock", "Counted Stock", "Quantity", "Cases", "Total to Add", "New Stock", "Label Item"},
                0
        ) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 7 || column == 8 || column == 9;
            }
        };
        inventoryTable = new JTable(inventoryModel);
        inventoryTable.removeColumn(inventoryTable.getColumnModel().getColumn(RECEIVING_LABEL_ITEM));
        inventoryTable.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
        inventoryTable.setFillsViewportHeight(true);
        DeckersSwing.styleTable(inventoryTable, DeckersPalette.LIME);
        inventoryTable.getColumnModel().getColumn(7).setCellEditor(new DefaultCellEditor(new JTextField()));
        inventoryTable.getColumnModel().getColumn(8).setCellEditor(new DefaultCellEditor(new JTextField()));
        inventoryTable.getColumnModel().getColumn(9).setCellEditor(new DefaultCellEditor(new JTextField()));
        configureInventoryTableColumns();

        JScrollPane inventoryScrollPane = new JScrollPane(inventoryTable);
        inventoryScrollPane.setBorder(BorderFactory.createEmptyBorder());
        inventoryScrollPane.getViewport().setBackground(DeckersPalette.tableBody(DeckersPalette.LIME));
        JPanel inventorySection = new JPanel(new BorderLayout());
        DeckersSwing.styleBand(inventorySection, DeckersPalette.LIME, new Insets(6, 6, 6, 6));
        inventorySection.add(inventoryScrollPane, BorderLayout.CENTER);

        JPanel bottomPanel = new JPanel(new BorderLayout(14, 0));
        DeckersSwing.styleBand(bottomPanel, DeckersPalette.CORAL, new Insets(14, 14, 14, 14));
        JButton removeSelectedBtn = new JButton("Remove Selected");
        JButton addBarcodeBtn = new JButton("Add Barcode");
        JButton clearBtn = new JButton("Clear");
        JButton receiveBtn = new JButton("Add to Inventory");
        JButton receiveAndPrintBtn = new JButton("Receive and Print Labels…");
        DeckersSwing.styleUtilityButton(removeSelectedBtn, DeckersPalette.CORAL);
        DeckersSwing.styleUtilityButton(addBarcodeBtn, DeckersPalette.MAGENTA);
        DeckersSwing.styleUtilityButton(clearBtn, DeckersPalette.PURPLE);
        DeckersSwing.styleUtilityButton(receiveBtn, DeckersPalette.LIME);
        DeckersSwing.styleUtilityButton(receiveAndPrintBtn, DeckersPalette.LIME);
        totalUnitsLabel = DeckersSwing.totalLabel("Units to Add: 0", true);
        JPanel utilityActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        utilityActions.setOpaque(false);
        utilityActions.add(removeSelectedBtn);
        utilityActions.add(addBarcodeBtn);
        utilityActions.add(clearBtn);
        JPanel receiveActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        receiveActions.setOpaque(false);
        receiveActions.add(receiveBtn);
        receiveActions.add(receiveAndPrintBtn);
        JPanel footerActions = new JPanel(new BorderLayout(0, 8));
        footerActions.setOpaque(false);
        footerActions.add(utilityActions, BorderLayout.WEST);
        footerActions.add(receiveActions, BorderLayout.EAST);
        totalUnitsLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        bottomPanel.add(totalUnitsLabel, BorderLayout.NORTH);
        bottomPanel.add(footerActions, BorderLayout.CENTER);
        receivingControls = List.of(inventoryTable, searchField, searchBtn, removeSelectedBtn,
                addBarcodeBtn, clearBtn, receiveBtn, receiveAndPrintBtn);

        panel.add(searchPanel, BorderLayout.NORTH);
        panel.add(inventorySection, BorderLayout.CENTER);
        panel.add(bottomPanel, BorderLayout.SOUTH);
        add(panel);

        searchBtn.addActionListener(e -> searchProducts());
        addBarcodeBtn.addActionListener(e -> addBarcodeToSelectedItem());
        searchField.addActionListener(e -> {
            if (searchDebounceTimer != null) searchDebounceTimer.stop();
            searchProducts(true, true);
        });
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            private void restartSearchDebounce() {
                if (searchDebounceTimer == null) {
                    searchDebounceTimer = new javax.swing.Timer(300, e -> searchProducts(false));
                    searchDebounceTimer.setRepeats(false);
                }
                searchDebounceTimer.restart();
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                SwingUtilities.invokeLater(this::restartSearchDebounce);
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                SwingUtilities.invokeLater(this::restartSearchDebounce);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                SwingUtilities.invokeLater(this::restartSearchDebounce);
            }
        });
        searchField.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyPressed(java.awt.event.KeyEvent e) {
                if (searchResultsTable == null || searchResultsTable.getRowCount() == 0) {
                    return;
                }

                int selectedRow = searchResultsTable.getSelectedRow();
                if (e.getKeyCode() == java.awt.event.KeyEvent.VK_DOWN) {
                    int nextRow = Math.min(selectedRow + 1, searchResultsTable.getRowCount() - 1);
                    if (nextRow >= 0) {
                        searchResultsTable.setRowSelectionInterval(nextRow, nextRow);
                        searchResultsTable.scrollRectToVisible(searchResultsTable.getCellRect(nextRow, 0, true));
                    }
                    e.consume();
                } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_UP) {
                    int nextRow = Math.max(selectedRow - 1, 0);
                    if (nextRow >= 0) {
                        searchResultsTable.setRowSelectionInterval(nextRow, nextRow);
                        searchResultsTable.scrollRectToVisible(searchResultsTable.getCellRect(nextRow, 0, true));
                    }
                    e.consume();
                } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE) {
                    closeSearchPopup();
                }
            }
        });
        inventoryModel.addTableModelListener(e -> {
            if (updatingInventoryRows) {
                return;
            }
            if (e.getColumn() == 7 || e.getColumn() == 8 || e.getColumn() == 9
                    || e.getColumn() == javax.swing.event.TableModelEvent.ALL_COLUMNS) {
                updateNewStockTotals();
            }
        });
        removeSelectedBtn.addActionListener(e -> removeSelectedRow());
        clearBtn.addActionListener(e -> {
            inventoryModel.setRowCount(0);
            updateTotalUnitsLabel();
        });
        receiveBtn.addActionListener(e -> addInventory(false));
        receiveAndPrintBtn.addActionListener(e -> addInventory(true));

        updateSelectedStoreLabel();
        updateCurrentUserLabel();
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowOpened(java.awt.event.WindowEvent event) {
                WindowHelper.configurePosWindow(EnterInventory.this);
                ui.helpers.UiTaskRunner.submit(EnterInventory.this, "receiving-inventory.logo", () -> {
                    ImageIcon icon = loadCenterLogoIcon();
                    return icon == null ? null : new ImageIcon(
                            icon.getImage().getScaledInstance(180, 80, Image.SCALE_SMOOTH));
                }, icon -> {
                    if (icon != null) {
                        logoLabel.setText("");
                        logoLabel.setIcon(icon);
                    }
                }, ignored -> { });
            }
        });
    }

    private ImageIcon loadCenterLogoIcon() {
        String[] resourcePaths = {
                "/Images/CenterLogo.png",
                "Images/CenterLogo.png",
                "/CenterLogo.png",
                "CenterLogo.png"
        };

        for (String path : resourcePaths) {
            URL url = getClass().getResource(path);
            if (url != null) {
                return new ImageIcon(url);
            }
        }

        String[] filePaths = {
                "src/main/Images/CenterLogo.png",
                "src/main/resources/Images/CenterLogo.png",
                "src/Images/CenterLogo.png",
                "Images/CenterLogo.png",
                "CenterLogo.png"
        };

        for (String path : filePaths) {
            ImageIcon icon = new ImageIcon(path);
            if (icon.getIconWidth() > 0) {
                return icon;
            }
        }

        return null;
    }

    private void configureInventoryTableColumns() {
        if (inventoryTable == null || inventoryTable.getColumnModel().getColumnCount() < 12) {
            return;
        }

        TableColumnModel columnModel = inventoryTable.getColumnModel();
        columnModel.getColumn(0).setMinWidth(80);
        columnModel.getColumn(0).setMaxWidth(120);
        columnModel.getColumn(0).setPreferredWidth(100);
        columnModel.getColumn(1).setMinWidth(40);
        columnModel.getColumn(1).setMaxWidth(70);
        columnModel.getColumn(1).setPreferredWidth(50);
        columnModel.getColumn(2).setMinWidth(90);
        columnModel.getColumn(2).setMaxWidth(220);
        columnModel.getColumn(2).setPreferredWidth(140);
        columnModel.getColumn(3).setMinWidth(120);
        columnModel.getColumn(3).setMaxWidth(240);
        columnModel.getColumn(3).setPreferredWidth(150);
        columnModel.getColumn(4).setMinWidth(220);
        columnModel.getColumn(4).setPreferredWidth(320);
        columnModel.getColumn(4).setCellRenderer(new MultiLineTableCellRenderer());
        columnModel.getColumn(5).setMinWidth(90);
        columnModel.getColumn(5).setPreferredWidth(110);
        columnModel.getColumn(6).setMinWidth(90);
        columnModel.getColumn(6).setMaxWidth(120);
        columnModel.getColumn(7).setMinWidth(80);
        columnModel.getColumn(7).setMaxWidth(120);
        columnModel.getColumn(8).setMinWidth(80);
        columnModel.getColumn(8).setMaxWidth(110);
        columnModel.getColumn(9).setMinWidth(80);
        columnModel.getColumn(9).setMaxWidth(110);
        columnModel.getColumn(10).setMinWidth(90);
        columnModel.getColumn(10).setMaxWidth(120);
        columnModel.getColumn(11).setMinWidth(80);
        columnModel.getColumn(11).setMaxWidth(110);
        updateDescriptionRowHeights();
    }

    private void updateDescriptionRowHeights() {
        if (inventoryTable == null || inventoryTable.getRowCount() == 0) {
            return;
        }

        for (int row = 0; row < inventoryTable.getRowCount(); row++) {
            int rowHeight = 24;
            Object value = inventoryTable.getValueAt(row, 4);
            String text = value == null ? "" : value.toString();

            TableCellRenderer renderer = inventoryTable.getCellRenderer(row, 4);
            Component component = renderer.getTableCellRendererComponent(inventoryTable, text, false, false, row, 4);
            if (component instanceof JTextArea textArea) {
                int columnWidth = inventoryTable.getColumnModel().getColumn(4).getWidth();
                textArea.setSize(columnWidth, Short.MAX_VALUE);
                rowHeight = Math.max(rowHeight, textArea.getPreferredSize().height + 4);
            }

            inventoryTable.setRowHeight(row, rowHeight);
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

    private void addBarcodeToSelectedItem(){
        int viewRow=inventoryTable.getSelectedRow();
        if(viewRow<0){JOptionPane.showMessageDialog(this,"Select an item in the receiving table first.");return;}
        int row=inventoryTable.convertRowIndexToModel(viewRow);
        String displayType=String.valueOf(inventoryModel.getValueAt(row,0));
        String itemType=switch(displayType){case "Custom Item"->"CUSTOM_ITEM";case "Custom Variant"->"CUSTOM_VARIANT";default->"PRODUCT";};
        int itemId=Integer.parseInt(String.valueOf(inventoryModel.getValueAt(row,1)));
        String itemName=String.valueOf(inventoryModel.getValueAt(row,2));

        JTextField barcodeField=new JTextField(28);DeckersSwing.styleField(barcodeField);
        JPanel content=new JPanel(new BorderLayout(0,10));content.setBorder(BorderFactory.createEmptyBorder(8,8,8,8));
        content.add(new JLabel("Scan or enter a barcode for "+itemName+":"),BorderLayout.NORTH);content.add(barcodeField,BorderLayout.CENTER);
        JOptionPane pane=new JOptionPane(content,JOptionPane.PLAIN_MESSAGE,JOptionPane.OK_CANCEL_OPTION);
        JDialog dialog=pane.createDialog(this,"Add Barcode");
        dialog.addWindowListener(new java.awt.event.WindowAdapter(){@Override public void windowOpened(java.awt.event.WindowEvent e){SwingUtilities.invokeLater(barcodeField::requestFocusInWindow);}});
        barcodeField.addActionListener(e->{pane.setValue(JOptionPane.OK_OPTION);dialog.dispose();});
        dialog.setVisible(true);
        if(!Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue()))return;
        String barcode=barcodeField.getText().trim();
        if(barcode.isEmpty()){JOptionPane.showMessageDialog(this,"Scan or enter a barcode first.");return;}
        String mutationKey=UUID.randomUUID().toString();
        LanApiClient.ReceivingBarcodeRequest request=new LanApiClient.ReceivingBarcodeRequest(itemType,itemId,barcode);
        UiTaskRunner.submit(this,"receiving-inventory.add-barcode",()->LanApiClient.addReceivingBarcode(request,mutationKey),result->{
            SessionDataCache.invalidate("inventory-");SessionDataCache.invalidate("catalog-");InventoryCatalogCache.refreshAfterMutation().exceptionally(failure->null);
            if ("PRIMARY".equals(result.destination())) {
                for (int i = 0; i < inventoryModel.getRowCount(); i++) {
                    if (displayType.equals(inventoryModel.getValueAt(i, 0)) && Integer.valueOf(itemId).equals(inventoryModel.getValueAt(i, 1))) {
                        PriceTagItem item = (PriceTagItem) inventoryModel.getValueAt(i, RECEIVING_LABEL_ITEM);
                        inventoryModel.setValueAt(new PriceTagItem(item.name(), item.size(), item.color(),
                                item.description(), item.sku(), result.barcode(), item.price(), item.brand()), i, RECEIVING_LABEL_ITEM);
                        break;
                    }
                }
            }
            String place="PRIMARY".equals(result.destination())?"primary barcode":"additional barcodes";
            JOptionPane.showMessageDialog(this,"Barcode "+result.barcode()+" added to "+place+" for "+itemName+".");
        },ex->JOptionPane.showMessageDialog(this,"Barcode was not added: "+ex.getMessage()));
    }

    private void searchProducts(boolean showMessages) {
        searchProducts(showMessages, false);
    }

    private void searchProducts(boolean showMessages, boolean addSingleResult) {
        if (receiving) {
            return;
        }
        String searchText = searchField.getText().trim();

        if (SessionManager.getCurrentLocationId() == null) {
            JOptionPane.showMessageDialog(this, "No store is selected for this session.");
            return;
        }

        if (searchText.isEmpty()) {
            closeSearchPopup();
            if (showMessages) {
                JOptionPane.showMessageDialog(this, "Type a product name, brand, item type, SKU, barcode, department, or shelf first.");
            }
            return;
        }

        UiTaskRunner.submit(this,"receiving.search",()->{
            java.util.List<Object[]> rows = new java.util.ArrayList<>();
            for (LanApiClient.LookupItem item : LanApiClient.searchReceivingItems(searchText, addSingleResult)) {
                String labelName = item.labelName() == null || item.labelName().isBlank() ? item.name() : item.labelName();
                PriceTagItem labelItem = new PriceTagItem(labelName, item.size(), item.color(),
                        item.description(), item.code(), item.barcode(), item.price(), item.brandName());
                rows.add(new Object[]{
                        item.itemType(), item.itemId(), item.name(), item.description(), item.code(), item.quantityOnHand(),
                        item.itemTypeName(), item.brandName(), item.price(), item.color(), item.flavor(), item.imageUrl(), item.size(), labelItem
                });
            }
            return rows;
        },rows->{
            if (!searchText.equals(searchField.getText().trim())) {
                return;
            }
            if (rows.isEmpty()) {
                closeSearchPopup();
                if (showMessages) {
                    JOptionPane.showMessageDialog(this, "No matching products or custom items found.");
                }
                return;
            }
            if (addSingleResult && (rows.size()>1 || services.BarcodeNormalizer.reusedLabel(searchText))) {
                closeSearchPopup();
                var row = ScanChoice.select(this,searchText,rows,r->
                        new ScanChoice.Row(r[0]+" · "+r[2],(String)r[9],(String)r[12],(String)r[4],r[8],r[5],(String)r[11]));
                if (row==null || !searchText.equals(searchField.getText().trim())) return;
                rows=java.util.Collections.singletonList(row);
            }
            showSearchResultsPopup(rows);
            if (addSingleResult && rows.size() == 1) {
                addSelectedSearchResultToInventory();
            }
        },failure->{if(showMessages)JOptionPane.showMessageDialog(this,"SmartStock server error: "+failure.getMessage());});
    }

    private void showSearchResultsPopup(java.util.List<Object[]> rows) {
        if (searchPopup == null) {
            searchPopup = new JPopupMenu();
            searchPopup.setBorder(BorderFactory.createLineBorder(
                    DeckersPalette.sectionBorder(DeckersPalette.MAGENTA)));
            searchPopup.setFocusable(false);

            String[] columns = {"Type", "ID", "Name", "Description", "SKU / Code", "Stock",
                    "Item Type", "Brand", "Price", "Color", "Flavor", "Image URL", "Size", "Label Item"};
            DefaultTableModel resultsModel = new DefaultTableModel(columns, 0) {
                @Override
                public boolean isCellEditable(int row, int column) {
                    return false;
                }
            };

            searchResultsTable = new JTable(resultsModel);
            DeckersSwing.styleTable(searchResultsTable, DeckersPalette.MAGENTA);
            searchResultsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            searchResultsTable.setAutoCreateRowSorter(true);
            searchResultsTable.setRowHeight(24);
            JTableHeader header = searchResultsTable.getTableHeader();
            header.setReorderingAllowed(false);
            TableImageHoverPreview.install(this, searchResultsTable, 11, DeckersPalette.MAGENTA);
            searchResultsTable.removeColumn(searchResultsTable.getColumnModel().getColumn(SEARCH_LABEL_ITEM));
            searchResultsTable.removeColumn(searchResultsTable.getColumnModel().getColumn(12));
            searchResultsTable.removeColumn(searchResultsTable.getColumnModel().getColumn(11));
            searchResultsTable.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (e.getClickCount() == 2) {
                        addSelectedSearchResultToInventory();
                    }
                }
            });

            searchResultsScrollPane = new JScrollPane(searchResultsTable);
            searchResultsScrollPane.setBorder(BorderFactory.createEmptyBorder());
            searchResultsScrollPane.getViewport().setBackground(
                    DeckersPalette.tableBody(DeckersPalette.MAGENTA));
            searchResultsScrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

            searchPopup.setLayout(new BorderLayout());
            searchPopup.add(searchResultsScrollPane, BorderLayout.CENTER);
        }

        DefaultTableModel model = (DefaultTableModel) searchResultsTable.getModel();
        model.setRowCount(0);
        for (Object[] row : rows) {
            model.addRow(row);
        }

        if (searchResultsTable.getRowCount() > 0) {
            searchResultsTable.setRowSelectionInterval(0, 0);
        }
        displayedSearchText = searchField.getText().trim();

        searchResultsScrollPane.setPreferredSize(new Dimension(Math.max(searchField.getWidth(), 980), 240));
        searchResultsTable.getColumnModel().getColumn(0).setPreferredWidth(90);
        searchResultsTable.getColumnModel().getColumn(1).setPreferredWidth(50);
        searchResultsTable.getColumnModel().getColumn(2).setPreferredWidth(140);
        searchResultsTable.getColumnModel().getColumn(3).setPreferredWidth(220);
        searchResultsTable.getColumnModel().getColumn(4).setPreferredWidth(110);
        searchResultsTable.getColumnModel().getColumn(5).setPreferredWidth(70);
        searchResultsTable.getColumnModel().getColumn(6).setPreferredWidth(110);
        searchResultsTable.getColumnModel().getColumn(7).setPreferredWidth(100);
        searchResultsTable.getColumnModel().getColumn(8).setPreferredWidth(80);
        searchResultsTable.getColumnModel().getColumn(9).setPreferredWidth(90);
        searchResultsTable.getColumnModel().getColumn(10).setPreferredWidth(100);

        if (searchPopup.isVisible()) {
            searchPopup.setVisible(false);
        }

        searchPopup.show(searchField, 0, searchField.getHeight());
        searchField.requestFocusInWindow();
    }

    private void addSelectedSearchResultToInventory() {
        if (searchResultsTable == null || searchResultsTable.getSelectedRow() == -1) {
            if (searchPopup != null && searchPopup.isVisible()) {
                JOptionPane.showMessageDialog(this, "Please select a product.");
            }
            return;
        }

        int selectedRow = searchResultsTable.convertRowIndexToModel(searchResultsTable.getSelectedRow());
        String itemType = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 0));
        int itemId = ((Number) searchResultsTable.getModel().getValueAt(selectedRow, 1)).intValue();
        String name = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 2));
        String description = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 3));
        String sku = String.valueOf(searchResultsTable.getModel().getValueAt(selectedRow, 4));
        int currentStock = ((Number) searchResultsTable.getModel().getValueAt(selectedRow, 5)).intValue();

        String qtyText = JOptionPane.showInputDialog(this, "Enter the quantity in each case:", "1");
        if (qtyText == null) {
            return;
        }

        int qty;
        try {
            qty = Integer.parseInt(qtyText.trim());
        } catch (NumberFormatException ex) {
            JOptionPane.showMessageDialog(this, "Please enter a valid number.");
            return;
        }

        if (qty <= 0) {
            JOptionPane.showMessageDialog(this, "Quantity in the case must be greater than zero.");
            return;
        }

        String attributes = availableAttributes(
                searchResultsTable.getModel().getValueAt(selectedRow, 12),
                searchResultsTable.getModel().getValueAt(selectedRow, 9),
                searchResultsTable.getModel().getValueAt(selectedRow, 10));
        PriceTagItem labelItem = (PriceTagItem) searchResultsTable.getModel().getValueAt(selectedRow, SEARCH_LABEL_ITEM);
        addToInventoryTable(itemType, itemId, name, attributes, description, sku, currentStock, qty, labelItem);
        clearSearchForNextItem();
        searchField.requestFocusInWindow();
    }

    private void clearSearchForNextItem() {
        if (searchDebounceTimer != null) {
            searchDebounceTimer.stop();
        }
        closeSearchPopup();
        displayedSearchText = null;
        if (searchResultsTable != null) {
            ((DefaultTableModel) searchResultsTable.getModel()).setRowCount(0);
        }
        searchField.setText("");
    }

    private void closeSearchPopup() {
        if (searchPopup != null) {
            searchPopup.setVisible(false);
        }
    }

    private void addToInventoryTable(String itemType, int itemId, String name, String attributes,
                                     String description, String sku, int currentStock, int qty, PriceTagItem labelItem) {
        for (int i = 0; i < inventoryModel.getRowCount(); i++) {
            String existingType = inventoryModel.getValueAt(i, 0).toString();
            int existingItemId = Integer.parseInt(inventoryModel.getValueAt(i, 1).toString());
            if (existingType.equals(itemType) && existingItemId == itemId) {
                int existingCases = parsePositiveInt(inventoryModel.getValueAt(i, 9), 1);
                inventoryModel.setValueAt(qty, i, 8);
                inventoryModel.setValueAt(existingCases + 1, i, 9);
                inventoryModel.setValueAt(labelItem, i, RECEIVING_LABEL_ITEM);
                updateNewStockTotals();
                return;
            }
        }

        inventoryModel.addRow(new Object[]{itemType, itemId, name, attributes, description, sku, currentStock,
                currentStock, qty, 1, qty, (long) currentStock + qty, labelItem});
        updateNewStockTotals();
        configureInventoryTableColumns();
    }

    private void updateNewStockTotals() {
        updatingInventoryRows = true;
        try {
            for (int i = 0; i < inventoryModel.getRowCount(); i++) {
                int countedStock = parseInt(inventoryModel.getValueAt(i, 7), 0);
                int quantityPerCase = parsePositiveInt(inventoryModel.getValueAt(i, 8), 1);
                int cases = parsePositiveInt(inventoryModel.getValueAt(i, 9), 1);
                long totalToAdd = calculateTotalToAdd(quantityPerCase, cases);
                inventoryModel.setValueAt(countedStock, i, 7);
                inventoryModel.setValueAt(quantityPerCase, i, 8);
                inventoryModel.setValueAt(cases, i, 9);
                inventoryModel.setValueAt(totalToAdd, i, 10);
                inventoryModel.setValueAt((long) countedStock + totalToAdd, i, 11);
            }
            updateTotalUnitsLabel();
            updateDescriptionRowHeights();
            configureInventoryTableColumns();
        } finally {
            updatingInventoryRows = false;
        }
    }

    private int parsePositiveInt(Object value, int fallback) {
        try {
            int parsed = Integer.parseInt(value.toString().trim());
            return parsed > 0 ? parsed : fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }

    private int parseInt(Object value, int fallback) {
        try {
            return Integer.parseInt(value.toString().trim());
        } catch (Exception ex) {
            return fallback;
        }
    }

    static long calculateTotalToAdd(int quantityPerCase, int cases) {
        return (long) quantityPerCase * cases;
    }

    static String availableAttributes(Object size, Object color, Object flavor) {
        return java.util.stream.Stream.of(size, color, flavor)
                .filter(java.util.Objects::nonNull)
                .map(value -> value.toString().trim())
                .filter(value -> !value.isEmpty() && !"null".equalsIgnoreCase(value))
                .collect(java.util.stream.Collectors.joining(" / "));
    }

    private void updateTotalUnitsLabel() {
        long total = 0;
        for (int i = 0; i < inventoryModel.getRowCount(); i++) {
            int quantityPerCase = parsePositiveInt(inventoryModel.getValueAt(i, 8), 0);
            int cases = parsePositiveInt(inventoryModel.getValueAt(i, 9), 0);
            total += calculateTotalToAdd(quantityPerCase, cases);
        }
        totalUnitsLabel.setText("Units to Add: " + total);
    }

    private void removeSelectedRow() {
        int selectedRow = inventoryTable.getSelectedRow();
        if (selectedRow == -1) {
            JOptionPane.showMessageDialog(this, "Please select a row to remove.");
            return;
        }

        int modelRow = inventoryTable.convertRowIndexToModel(selectedRow);
        inventoryModel.removeRow(modelRow);
        updateTotalUnitsLabel();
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
        if (currentUserLabel == null) {
            return;
        }

        if (SessionManager.getCurrentUserId() == null || SessionManager.getCurrentUsername() == null) {
            currentUserLabel.setText("No User currently logged in");
        } else {
            currentUserLabel.setText("Current User: " + SessionManager.getCurrentUserDisplayName());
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

    private void addInventory(boolean printLabels) {
        if (receiving) {
            return;
        }
        if (!PermissionManager.requirePermission("RECEIVING_INVENTORY", this, "Add to Inventory")) {
            return;
        }
        if (inventoryModel.getRowCount() == 0) {
            JOptionPane.showMessageDialog(this, "No inventory entries have been added.");
            return;
        }
        if (SessionManager.getCurrentLocationId() == null) {
            JOptionPane.showMessageDialog(this, "No store is selected for this session.");
            return;
        }
        if (SessionManager.getCurrentUserId() == null) {
            JOptionPane.showMessageDialog(this, "No user is logged in for this session.");
            return;
        }

        if (inventoryTable.isEditing() && !inventoryTable.getCellEditor().stopCellEditing()) {
            return;
        }
        updateNewStockTotals();
        StockOverrideAuthorization authorization = requestStockOverrideAuthorizationIfNeeded();
        if (authorization == null && hasStockCountOverrides()) {
            return;
        }

        try {
            List<LanApiClient.ReceiveInventoryLine> lines = new ArrayList<>();
            List<ReceivingLabelsDialog.Line> labelLines = new ArrayList<>();
            for (int i = 0; i < inventoryModel.getRowCount(); i++) {
                String displayType = String.valueOf(inventoryModel.getValueAt(i, 0));
                String itemType = switch (displayType) {
                    case "Custom Item" -> "CUSTOM_ITEM";
                    case "Custom Variant" -> "CUSTOM_VARIANT";
                    default -> "PRODUCT";
                };
                int itemId = Integer.parseInt(String.valueOf(inventoryModel.getValueAt(i, 1)));
                int countedStock = parseInt(inventoryModel.getValueAt(i, 7), 0);
                int quantityPerCase = parsePositiveInt(inventoryModel.getValueAt(i, 8), 0);
                int cases = parsePositiveInt(inventoryModel.getValueAt(i, 9), 0);
                if (quantityPerCase <= 0 || cases <= 0) {
                    throw new IllegalArgumentException("Quantity per case and number of cases must be greater than zero for "
                            + inventoryModel.getValueAt(i, 2) + ".");
                }
                long totalToAdd = calculateTotalToAdd(quantityPerCase, cases);
                if (totalToAdd > 1_000_000) {
                    throw new IllegalArgumentException("Total to add cannot exceed 1,000,000 units for "
                            + inventoryModel.getValueAt(i, 2) + ".");
                }
                String lossReason=null,lossNotes=null;
                if(countedStock<parseInt(inventoryModel.getValueAt(i,6),0)){
                    JComboBox<String> reasons=new JComboBox<>(new String[]{"Unexplained Shortage","Suspected Theft","Damage","Counting Error","Other"});
                    if(JOptionPane.showConfirmDialog(this,reasons,"Loss reason — "+inventoryModel.getValueAt(i,2),JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
                    lossReason=(String)reasons.getSelectedItem();
                }
                lines.add(new LanApiClient.ReceiveInventoryLine(itemType,itemId,countedStock,(int)totalToAdd,lossReason,lossNotes,parseInt(inventoryModel.getValueAt(i,6),0)));
                if (printLabels) {
                    labelLines.add(new ReceivingLabelsDialog.Line(String.valueOf(inventoryModel.getValueAt(i, 2)),
                            (PriceTagItem) inventoryModel.getValueAt(i, RECEIVING_LABEL_ITEM), (int) totalToAdd));
                }
            }

            LanApiClient.ReceiveInventoryRequest request = new LanApiClient.ReceiveInventoryRequest(
                    authorization == null ? null : authorization.approvalToken(),
                    authorization == null ? null : authorization.reason(),
                    List.copyOf(lines)
            );
            String fingerprint = request.toString();
            if (!fingerprint.equals(pendingReceiveFingerprint) || pendingReceiveKey == null) {
                pendingReceiveFingerprint = fingerprint;
                pendingReceiveKey = UUID.randomUUID().toString();
            }

            String mutationKey = pendingReceiveKey;
            closeSearchPopup();
            UiTaskRunner.cancel(this, "receiving.search");
            setReceiving(true);
            UiTaskRunner.submit(this, "receiving-inventory.receive",
                    () -> LanApiClient.receiveInventory(request, mutationKey), result -> {
                pendingReceiveKey = null;
                pendingReceiveFingerprint = null;
                SessionDataCache.invalidate("inventory-");
                InventoryCatalogCache.refreshAfterMutation().exceptionally(failure -> null);
                inventoryModel.setRowCount(0);
                clearSearchForNextItem();
                updateTotalUnitsLabel();
                configureInventoryTableColumns();
                setReceiving(false);
                if (printLabels) {
                    new ReceivingLabelsDialog(this, result.receiveId(), labelLines).setVisible(true);
                } else {
                    JOptionPane.showMessageDialog(this, "Inventory added successfully.\nReceive ID: " + result.receiveId());
                }
            }, ex -> {
                setReceiving(false);
                JOptionPane.showMessageDialog(this, "Inventory entry failed: " + ex.getMessage());
            });
        } catch (Exception ex) {
            setReceiving(false);
            JOptionPane.showMessageDialog(this, "Inventory entry failed: " + ex.getMessage());
        }
    }

    private void setReceiving(boolean receiving) {
        this.receiving = receiving;
        receivingControls.forEach(control -> control.setEnabled(!receiving));
        setDefaultCloseOperation(receiving ? DO_NOTHING_ON_CLOSE : DISPOSE_ON_CLOSE);
    }

    private boolean hasStockCountOverrides() {
        for (int i = 0; i < inventoryModel.getRowCount(); i++) {
            int systemStock = parseInt(inventoryModel.getValueAt(i, 6), 0);
            int countedStock = parseInt(inventoryModel.getValueAt(i, 7), 0);
            if (systemStock != countedStock) {
                return true;
            }
        }
        return false;
    }

    private StockOverrideAuthorization requestStockOverrideAuthorizationIfNeeded() {
        if (!hasStockCountOverrides()) {
            return null;
        }

        if (currentUserHasPermission("RECEIVING_STOCK_OVERRIDE")) {
            return new StockOverrideAuthorization(SessionManager.getCurrentUserId(),
                    SessionManager.getCurrentUserDisplayName(), "Physical stock count correction", null);
        }

        try {
            ManagerApprovalService.ApprovalResult approval = ManagerApprovalService.requestApprovalWithReason(
                    this,
                    new ManagerApprovalService.OverrideContext("RECEIVING"),
                    "RECEIVING_STOCK_OVERRIDE",
                    "Receiving Stock Override",
                    "Physical stock count correction"
            );
            if (approval == null) {
                return null;
            }
            return new StockOverrideAuthorization(approval.approvedByUserId(), approval.approvedByName(),
                    approval.reason(), approval.lanApprovalToken());
        } catch (IllegalStateException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Override Approval Failed", JOptionPane.WARNING_MESSAGE);
            return null;
        }
    }

    private String stockOverrideSummary() {
        StringBuilder summary = new StringBuilder("<ul>");
        int count = 0;
        for (int i = 0; i < inventoryModel.getRowCount(); i++) {
            int systemStock = parseInt(inventoryModel.getValueAt(i, 6), 0);
            int countedStock = parseInt(inventoryModel.getValueAt(i, 7), 0);
            if (systemStock == countedStock) {
                continue;
            }
            String itemName = String.valueOf(inventoryModel.getValueAt(i, 2));
            summary.append("<li>")
                    .append(escapeHtml(itemName))
                    .append(": system ")
                    .append(systemStock)
                    .append(", counted ")
                    .append(countedStock)
                    .append("</li>");
            count++;
            if (count == 5) {
                break;
            }
        }
        if (count < countStockOverrideRows()) {
            summary.append("<li>...and ")
                    .append(countStockOverrideRows() - count)
                    .append(" more</li>");
        }
        summary.append("</ul>");
        return summary.toString();
    }

    private int countStockOverrideRows() {
        int count = 0;
        for (int i = 0; i < inventoryModel.getRowCount(); i++) {
            int systemStock = parseInt(inventoryModel.getValueAt(i, 6), 0);
            int countedStock = parseInt(inventoryModel.getValueAt(i, 7), 0);
            if (systemStock != countedStock) {
                count++;
            }
        }
        return count;
    }

    private boolean currentUserHasPermission(String permissionKey) {
        return permissionKey != null && !permissionKey.isBlank()
                && PermissionManager.hasPermission(permissionKey);
    }

    private String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private record StockOverrideAuthorization(Integer approvedByUserId, String approvedByName, String reason,
                                              String approvalToken) {}
}

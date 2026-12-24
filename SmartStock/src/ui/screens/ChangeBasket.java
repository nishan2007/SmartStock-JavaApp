package ui.screens;

import utils.CurrencyFormatter;
import managers.NavigationManager;
import managers.PermissionManager;
import managers.SessionManager;
import services.LanApiClient;
import ui.components.AppMenuBar;
import ui.helpers.CachedUiLoader;
import ui.helpers.SessionDataCache;
import ui.helpers.WindowHelper;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.TableModelEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class ChangeBasket extends JFrame {
    private static final int[] DENOMINATIONS = {5000, 2000, 1000, 500, 100, 50, 20};
    private static final NumberFormat CURRENCY = CurrencyFormatter.create(Locale.US);

    private final DefaultTableModel denominationModel;
    private final ChangeBasketView view;

    private BigDecimal targetAmount = BigDecimal.ZERO;
    private BigDecimal countedAmount = BigDecimal.ZERO;
    private boolean updatingTable;
    private String pendingUpdateKey;
    private String pendingUpdateFingerprint;

    public ChangeBasket() {
        setTitle("Change Basket");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(1024, 720);
        setJMenuBar(AppMenuBar.create(this, "ChangeBasket"));

        denominationModel = new DefaultTableModel(new Object[]{"Denomination", "Quantity", "Amount"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 1 && row < DENOMINATIONS.length && PermissionManager.hasPermission("BALANCE_DRAWER");
            }

            @Override
            public Class<?> getColumnClass(int columnIndex) {
                return columnIndex == 1 ? Integer.class : String.class;
            }
        };
        view = new ChangeBasketView(denominationModel);
        setContentPane(view);
        view.store.setText(displayStore());
        view.onQuantityEdit(this::recalculate);
        denominationModel.addTableModelListener(e -> {
            if (!updatingTable && e.getType() == TableModelEvent.UPDATE && e.getColumn() == 1) {
                recalculate();
            }
        });

        view.clear.addActionListener(e -> clearQuantities());
        view.update.addActionListener(e -> updateChange());
        view.refresh.addActionListener(e -> loadState());
        view.history.addActionListener(e -> showHistory());
        view.back.addActionListener(e -> NavigationManager.showMainMenu(this));

        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowOpened(java.awt.event.WindowEvent event) {
                WindowHelper.configurePosWindow(ChangeBasket.this);
                loadState();
            }
        });
    }

    private void loadState() {
        if (!PermissionManager.hasPermission("BALANCE_DRAWER")) {
            view.status.setText("You do not have permission to count the change basket.");
            view.update.setEnabled(false);
            view.clear.setEnabled(false);
            view.history.setEnabled(false);
            resetTable();
            return;
        }

        CachedUiLoader.load(this, "change-basket:state:" + SessionManager.getCurrentLocationId(), LanApiClient.ChangeBasketState.class,
                SessionDataCache.SCREEN_TTL, view.loading,
                LanApiClient::loadChangeBasketState, this::applyState);
    }

    private void applyState(LanApiClient.ChangeBasketState state) {
        targetAmount = state.targetAmount() == null ? BigDecimal.ZERO : state.targetAmount();
        view.store.setText(state.storeName());
        view.target.setText(basketMoney(targetAmount));
        LanApiClient.ChangeBasketUpdate latest = state.latestUpdate();
        view.status.setText(latest == null ? "No saved change basket count yet." :
                "Last updated " + displayTime(latest.updatedAt()) + " by " + latest.updatedByName());
        view.update.setEnabled(true);
        view.clear.setEnabled(true);
        view.history.setEnabled(true);
        resetTable();
        if(latest!=null && latest.denominationCounts()!=null) {
            updatingTable=true;
            for(int row=0;row<DENOMINATIONS.length;row++)
                denominationModel.setValueAt(latest.denominationCounts().getOrDefault(DENOMINATIONS[row],0),row,1);
            updatingTable=false;
            recalculate();
        }
    }

    private void resetTable() {
        if (view.table.isEditing()) view.table.getCellEditor().cancelCellEditing();
        updatingTable = true;
        denominationModel.setRowCount(0);
        for (int denomination : DENOMINATIONS) {
            denominationModel.addRow(new Object[]{
                    basketMoney(denomination),
                    0,
                    basketMoney(0)
            });
        }
        denominationModel.addRow(new Object[]{"Total", 0, basketMoney(0)});
        updatingTable = false;
        recalculate();
    }

    private void recalculate() {
        updatingTable = true;
        BigDecimal total = BigDecimal.ZERO;
        long notes = 0;
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            int denomination = DENOMINATIONS[row];
            int quantity = quantityValue(view.displayedQuantity(row));
            notes += quantity;
            BigDecimal rowAmount = BigDecimal.valueOf((long) denomination * quantity);
            denominationModel.setValueAt(basketMoney(rowAmount), row, 2);
            total = total.add(rowAmount);
        }

        countedAmount = total;
        BigDecimal variance = countedAmount.subtract(targetAmount);
        view.counted.setText(basketMoney(countedAmount));
        view.showVariance(variance, basketMoney(variance.abs()));

        int totalRow = DENOMINATIONS.length;
        if (denominationModel.getRowCount() > totalRow) {
            denominationModel.setValueAt(notes, totalRow, 1);
            denominationModel.setValueAt(basketMoney(countedAmount), totalRow, 2);
        }
        updatingTable = false;
    }

    private void clearQuantities() {
        if (view.table.isEditing()) view.table.getCellEditor().cancelCellEditing();
        updatingTable = true;
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            denominationModel.setValueAt(0, row, 1);
        }
        updatingTable = false;
        recalculate();
    }

    private void updateChange() {
        if (view.table.isEditing() && !view.table.getCellEditor().stopCellEditing()) return;
        Integer locationId = SessionManager.getCurrentLocationId();
        if (locationId == null) {
            JOptionPane.showMessageDialog(this, "Select a store before saving a change basket update.", "Change Basket", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!allQuantityCellsReady()) {
            JOptionPane.showMessageDialog(this, "Enter 0 or more for every bill quantity before updating change.", "Change Basket", JOptionPane.WARNING_MESSAGE);
            return;
        }
        recalculate();
        BigDecimal variance = countedAmount.subtract(targetAmount);
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Save this change basket update?\n\nTarget: " + CURRENCY.format(targetAmount)
                        + "\nCounted: " + CURRENCY.format(countedAmount)
                        + "\nShort / Extra: " + formatVariance(variance),
                "Update Change",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        try {
            Map<Integer,Integer>counts=denominationCounts();String fingerprint=counts.toString()+"|"+targetAmount;
            if(pendingUpdateKey==null||!fingerprint.equals(pendingUpdateFingerprint)){pendingUpdateFingerprint=fingerprint;pendingUpdateKey=UUID.randomUUID().toString();}
            String mutationKey=pendingUpdateKey;
            UiTaskRunner.submit(this,"change-basket.update",()->LanApiClient.updateChangeBasket(counts,mutationKey),updateId->{pendingUpdateKey=null;pendingUpdateFingerprint=null;
            SessionDataCache.invalidate("change-basket:state:" + locationId);
            loadState();
            JOptionPane.showMessageDialog(
                    this,
                    "Change basket update saved.\nUpdate ID: " + updateId
                            + "\nCounted: " + CURRENCY.format(countedAmount)
                            + "\nShort / Extra: " + formatVariance(variance),
                    "Update Change",
                    JOptionPane.INFORMATION_MESSAGE
            );
            },ex->JOptionPane.showMessageDialog(this,"Failed to save change basket update: "+ex.getMessage(),"Change Basket",JOptionPane.ERROR_MESSAGE));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Failed to save change basket update: " + ex.getMessage(), "Change Basket", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static String displayTime(String value) {
        if(value==null)return "";
        try{return java.time.OffsetDateTime.parse(value).atZoneSameInstant(java.time.ZoneId.of("America/Guyana"))
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));}
        catch(java.time.DateTimeException ex){return value;}
    }

    private void showHistory() {
        JDialog dialog=new JDialog(this,"Change Basket History — " + view.store.getText(),true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        DefaultTableModel model=new DefaultTableModel(new Object[]{"Update","Saved (Guyana)","User","Device","Target","Counted","Short / Extra",
                "$5,000 Qty","$2,000 Qty","$1,000 Qty","$500 Qty","$100 Qty","$50 Qty","$20 Qty","Notes"},0) {
            @Override public boolean isCellEditable(int row,int column){return false;}
        };
        JTable table=new JTable(model);table.setRowHeight(30);table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for(int i=0;i<table.getColumnCount();i++)table.getColumnModel().getColumn(i).setPreferredWidth(i==1||i==2||i==3||i==14?180:110);
        JLabel message=new JLabel("Loading history...");
        JButton previous=new JButton("Newer"),next=new JButton("Older"),refresh=new JButton("Refresh");
        int[] offset={0};
        Runnable load=()->{
            previous.setEnabled(false);next.setEnabled(false);refresh.setEnabled(false);message.setText("Loading history...");
            UiTaskRunner.submit(dialog,"change-basket.history",()->LanApiClient.loadChangeBasketHistory(offset[0]),history->{
                model.setRowCount(0);
                for(LanApiClient.ChangeBasketUpdate update:history.updates()) {
                    Object[] row=new Object[15];row[0]=update.updateId();row[1]=displayTime(update.updatedAt());
                    row[2]=update.updatedByName();row[3]=update.deviceName();row[4]=CURRENCY.format(update.targetAmount());
                    row[5]=CURRENCY.format(update.countedAmount());row[6]=formatVariance(update.variance());
                    for(int i=0;i<DENOMINATIONS.length;i++)row[7+i]=update.denominationCounts()==null?0:update.denominationCounts().getOrDefault(DENOMINATIONS[i],0);
                    row[14]=update.notes();model.addRow(row);
                }
                message.setText(model.getRowCount()==0?"No saved updates.":"Updates " + (offset[0]+1) + "–" + (offset[0]+model.getRowCount()) + " (newest first)");
                previous.setEnabled(offset[0]>0);next.setEnabled(history.hasMore());refresh.setEnabled(true);
            },failure->{message.setText("Could not load history: " + failure.getMessage());refresh.setEnabled(true);});
        };
        previous.addActionListener(e->{offset[0]=Math.max(0,offset[0]-100);load.run();});
        next.addActionListener(e->{offset[0]+=100;load.run();});refresh.addActionListener(e->load.run());
        JPanel controls=new JPanel(new FlowLayout(FlowLayout.RIGHT));controls.add(previous);controls.add(next);controls.add(refresh);
        JPanel content=new JPanel(new BorderLayout(10,10));content.setBorder(new EmptyBorder(12,12,12,12));
        content.add(message,BorderLayout.NORTH);content.add(new JScrollPane(table),BorderLayout.CENTER);content.add(controls,BorderLayout.SOUTH);
        dialog.setContentPane(content);dialog.setSize(1100,500);dialog.setLocationRelativeTo(this);
        dialog.addWindowListener(new java.awt.event.WindowAdapter(){@Override public void windowOpened(java.awt.event.WindowEvent e){load.run();}});
        dialog.setVisible(true);
    }

    private Map<Integer, Integer> denominationCounts() {
        Map<Integer, Integer> counts = new HashMap<>();
        for (int row = 0; row < DENOMINATIONS.length; row++) {
            counts.put(DENOMINATIONS[row], quantityAt(row));
        }
        return counts;
    }

    private int quantityAt(int row) {
        return quantityValue(denominationModel.getValueAt(row, 1));
    }

    private static int quantityValue(Object value) {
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
            Object value = denominationModel.getValueAt(row, 1);
            if (value instanceof Number number) {
                if (number.intValue() < 0) {
                    return false;
                }
                continue;
            }
            String text = String.valueOf(value == null ? "" : value).trim();
            if (text.isEmpty()) {
                return false;
            }
            try {
                if (Integer.parseInt(text) < 0) {
                    return false;
                }
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        return true;
    }

    private static String basketMoney(Number amount) {
        return "G" + CURRENCY.format(amount);
    }

    private String formatVariance(BigDecimal variance) {
        if (variance.compareTo(BigDecimal.ZERO) == 0) {
            return CURRENCY.format(BigDecimal.ZERO);
        }
        String label = variance.compareTo(BigDecimal.ZERO) < 0 ? "Short " : "Extra ";
        return label + CURRENCY.format(variance.abs());
    }

    private String displayStore() {
        String locationName = SessionManager.getCurrentLocationName();
        return locationName == null || locationName.isBlank() ? "Current Store" : locationName.trim();
    }
}

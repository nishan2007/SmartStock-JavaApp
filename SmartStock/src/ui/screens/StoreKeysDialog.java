package ui.screens;

import com.google.gson.JsonObject;
import managers.PermissionManager;
import managers.SessionManager;
import services.LanApiClient;
import services.PcscNfcService;
import services.StoreKeys;
import ui.components.AppMenuBar;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.border.LineBorder;
import java.awt.*;
import java.awt.event.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.Callable;

/** Key custody for a selected store. Assisted actions retain both the employee and recording actor. */
public final class StoreKeysDialog extends JFrame {
    private int location;
    private String storeName;
    private String timezone;
    private final Integer sessionUser=SessionManager.getCurrentUserId();
    private final Integer sessionLocation=SessionManager.getCurrentLocationId();
    private final String workingStore=Objects.toString(SessionManager.getCurrentLocationName(), "Current store");
    private final DefaultTableModel model=tableModel("Key","Status","Action");
    private final JTable table=new JTable(model);
    private final JLabel status=new JLabel("Loading store keys…");
    private final JToggleButton assisted=new JToggleButton("Record for employee");
    private final JComboBox<StoreKeys.Employee> employees=new JComboBox<>();
    private final List<JButton> buttons=new ArrayList<>();
    private final JButton retry=new JButton("Retry last save");
    private final JButton pairCard=actionButton("Pair NFC card", false);
    private final JPanel storeTabs=new JPanel();
    private final List<StoreKeys.Store> stores=new ArrayList<>();
    private boolean storesLoaded;
    private StoreKeys.Dashboard dashboard;
    private UUID confirmingKey;
    private boolean busy;
    private Pending pending;
    private record Pending(String action,JsonObject body,String requestId) { }
    private record ScannedKey(StoreKeys.Store store, UUID keyId, String token, StoreKeys.Dashboard dashboard) { }

    public StoreKeysDialog(Window owner,int location) {
        this(owner, location, SessionManager.getCurrentLocationName(), SessionManager.getCurrentLocationTimezone());
    }

    public StoreKeysDialog(Window owner, int location, String storeName, String timezone) {
        super("SmartStock — Store Keys");
        this.location=location;
        this.storeName=storeName==null || storeName.isBlank() ? "Store " + location : storeName;
        this.timezone=timezone;
        stores.add(new StoreKeys.Store(location, this.storeName, timezone));
        if (sessionLocation != null && sessionLocation != location)
            stores.add(0, new StoreKeys.Store(sessionLocation, workingStore, SessionManager.getCurrentLocationTimezone()));

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        if (owner != null) setIconImages(owner.getIconImages());
        setJMenuBar(AppMenuBar.create(this, "StoreKeys"));
        JPanel content = surface(new BorderLayout());
        content.add(SalesTasks.buildBrandHeader(this, "Store Keys"), BorderLayout.NORTH);
        JPanel root = surface(new BorderLayout(0, 16));
        root.setBorder(BorderFactory.createEmptyBorder(18, 24, 14, 24));
        root.add(keyHeader(), BorderLayout.NORTH);
        root.add(keyList(), BorderLayout.CENTER);
        root.add(footer(), BorderLayout.SOUTH);
        content.add(root, BorderLayout.CENTER);
        setContentPane(content);
        getRootPane().putClientProperty("SmartStock.responsiveMinimumSize", new Dimension(900, 540));
        updateTabs();
        refresh();
        loadStores();
    }
    private boolean can(String p){return PermissionManager.hasPermission(p);}

    private JPanel keyHeader() {
        JPanel header = surface(new BorderLayout(16, 0));
        JPanel titleAndStores = surface(new BorderLayout(0, 14));
        titleAndStores.add(label("Keys by store", 24, Font.BOLD), BorderLayout.NORTH);
        storeTabs.setLayout(new BoxLayout(storeTabs, BoxLayout.X_AXIS));
        storeTabs.setOpaque(false);
        JScrollPane tabScroll = new JScrollPane(storeTabs, ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        tabScroll.setBorder(BorderFactory.createEmptyBorder());
        tabScroll.getViewport().setOpaque(false);
        tabScroll.setOpaque(false);
        titleAndStores.add(tabScroll, BorderLayout.CENTER);
        header.add(titleAndStores);
        JButton scan = actionButton("<html><b>Tap key tag</b><br>Finds keys from any store</html>", false);
        scan.setIcon(keyIcon("nfc", 30));
        scan.setIconTextGap(12);
        scan.setToolTipText("Read the NFC tag attached to the key");
        scan.addActionListener(e -> scan());
        buttons.add(scan);
        JPanel scanArea = surface(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        scanArea.add(scan);
        header.add(scanArea, BorderLayout.EAST);
        header.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DeckersPalette.border()));
        return header;
    }

    private void loadStores() {
        UiTaskRunner.submit(this, "key-stores", LanApiClient::loadStoreKeyLocations, result -> {
            if (!sameSession()) return;
            storesLoaded = true;
            stores.clear();
            stores.addAll(result.stores());
            stores.sort(Comparator.comparing(store -> !Objects.equals(sessionLocation, store.locationId())));
            updateTabs();
        }, failure -> {
            if (!busy && dashboard != null) status.setText("Other stores could not be loaded. Use Refresh to try again.");
        });
    }

    private void updateTabs() {
        storeTabs.removeAll();
        for (StoreKeys.Store store : stores) {
            boolean selected = store.locationId() == location;
            JButton tab = actionButton(store.name(), selected);
            tab.setEnabled(!busy);
            tab.getAccessibleContext().setAccessibleDescription(selected ? "Currently viewing this store" : "View keys for this store");
            tab.addActionListener(e -> openStore(store));
            storeTabs.add(tab);
            storeTabs.add(Box.createHorizontalStrut(4));
        }
        storeTabs.revalidate();
        storeTabs.repaint();
    }

    private void openStore(StoreKeys.Store next) {
        if (next.locationId() == location || busy || !canLeavePending()) return;
        work("Loading " + next.name() + " keys…", () -> LanApiClient.loadStoreKeys(next.locationId()), result -> {
            assisted.setSelected(false);
            showStore(next, result);
            updateEmployeeSelection();
        });
    }

    private void showStore(StoreKeys.Store store, StoreKeys.Dashboard result) {
        if (location != store.locationId()) employees.setSelectedIndex(-1);
        if (stores.stream().noneMatch(existing -> existing.locationId() == store.locationId())) stores.add(store);
        location = store.locationId();
        storeName = store.name();
        timezone = store.timezone();
        updateTabs();
        showDashboard(result);
    }

    private JPanel surface(LayoutManager layout) {
        JPanel panel = new JPanel(layout);
        panel.setBackground(DeckersPalette.surface());
        return panel;
    }

    private JLabel label(String text, int size, int style) {
        JLabel label = new JLabel(text);
        label.setForeground(DeckersPalette.text());
        label.setFont(new Font("SansSerif", style, size));
        return label;
    }

    private JButton actionButton(String name, boolean primary) {
        JButton button = new JButton(name);
        button.setFont(new Font("SansSerif", Font.BOLD, 14));
        button.setBackground(primary ? DeckersPalette.YELLOW : DeckersPalette.fieldBackground());
        button.setForeground(primary ? Color.BLACK : DeckersPalette.text());
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(BorderFactory.createCompoundBorder(new LineBorder(primary
                        ? DeckersPalette.sectionBorder(DeckersPalette.YELLOW) : DeckersPalette.border(), 1, true),
                BorderFactory.createEmptyBorder(9, 15, 9, 15)));
        button.setContentAreaFilled(true);
        return button;
    }

    private Icon keyIcon(String name, int size) {
        String tone = DeckersPalette.dark() ? "-light" : "-dark";
        var path = StoreKeysDialog.class.getResource("/ICONS/StoreKeys/" + name + tone + ".png");
        if (path == null) return null;
        ImageIcon image = new ImageIcon(path);
        return new ImageIcon(image.getImage().getScaledInstance(size, size, Image.SCALE_SMOOTH));
    }

    private JScrollPane keyList() {
        DeckersSwing.styleTable(table, DeckersPalette.YELLOW);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(e -> updatePairCard());
        table.setRowHeight(48);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(0, 36));
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable source, Object value, boolean selected,
                                                                     boolean focused, int row, int column) {
                super.getTableCellRendererComponent(source, value, selected, focused, row, column);
                setFont(source.getTableHeader().getFont());
                setBackground(DeckersPalette.tableHeader(DeckersPalette.YELLOW));
                setForeground(DeckersPalette.text());
                setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 8));
                return this;
            }
        });
        table.getColumnModel().getColumn(0).setPreferredWidth(390);
        table.getColumnModel().getColumn(1).setPreferredWidth(390);
        table.getColumnModel().getColumn(2).setPreferredWidth(175);
        table.getColumnModel().getColumn(2).setMinWidth(155);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable source, Object value, boolean selected,
                                                                     boolean focused, int row, int column) {
                super.getTableCellRendererComponent(source, value, selected, focused, row, column);
                StoreKeys.Key key = dashboard.keys().get(source.convertRowIndexToModel(row));
                setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 8));
                setFont(source.getFont().deriveFont(column == 0 ? Font.BOLD : Font.PLAIN, 16f));
                setToolTipText(keyDetails(key));
                setBackground(selected || key.keyId().equals(confirmingKey)
                        ? DeckersPalette.blend(DeckersPalette.surface(), DeckersPalette.YELLOW, 0.28)
                        : DeckersPalette.tableBody(DeckersPalette.YELLOW));
                if (column == 2 && !Objects.toString(value, "").isEmpty()) {
                    JPanel cell = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 5));
                    cell.setBackground(getBackground());
                    JButton action = actionButton(value.toString(), key.custodyId() == null);
                    action.setPreferredSize(new Dimension(128, 32));
                    action.setEnabled(!busy);
                    cell.add(action);
                    return cell;
                }
                if (column == 1) {
                    setIcon(new StatusDot(key.retired() ? DeckersPalette.muted() : key.custodyId() == null
                            ? new Color(34, 144, 71) : isMine(key) ? new Color(28, 94, 179) : DeckersPalette.muted()));
                    setIconTextGap(10);
                } else {
                    setIcon(null);
                }
                return this;
            }
        });
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint());
                if (!SwingUtilities.isLeftMouseButton(event) || row < 0 || busy) return;
                table.setRowSelectionInterval(row, row);
                StoreKeys.Key key = selected();
                if (key == null) return;
                boolean action = table.columnAtPoint(event.getPoint()) == 2 && !keyAction(key).isEmpty();
                if (action && event.getClickCount() == 1) activateSelectedKey();
                if (!action && event.getClickCount() == 2) history(key);
            }
        });
        table.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-key");
        table.getActionMap().put("open-key", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { activateSelectedKey(); }
        });
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
        return scroll;
    }

    private record StatusDot(Color color) implements Icon {
        @Override public int getIconWidth() { return 12; }
        @Override public int getIconHeight() { return 12; }
        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            Graphics2D dot = (Graphics2D) graphics.create();
            dot.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            dot.setColor(color);
            dot.fillOval(x, y, getIconWidth(), getIconHeight());
            dot.dispose();
        }
    }

    private JPanel footer() {
        JPanel footer = surface(new BorderLayout(12, 8));
        footer.add(status, BorderLayout.CENTER);
        status.setFont(new Font("SansSerif", Font.PLAIN, 13));
        JPanel tools = surface(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        if (can("STORE_KEYS_ASSIST")) {
            assisted.setFont(new Font("SansSerif", Font.BOLD, 14));
            assisted.setIcon(keyIcon("user", 18));
            assisted.setMargin(new Insets(8, 14, 8, 14));
            tools.add(assisted);
            employees.setPreferredSize(new Dimension(166, 32));
            assisted.addActionListener(e -> updateEmployeeSelection());
            employees.addActionListener(e -> updateKeyActions());
            tools.add(employees);
            updateEmployeeSelection();
        }
        retry.setVisible(false);
        retry.addActionListener(e -> { if (pending != null) savePending(); });
        tools.add(retry);
        pairCard.addActionListener(e -> pair());
        tools.add(pairCard);
        updatePairCard();
        JButton more = actionButton("More", false);
        JPopupMenu menu = new JPopupMenu();
        menuItem(menu, "Refresh", () -> { refresh(); if (!storesLoaded) loadStores(); });
        if (can("STORE_KEYS_HISTORY") || can("STORE_KEYS_SELF")) menuItem(menu, "History", () -> history(null));
        if (can("STORE_KEYS_FORCE_RETURN")) menuItem(menu, "Recover key", this::recover);
        int configurationStart = menu.getComponentCount();
        menu.addSeparator();
        menuItem(menu, "Set key count", this::count);
        menuItem(menu, "Rename selected key", this::rename);
        menuItem(menu, "Retire selected key", this::retire);
        more.addActionListener(e -> {
            for (int i = configurationStart; i < menu.getComponentCount(); i++)
                menu.getComponent(i).setVisible(canConfigure());
            menu.show(more, Math.min(0, more.getWidth() - menu.getPreferredSize().width),
                    -menu.getPreferredSize().height);
        });
        buttons.add(more);
        tools.add(more);
        footer.add(tools, BorderLayout.EAST);
        return footer;
    }

    private void menuItem(JPopupMenu menu, String name, Runnable action) {
        JMenuItem item = new JMenuItem(name);
        item.addActionListener(e -> action.run());
        menu.add(item);
    }

    private boolean canConfigure() {
        return dashboard != null && (dashboard.canConfigure() == null
                ? can("STORE_KEYS_CONFIGURE") : dashboard.canConfigure());
    }

    private void updatePairCard() {
        StoreKeys.Key key = selected();
        String reason = null;
        if (dashboard == null || busy) reason = "Wait for Store Keys to finish loading.";
        else if (!canConfigure()) reason = "Your role needs Configure Store Keys permission.";
        else if (pending != null) reason = "Retry the pending save or refresh first.";
        else if (key == null) reason = "Select a key to pair an NFC card.";
        else if (key.retired()) reason = "Select an active key.";
        else if (key.custodyId() != null) reason = "Return the key before pairing an NFC card.";
        pairCard.setEnabled(reason == null);
        pairCard.setToolTipText(reason == null ? "Pair an NFC card with " + key.label() : reason);
    }

    private void updateEmployeeSelection() {
        employees.setVisible(assisted.isSelected());
        employees.setEnabled(!busy && assisted.isSelected());
        updateKeyActions();
    }

    private boolean isMine(StoreKeys.Key key) {
        return dashboard != null && Objects.equals(key.holderUserId(), dashboard.currentUserId());
    }

    private String keyAction(StoreKeys.Key key) {
        if (key.retired()) return "";
        if (!assisted.isSelected() && !can("STORE_KEYS_SELF")) {
            return can("STORE_KEYS_ASSIST") ? (key.custodyId() == null ? "Assign key" : "Record return") : "";
        }
        if (key.custodyId() == null) return assisted.isSelected() ? "Assign key" : "Take key";
        return assisted.isSelected() ? "Record return" : isMine(key) ? "Return key" : "";
    }

    private String keyLabel(StoreKeys.Key key) {
        return key.label().equalsIgnoreCase("Key " + key.keyNumber())
                ? key.label() : key.label() + " · " + storeName.substring(0, storeName.offsetByCodePoints(0, 1))
                        .toUpperCase(Locale.ROOT) + "-" + String.format(Locale.ROOT, "%02d", key.keyNumber());
    }

    static String statusText(StoreKeys.Key key, boolean mine) {
        if (key.retired() || key.custodyId() == null) return key.status();
        String status = mine ? "With you" : "Checked out";
        return key.holderName() == null || key.holderName().isBlank()
                ? status : status + " · " + key.holderName();
    }

    private String keyDetails(StoreKeys.Key key) {
        return keyLabel(key) + " · " + (key.paired() ? "NFC tag paired" : "No NFC tag paired")
                + (key.holderName() == null ? "" : " · " + key.holderName() + " · " + time(key.checkedOutAt()));
    }

    private void updateKeyActions() {
        if (dashboard == null || model.getRowCount() != dashboard.keys().size()) return;
        for (int row = 0; row < dashboard.keys().size(); row++)
            model.setValueAt(keyAction(dashboard.keys().get(row)), row, 2);
    }

    private void activateSelectedKey() {
        StoreKeys.Key key = selected();
        if (busy || key == null || keyAction(key).isEmpty() || !canLeavePending()) return;
        if (!can("STORE_KEYS_SELF") && can("STORE_KEYS_ASSIST") && !assisted.isSelected()) {
            assisted.setSelected(true);
            updateEmployeeSelection();
        }
        custody(key, null);
    }

    private boolean canLeavePending() {
        if (pending == null) return true;
        JOptionPane.showMessageDialog(this, "Retry the pending save or refresh before starting another action.");
        return false;
    }

    private static DefaultTableModel tableModel(String... columns){return new DefaultTableModel(columns,0){@Override public boolean isCellEditable(int r,int c){return false;}};}
    private boolean sameSession(){return Objects.equals(sessionUser,SessionManager.getCurrentUserId())&&Objects.equals(sessionLocation,SessionManager.getCurrentLocationId());}
    private <T> void work(String message,Callable<T> task,java.util.function.Consumer<T> success) {
        if(busy)return;if(!sameSession()){error(new IllegalStateException("The signed-in employee or store changed. Reopen Store Keys."));return;}
        setBusy(true);status.setText(message);
        UiTaskRunner.submit(this,"store-keys",task,result->{
            setBusy(false);
            if (sameSession()) success.accept(result); else dispose();
        },e->{
            setBusy(false);
            if (!sameSession()) { dispose(); return; }
            status.setText(pending==null?"Could not complete action.":"Save not confirmed. Retry the same save, or refresh to check the server.");
            error(e);
        });
    }
    private void setBusy(boolean value){
        busy=value;
        for(JButton b:buttons)b.setEnabled(!value);
        for (Component tab : storeTabs.getComponents()) if (tab instanceof JButton button) button.setEnabled(!value);
        employees.setEnabled(!value && assisted.isSelected());
        assisted.setEnabled(!value);
        retry.setVisible(pending != null);
        retry.setEnabled(!value && pending != null);
        table.setEnabled(!value);
        updatePairCard();
        table.repaint();
    }
    private void error(Throwable e){JOptionPane.showMessageDialog(this,e.getMessage(),"Store Keys",JOptionPane.ERROR_MESSAGE);}
    private void refresh(){ refresh(null); }
    private void refresh(String notice){work("Loading store keys…",()->LanApiClient.loadStoreKeys(location),d->{
        pending=null;
        retry.setVisible(false);
        showDashboard(d);
        if (notice != null) status.setText(notice);
    });}
    private void showDashboard(StoreKeys.Dashboard d) {
        dashboard=d;
        model.setRowCount(0);
        StoreKeys.Employee previous = (StoreKeys.Employee) employees.getSelectedItem();
        employees.setModel(new DefaultComboBoxModel<>(d.employees().toArray(StoreKeys.Employee[]::new)));
        employees.setSelectedIndex(-1);
        if (previous != null) d.employees().stream().filter(employee -> employee.userId() == previous.userId())
                .findFirst().ifPresent(employees::setSelectedItem);
        for (StoreKeys.Key key : d.keys())
            model.addRow(new Object[]{keyLabel(key), statusText(key, isMine(key)), keyAction(key)});
        updatePairCard();
        table.revalidate();
        getContentPane().revalidate();
        long available=d.keys().stream().filter(k->"Available".equals(k.status())).count(),out=d.keys().stream().filter(k->k.custodyId()!=null).count();
        status.setText(d.keys().isEmpty() ? "No keys have been set up for " + storeName + "."
                : available+" available · "+out+" checked out");
    }
    private StoreKeys.Key selected(){
        int row=table.getSelectedRow();
        if(dashboard==null||row<0||row>=table.getRowCount())return null;
        int index=table.convertRowIndexToModel(row);
        return index<dashboard.keys().size()?dashboard.keys().get(index):null;
    }
    private StoreKeys.Key needKey(){StoreKeys.Key k=selected();if(k==null)JOptionPane.showMessageDialog(this,"Select a key first.");return k;}
    private JsonObject request(StoreKeys.Key k){JsonObject b=new JsonObject();b.addProperty("locationId",location);if(k!=null){b.addProperty("keyId",k.keyId().toString());b.addProperty("version",k.version());if(k.custodyId()!=null)b.addProperty("custodyId",k.custodyId().toString());}return b;}
    private boolean confirm(String text){return JOptionPane.showConfirmDialog(this,text,"Confirm key transaction",JOptionPane.OK_CANCEL_OPTION)==JOptionPane.OK_OPTION;}
    private void save(String action,JsonObject b){if(pending!=null){JOptionPane.showMessageDialog(this,"Retry the unconfirmed save or refresh before starting another transaction.");return;}pending=new Pending(action,b.deepCopy(),UUID.randomUUID().toString());savePending();}
    private void savePending(){Pending p=pending;work("Saving key transaction…",()->{LanApiClient.changeStoreKey(p.action(),p.body(),p.requestId());return true;},ok->{
        pending=null;
        String notice = switch (p.action()) {
            case "checkout" -> p.body().has("employeeId") ? "Key assigned." : "Key checked out to you.";
            case "return" -> "Key returned.";
            default -> null;
        };
        refresh(notice);
    });}
    private void custody(StoreKeys.Key key, String token) {
        boolean returning = key.custodyId() != null;
        StoreKeys.Employee employee = null;
        if (assisted.isSelected()) {
            employee = (StoreKeys.Employee) employees.getSelectedItem();
            if (employee == null) {
                JOptionPane.showMessageDialog(this, "Select an employee assigned to " + storeName + ".");
                employees.requestFocusInWindow();
                return;
            }
            if (returning && !Objects.equals(key.holderUserId(), employee.userId())) {
                JOptionPane.showMessageDialog(this, "Select the employee who currently holds this key.");
                return;
            }
        } else if (returning && !isMine(key)) {
            status.setText(keyLabel(key) + " · " + statusText(key, false));
            return;
        }
        String name = employee == null ? SessionManager.getCurrentUserDisplayName() : employee.name();
        confirmingKey = key.keyId();
        table.repaint();
        boolean confirmed;
        try {
            confirmed = confirmCustody(key, name, returning, employee != null);
        } finally {
            confirmingKey = null;
            table.repaint();
        }
        if (!confirmed) return;
        JsonObject body = request(key);
        if (employee != null) body.addProperty("employeeId", employee.userId());
        if (token != null) body.addProperty("cardToken", token);
        save(returning ? "return" : "checkout", body);
    }

    private boolean confirmCustody(StoreKeys.Key key, String name, boolean returning, boolean recording) {
        JDialog dialog = new JDialog(this, "Confirm key transaction", Dialog.ModalityType.DOCUMENT_MODAL);
        dialog.setUndecorated(true);
        JPanel panel = surface(new BorderLayout(0, 15));
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(DeckersPalette.border()),
                BorderFactory.createEmptyBorder(24, 27, 22, 27)));
        String title = returning ? "Return this key?" : recording ? "Assign this key?" : "Take this key with you?";
        panel.add(label(title, 27, Font.BOLD), BorderLayout.NORTH);
        JPanel details = surface(new GridBagLayout());
        GridBagConstraints line = new GridBagConstraints();
        line.gridx = 0;
        line.weightx = 1;
        line.fill = GridBagConstraints.HORIZONTAL;
        line.insets = new Insets(0, 0, 11, 0);
        JPanel highlight = new JPanel(new GridLayout(2, 1, 0, 4));
        highlight.setBackground(DeckersPalette.tilePressed(DeckersPalette.YELLOW));
        highlight.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
        JLabel keyName = label(keyLabel(key), 19, Font.BOLD);
        keyName.setToolTipText(keyLabel(key));
        highlight.add(keyName);
        highlight.add(label("Key belongs to " + storeName, 16, Font.PLAIN));
        details.add(highlight, line);
        details.add(detailLine(returning ? "Returning at" : "Picking up at", workingStore, "map-pin"), line);
        details.add(detailLine(recording ? "Recording for" : returning ? "Returning as" : "Checking out as", name, "user"), line);
        panel.add(details, BorderLayout.CENTER);

        JPanel controls = surface(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        controls.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, DeckersPalette.border()),
                BorderFactory.createEmptyBorder(14, 0, 0, 0)));
        JButton cancel = actionButton("Cancel", false);
        JButton commit = actionButton(returning ? "Confirm return" : recording ? "Confirm assignment" : "Confirm take", true);
        cancel.setPreferredSize(new Dimension(132, 43));
        commit.setPreferredSize(new Dimension(Math.max(160, commit.getPreferredSize().width), 43));
        boolean[] confirmed = {false};
        cancel.addActionListener(e -> dialog.dispose());
        commit.addActionListener(e -> { confirmed[0] = true; dialog.dispose(); });
        controls.add(cancel);
        controls.add(commit);
        panel.add(controls, BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.getRootPane().setDefaultButton(cancel);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        dialog.setSize(Math.min(getWidth() - 36, Math.max(542, dialog.getWidth())), dialog.getHeight());
        dialog.setLocation(getX() + (getWidth() - dialog.getWidth()) / 2,
                getY() + Math.max((getHeight() - dialog.getHeight()) / 2, getHeight() - dialog.getHeight() - 36));
        Component previousGlass = getGlassPane();
        JPanel scrim = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                graphics.setColor(new Color(15, 23, 42, 90));
                graphics.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        scrim.setOpaque(false);
        setGlassPane(scrim);
        scrim.setVisible(true);
        try {
            dialog.setVisible(true);
        } finally {
            setGlassPane(previousGlass);
        }
        return confirmed[0];
    }

    private JPanel detailLine(String name, String value, String icon) {
        JPanel row = surface(new FlowLayout(FlowLayout.LEFT, 7, 0));
        JLabel caption = label(name, 16, Font.PLAIN);
        caption.setIcon(keyIcon(icon, 19));
        caption.setIconTextGap(9);
        row.add(caption);
        JLabel data = label(value, 16, Font.BOLD);
        data.setToolTipText(value);
        row.add(data);
        return row;
    }
    private void recover(){if (!Objects.equals(sessionLocation, location)) {
            JOptionPane.showMessageDialog(this, "Use " + storeName + "’s register to record a management recovery.");return;
        }
        StoreKeys.Key k=needKey();if(k==null)return;if(k.custodyId()==null){JOptionPane.showMessageDialog(this,"This key is not checked out.");return;}
        JTextArea reason=new JTextArea(4,35);reason.setLineWrap(true);reason.setWrapStyleWord(true);JCheckBox recovered=new JCheckBox("I have physically recovered this key.");
        JPanel panel=new JPanel(new BorderLayout(8,8));panel.add(new JLabel("Recover "+k.label()+" from "+k.holderName()+". Enter the reason:"),BorderLayout.NORTH);panel.add(new JScrollPane(reason));panel.add(recovered,BorderLayout.SOUTH);
        if(JOptionPane.showConfirmDialog(this,panel,"Return by management",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        if(reason.getText().isBlank()||!recovered.isSelected()){JOptionPane.showMessageDialog(this,"A reason and confirmation of physical recovery are required.");return;}
        JsonObject b=request(k);b.remove("cardToken");b.addProperty("reason",reason.getText().trim());b.addProperty("recovered",true);save("force-return",b);
    }
    private void scan() {
        if (!canLeavePending()) return;
        List<StoreKeys.Store> candidates = List.copyOf(stores);
        boolean reloadStores = !storesLoaded;
        work("Tap the NFC tag attached to the key…", () -> {
            String token = PcscNfcService.read(Duration.ofSeconds(20)).payload();
            if (token == null || !token.matches("SSK1[0-9a-f]{32}"))
                throw new IllegalArgumentException("Tap the NFC tag attached to a Store Key.");
            List<StoreKeys.Store> searchable = reloadStores ? LanApiClient.loadStoreKeyLocations().stores().stream()
                    .sorted(Comparator.comparing(store -> !Objects.equals(sessionLocation, store.locationId())))
                    .toList() : candidates;
            return findScannedKey(searchable, token);
        }, found -> {
            if (found.store().locationId() != location) assisted.setSelected(false);
            showStore(found.store(), found.dashboard());
            updateEmployeeSelection();
            for (int row = 0; row < dashboard.keys().size(); row++) {
                StoreKeys.Key key = dashboard.keys().get(row);
                if (!key.keyId().equals(found.keyId())) continue;
                table.setRowSelectionInterval(row, row);
                table.scrollRectToVisible(table.getCellRect(row, 0, true));
                status.setText("Key tag found · " + storeName);
                if (!can("STORE_KEYS_SELF") && can("STORE_KEYS_ASSIST")) {
                    assisted.setSelected(true);
                    updateEmployeeSelection();
                }
                if (!keyAction(key).isEmpty()) custody(key, found.token());
                return;
            }
            status.setText("The key changed. Refresh and tap the tag again.");
        });
    }

    private ScannedKey findScannedKey(List<StoreKeys.Store> searchable, String token) throws Exception {
        boolean incomplete = false;
        for (StoreKeys.Store store : searchable) {
            UUID id;
            try {
                id = LanApiClient.resolveStoreKey(store.locationId(), token);
            } catch (LanApiClient.LanApiException failure) {
                if ("KEY_CARD_UNKNOWN".equals(failure.code())) continue;
                if (failure.statusCode() == 401) throw failure;
                incomplete = true;
                continue;
            }
            return new ScannedKey(store, id, token, LanApiClient.loadStoreKeys(store.locationId()));
        }
        throw new IllegalStateException(incomplete
                ? "No matching key was found in the stores that could be checked. Check the store connection and try again."
                : "This tag does not match an active key in your stores.");
    }
    private void count(){if(dashboard==null)return;int current=(int)dashboard.keys().stream().filter(k->!k.retired()).count();
        String value=JOptionPane.showInputDialog(this,"Number of active keys (currently "+current+"). To reduce, retire selected keys first:",current);if(value==null)return;
        try{int desired=Integer.parseInt(value.trim());if(desired<current||desired>1000)throw new NumberFormatException();JsonObject b=request(null);b.addProperty("count",desired);b.addProperty("expectedCount",current);save("count",b);}catch(NumberFormatException e){JOptionPane.showMessageDialog(this,"Enter a whole number from "+current+" to 1000. Retire returned keys individually to reduce the count.");}
    }
    private void rename(){StoreKeys.Key k=needKey();if(k==null)return;String label=JOptionPane.showInputDialog(this,"Key label:",k.label());if(label==null||label.isBlank())return;JsonObject b=request(k);b.addProperty("label",label.trim());save("label",b);}
    private void pair(){StoreKeys.Key k=needKey();if(k==null)return;if(k.retired()||k.custodyId()!=null){JOptionPane.showMessageDialog(this,"Return the key before pairing a card.");return;}
        if(pending!=null){JOptionPane.showMessageDialog(this,"Retry the pending save or refresh first.");return;}
        if(!confirm("Pair an NFC card with "+k.label()+" at "+storeName+"?\nPlace a blank card or this key’s SmartStock card on this computer’s reader.\nReplacing the pairing invalidates the previous card for this key."))return;
        work("Place the key card on the NFC reader…",()->PcscNfcService.prepareKeyCard("SSK1"+UUID.randomUUID().toString().replace("-","")),token->{JsonObject b=request(k);b.addProperty("cardToken",token);save("pair",b);});
    }
    private void retire(){StoreKeys.Key k=needKey();if(k==null)return;if(confirm("Retire "+k.label()+"? Its history will be retained. Checked-out keys must be returned first."))save("retire",request(k));}
    private String time(String value){return time(value, timezone);}
    private static String time(String value, String zone){if(value==null)return "";try{return OffsetDateTime.parse(value.replace(' ','T')).atZoneSameInstant(ZoneId.of(zone==null||zone.isBlank()?"UTC":zone)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));}catch(Exception e){return value;}}
    private void history(StoreKeys.Key key) {
        if (!sameSession()) { dispose(); return; }
        int historyLocation = location;
        String historyZone = timezone;
        boolean fullHistory = can("STORE_KEYS_HISTORY");
        boolean mayRead = fullHistory || can("STORE_KEYS_SELF");
        String title = key == null ? "Key custody history" : "Key details and history";
        JDialog dialog = new JDialog(this, title + " — " + storeName, false);
        dialog.setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

        JPanel content = surface(new BorderLayout(0, 12));
        content.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        dialog.setContentPane(content);
        JPanel top = surface(new BorderLayout(0, 10));
        content.add(top, BorderLayout.NORTH);
        if (key != null) {
            JPanel summary = surface(new GridLayout(0, 1, 0, 5));
            summary.add(label(keyLabel(key) + " · " + storeName, 22, Font.BOLD));
            String since = time(key.checkedOutAt(), historyZone);
            summary.add(label(statusText(key, isMine(key)) + (since.isBlank() ? "" : " since " + since)
                    + (key.paired() ? " · NFC tag paired" : " · No NFC tag paired"), 16, Font.PLAIN));
            top.add(summary, BorderLayout.NORTH);
        }
        if (!mayRead) {
            content.add(label("Your role does not include key history.", 15, Font.PLAIN));
            dialog.pack();
            dialog.setLocationRelativeTo(this);
            dialog.setVisible(true);
            return;
        }

        DefaultTableModel rows = tableModel("Time", "Key", "Action", "Employee", "Recorded by", "Method", "Reason");
        JTable events = new JTable(rows);
        DeckersSwing.styleTable(events);
        if (key != null) events.removeColumn(events.getColumn("Key"));
        events.getColumn("Time").setPreferredWidth(155);
        events.getColumn("Action").setPreferredWidth(180);
        content.add(new JScrollPane(events), BorderLayout.CENTER);

        JTextField search = new JTextField(16), from = new JTextField(10), to = new JTextField(10);
        JButton load = actionButton("Search", true);
        JButton prev = actionButton("Previous", false), next = actionButton("Next", false);
        JLabel pageLabel = label("", 14, Font.PLAIN);
        JPanel filters = surface(new FlowLayout(FlowLayout.LEFT, 8, 2));
        filters.add(label(fullHistory ? "History" : "My history", 16, Font.BOLD));
        filters.add(search);
        search.setToolTipText("Search by key, employee or action");
        filters.add(new JLabel("From YYYY-MM-DD"));
        filters.add(from);
        filters.add(new JLabel("To"));
        filters.add(to);
        filters.add(load);
        top.add(filters, BorderLayout.SOUTH);
        JPanel paging = surface(new FlowLayout(FlowLayout.RIGHT));
        paging.add(pageLabel);
        paging.add(prev);
        paging.add(next);
        content.add(paging, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(load);

        int[] page = {0};
        Runnable fetch = () -> {
            if (!sameSession()) { dialog.dispose(); return; }
            JsonObject request = new JsonObject();
            request.addProperty("locationId", historyLocation);
            if (key != null) request.addProperty("keyId", key.keyId().toString());
            request.addProperty("search", search.getText().trim());
            request.addProperty("from", from.getText().trim());
            request.addProperty("to", to.getText().trim());
            request.addProperty("offset", page[0] * 200);
            load.setEnabled(false);
            prev.setEnabled(false);
            next.setEnabled(false);
            rows.setRowCount(0);
            pageLabel.setText("Loading history…");
            UiTaskRunner.submit(dialog, "key-history", () -> LanApiClient.loadStoreKeyHistory(request), history -> {
                if (!sameSession()) { dialog.dispose(); return; }
                load.setEnabled(true);
                // Older store servers ignore keyId and return the entire store's history.
                if (key != null && !key.keyId().equals(history.keyId())) {
                    pageLabel.setText("Update the store server to view history for a single key.");
                    return;
                }
                for (var event : history.events()) {
                    rows.addRow(new Object[]{time(event.createdAt(), historyZone), event.keyLabel(),
                            "FORCED_RETURN".equals(event.eventType()) ? "Returned by management" : event.eventType(),
                            event.holderName(), event.actorName(), event.method(), event.reason()});
                }
                prev.setEnabled(page[0] > 0);
                next.setEnabled(history.events().size() == 200);
                pageLabel.setText(history.events().isEmpty() ? "No matching history" : "Page " + (page[0] + 1));
            }, failure -> {
                load.setEnabled(true);
                pageLabel.setText("Could not load history");
                error(failure);
            });
        };
        load.addActionListener(e -> { page[0] = 0; fetch.run(); });
        prev.addActionListener(e -> { page[0]--; fetch.run(); });
        next.addActionListener(e -> { page[0]++; fetch.run(); });
        dialog.setSize(Math.min(getWidth(), 1100), Math.min(getHeight(), 580));
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        fetch.run();
    }
}

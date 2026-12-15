package ui.screens.customorders;

import services.CustomOrderDataService;
import services.CustomOrderDataService.CustomerOption;
import ui.components.LoadingStatePanel;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.helpers.CachedUiLoader;
import ui.helpers.SessionDataCache;
import ui.helpers.UiDebouncer;

import javax.swing.*;
import java.awt.*;
import java.util.List;

public class CustomerInfoPanel extends JPanel {
    private final JCheckBox oneTimeCustomerBox = new JCheckBox("Use a one-time customer name");
    private final JToggleButton existing = new JToggleButton("Existing");
    private final JToggleButton create = new JToggleButton("New");
    private final JToggleButton oneTime = new JToggleButton("One-time");
    private final JLabel searchLabel = new JLabel("Search Customer:");
    private final JLabel accountLabel = new JLabel("Account #:");
    private final JLabel emailLabel = new JLabel("Email:");
    private final JLabel phoneLabel = new JLabel("Phone:");
    private Runnable customerChanged = () -> {};

    void onCustomerChanged(Runnable listener) { customerChanged=listener; }

    private void showMode(JToggleButton mode) {
        mode.setSelected(true);
        searchLabel.setVisible(mode==existing);
        searchField.setVisible(mode==existing);
        accountLabel.setVisible(mode==existing);
        accountNumberField.setVisible(mode==existing);
        emailLabel.setVisible(mode!=oneTime);
        emailField.setVisible(mode!=oneTime);
        emailField.setEditable(mode==create);
        phoneField.setVisible(mode!=oneTime);
        phoneLabel.setVisible(mode!=oneTime);
        for (var button : List.of(existing,create,oneTime)) {
            button.setBackground(button==mode?DeckersPalette.tileFill(DeckersPalette.PURPLE):DeckersPalette.surface());
            button.setForeground(DeckersPalette.text());
        }
        revalidate();
        repaint();
        customerChanged.run();
    }
    private final JTextField searchField = new JTextField();
    private final JTextField nameField = new JTextField();
    private final JTextField phoneField = new JTextField();
    private final JTextField accountNumberField = new JTextField();
    private final JTextField emailField = new JTextField();
    private final JCheckBox applyCustomerDiscountBox=new JCheckBox("Apply customer custom-order discount");
    private JComponent trailingField;
    private String trailingLabel;
    private final JPopupMenu searchPopup = new JPopupMenu();
    private final DefaultListModel<CustomerOption> searchModel = new DefaultListModel<>();
    private final JList<CustomerOption> searchList = new JList<>(searchModel);
    private CustomerOption selectedCustomer;
    private boolean updatingSearch;
    private final LoadingStatePanel searchLoadingState = new LoadingStatePanel();
    private final JPanel phoneMatches=new JPanel();
    private long phoneLookupVersion;
    private String phoneIssue;
    private static final String CHECKING = "Checking customer phone number…";
    @FunctionalInterface interface PhoneLookup {com.google.gson.JsonObject find(String phone)throws Exception;}
    private PhoneLookup phoneLookup=services.LanApiClient::customOrderCustomerPhone;
    CustomerInfoPanel(PhoneLookup lookup){this();phoneLookup=lookup;}

    public CustomerInfoPanel() {
        super(new GridBagLayout());
        buildLayout();
        setupSearch();
    }

    public CustomerInfoPanel(String trailingLabel, JComponent trailingField) {
        super(new GridBagLayout());
        this.trailingLabel = trailingLabel;
        this.trailingField = trailingField;
        buildLayout();
        setupSearch();
    }

    public CustomerOption getSelectedCustomer() {
        return selectedCustomer;
    }

    public String getCustomerName() {
        return nameField.getText().trim();
    }

    public String getCustomerPhone() {
        return phoneField.getText().trim();
    }

    public String getCustomerAccountNumber(){return accountNumberField.getText().trim();}
    public String getCustomerEmail(){return emailField.getText().trim();}
    String newCustomerEmail(){return create.isSelected()?getCustomerEmail():"";}
    public boolean applyCustomerDiscount(){return applyCustomerDiscountBox.isSelected();}
    public boolean isOneTimeCustomer() { return oneTimeCustomerBox.isSelected(); }

    public record Draft(CustomerOption customer,String name,String phone,String accountNumber,String email,
                        boolean applyDiscount,boolean oneTimeCustomer) {
        public Draft(CustomerOption customer,String name,String phone,String accountNumber,String email,boolean applyDiscount) {
            this(customer,name,phone,accountNumber,email,applyDiscount,false);
        }
    }
    public Draft draft(){return new Draft(selectedCustomer,getCustomerName(),getCustomerPhone(),getCustomerAccountNumber(),getCustomerEmail(),applyCustomerDiscount(),isOneTimeCustomer());}
    public void restoreDraft(Draft draft){
        clear();
        if (draft.oneTimeCustomer()) {
            nameField.setText(draft.name());
            setOneTimeCustomer(oneTimeCustomerBox.isVisible());
            return;
        }
        selectedCustomer=draft.customer();updatingSearch=true;
        try{nameField.setText(draft.name());searchField.setText(selectedCustomer==null?draft.name():selectedCustomer.toString());phoneField.setText(draft.phone());accountNumberField.setText(draft.accountNumber());emailField.setText(draft.email());}
        finally{updatingSearch=false;}
        boolean available=selectedCustomer!=null&&selectedCustomer.customOrderDiscountEnabled();
        applyCustomerDiscountBox.setVisible(available);applyCustomerDiscountBox.setSelected(available&&draft.applyDiscount());
        applyCustomerDiscountBox.setText(available&&selectedCustomer.customOrderDiscountPercent()!=null?"Apply customer custom-order discount ("+selectedCustomer.customOrderDiscountPercent().stripTrailingZeros().toPlainString()+"%)":"Apply customer custom-order discount");
        showMode(selectedCustomer==null?create:existing);
    }

    private void setOneTimeCustomer(boolean selected) {
        oneTimeCustomerBox.setSelected(selected);
        searchField.setEnabled(!selected);
        phoneField.setEnabled(!selected);
        if (selected) {
            String name = getCustomerName();
            clearCustomerFields();
            nameField.setText(name);
            nameField.requestFocusInWindow();
        }
        showMode(selected?oneTime:existing);
    }

    public void clear() {
        clearCustomerFields();
        setOneTimeCustomer(false);
    }

    private void clearCustomerFields() {
        selectedCustomer = null;
        updatingSearch = true;
        searchField.setText("");
        nameField.setText("");
        updatingSearch = false;
        phoneField.setText("");
        accountNumberField.setText("");
        emailField.setText("");
        applyCustomerDiscountBox.setSelected(false);applyCustomerDiscountBox.setVisible(false);
        searchPopup.setVisible(false);
    }

    public void preloadCustomers(List<CustomerOption> customers) {
        CustomerSearchSnapshot snapshot = new CustomerSearchSnapshot(customers == null ? List.of() : List.copyOf(customers));
        SessionDataCache.put("custom-orders:customers:", snapshot);
    }

    private void buildLayout() {
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(6, 6, 6, 6);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        accountNumberField.setEditable(false);
        emailField.setEditable(false);
        gbc.gridx = 0;gbc.gridy = 1;
        gbc.weightx = 0;
        add(searchLabel, gbc);
        gbc.gridx = 1;
        gbc.gridwidth = 3;
        gbc.weightx = 1;
        searchField.setToolTipText("Search by customer name, email, phone number, or account number");
        add(searchField, gbc);
        gbc.gridwidth = 1;
        gbc.gridx = 0;gbc.gridy = 2;
        gbc.weightx = 0;
        add(new JLabel("Name:"), gbc);
        gbc.gridx = 1;gbc.weightx = 1;add(nameField, gbc);
        gbc.gridx = 2;
        gbc.weightx = 0;
        add(phoneLabel, gbc);
        gbc.gridx = 3;
        gbc.weightx = 1;
        phoneField.setColumns(16);
        add(phoneField, gbc);
        gbc.gridx=0;gbc.gridy=3;gbc.weightx=0;add(accountLabel,gbc);
        gbc.gridx=1;gbc.weightx=1;add(accountNumberField,gbc);
        gbc.gridx=2;gbc.weightx=0;add(emailLabel,gbc);
        gbc.gridx=3;gbc.weightx=1;add(emailField,gbc);
        gbc.gridx=0;gbc.gridy=4;gbc.gridwidth=4;gbc.weightx=1;applyCustomerDiscountBox.setVisible(false);add(applyCustomerDiscountBox,gbc);
        gbc.gridy=5;phoneMatches.setLayout(new BoxLayout(phoneMatches,BoxLayout.Y_AXIS));phoneMatches.setVisible(false);add(phoneMatches,gbc);
        oneTimeCustomerBox.setVisible("ADMIN".equalsIgnoreCase(managers.SessionManager.getCurrentRole()));
        JPanel modes=new JPanel(new GridLayout(1,0,6,0));
        modes.setOpaque(false);
        ButtonGroup group=new ButtonGroup();
        for (var button:List.of(existing,create,oneTime)) {
            if(button==oneTime && !oneTimeCustomerBox.isVisible()) continue;
            button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
            button.setOpaque(true);
            button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(DeckersPalette.border()),BorderFactory.createEmptyBorder(6,8,6,8)));
            group.add(button);
            modes.add(button);
        }
        existing.addActionListener(e->{setOneTimeCustomer(false);searchField.requestFocusInWindow();});
        create.addActionListener(e->{
            if (selectedCustomer!=null) clearCustomerFields();
            setOneTimeCustomer(false);
            showMode(create);
            nameField.requestFocusInWindow();
        });
        oneTime.addActionListener(e->setOneTimeCustomer(true));
        applyCustomerDiscountBox.addActionListener(e->customerChanged.run());
        gbc.gridy=0;
        add(modes,gbc);
        showMode(existing);
        setOpaque(false);
        for (JTextField field:List.of(nameField,phoneField,emailField,accountNumberField,searchField))
            DeckersSwing.styleField(field);
        emailField.setToolTipText("Optional email for a new customer");
        gbc.gridwidth = 1;
        if (trailingField != null) {
            gbc.gridx = 4;
            gbc.gridy = 2;
            gbc.weightx = 0;
            add(new JLabel(trailingLabel == null ? "" : trailingLabel), gbc);
            gbc.gridx = 5;
            gbc.weightx = 0;
            add(trailingField, gbc);
        }
    }

    private void setupSearch() {
        searchList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        searchList.setVisibleRowCount(8);
        searchPopup.setFocusable(false);
        JScrollPane scrollPane = new JScrollPane(searchList);
        scrollPane.setPreferredSize(new Dimension(360, 180));
        searchPopup.add(scrollPane);

        UiDebouncer.bind(searchField, 300, this::searchFromSearchField);
        UiDebouncer.bind(phoneField,350,this::lookupPhone);
        phoneField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
            private void changed(){resetPhoneCheck();}
            public void insertUpdate(javax.swing.event.DocumentEvent e){changed();}public void removeUpdate(javax.swing.event.DocumentEvent e){changed();}public void changedUpdate(javax.swing.event.DocumentEvent e){changed();}
        });
        nameField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e){changed();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){changed();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){changed();}
            private void changed(){
                if (!updatingSearch && selectedCustomer != null && !getCustomerName().equals(selectedCustomer.name()))
                    detachCustomer();
            }
        });
        searchField.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                searchFromSearchField();
            }
        });
        searchField.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyPressed(java.awt.event.KeyEvent e) {
                if (!searchPopup.isVisible()) {
                    return;
                }
                if (e.getKeyCode() == java.awt.event.KeyEvent.VK_DOWN) {
                    int next = Math.min(searchList.getSelectedIndex() + 1, searchModel.getSize() - 1);
                    searchList.setSelectedIndex(Math.max(next, 0));
                    e.consume();
                } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_UP) {
                    int previous = Math.max(searchList.getSelectedIndex() - 1, 0);
                    searchList.setSelectedIndex(previous);
                    e.consume();
                } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ENTER) {
                    selectHighlightedCustomer();
                    e.consume();
                } else if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE) {
                    searchPopup.setVisible(false);
                }
            }
        });
        searchList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 1) {
                    selectHighlightedCustomer();
                }
            }
        });
    }

    private void searchFromSearchField() {
        if (updatingSearch || !existing.isSelected()) {
            return;
        }
        String text = searchField.getText().trim();
        if(selectedCustomer!=null&&text.equals(selectedCustomer.toString()))return;
        if (selectedCustomer != null && !text.equals(selectedCustomer.toString())) {
            detachCustomer();
        }
        loadCustomers(text);
    }

    private void loadCustomers(String search) {
        String query=search==null?"":search.trim();
        Window owner = SwingUtilities.getWindowAncestor(this);
        if (owner == null) return;
        CachedUiLoader.loadIfStale(owner,"custom-orders.customer-search","custom-orders:customers:"+query,
                CustomerSearchSnapshot.class, SessionDataCache.SCREEN_TTL,searchLoadingState,
                ()->new CustomerSearchSnapshot(CustomOrderDataService.searchCustomers(query)),snapshot->{
                    if(!searchField.getText().trim().equals(query))return;
                    searchModel.clear();snapshot.customers().forEach(searchModel::addElement);showCustomerPopup();
                });
    }

    private record CustomerSearchSnapshot(List<CustomerOption> customers) { }

    private void showCustomerPopup() {
        if (isOneTimeCustomer() || !searchField.isShowing()) {
            return;
        }
        if (searchModel.isEmpty()) {
            searchPopup.setVisible(false);
            return;
        }
        searchList.setSelectedIndex(0);
        searchPopup.setPopupSize(searchField.getWidth(), 180);
        searchPopup.show(searchField, 0, searchField.getHeight());
        searchField.requestFocusInWindow();
    }

    private void detachCustomer() {
        selectedCustomer = null;
        accountNumberField.setText("");
        emailField.setText("");
        applyCustomerDiscountBox.setSelected(false);
        applyCustomerDiscountBox.setVisible(false);
        customerChanged.run();
        resetPhoneCheck();
        lookupPhone();
    }

    private void resetPhoneCheck() {
        phoneLookupVersion++;
        phoneMatches.removeAll();
        phoneMatches.setBorder(null);
        phoneMatches.setVisible(false);
        phoneIssue = null;
        if (isOneTimeCustomer() || getCustomerPhone().isBlank()) return;
        try {
            String number = utils.CustomerPhoneNumber.normalize(getCustomerPhone());
            if (selectedCustomer != null && number.equals(utils.CustomerPhoneNumber.normalize(selectedCustomer.phone()))) return;
            phoneIssue = CHECKING;
        } catch (IllegalArgumentException invalid) {
            phoneIssue = "Enter a valid Guyana or international phone number.";
        }
    }

    void requireResolvedPhone() {
        if (!isOneTimeCustomer() && phoneIssue != null) throw new IllegalArgumentException(phoneIssue);
    }

    void refreshConflictingPhone() {
        resetPhoneCheck();
        phoneIssue = CHECKING;
        lookupPhone();
    }

    private void lookupPhone(){
        if(updatingSearch || isOneTimeCustomer() || !CHECKING.equals(phoneIssue)) return;
        String query=getCustomerPhone();
        long version=++phoneLookupVersion;
        new SwingWorker<com.google.gson.JsonObject,Void>(){
            protected com.google.gson.JsonObject doInBackground()throws Exception{return phoneLookup.find(query);}
            protected void done(){if(version!=phoneLookupVersion||!query.equals(phoneField.getText().trim()))return;
                try {
                    showMatches(get(),version);
                } catch(Exception e) {
                    phoneMatches.removeAll();
                    phoneIssue = "Phone lookup unavailable. Retry or search for the customer.";
                    phoneMatches.add(new JLabel(phoneIssue));
                    JButton retry = new JButton("Retry");
                    retry.addActionListener(event -> refreshConflictingPhone());
                    phoneMatches.add(retry);
                }
                phoneMatches.setVisible(phoneMatches.getComponentCount()>0);
                revalidate();repaint();
            }
        }.execute();
    }

    private void showMatches(com.google.gson.JsonObject result,long version) {
        phoneMatches.removeAll();
        var customers = result.getAsJsonArray("customers");
        phoneIssue = null;
        for (var element : customers) {
            var data = element.getAsJsonObject();
            CustomerOption match = new com.google.gson.Gson().fromJson(data,CustomerOption.class);
            if (!data.get("active").getAsBoolean()) {
                phoneIssue = "Inactive account. Ask an administrator to check the number.";
                phoneMatches.add(new JLabel(match.name()+" — "+phoneIssue));
                continue;
            }
            if (selectedCustomer != null && java.util.Objects.equals(selectedCustomer.customerId(),match.customerId())) continue;
            phoneIssue = "Use the existing customer or change the phone number.";
            JButton choose = new JButton("Use Existing Customer");
            choose.addActionListener(e -> { if (version==phoneLookupVersion) selectCustomer(match); });
            phoneMatches.add(choose);
            phoneMatches.add(new JLabel(match.name()+" · "+match.accountNumber()));
            phoneMatches.add(new JLabel(String.join(" · ", java.util.stream.Stream.of(match.phone(),match.email())
                    .filter(s -> s!=null && !s.isBlank()).toList())));
        }
        if (customers.isEmpty() && result.get("reserved").getAsBoolean()) {
            phoneIssue = "Reserved number. Ask an administrator to check the customer account.";
            phoneMatches.add(new JLabel(phoneIssue));
        }
        if (phoneIssue != null) {
            phoneMatches.setBorder(BorderFactory.createTitledBorder("Existing customer or reserved number"));
            JButton change = new JButton("Change Number");
            change.addActionListener(e -> {phoneField.requestFocusInWindow();phoneField.selectAll();});
            phoneMatches.add(change);
        }
    }

    private void selectHighlightedCustomer() {
        CustomerOption customer = searchList.getSelectedValue();
        if (customer == null) {
            return;
        }
        selectCustomer(customer);
    }
    private void selectCustomer(CustomerOption customer){
        if (isOneTimeCustomer()) return;
        selectedCustomer = customer;
        updatingSearch = true;
        searchField.setText(customer.toString());
        nameField.setText(customer.name() == null ? "" : customer.name());
        updatingSearch = false;
        phoneField.setText(customer.phone() == null ? "" : customer.phone());
        accountNumberField.setText(customer.accountNumber() == null ? "" : customer.accountNumber());
        emailField.setText(customer.email() == null ? "" : customer.email());
        emailField.setToolTipText(customer.email());
        boolean discount=customer.customOrderDiscountEnabled()&&customer.customOrderDiscountPercent()!=null&&customer.customOrderDiscountPercent().signum()>0;applyCustomerDiscountBox.setVisible(discount);applyCustomerDiscountBox.setSelected(discount);applyCustomerDiscountBox.setText(discount?"Apply customer custom-order discount ("+customer.customOrderDiscountPercent().stripTrailingZeros().toPlainString()+"%)":"Apply customer custom-order discount");
        searchPopup.setVisible(false);
        showMode(existing);
        phoneField.requestFocusInWindow();
    }
}

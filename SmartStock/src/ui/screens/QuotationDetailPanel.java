package ui.screens;

import managers.PermissionManager;
import services.QuotationInvoiceService;
import services.QuotationInvoiceViewService;
import services.QuotationInvoiceViewService.AuditEntry;
import services.QuotationInvoiceViewService.QuotationWorkspace;
import ui.components.WrappingToolbarLayout;
import ui.design.DeckersPalette;
import ui.helpers.ResponsiveTask;
import ui.helpers.UiTaskRunner;
import utils.CurrencyFormatter;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;

/** Quotation-specific documents and history alongside the shared print preview. */
final class QuotationDetailPanel extends JPanel {
    record Actions(LongConsumer edit, LongConsumer issue, LongFunction<Long> accept, LongConsumer cancel, Runnable refreshList) { }

    private record DocumentKey(String type, long id, long invoiceId) { }

    private record Document(String type, long id, long invoiceId, int customerId,
                            String number, String status, String description, boolean cancellable) {
        boolean active() { return !"CANCELLED".equals(status); }
        DocumentKey key() { return new DocumentKey(type, id, invoiceId); }
    }

    private static final String QUOTATION = "QUOTATION";
    private static final String INVOICE = "INVOICE";
    private static final String DELIVERY = "DELIVERY_BILL";
    private static final String PAYMENT = "PAYMENT";
    private final JFrame owner;
    private final JTable quotations;
    private final SalesDocumentPanel preview;
    private final Actions actions;
    private final CardLayout cards = new CardLayout();
    private final JLabel number = DocumentStudio.label("");
    private final JLabel quotationStatus = DocumentStudio.statusBadge(null, true);
    private final JLabel customer = DocumentStudio.label("");
    private final JLabel balance = DocumentStudio.label("");
    private final JLabel loading = DocumentStudio.label("");
    private final JPanel documents = DocumentStudio.surface(new BorderLayout());
    private final DefaultTableModel auditModel = Quotations.readOnlyModel("Time", "Change", "By");
    private final JTable auditTable = new JTable(auditModel);
    private final JTextArea auditDetail = new JTextArea(5, 24);
    private final JButton viewAuditDocument = button("View document", false, this::showAuditDocument);
    private final JTabbedPane tabs = new JTabbedPane();
    private final String loadTask = "quotation.workspace-" + System.identityHashCode(this);
    private Long quotationId;
    private long generation;
    private QuotationWorkspace snapshot;
    private Document selected;
    private List<Document> entries = List.of();

    QuotationDetailPanel(JFrame owner, JTable quotations, JComponent list, SalesDocumentPanel preview, Actions actions) {
        this.owner = owner;
        this.quotations = quotations;
        this.preview = preview;
        this.actions = actions;
        setLayout(cards);
        add(list, "list");

        var detail = DocumentStudio.surface(new BorderLayout(0, 10));
        detail.setBorder(new EmptyBorder(14, 16, 14, 16));
        var toolbar = DocumentStudio.surface(new WrappingToolbarLayout());
        toolbar.add(button("‹ Quotations", false, this::back));
        toolbar.add(button("Refresh", false, () -> load(selected == null ? null : selected.key())));
        number.setFont(number.getFont().deriveFont(17f));
        var identity = DocumentStudio.surface(new GridLayout(0, 1, 0, 3));
        var quotationIdentity = DocumentStudio.surface(new FlowLayout(FlowLayout.LEFT, 8, 0));
        quotationIdentity.add(number);
        quotationIdentity.add(quotationStatus);
        identity.add(quotationIdentity);
        identity.add(customer);
        identity.add(balance);
        var header = DocumentStudio.surface(new BorderLayout(0, 4));
        header.add(toolbar, BorderLayout.NORTH);
        header.add(identity, BorderLayout.CENTER);
        header.add(loading, BorderLayout.SOUTH);
        detail.add(header, BorderLayout.NORTH);
        tabs.addTab("Documents & actions", DocumentStudio.scroll(DocumentStudio.topAligned(documents)));
        tabs.addTab("Audit", auditPanel());
        detail.add(tabs, BorderLayout.CENTER);
        add(detail, "detail");
    }

    boolean isOpen() {
        return quotationId != null;
    }

    void openSelected() {
        Long id = SalesDocumentWorkspace.selectedModelId(quotations);
        if (id == null || isOpen()) return;
        int row = quotations.convertRowIndexToModel(quotations.getSelectedRow());
        quotationId = id;
        number.setText(Objects.toString(quotations.getModel().getValueAt(row, 1), ""));
        DocumentStudio.setStatusBadge(quotationStatus, quotations.getModel().getValueAt(row, 3), true);
        customer.setText(Objects.toString(quotations.getModel().getValueAt(row, 2), ""));
        balance.setText("");
        tabs.setSelectedIndex(0);
        cards.show(this, "detail");
        load(null);
        tabs.requestFocusInWindow();
    }

    private void back() {
        Long id = quotationId;
        quotationId = null;
        generation++;
        UiTaskRunner.cancel(owner, loadTask);
        snapshot = null;
        entries = List.of();
        selected = null;
        preview.setDocumentAction(null, null);
        preview.setReprint(false);
        cards.show(this, "list");
        SalesDocumentWorkspace.restoreSelection(quotations, id);
        SalesDocumentWorkspace.previewSelection(quotations, preview, QUOTATION);
        quotations.requestFocusInWindow();
    }

    private void load(DocumentKey preferred) {
        if (!isOpen()) return;
        long id = quotationId;
        long request = ++generation;
        loading.setText("Loading quotation details…");
        loading.setVisible(true);
        if (snapshot != null || preferred != null) {
            preview.clear();
            balance.setText("");
        }
        snapshot = null;
        entries = List.of();
        documents.removeAll();
        documents.revalidate();
        documents.repaint();
        auditModel.setRowCount(0);
        updateAuditDetail();
        UiTaskRunner.submit(owner, loadTask, () -> QuotationInvoiceViewService.loadQuotationWorkspace(id), data -> {
            if (request == generation && isOpen()) showSnapshot(data, preferred);
        }, error -> {
            if (request == generation && isOpen()) {
                loading.setText("Could not load quotation details. Use Refresh to try again.");
                loading.setToolTipText(error.getMessage());
            }
        });
    }

    private void showSnapshot(QuotationWorkspace data, DocumentKey preferred) {
        snapshot = data;
        var quotation = data.quotation();
        number.setText(quotation.quotationNumber());
        DocumentStudio.setStatusBadge(quotationStatus, quotation.displayStatus(), true);
        customer.setText(quotation.customerName());
        loading.setVisible(false);
        loading.setToolTipText(null);
        var docs = new ArrayList<Document>();
        docs.add(new Document(QUOTATION, quotation.quotationId(), 0, 0, quotation.quotationNumber(),
                quotation.displayStatus(), quotation.validUntil() == null ? "" : "Valid until " + quotation.validUntil(), true));
        for (var invoice : data.invoices()) {
            docs.add(new Document(INVOICE, invoice.id(), invoice.id(), 0, invoice.number(), invoice.status(),
                    date(invoice.date()) + " · " + utils.SalesDocumentCurrency.format(invoice.total(), invoice.usdExchangeRate()), true));
        }
        for (var delivery : data.deliveries()) {
            docs.add(new Document(DELIVERY, delivery.id(), delivery.invoiceId(), 0, delivery.number(), delivery.status(),
                    date(delivery.date()) + " · " + delivery.units() + " units · " + display(delivery.method()), true));
        }
        for (var payment : data.payments()) {
            docs.add(new Document(PAYMENT, payment.id(), payment.invoiceId(), payment.customerId(), payment.number(),
                    payment.status(), date(payment.date()) + " · " + money(payment.amount()) + " · " + display(payment.method()),
                    payment.directPayment()));
        }
        entries = List.copyOf(docs);
        Document next = preferred == null ? entries.get(0) : entries.stream()
                .filter(doc -> doc.type().equals(preferred.type()) && doc.id() == preferred.id()
                        && (preferred.invoiceId() == 0 || doc.invoiceId() == preferred.invoiceId()))
                .findFirst().orElse(entries.get(0));
        for (var event : data.audit()) {
            auditModel.addRow(new Object[]{event.createdAt(), display(event.actionType()), event.userName()});
        }
        updateAuditDetail();
        selectDocument(next, false);
    }

    private void selectDocument(Document doc, boolean focus) {
        selected = doc;
        if (PAYMENT.equals(doc.type())) {
            preview.showPaymentReceipt(doc.customerId(), doc.id(), "Payment receipt · " + doc.number());
        } else {
            String title = switch (doc.type()) { case INVOICE -> "Invoice"; case DELIVERY -> "Delivery bill"; default -> "Quotation"; };
            preview.showDocument(doc.type(), doc.id(), title + " · " + doc.number());
        }
        preview.setReprint(!QUOTATION.equals(doc.type()));
        configureCancellation(doc);
        renderDocuments(focus);
    }

    private void renderDocuments(boolean focus) {
        var quote = snapshot.quotation();
        var invoice = snapshot.invoices().stream()
                .filter(row -> selected.invoiceId() == 0 ? !"CANCELLED".equals(row.status()) : row.id() == selected.invoiceId())
                .findFirst().orElse(null);
        boolean liveInvoice = invoice != null && !"CANCELLED".equals(invoice.status());
        balance.setText("Quote " + utils.SalesDocumentCurrency.format(quote.totalAmount(), quote.usdExchangeRate()) + (liveInvoice
                ? "   ·   Paid " + utils.SalesDocumentCurrency.format(invoice.paid(), invoice.usdExchangeRate()) + "   ·   Balance " + utils.SalesDocumentCurrency.format(invoice.balance(), invoice.usdExchangeRate()) : ""));

        var quoteActions = new ArrayList<JButton>();
        if (isEditable(quote.status())) {
            quoteActions.add(button("Edit Quotation", false, () -> runQuoteAction(actions.edit())));
            if ("DRAFT".equals(quote.status())) quoteActions.add(button("Issue Quotation", false, () -> runQuoteAction(actions.issue())));
        }
        if ("ISSUED".equals(quote.status()) && snapshot.invoices().isEmpty()) {
            quoteActions.add(button("Accept Quotation", true, this::acceptQuotation));
        }
        JPanel quoteSection = documentGroup("Quotation", QUOTATION, null, focus, quoteActions.toArray(JButton[]::new));
        JButton create = null;
        if (snapshot.invoices().isEmpty() && "ACCEPTED".equals(quote.status())) {
            create = button("Create Invoice", true, this::createInvoice);
        }
        JPanel invoiceSection = documentGroup("Invoice", INVOICE,
                snapshot.invoices().isEmpty() ? "No invoice yet." : null, focus, create);

        String invoiceContext = snapshot.invoices().size() > 1 && invoice != null ? invoice.number() + " · " : "";
        String unavailable = snapshot.invoices().isEmpty() ? "Create an invoice to continue."
                : "Select an active invoice to continue.";
        JButton deliver = liveInvoice && invoice.ordered() > invoice.delivered()
                ? button("Record Delivery", true, () -> recordDelivery(invoice.id())) : null;
        JPanel deliverySection = documentGroup("Deliveries", DELIVERY, liveInvoice ? invoiceContext + invoice.delivered()
                + " of " + invoice.ordered() + " units delivered" : unavailable, focus, deliver);
        JButton pay = liveInvoice && invoice.balance() != null && invoice.balance().signum() > 0
                ? button("Record Payment", true, () -> recordPayment(invoice.id())) : null;
        JPanel paymentSection = documentGroup("Payments", PAYMENT,
                liveInvoice ? invoiceContext + utils.SalesDocumentCurrency.format(invoice.balance(), invoice.usdExchangeRate()) + " balance due" : unavailable, focus, pay);
        documents.removeAll();
        documents.add(DocumentStudio.stack(quoteSection, invoiceSection, deliverySection, paymentSection), BorderLayout.NORTH);
        documents.revalidate();
        documents.repaint();
    }

    private JPanel documentGroup(String title, String type, String summary, boolean focus, JButton... actions) {
        JPanel group = DocumentStudio.surface(new BorderLayout(0, 5));
        var heading = DocumentStudio.surface(new BorderLayout(6, 0));
        heading.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DeckersPalette.border()));
        heading.add(DocumentStudio.label(title), BorderLayout.WEST);
        var controls = DocumentStudio.surface(new FlowLayout(FlowLayout.RIGHT, 4, 3));
        for (JButton action : actions) if (action != null) controls.add(action);
        if (controls.getComponentCount() > 0) heading.add(controls, BorderLayout.EAST);
        group.add(heading, BorderLayout.NORTH);

        JPanel rows = DocumentStudio.surface(new GridBagLayout());
        GridBagConstraints row = new GridBagConstraints();
        row.gridx = 0;
        row.weightx = 1;
        row.fill = GridBagConstraints.HORIZONTAL;
        row.insets = new Insets(0, 0, 4, 0);
        if (summary != null) rows.add(DocumentStudio.label(summary), row);
        for (Document doc : entries) {
            if (!type.equals(doc.type())) continue;
            boolean colorStatus = QUOTATION.equals(type) || INVOICE.equals(type);
            String label = colorStatus ? doc.number() : doc.number() + "  ·  " + display(doc.status());
            JButton control = button(label, false, () -> selectDocument(doc, true));
            control.setHorizontalAlignment(SwingConstants.LEFT);
            control.getAccessibleContext().setAccessibleDescription(
                    colorStatus ? display(doc.status()) + ". " + doc.description() : doc.description());
            control.setToolTipText(doc.description());
            if (doc.equals(selected)) {
                var tint = DeckersPalette.tilePressed(DeckersPalette.PURPLE);
                control.setBackground(tint);
                control.putClientProperty("SmartStock.ownedButtonBackground", tint);
                if (focus && tabs.getSelectedIndex() == 0) SwingUtilities.invokeLater(control::requestFocusInWindow);
            }
            if (colorStatus) {
                JPanel document = DocumentStudio.surface(new BorderLayout(8, 0));
                document.add(control, BorderLayout.CENTER);
                var status = DocumentStudio.surface(new GridBagLayout());
                status.add(DocumentStudio.statusBadge(doc.status(), true));
                document.add(status, BorderLayout.EAST);
                rows.add(document, row);
            } else {
                rows.add(control, row);
            }
            if (!doc.description().isBlank()) {
                var metadata = DocumentStudio.label(doc.description());
                metadata.setFont(metadata.getFont().deriveFont(Font.PLAIN, 12f));
                metadata.setBorder(new EmptyBorder(0, 8, 0, 0));
                rows.add(metadata, row);
            }
        }
        group.add(rows, BorderLayout.CENTER);
        return group;
    }

    private void configureCancellation(Document doc) {
        preview.setDocumentAction(null, null);
        if (!doc.active() || !doc.cancellable()) return;
        if (QUOTATION.equals(doc.type())) {
            if (isEditable(doc.status()) && PermissionManager.hasPermission("CANCEL_QUOTATIONS")) {
                preview.setDocumentAction("Cancel Quotation", () -> runQuoteAction(actions.cancel()));
            }
            return;
        }
        String permission = switch (doc.type()) {
            case INVOICE -> "CANCEL_INVOICES";
            case DELIVERY -> "CANCEL_INVOICE_DELIVERIES";
            default -> "CANCEL_INVOICE_PAYMENTS";
        };
        boolean invoiceHasActivity = INVOICE.equals(doc.type()) && entries.stream().anyMatch(entry ->
                entry.invoiceId() == doc.id() && !INVOICE.equals(entry.type()) && entry.active());
        if (!invoiceHasActivity && PermissionManager.hasPermission(permission)) {
            long id = quotationId;
            String type = DELIVERY.equals(doc.type()) ? "DELIVERY" : doc.type();
            String label = "Cancel " + display(type);
            preview.setDocumentAction(label, () -> Invoices.cancelDocument(owner, doc.id(), label, permission, type,
                    () -> refreshAfterChange(id, doc.key())));
        }
    }

    private JPanel auditPanel() {
        DocumentStudio.table(auditTable);
        auditTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        auditTable.getColumnModel().getColumn(0).setPreferredWidth(145);
        auditTable.getColumnModel().getColumn(1).setPreferredWidth(130);
        auditTable.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) updateAuditDetail();
        });
        auditDetail.setEditable(false);
        auditDetail.setLineWrap(true);
        auditDetail.setWrapStyleWord(true);
        auditDetail.setBorder(new EmptyBorder(6, 8, 6, 8));
        auditDetail.getAccessibleContext().setAccessibleName("Audit entry details");
        var panel = DocumentStudio.surface(new BorderLayout(0, 6));
        panel.add(DocumentStudio.scroll(auditTable), BorderLayout.CENTER);
        panel.add(DocumentStudio.stack(DocumentStudio.scroll(auditDetail), DocumentStudio.inline(viewAuditDocument)), BorderLayout.SOUTH);
        return panel;
    }

    private AuditEntry selectedAudit() {
        int row = auditTable.getSelectedRow();
        return snapshot == null || row < 0 ? null : snapshot.audit().get(auditTable.convertRowIndexToModel(row));
    }

    private void updateAuditDetail() {
        var audit = selectedAudit();
        if (audit == null) {
            auditDetail.setText(snapshot == null || snapshot.audit().isEmpty()
                    ? "No audit entries to display." : "Select a change to see details.");
        } else {
            String change = audit.oldValue() == null && audit.newValue() == null ? ""
                    : "\n" + Objects.toString(audit.oldValue(), "—") + " → " + Objects.toString(audit.newValue(), "—");
            auditDetail.setText(Objects.toString(audit.createdAt(), "") + " · " + Objects.toString(audit.userName(), "")
                    + "\n" + audit.document() + " · " + display(audit.fieldName()) + change
                    + (audit.reason() == null || audit.reason().isBlank() ? "" : "\n" + audit.reason()));
            auditDetail.setCaretPosition(0);
        }
        viewAuditDocument.setEnabled(audit != null && auditDocument(audit) != null);
    }

    private void showAuditDocument() {
        var audit = selectedAudit();
        if (audit == null) return;
        var doc = auditDocument(audit);
        if (doc != null) selectDocument(doc, false);
    }

    private Document auditDocument(AuditEntry event) {
        for (var doc : entries) {
            if (INVOICE.equals(doc.type()) && "INVOICE_CREATED".equals(event.actionType())
                    && doc.number().equals(event.newValue())) return doc;
            if (DELIVERY.equals(doc.type()) && (("DELIVERY_POSTED".equals(event.actionType()) && doc.number().equals(event.newValue()))
                    || ("DELIVERY_CANCELLED".equals(event.actionType()) && Long.toString(doc.id()).equals(event.oldValue())))) return doc;
            if (PAYMENT.equals(doc.type()) && "PAYMENT_CANCELLED".equals(event.actionType())
                    && Long.toString(doc.id()).equals(event.oldValue())) return doc;
        }
        return entries.stream().filter(doc -> (QUOTATION.equals(doc.type()) || INVOICE.equals(doc.type()))
                && Objects.equals(event.document(), (QUOTATION.equals(doc.type()) ? "Quotation #" : "Invoice #")
                + doc.number())).findFirst().orElse(null);
    }

    private void runQuoteAction(LongConsumer action) {
        long id = quotationId;
        action.accept(id);
        if (Objects.equals(quotationId, id)) load(selected.key());
    }

    private void acceptQuotation() {
        long id = quotationId;
        Long invoiceId = actions.accept().apply(id);
        if (invoiceId != null && Objects.equals(quotationId, id)) {
            load(new DocumentKey(INVOICE, invoiceId, 0));
        }
    }

    private void createInvoice() {
        long id = quotationId;
        var quote = snapshot.quotation();
        String question = "Create an invoice for quotation " + quote.quotationNumber() + "?";
        if (JOptionPane.showConfirmDialog(owner, question, "Create Invoice",
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        try {
            var result = ResponsiveTask.await(owner, "Creating invoice…", () -> QuotationInvoiceService.acceptQuotation(id));
            if (result != null) refreshAfterChange(id, new DocumentKey(INVOICE, result.invoiceId(), 0));
        } catch (Exception error) {
            JOptionPane.showMessageDialog(owner, error.getMessage(), "Create Invoice", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void recordDelivery(long invoiceId) {
        long quoteId = quotationId;
        var dialog = new Invoices.DeliveryDialog(owner, invoiceId);
        dialog.setVisible(true);
        Long id = dialog.deliveryEventId();
        if (id != null) refreshAfterChange(quoteId, new DocumentKey(DELIVERY, id, invoiceId));
    }

    private void recordPayment(long invoiceId) {
        long quoteId = quotationId;
        var receipt = Invoices.recordPayment(owner, invoiceId);
        if (receipt != null) refreshAfterChange(quoteId, new DocumentKey(PAYMENT, receipt.transactionId(), invoiceId));
    }

    private void refreshAfterChange(long id, DocumentKey preferred) {
        actions.refreshList().run();
        if (Objects.equals(quotationId, id)) load(preferred);
    }

    private static boolean isEditable(String status) {
        return "ISSUED".equals(status) || "DRAFT".equals(status);
    }

    private static JButton button(String label, boolean primary, Runnable action) {
        JButton button = new JButton(label);
        DocumentStudio.button(button, primary);
        button.setFocusPainted(true);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static String money(BigDecimal amount) {
        return CurrencyFormatter.format(amount == null ? BigDecimal.ZERO : amount);
    }

    private static String date(String value) {
        return value == null ? "" : value.substring(0, Math.min(10, value.length()));
    }

    private static String display(String value) {
        if (value == null || value.isBlank()) return "";
        String text = value.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}

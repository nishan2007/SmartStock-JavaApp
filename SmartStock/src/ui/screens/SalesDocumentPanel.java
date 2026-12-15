package ui.screens;

import ui.design.DeckersPalette;

import Receipt.AccountPaymentReceiptBuilder;
import Receipt.AccountPaymentReceiptPrinter;
import Receipt.QuotationInvoiceDocumentBuilder;
import managers.CompanyCustomizationManager;
import managers.PermissionManager;
import ui.components.WrappingToolbarLayout;
import ui.helpers.UiTaskRunner;
import ui.helpers.WindowHelper;

import javax.swing.*;
import java.awt.*;

/** Shared saved-document preview for quotation, invoice, and delivery workspaces. */
final class SalesDocumentPanel extends JPanel {
    private final Window owner;
    private final LetterDocumentView view = new LetterDocumentView();
    private final JComboBox<String> template = new JComboBox<>(new String[]{"Grid", "Compact"});
    private final JLabel heading = new JLabel("Document preview");
    private final JButton print = new JButton("Print"), open = new JButton("Open preview");
    private final JButton documentAction = new JButton();
    private final JComponent templateSwitch = DocumentStudio.templateSwitch(template);
    private String type;
    private Long id;
    private int receiptCustomerId;
    private Runnable selectedAction;
    private long generation;

    SalesDocumentPanel(Window owner) {
        super(new BorderLayout(6, 6)); this.owner = owner;
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        setBackground(DeckersPalette.surface()); putClientProperty("SmartStock.preserveBackground", true);
        JPanel toolbar = DocumentStudio.surface(new WrappingToolbarLayout());
        DocumentStudio.button(print, false); DocumentStudio.button(open, false); DocumentStudio.button(documentAction, false);
        toolbar.add(templateSwitch); toolbar.add(print); toolbar.add(open); toolbar.add(documentAction);
        documentAction.addActionListener(event -> { if (selectedAction != null) selectedAction.run(); });
        heading.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
        JPanel top = DocumentStudio.surface(new BorderLayout(0, 8)); top.add(heading, BorderLayout.NORTH); top.add(toolbar, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH); add(view, BorderLayout.CENTER);
        template.addActionListener(e -> reload());
        view.addPropertyChangeListener("documentReady", e -> print.setEnabled(Boolean.TRUE.equals(e.getNewValue())));
        print.addActionListener(e -> view.printDocument(this, heading.getText()));
        open.addActionListener(e -> {
            if ("PAYMENT".equals(type) && id != null) {
                WindowHelper.showPosWindow(new AccountPaymentReceiptPreview(receiptCustomerId, id), owner);
            } else if (id != null) WindowHelper.showPosWindow(new QuotationInvoiceDocumentPreview(
                    heading.getText(), false, type, id, template.getSelectedIndex() == 1), owner);
        });
        clear();
    }

    void clear() {
        generation++; type = null; id = null;
        heading.setText("Document preview"); template.setEnabled(false); print.setEnabled(false); open.setEnabled(false);
        templateSwitch.setVisible(true);
        setDocumentAction(null, null);
        setReprint(false);
        view.showMessage("Select a document to preview");
    }

    void showDocument(String type, long id, String title) {
        this.type = type; this.id = id; heading.setText(title);
        boolean layouts = "QUOTATION".equals(type) || "INVOICE".equals(type);
        templateSwitch.setVisible(layouts);
        template.setEnabled(layouts);
        reload();
    }

    void showPaymentReceipt(int customerId, long transactionId, String title) {
        receiptCustomerId = customerId;
        showDocument("PAYMENT", transactionId, title);
    }

    void setReprint(boolean reprint) {
        print.setText(reprint ? "Reprint" : "Print");
    }

    void setDocumentAction(String label, Runnable action) {
        selectedAction = action;
        documentAction.setText(label);
        documentAction.setVisible(action != null);
    }

    void reload() {
        if (id == null) return;
        final long request = ++generation;
        final long documentId = id;
        final String documentType = type;
        final boolean compact = template.getSelectedIndex() == 1;
        final String task = "sales-preview-" + System.identityHashCode(this);
        print.setEnabled(false); open.setEnabled(false);
        heading.setToolTipText(null);
        view.showMessage("Loading document…");
        if ("PAYMENT".equals(documentType)) {
            if (!PermissionManager.hasPermission("CUSTOMER_ACCOUNTS")) {
                view.showMessage("Customer Accounts permission is required to preview this receipt.");
                return;
            }
            final int customer = receiptCustomerId;
            UiTaskRunner.submit(owner, task, () -> {
                var receipt = AccountPaymentReceiptBuilder.loadPaymentReceipt(customer, documentId);
                return AccountPaymentReceiptPrinter.prepareLetterReceipt(receipt, CompanyCustomizationManager.loadReceiptSettings());
            }, receipt -> {
                if (request != generation) return;
                view.setDocument(receipt, AccountPaymentReceiptPrinter.letterPageFormat(), receipt.pageCount());
                open.setEnabled(true);
            }, error -> showLoadError(request, error));
            return;
        }
        UiTaskRunner.submit(owner, task, () -> switch (documentType) {
            case "QUOTATION" -> QuotationInvoiceDocumentBuilder.buildQuotation(documentId, compact);
            case "INVOICE" -> QuotationInvoiceDocumentBuilder.buildInvoice(documentId, compact);
            case "DELIVERY_BILL" -> QuotationInvoiceDocumentBuilder.buildDelivery(documentId);
            default -> throw new IllegalArgumentException("Unsupported document");
        }, html -> {
            if (request != generation) return;
            view.setDocument(html); open.setEnabled(true);
        }, error -> showLoadError(request, error));
    }

    private void showLoadError(long request, Throwable error) {
        if (request != generation) return;
        view.showMessage("Could not load preview. Use Refresh to retry.");
        heading.setToolTipText(error.getMessage());
    }
}

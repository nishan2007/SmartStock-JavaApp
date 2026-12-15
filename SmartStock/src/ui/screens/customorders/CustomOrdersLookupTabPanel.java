package ui.screens.customorders;

import ui.helpers.UiDebouncer;
import com.google.gson.JsonObject;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

class CustomOrdersLookupTabPanel extends JPanel {
    final JTextField searchField;
    final DefaultTableModel model;
    final JTable table;
    final JTextArea detailsArea;
    final CustomOrderDetailsPanel orderDetails;
    final JComboBox<String> methodBox;
    final JTextField amountField;
    final JTextField referenceField;
    final OrdersDetailWorkspace workspace;
    final OrdersListWorkspace orderList;

    CustomOrdersLookupTabPanel(Handler handler) {
        super(new BorderLayout(10, 10));
        setBorder(new EmptyBorder(12, 12, 12, 12));

        searchField = new OrdersDesign.SearchField();
        JButton searchButton = new JButton("Search");
        JPanel searchPanel = new JPanel(new BorderLayout(8, 0));
        searchPanel.add(new JLabel("Search:"), BorderLayout.WEST);
        searchPanel.add(searchField, BorderLayout.CENTER);
        searchPanel.add(searchButton, BorderLayout.EAST);

        model = new DefaultTableModel(
                CustomOrderListColumns.workspaceHeadings(),
                0
        ) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        table = new JTable(model);
        CustomOrderListColumns.installSorting(table, new javax.swing.table.TableRowSorter<>(model));
        CustomOrderListColumns.installDateRenderers(table);
        table.getRowSorter().setSortKeys(List.of(new RowSorter.SortKey(model.findColumn("Due"),SortOrder.ASCENDING),new RowSorter.SortKey(model.findColumn("ID"),SortOrder.DESCENDING)));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(28);
        table.getColumnModel().getColumn(0).setMaxWidth(70);

        detailsArea = new JTextArea();
        detailsArea.setEditable(false);
        detailsArea.setLineWrap(true);
        detailsArea.setWrapStyleWord(true);

        methodBox = new JComboBox<>(new String[]{"Cash", "Card", "Cheque", "MMG"});
        amountField = new OrdersDesign.MoneyField(8);
        referenceField = new JTextField(14);
        JButton payButton = new JButton("Apply Payment");
        JButton cancelButton = new JButton("Cancel Order");
        styleDialogButton(cancelButton);
        cancelButton.setEnabled(handler.canCancelOrders());
        JButton finalizePriceButton = new JButton("Finalize price");
        styleDialogButton(finalizePriceButton);finalizePriceButton.setEnabled(handler.canFinalizePrice());
        finalizePriceButton.addActionListener(e->{Long id=handler.selectedLookupOrderId(table,model);if(id==null){JOptionPane.showMessageDialog(this,"Select an order first.");return;}handler.finalizePrice(id,success->{if(success)refreshAfterMutation(handler,id);});});
        JButton reversePaymentButton = new JButton("Reverse selected payment");
        styleDialogButton(reversePaymentButton);
        reversePaymentButton.setVisible(handler.canReversePayments());
        JButton refundButton = new JButton("Refund");
        JButton productionButton = new JButton("Production");
        JButton mediaButton = new JButton("Files & Design Approval");
        JButton deliveredButton = new JButton("Delivery / Calls");
        JButton previewSlipButton = new JButton("Preview Slip");
        JButton printSlipButton = new JButton("Print Slip");
        JButton reprintLabelButton = new JButton("Reprint Order Label(s)");
        JButton closeButton = new JButton("Close");
        styleDialogButton(searchButton);
        styleDialogButton(payButton);
        styleDialogButton(refundButton);
        styleDialogButton(productionButton);
        styleDialogButton(mediaButton);
        styleDialogButton(deliveredButton);
        styleDialogButton(previewSlipButton);
        styleDialogButton(printSlipButton);
        styleDialogButton(reprintLabelButton);
        styleDialogButton(closeButton);
        refundButton.setEnabled(handler.canRefundPayments());
        productionButton.setEnabled(handler.canUpdateProduction());
        deliveredButton.setEnabled(handler.canDeliverOrderLines());
        previewSlipButton.setEnabled(false);
        printSlipButton.setEnabled(false);
        reprintLabelButton.setEnabled(false);

        orderDetails = new CustomOrderDetailsPanel(enabled -> payButton.setEnabled(enabled));
        reversePaymentButton.addActionListener(e->{
            Long id=handler.selectedLookupOrderId(table,model);
            JsonObject payment=orderDetails.selectedPayment();
            if(id==null||payment==null){JOptionPane.showMessageDialog(this,"Select a payment in the Payments tab first.");return;}
            if(!"PAYMENT".equals(CustomOrderDetailsPanel.text(payment,"payment_action"))||Boolean.parseBoolean(CustomOrderDetailsPanel.text(payment,"reversed"))) {
                JOptionPane.showMessageDialog(this,"Select a received payment that has not been reversed.");return;
            }
            handler.reversePayment(id,payment,success->{if(success)refreshAfterMutation(handler,id);});
        });

        if(handler.canUpdateProduction())orderDetails.setProductionUpdater((orderId,lineId,status,completion)->
                handler.updateProductionLines(orderId,List.of(lineId),status,"Updated from line details",this,success->{
                    completion.accept(success);
                    if(success)refreshAfterMutation(handler,orderId);
                }));
        JPanel printControls = new JPanel(new OrderDetailsWrapLayout());
        printControls.add(mediaButton);
        printControls.add(previewSlipButton);
        JButton printMenu = new JButton("Print");
        JPopupMenu printOptions = new JPopupMenu();
        JMenuItem slipOption = new JMenuItem("Print Slip"); slipOption.addActionListener(e -> printSlipButton.doClick()); printOptions.add(slipOption);
        JMenuItem labelsOption = new JMenuItem("Reprint Order Labels"); labelsOption.addActionListener(e -> reprintLabelButton.doClick()); printOptions.add(labelsOption);
        printMenu.addActionListener(e -> printOptions.show(printMenu, 0, printMenu.getHeight())); printControls.add(printMenu);
        JPanel detailsHeader = detailsHeader(printControls);
        JPanel detailsPanel = new JPanel(new BorderLayout(0, 8));
        detailsPanel.add(detailsHeader, BorderLayout.NORTH);
        detailsPanel.add(orderDetails, BorderLayout.CENTER);
        JPanel center = new JPanel(new GridLayout(1, 2, 10, 0));
        center.add(new JScrollPane(table));
        center.add(detailsPanel);

        JPanel actionPanel = new JPanel(new OrderDetailsWrapLayout());
        JPanel paymentControls = orderDetails.paymentActions;
        paymentControls.add(new JLabel("Amount:"));
        paymentControls.add(amountField);
        paymentControls.add(new JLabel("Method:"));
        paymentControls.add(methodBox);
        paymentControls.add(new JLabel("Reference:"));
        paymentControls.add(referenceField);
        paymentControls.add(payButton);
        paymentControls.add(refundButton);
        paymentControls.add(reversePaymentButton);
        paymentControls.add(finalizePriceButton);
        orderDetails.itemActions.add(productionButton);
        JButton exchangeButton=new JButton("Exchange item");
        styleDialogButton(exchangeButton);
        exchangeButton.setVisible(handler.canExchangeItems());
        exchangeButton.addActionListener(e->{Long id=handler.selectedLookupOrderId(table,model);if(id==null){JOptionPane.showMessageDialog(this,"Select an order first.");return;}handler.exchangeItem(id,success->{if(success)refreshAfterMutation(handler,id);});});
        orderDetails.itemActions.add(exchangeButton);

        orderDetails.itemActions.add(deliveredButton);
        actionPanel.add(cancelButton);
        actionPanel.add(closeButton);

        searchButton.addActionListener(e -> handler.loadLookupOrders(model, searchField.getText().trim()));
        mediaButton.addActionListener(e -> { Long orderId=handler.selectedLookupOrderId(table,model);if(orderId==null)JOptionPane.showMessageDialog(this,"Select an order first.");else {handler.openMedia(orderId,this);handler.loadStructuredOrderDetails(orderId,orderDetails);} });
        searchField.addActionListener(e -> handler.loadLookupOrders(model, searchField.getText().trim()));
        UiDebouncer.bind(searchField, 300,
                () -> handler.loadLookupOrders(model, searchField.getText().trim()));
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                Long orderId = handler.selectedLookupOrderId(table, model);
                if (orderId != null) {
                    previewSlipButton.setEnabled(true);
                    printSlipButton.setEnabled(true);
                    reprintLabelButton.setEnabled(true);
                    handler.loadStructuredOrderDetails(orderId, orderDetails);
                    BigDecimal balance = handler.parseNullableMoneyValue(model.getValueAt(table.convertRowIndexToModel(table.getSelectedRow()), model.findColumn("Balance")));
                    amountField.setText(balance == null ? "" : new java.text.DecimalFormat("#,##0").format(balance));
                } else {
                    orderDetails.empty();
                    previewSlipButton.setEnabled(false);
                    printSlipButton.setEnabled(false);
                    reprintLabelButton.setEnabled(false);
                }
            }
        });
        methodBox.addActionListener(e -> {
            boolean needsReference = !"Cash".equals(methodBox.getSelectedItem());
            referenceField.setEnabled(needsReference);
            if (!needsReference) {
                referenceField.setText("");
            }
        });
        payButton.addActionListener(e -> {
            Long orderId = handler.selectedLookupOrderId(table, model);
            if (orderId == null) {
                JOptionPane.showMessageDialog(this, "Select an order first.");
                return;
            }
            payButton.setEnabled(false);
            handler.applyLookupPayment(orderId, amountField.getText().trim(),
                    methodBox.getSelectedItem().toString(), referenceField.getText().trim(), this,
                    success -> {
                        payButton.setEnabled(orderDetails.canPay());
                        if (success) refreshAfterMutation(handler, orderId);
                    });
        });
        cancelButton.addActionListener(e -> {
            Long id=handler.selectedLookupOrderId(table,model);
            if(id==null){JOptionPane.showMessageDialog(this,"Select an order first.");return;}
            int row=table.convertRowIndexToModel(table.getSelectedRow());
            BigDecimal paid=handler.parseNullableMoneyValue(model.getValueAt(row,model.findColumn("Paid")));
            boolean storeExpense = CustomOrderListColumns.STORE_EXPENSE_LABEL.equals(model.getValueAt(row,model.findColumn("Payment")));
            cancelButton.setEnabled(false);
            handler.loadCancellationLines(id,lines->{
                if(lines==null){cancelButton.setEnabled(handler.canCancelOrders());return;}
                CancellationRequest request=promptCancellation(lines,paid==null?BigDecimal.ZERO:paid,storeExpense);
                if(request==null){cancelButton.setEnabled(handler.canCancelOrders());return;}
                handler.cancelOrder(id,request,success->{cancelButton.setEnabled(handler.canCancelOrders());if(success)refreshAfterMutation(handler,id);});
            });
        });
        refundButton.addActionListener(e -> {
            Long orderId = handler.selectedLookupOrderId(table, model);
            if (orderId == null) {
                JOptionPane.showMessageDialog(this, "Select an order first.");
                return;
            }
            if (overpayment().signum()>0) {
                promptOverpaymentRefund(handler,orderId);
                return;
            }
            int row=table.convertRowIndexToModel(table.getSelectedRow());
            if("Price pending".equals(model.getValueAt(row,model.findColumn("Total")))) {
                handler.refundPendingDeposit(orderId,methodBox.getSelectedItem().toString(),referenceField.getText().trim(),success->{if(success)refreshAfterMutation(handler,orderId);});return;
            }
            boolean storeExpense = CustomOrderListColumns.STORE_EXPENSE_LABEL.equals(model.getValueAt(row,model.findColumn("Payment")));
            refundButton.setEnabled(false);
            handler.loadReturnableLines(orderId, lines -> {
                if (lines == null) {
                    refundButton.setEnabled(true);
                    return;
                }
                if (lines.isEmpty()) {
                    refundButton.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "There are no refundable order lines left on this order.");
                    return;
                }
                RefundRequest refundRequest = promptLineRefund(lines, storeExpense);
                if (refundRequest == null) {
                    refundButton.setEnabled(true);
                    return;
                }
                handler.applyLookupLineRefund(orderId, refundRequest.lines(),
                        storeExpense ? "STORE_EXPENSE" : methodBox.getSelectedItem().toString(),
                        storeExpense ? "" : referenceField.getText().trim(), refundRequest.reason(), this, success -> {
                            refundButton.setEnabled(true);
                            if (success) refreshAfterMutation(handler, orderId);
                        });
            });
        });
        productionButton.addActionListener(e -> {
            Long orderId = handler.selectedLookupOrderId(table, model);
            if (orderId == null) {
                JOptionPane.showMessageDialog(this, "Select an order first.");
                return;
            }
            productionButton.setEnabled(false);
            handler.loadProductionLines(orderId, lines -> {
                if (lines == null) {
                    productionButton.setEnabled(true);
                    return;
                }
                if (lines.isEmpty()) {
                    productionButton.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "There are no order lines to update.");
                    return;
                }
                ProductionUpdateRequest request = promptProductionUpdate(lines);
                if (request == null) {
                    productionButton.setEnabled(true);
                    return;
                }
                handler.updateProductionLines(orderId, request.lineIds(), request.status(), request.notes(), this,
                        success -> {
                            productionButton.setEnabled(true);
                            if (success) refreshAfterMutation(handler, orderId);
                        });
            });
        });
        deliveredButton.addActionListener(e -> {
            Long orderId = handler.selectedLookupOrderId(table, model);
            if (orderId == null) {
                JOptionPane.showMessageDialog(this, "Select an order first.");
                return;
            }
            deliveredButton.setEnabled(false);
            handler.loadDeliverableLines(orderId, lines -> {
                if (lines == null) {
                    deliveredButton.setEnabled(true);
                    return;
                }
                if (lines.isEmpty()) {
                    deliveredButton.setEnabled(true);
                    JOptionPane.showMessageDialog(this, "There are no order lines left to deliver.");
                    return;
                }
                LineDeliveryRequest deliveryRequest = promptLineDelivery(lines);
                if (deliveryRequest == null) {
                    deliveredButton.setEnabled(true);
                    return;
                }
                handler.updateLookupLineDelivery(orderId, deliveryRequest.lineIds(), deliveryRequest.status(), deliveryRequest.notes(), this,
                        success -> {
                            deliveredButton.setEnabled(true);
                            if (success) refreshAfterMutation(handler, orderId);
                        });
            });
        });
        previewSlipButton.addActionListener(e -> {
            String orderNumber = selectedOrderNumber();
            if (orderNumber != null) handler.previewOrderSlip(orderNumber);
        });
        printSlipButton.addActionListener(e -> {
            String orderNumber = selectedOrderNumber();
            if (orderNumber != null) handler.printOrderSlip(orderNumber);
        });
        reprintLabelButton.addActionListener(e -> {
            String orderNumber = selectedOrderNumber();
            if (orderNumber != null) handler.reprintOrderLabels(orderNumber);
        });
        closeButton.addActionListener(e -> {
            Window window = SwingUtilities.getWindowAncestor(this);
            if (window != null) {
                window.dispose();
            }
        });
        methodBox.setSelectedItem("Cash");
        referenceField.setEnabled(false);

        // Keep the established action handlers and replace only their presentation.
        setBorder(null);setLayout(new BorderLayout());
        orderList=new OrdersListWorkspace(table,model,searchField);
        orderList.newOrder.setEnabled(handler.canCreateOrders());
        orderList.newOrder.addActionListener(e->handler.newOrder());
        workspace=new OrdersDetailWorkspace(orderDetails);
        if(handler.canUpdateProduction())workspace.setProductionUpdater((orderId,lineIds,status,completion)->
                handler.updateProductionLines(orderId,lineIds,status,"Whole order updated from production overview",this,success->{
                    completion.accept(success);
                    if(success)refreshAfterMutation(handler,orderId);
                }));
        workspace.actions(mediaButton::doClick,
                ()->handler.changeAssignment(handler.selectedLookupOrderId(table,model)),this::showDetailedOrder);
        workspace.allowAssignment(handler.canAssignOrders());
        if(handler.canAssignOrders())workspace.setDueDateUpdater((orderId,date,completion)->
            handler.setMissingDueDate(orderId,date,success->{completion.accept(success);if(success)refreshAfterMutation(handler,orderId);}));
        if(handler.canDeliverOrderLines())workspace.setDeliveryUpdater((orderId,status,completion)->
            handler.loadDeliverableLines(orderId,lines->{
                if(lines==null){completion.accept(false);return;}
                List<Long> ids=lines.stream().filter(line->!"DELIVERED".equals(line.deliveryStatus())&&!"FULL".equals(line.returnStatus())).map(LineDeliveryOption::lineId).toList();
                if(ids.isEmpty()){completion.accept(false);JOptionPane.showMessageDialog(this,"There are no order lines left to update.");return;}
                handler.updateLookupLineDelivery(orderId,ids,status,"Whole order updated from delivery overview",this,success->{
                    completion.accept(success);if(success)refreshAfterMutation(handler,orderId);
                });
            }));
        workspace.setAssignmentHandler(new OrdersDetailWorkspace.AssignmentHandler(){
            public void load(Consumer<List<services.CustomOrderDataService.EmployeeOption>> completion){handler.loadAssignmentEmployees(completion);}
            public void save(long orderId,Integer employeeId,String status,Consumer<Boolean> completion){
                handler.assignOrder(orderId,employeeId,status,success->{completion.accept(success);if(success)refreshAfterMutation(handler,orderId);});
            }
        });
        JPanel paymentFields=OrdersDesign.panel(new GridBagLayout());
        JPanel[] fields={paymentField("Amount",amountField),paymentField("Method",methodBox),paymentField("Reference (optional)",referenceField)};double[] weights={.26,.30,.44};for(int i=0;i<fields.length;i++){GridBagConstraints constraints=new GridBagConstraints();constraints.gridx=i;constraints.fill=GridBagConstraints.BOTH;constraints.weightx=weights[i];constraints.weighty=1;constraints.insets=new Insets(0,0,0,i==2?0:16);fields[i].setPreferredSize(new Dimension(0,60));fields[i].setMinimumSize(new Dimension(0,60));paymentFields.add(fields[i],constraints);}
        JPanel paymentBody=OrdersDesign.panel(new BorderLayout(8,8));paymentBody.add(paymentFields);OrdersDesign.style(payButton,true);payButton.setBorder(new EmptyBorder(6,12,6,12));JPanel payAction=OrdersDesign.panel(new FlowLayout(FlowLayout.RIGHT,0,0));payAction.add(payButton);paymentBody.add(payAction,BorderLayout.SOUTH);workspace.paymentForm.add(paymentBody);
        paymentControls.removeAll();
        JPanel toolbar=OrdersDesign.panel(new OrderDetailsWrapLayout());
        for(JButton b:List.of(productionButton,mediaButton,deliveredButton,previewSlipButton,printMenu)){OrdersDesign.style(b,b==productionButton);b.setFont(OrdersDesign.font(Font.PLAIN,16));b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(OrdersDesign.line()),new EmptyBorder(10,8,10,8)));toolbar.add(b);}
        OrdersIcons.install(productionButton,"production",true);OrdersIcons.install(mediaButton,"file",false);OrdersIcons.install(deliveredButton,"delivery",false);OrdersIcons.install(previewSlipButton,"print",false);OrdersIcons.install(printMenu,"print",false);
        if (handler.canEditOrder()) {
            JButton edit = OrdersDesign.button("Edit Order",false);
            workspace.showEditAction(edit);
            edit.addActionListener(e -> {
                JsonObject details = workspace.selected();
                Long id = handler.selectedLookupOrderId(table,model);
                if (details!=null && id!=null) handler.loadEditDraft(id,draft -> chooseEditScope(handler,id,details,draft));
            });
            toolbar.add(edit);
        }
        if (handler.canRefundPayments()) {
            JButton refund = OrdersDesign.button("Process Refund",true);
            workspace.showOverpaymentAction(refund);
            refund.addActionListener(e -> {
                Long id=handler.selectedLookupOrderId(table,model);
                if (id!=null) promptOverpaymentRefund(handler,id);
            });
            toolbar.add(refund);
        }
        JButton more=OrdersDesign.button("More",false);more.setFont(OrdersDesign.font(Font.PLAIN,16));more.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(OrdersDesign.line()),new EmptyBorder(10,8,10,8)));JPopupMenu moreOptions=new JPopupMenu();
        moreOptions.add(menuAction("Item details / loyalty / account authorization",this::showDetailedOrder));
        if(handler.canExchangeItems())moreOptions.add(menuButton(exchangeButton));
        moreOptions.add(menuButton(refundButton));moreOptions.add(menuButton(cancelButton));moreOptions.add(menuButton(finalizePriceButton));
        handler.addMoreActions(moreOptions,()->handler.selectedLookupOrderId(table,model));
        OrdersIcons.install(more,"more",false);more.addActionListener(e->moreOptions.show(more,0,more.getHeight()));toolbar.add(more);workspace.add(toolbar,BorderLayout.SOUTH);
        JScrollPane detailsScroll=new JScrollPane(workspace);detailsScroll.setBorder(null);detailsScroll.setMinimumSize(new Dimension(550,300));detailsScroll.getVerticalScrollBar().setUnitIncrement(24);
        JSplitPane split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,orderList,detailsScroll);split.setBorder(null);split.setDividerSize(6);split.setResizeWeight(.40);add(split);
        Runnable sizeQueue=()->{if(split.getWidth()>0)split.setDividerLocation(queueWidth(split.getWidth()));};
        addComponentListener(new java.awt.event.ComponentAdapter(){public void componentResized(java.awt.event.ComponentEvent e){SwingUtilities.invokeLater(sizeQueue);}});
        addHierarchyListener(e->{if((e.getChangeFlags()&java.awt.event.HierarchyEvent.SHOWING_CHANGED)!=0&&isShowing())SwingUtilities.invokeLater(sizeQueue);});
    }

    static int queueWidth(int availableWidth){return Math.min(Math.max(660,(int)Math.round(availableWidth*.40)),Math.max(0,availableWidth-556));}

    private JPanel paymentField(String title,JComponent field){JPanel p=OrdersDesign.panel(new BorderLayout(0,6));JLabel label=OrdersDesign.label(title,15,false);label.setLabelFor(field);p.add(label,BorderLayout.NORTH);OrdersDesign.field(field);p.add(field);return p;}
    private JMenuItem menuAction(String text,Runnable action){JMenuItem item=new JMenuItem(text);item.addActionListener(e->action.run());return item;}
    private JMenuItem menuButton(JButton button){JMenuItem item=menuAction(button.getText(),button::doClick);item.setEnabled(button.isEnabled());button.addPropertyChangeListener("enabled",e->item.setEnabled(button.isEnabled()));return item;}
    record EditChoice(String label,List<Long> ids,boolean selectable) {
        @Override public String toString() { return label; }
    }

    static List<EditChoice> editChoices(JsonObject details,JsonObject draft) {
        var remaining = new java.util.LinkedHashMap<Long,JsonObject>();
        for (var element : draft.getAsJsonArray("lines")) {
            var line = element.getAsJsonObject();
            remaining.put(line.get("id").getAsLong(),line);
        }
        List<EditChoice> choices = new java.util.ArrayList<>();
        var detailGroups = details.has("lines") && details.has("addons")
                ? CustomOrderQuantityGroups.group(details) : List.<List<JsonObject>>of();
        for (var group : detailGroups) {
            var members = group.stream()
                    .map(line -> remaining.remove(line.get("custom_order_line_id").getAsLong()))
                    .filter(java.util.Objects::nonNull).toList();
            if (!members.isEmpty()) addEditChoices(choices,members);
        }
        var draftGroups = new java.util.LinkedHashMap<JsonObject,List<JsonObject>>();
        for (var line : remaining.values()) {
            draftGroups.computeIfAbsent(line.getAsJsonObject("request"),request -> new ArrayList<>()).add(line);
        }
        draftGroups.values().forEach(group -> addEditChoices(choices,group));
        return choices;
    }

    private static void addEditChoices(List<EditChoice> choices,List<JsonObject> members) {
        var request = members.get(0).getAsJsonObject("request");
        String item = CustomOrderDetailsPanel.text(request,"itemName");
        String variant = CustomOrderDetailsPanel.text(request,"variantName");
        String label = variant.isBlank()?item:item+" / "+variant;
        String notes = CustomOrderDetailsPanel.text(request,"orderInstructions");
        if (!notes.isBlank()) label+=" — "+notes.replace("\n"," / ");
        if (members.size()>1 && members.stream().allMatch(line -> line.get("editable").getAsBoolean())
                && members.stream().map(line -> line.getAsJsonObject("request").get("printAddons")).distinct().count()==1) {
            var ids = members.stream().map(line -> line.get("id").getAsLong()).toList();
            choices.add(new EditChoice(label+" — Edit all "+ids.size(),ids,true));
        }
        for (int i=0; i<members.size(); i++) {
            var line = members.get(i);
            boolean editable = line.get("editable").getAsBoolean();
            String reason = CustomOrderDetailsPanel.text(line,"editBlock");
            String number = members.size()==1?"":" — Line "+(i+1)+" of "+members.size();
            String restriction = editable?"":" — Locked"+(reason.isBlank()?"":" ("+reason+")");
            choices.add(new EditChoice(label+number+restriction,List.of(line.get("id").getAsLong()),editable));
        }
    }

    private void chooseEditScope(Handler handler,long id,JsonObject details,JsonObject draft) {
        var choices = editChoices(details,draft);
        var orderDetails = new EditChoice("Add items or change due date and notes",List.of(),true);
        choices.add(orderDetails);
        EditChoice selected = choices.stream().filter(choice -> choice.selectable() && !choice.ids().isEmpty())
                .findFirst().orElse(choices.get(0));
        while (true) {
            var choice = (EditChoice)JOptionPane.showInputDialog(this,"Choose a line or group to change its item, quantity or add-ons.",
                    "Edit Custom Order",JOptionPane.PLAIN_MESSAGE,null,choices.toArray(),selected);
            if (choice==null) return;
            if (choice.selectable()) {
                handler.editOrder(id,draft,choice.ids(),success -> {
                    if (success) refreshAfterMutation(handler,id);
                });
                return;
            }
            selected=choice;
            JOptionPane.showMessageDialog(this,choice.label(),"Line unavailable for editing",JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private BigDecimal overpayment() {
        JsonObject details=workspace.selected();
        if (details==null) return BigDecimal.ZERO;
        var balance=details.getAsJsonObject("summary").get("balance_due");
        return balance==null || balance.isJsonNull()?BigDecimal.ZERO:balance.getAsBigDecimal().negate().max(BigDecimal.ZERO);
    }

    private void promptOverpaymentRefund(Handler handler,long orderId) {
        BigDecimal due = overpayment();
        if (due.signum()==0) return;
        JTextField amount = new JTextField(due.stripTrailingZeros().toPlainString());
        JComboBox<String> method = new JComboBox<>(new String[]{"Cash","Card","Cheque","MMG"});
        JTextField reference = new JTextField();
        JTextField reason = new JTextField();
        JPanel panel = new JPanel(new GridLayout(0,2,8,8));
        panel.add(new JLabel("Refund due"));
        panel.add(new JLabel(utils.CurrencyFormatter.format(due)));
        panel.add(new JLabel("Refund amount"));
        panel.add(amount);
        panel.add(new JLabel("Refund method"));
        panel.add(method);
        panel.add(new JLabel("Transaction reference"));
        panel.add(reference);
        panel.add(new JLabel("Reason"));
        panel.add(reason);
        reference.setEnabled(false);
        method.addActionListener(e -> reference.setEnabled(method.getSelectedIndex()!=0));
        while (JOptionPane.showConfirmDialog(this,panel,"Process Refund",JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION) {
            BigDecimal value = handler.parseNullableMoneyValue(amount.getText());
            if (value==null || value.signum()<=0 || value.compareTo(due)>0
                    || value.stripTrailingZeros().scale()>0 || reason.getText().isBlank()
                    || (method.getSelectedIndex()!=0 && reference.getText().isBlank())) {
                JOptionPane.showMessageDialog(this,"Enter a whole-dollar amount up to the refund due, a reason, and a reference for non-cash refunds.");
                continue;
            }
            handler.refundOverpayment(orderId,value,method.getSelectedItem().toString(),reference.getText().trim(),
                    reason.getText().trim(),success -> { if (success) refreshAfterMutation(handler,orderId); });
            return;
        }
    }

    private void showDetailedOrder(){if(table.getSelectedRow()<0){JOptionPane.showMessageDialog(this,"Select an order first.");return;}Window owner=SwingUtilities.getWindowAncestor(this);JDialog dialog=new JDialog(owner,"Order details",Dialog.ModalityType.APPLICATION_MODAL);dialog.setContentPane(orderDetails);dialog.setSize(900,680);dialog.setLocationRelativeTo(this);dialog.setVisible(true);}

    static JPanel detailsHeader(JPanel controls) {
        JPanel header = new JPanel(new BorderLayout(0, 4));
        JLabel title = new JLabel("Order Details");
        title.setBorder(new EmptyBorder(0, 8, 0, 0));
        header.add(title, BorderLayout.NORTH);
        header.add(controls, BorderLayout.CENTER);
        controls.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                header.revalidate();
            }
        });
        return header;
    }

    private String selectedOrderNumber() {
        int selectedRow = table.getSelectedRow();
        if (selectedRow < 0) return null;
        int modelRow = table.convertRowIndexToModel(selectedRow);
        return String.valueOf(model.getValueAt(modelRow, 1));
    }

    private void refreshAfterMutation(Handler handler, Long orderId) {
        handler.loadLookupOrders(model, searchField.getText().trim());
        handler.refreshRelatedOrders();
        if (orderId.equals(handler.selectedLookupOrderId(table, model))) handler.loadStructuredOrderDetails(orderId, orderDetails);
    }

    private CancellationRequest promptCancellation(List<LineReturnOption> lines,BigDecimal paid,boolean storeExpense) {
        DefaultTableModel rows=new DefaultTableModel(new Object[]{"Item","Variant","Amount cancelled","Stock action"},0){
            public boolean isCellEditable(int row,int column){return column==3;}
        };
        for(LineReturnOption line:lines)rows.addRow(new Object[]{line.itemName(),line.variantName(),line.remainingAmount().toPlainString(),"No Restock"});
        JTable items=new JTable(rows);items.setRowHeight(28);
        items.getColumnModel().getColumn(3).setCellEditor(new DefaultCellEditor(new JComboBox<>(new String[]{"No Restock","Restock","Damaged","Customer Kept","Waste"})));
        JTextArea reason=new JTextArea(3,30);reason.setLineWrap(true);reason.setWrapStyleWord(true);
        JComboBox<String> method=new JComboBox<>(new String[]{"Cash","Card","Cheque","MMG","Account"});
        method.setSelectedItem(methodBox.getSelectedItem());
        JTextField reference=new JTextField(20);
        JPanel fields=new JPanel(new GridLayout(0,2,8,8));
        fields.add(new JLabel(storeExpense ? "The store expense will be reversed." : "Refund to customer: "+paid.toPlainString()));
        fields.add(new JLabel("All remaining lines will be returned."));
        if (!storeExpense) {
            fields.add(new JLabel("Refund method:"));fields.add(method);
            fields.add(new JLabel("Refund reference:"));fields.add(reference);
        }
        method.setEnabled(paid.signum()>0);reference.setEnabled(paid.signum()>0);
        fields.add(new JLabel("Cancellation reason:"));fields.add(new JScrollPane(reason));
        JPanel panel=new JPanel(new BorderLayout(8,8));panel.add(new JScrollPane(items),BorderLayout.CENTER);panel.add(fields,BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(780,380));
        while(JOptionPane.showConfirmDialog(this,panel,storeExpense ? "Cancel Store Expense Order" : "Cancel Order — Return & Refund",JOptionPane.OK_CANCEL_OPTION,JOptionPane.WARNING_MESSAGE)==JOptionPane.OK_OPTION){
            if(items.isEditing()&&!items.getCellEditor().stopCellEditing())continue;
            if(reason.getText().isBlank()){JOptionPane.showMessageDialog(this,"A cancellation reason is required.");continue;}
            String selected=storeExpense?"STORE_EXPENSE":paid.signum()>0?method.getSelectedItem().toString():"Account";
            if(List.of("Card","Cheque","MMG").contains(selected)&&reference.getText().isBlank()){JOptionPane.showMessageDialog(this,"Enter a refund reference.");continue;}
            List<LineReturnRequest> returns=new ArrayList<>();
            for(int i=0;i<lines.size();i++)returns.add(new LineReturnRequest(lines.get(i).lineId(),lines.get(i).remainingAmount(),false,restockCode(rows.getValueAt(i,3))));
            return new CancellationRequest(returns,selected,reference.getText().trim(),reason.getText().trim());
        }
        return null;
    }

    record CancellationRequest(List<LineReturnRequest> lines,String method,String reference,String reason){}

    private RefundRequest promptLineRefund(List<LineReturnOption> lines, boolean storeExpense) {
        JComboBox<String> reasonBox = new JComboBox<>(new String[]{
                "Returned Order",
                "Customer Cancelled",
                "Quality Issue",
                "Payment Mistake",
                "Other"
        });
        if (storeExpense) reasonBox.removeItem("Payment Mistake");
        JTextArea notesArea = new JTextArea(3, 38);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);

        DefaultTableModel refundModel = new DefaultTableModel(
                new Object[]{"Return", "Line ID", "Item", "Variant", "Line Total", "Returned", "Remaining", "Partial", storeExpense ? "Expense Reduction" : "Refund Amount", "Restock"},
                0
        ) {
            @Override
            public Class<?> getColumnClass(int columnIndex) {
                return switch (columnIndex) {
                    case 0, 7 -> Boolean.class;
                    default -> Object.class;
                };
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0 || column == 7 || column == 8 || column == 9;
            }
        };
        for (LineReturnOption line : lines) {
            refundModel.addRow(new Object[]{
                    Boolean.FALSE,
                    line.lineId(),
                    line.itemName(),
                    line.variantName() == null ? "" : line.variantName(),
                    line.lineTotal().toPlainString(),
                    line.returnedAmount().toPlainString(),
                    line.remainingAmount().toPlainString(),
                    Boolean.FALSE,
                    line.remainingAmount().toPlainString(),
                    "No Restock"
            });
        }

        JTable refundTable = new JTable(refundModel);
        refundTable.setRowHeight(26);
        refundTable.getColumnModel().getColumn(1).setMinWidth(0);
        refundTable.getColumnModel().getColumn(1).setMaxWidth(0);
        refundTable.getColumnModel().getColumn(1).setPreferredWidth(0);
        JComboBox<String> restockBox = new JComboBox<>(new String[]{"No Restock", "Restock", "Damaged", "Customer Kept", "Waste"});
        refundTable.getColumnModel().getColumn(9).setCellEditor(new DefaultCellEditor(restockBox));

        JPanel reasonPanel = new JPanel(new BorderLayout(8, 8));
        JPanel reasonRow = new JPanel(new BorderLayout(8, 0));
        reasonRow.add(new JLabel("Reason:"), BorderLayout.WEST);
        reasonRow.add(reasonBox, BorderLayout.CENTER);
        reasonPanel.add(reasonRow, BorderLayout.NORTH);
        reasonPanel.add(new JScrollPane(notesArea), BorderLayout.CENTER);
        JLabel hint = new JLabel(storeExpense ? "The return reduces the store expense. Restock only a full line."
                : "Check each returned line. Use Partial when the customer is only refunded part of that line.");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        reasonPanel.add(hint, BorderLayout.SOUTH);

        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.add(new JScrollPane(refundTable), BorderLayout.CENTER);
        panel.add(reasonPanel, BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(900, 420));

        int choice = JOptionPane.showConfirmDialog(this, panel, storeExpense ? "Return Store Expense Items" : "Refund Order Lines", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return null;
        }
        if (refundTable.isEditing()) {
            refundTable.getCellEditor().stopCellEditing();
        }
        String reason = reasonBox.getSelectedItem() == null ? "" : reasonBox.getSelectedItem().toString();
        String notes = notesArea.getText() == null ? "" : notesArea.getText().trim();
        if (reason.isBlank()) {
            JOptionPane.showMessageDialog(this, "A refund reason is required.");
            return null;
        }
        List<LineReturnRequest> requests = new ArrayList<>();
        for (int row = 0; row < refundModel.getRowCount(); row++) {
            if (!Boolean.TRUE.equals(refundModel.getValueAt(row, 0))) {
                continue;
            }
            BigDecimal amount;
            try {
                amount = new BigDecimal(refundModel.getValueAt(row, 8).toString().replace("$", "").replace(",", "").trim());
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Refund amount must be valid for every selected line.");
                return null;
            }
            BigDecimal remaining = new BigDecimal(refundModel.getValueAt(row, 6).toString());
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                JOptionPane.showMessageDialog(this, "Refund amount must be greater than zero for every selected line.");
                return null;
            }
            if (amount.compareTo(remaining) > 0) {
                JOptionPane.showMessageDialog(this, "Refund amount cannot be more than the remaining refundable amount for a line.");
                return null;
            }
            requests.add(new LineReturnRequest(
                    Long.parseLong(refundModel.getValueAt(row, 1).toString()),
                    amount,
                    Boolean.TRUE.equals(refundModel.getValueAt(row, 7)),
                    restockCode(refundModel.getValueAt(row, 9))
            ));
        }
        if (requests.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Select at least one order line to refund.");
            return null;
        }
        return new RefundRequest(requests, notes.isBlank() ? reason : reason + ": " + notes);
    }

    private LineDeliveryRequest promptLineDelivery(List<LineDeliveryOption> lines) {
        DefaultTableModel deliveryModel = new DefaultTableModel(
                new Object[]{"Select", "Line ID", "Item", "Variant", "Status", "Return"},
                0
        ) {
            @Override
            public Class<?> getColumnClass(int columnIndex) {
                return columnIndex == 0 ? Boolean.class : Object.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0 && !"DELIVERED".equals(getValueAt(row, 4))
                        && !"FULL".equals(getValueAt(row, 5));
            }
        };
        for (LineDeliveryOption line : lines) {
            deliveryModel.addRow(new Object[]{
                    Boolean.FALSE,
                    line.lineId(),
                    line.itemName(),
                    line.variantName() == null ? "" : line.variantName(),
                    line.deliveryStatus(),
                    line.returnStatus()
            });
        }
        JTable deliveryTable = new JTable(deliveryModel);
        deliveryTable.setRowHeight(26);
        deliveryTable.getColumnModel().getColumn(1).setMinWidth(0);
        deliveryTable.getColumnModel().getColumn(1).setMaxWidth(0);
        deliveryTable.getColumnModel().getColumn(1).setPreferredWidth(0);

        JTextArea notesArea = new JTextArea(3, 38);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        JComboBox<String> deliveryStatusBox = new JComboBox<>(new String[]{"Delivered", "Called", "Called - No Answer"});
        JButton deliverAllButton = new JButton("Select All");
        styleDialogButton(deliverAllButton);
        deliverAllButton.setToolTipText("Select all pending lines, then choose the delivery or call status.");
        deliverAllButton.addActionListener(e -> {
            if(deliveryTable.isEditing())deliveryTable.getCellEditor().stopCellEditing();
            for(int row=0;row<deliveryModel.getRowCount();row++)
                deliveryModel.setValueAt(deliveryModel.isCellEditable(row,0),row,0);
        });
        JPanel deliveryActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        deliveryActions.add(new JLabel("Set Status: "));
        deliveryActions.add(deliveryStatusBox);
        deliveryActions.add(deliverAllButton);
        panel.add(deliveryActions, BorderLayout.NORTH);
        panel.add(new JScrollPane(deliveryTable), BorderLayout.CENTER);
        JPanel notesPanel = new JPanel(new BorderLayout(8, 0));
        notesPanel.add(new JLabel("Notes:"), BorderLayout.WEST);
        notesPanel.add(new JScrollPane(notesArea), BorderLayout.CENTER);
        panel.add(notesPanel, BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(780, 360));

        int choice = JOptionPane.showConfirmDialog(this, panel, "Delivery / Call Status", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return null;
        }
        if(deliveryTable.isEditing())deliveryTable.getCellEditor().stopCellEditing();
        List<Long> lineIds = new ArrayList<>();
        for (int row = 0; row < deliveryModel.getRowCount(); row++) {
            if (Boolean.TRUE.equals(deliveryModel.getValueAt(row, 0))) {
                lineIds.add(Long.parseLong(deliveryModel.getValueAt(row, 1).toString()));
            }
        }
        if (lineIds.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Select at least one order line to update.");
            return null;
        }
        String status = switch (deliveryStatusBox.getSelectedIndex()) { case 1 -> "CALLED"; case 2 -> "CALLED_NO_ANSWER"; default -> "DELIVERED"; };
        return new LineDeliveryRequest(lineIds, status, notesArea.getText() == null ? "" : notesArea.getText().trim());
    }

    private ProductionUpdateRequest promptProductionUpdate(List<ProductionLineOption> lines) {
        DefaultTableModel productionModel = new DefaultTableModel(
                new Object[]{"Update", "Line ID", "Item", "Variant", "Production", "Delivery"},
                0
        ) {
            @Override
            public Class<?> getColumnClass(int columnIndex) {
                return columnIndex == 0 ? Boolean.class : Object.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0;
            }
        };
        for (ProductionLineOption line : lines) {
            productionModel.addRow(new Object[]{
                    Boolean.FALSE,
                    line.lineId(),
                    line.itemName(),
                    line.variantName() == null ? "" : line.variantName(),
                    line.productionStatus(),
                    line.deliveryStatus()
            });
        }
        JTable productionTable = new JTable(productionModel);
        productionTable.setRowHeight(26);
        productionTable.getColumnModel().getColumn(1).setMinWidth(0);
        productionTable.getColumnModel().getColumn(1).setMaxWidth(0);
        productionTable.getColumnModel().getColumn(1).setPreferredWidth(0);

        JComboBox<String> statusBox = new JComboBox<>(services.CustomOrderProductionStages.CODES.stream().map(services.CustomOrderProductionStages::label).toArray(String[]::new));
        String currentProduction=services.CustomOrderProductionStages.summarize(lines.stream().map(line->services.CustomOrderProductionStages.code(line.productionStatus())).collect(java.util.stream.Collectors.joining(",")));
        if("MIXED".equals(currentProduction)){statusBox.insertItemAt("Choose production stage",0);statusBox.setSelectedIndex(0);}
        else statusBox.setSelectedItem(services.CustomOrderProductionStages.label(currentProduction));
        JTextArea notesArea = new JTextArea(3, 38);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);

        JPanel controls = new JPanel(new BorderLayout(8, 8));
        JPanel statusRow = new JPanel(new BorderLayout(8, 0));
        statusRow.add(new JLabel("Set Status:"), BorderLayout.WEST);
        statusRow.add(statusBox, BorderLayout.CENTER);
        controls.add(statusRow, BorderLayout.NORTH);
        controls.add(new JScrollPane(notesArea), BorderLayout.CENTER);

        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.add(new JScrollPane(productionTable), BorderLayout.CENTER);
        panel.add(controls, BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(820, 380));

        int choice = JOptionPane.showConfirmDialog(this, panel, "Update Production Checklist", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return null;
        }
        List<Long> lineIds = new ArrayList<>();
        for (int row = 0; row < productionModel.getRowCount(); row++) {
            if (Boolean.TRUE.equals(productionModel.getValueAt(row, 0))) {
                lineIds.add(Long.parseLong(productionModel.getValueAt(row, 1).toString()));
            }
        }
        if (lineIds.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Select at least one order line to update.");
            return null;
        }
        String chosenStage=statusCode(statusBox.getSelectedItem());
        if(!services.CustomOrderProductionStages.CODES.contains(chosenStage)){JOptionPane.showMessageDialog(this,"Choose a production stage.");return null;}
        return new ProductionUpdateRequest(lineIds, chosenStage, notesArea.getText() == null ? "" : notesArea.getText().trim());
    }

    private String statusCode(Object value) {
        String text = services.CustomOrderProductionStages.code(value == null ? "" : value.toString());
        return text.isBlank() ? "DESIGN_APPROVED" : text;
    }

    private String restockCode(Object value) {
        String text = value == null ? "" : value.toString();
        return switch (text) {
            case "Restock" -> "RESTOCK";
            case "Damaged" -> "DAMAGED";
            case "Customer Kept" -> "CUSTOMER_KEPT";
            case "Waste" -> "WASTE";
            default -> "NO_RESTOCK";
        };
    }

    void load(Handler handler) {
        handler.loadLookupOrders(model, searchField.getText().trim());
    }

    private String promptRefundReason() {
        JComboBox<String> reasonBox = new JComboBox<>(new String[]{
                "Returned Order",
                "Customer Cancelled",
                "Quality Issue",
                "Payment Mistake",
                "Other"
        });
        JTextArea notesArea = new JTextArea(4, 26);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);

        JPanel panel = new JPanel(new BorderLayout(8, 8));
        JPanel reasonRow = new JPanel(new BorderLayout(8, 0));
        reasonRow.add(new JLabel("Reason:"), BorderLayout.WEST);
        reasonRow.add(reasonBox, BorderLayout.CENTER);
        panel.add(reasonRow, BorderLayout.NORTH);
        panel.add(new JScrollPane(notesArea), BorderLayout.CENTER);

        JLabel hint = new JLabel("Payment Mistake means the customer should still owe the refunded amount.");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        panel.add(hint, BorderLayout.SOUTH);

        int choice = JOptionPane.showConfirmDialog(this, panel, "Refund Payment", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return null;
        }
        String reason = reasonBox.getSelectedItem() == null ? "" : reasonBox.getSelectedItem().toString();
        String notes = notesArea.getText() == null ? "" : notesArea.getText().trim();
        if (reason.isBlank()) {
            JOptionPane.showMessageDialog(this, "A refund reason is required.");
            return null;
        }
        return notes.isBlank() ? reason : reason + ": " + notes;
    }

    private void styleDialogButton(JButton button) {
        button.setBackground(new Color(64, 64, 64));
        button.setForeground(Color.WHITE);
        button.setBorder(BorderFactory.createLineBorder(new Color(120, 120, 120), 1));
        button.setFocusPainted(false);
        button.setOpaque(true);
    }

    interface Handler {
        default boolean canCreateOrders(){return false;}
        default void newOrder(){}
        default boolean canAssignOrders(){return false;}
        default void changeAssignment(Long id){}
        default void setMissingDueDate(long orderId,java.time.LocalDate date,Consumer<Boolean> completion){completion.accept(false);}
        default void loadAssignmentEmployees(Consumer<List<services.CustomOrderDataService.EmployeeOption>> completion){completion.accept(null);}
        default void assignOrder(long orderId,Integer employeeId,String status,Consumer<Boolean> completion){completion.accept(false);}
        default void addMoreActions(JPopupMenu menu,java.util.function.Supplier<Long> selected){}
        void loadLookupOrders(DefaultTableModel model, String search);
        Long selectedLookupOrderId(JTable table, DefaultTableModel model);
        void loadOrderDetails(Long orderId, JTextArea detailsArea);
        default void loadStructuredOrderDetails(Long orderId, CustomOrderDetailsPanel panel) { }
        void loadReturnableLines(Long orderId, Consumer<List<LineReturnOption>> completion);
        void loadDeliverableLines(Long orderId, Consumer<List<LineDeliveryOption>> completion);
        BigDecimal parseNullableMoneyValue(Object value);
        void applyLookupPayment(Long orderId, String amountText, String method, String reference,
                                Component parent, Consumer<Boolean> completion);
        void applyLookupLineRefund(Long orderId, List<LineReturnRequest> lines, String method,
                                   String reference, String reason, Component parent,
                                   Consumer<Boolean> completion);
        void markLookupLinesDelivered(Long orderId, List<Long> lineIds, String notes,
                                      Component parent, Consumer<Boolean> completion);
        default void updateLookupLineDelivery(Long orderId, List<Long> lineIds, String status, String notes,
                                              Component parent, Consumer<Boolean> completion) {
            if ("DELIVERED".equals(status)) markLookupLinesDelivered(orderId,lineIds,notes,parent,completion);
            else completion.accept(false);
        }
        void loadProductionLines(Long orderId, Consumer<List<ProductionLineOption>> completion);
        void updateProductionLines(Long orderId, List<Long> lineIds, String productionStatus,
                                   String notes, Component parent, Consumer<Boolean> completion);
        default boolean canCancelOrders(){return false;}
        default void loadCancellationLines(Long id,Consumer<List<LineReturnOption>> completion){loadReturnableLines(id,completion);}
        default void cancelOrder(Long id,CancellationRequest request,Consumer<Boolean> completion){completion.accept(false);}
        default boolean canFinalizePrice(){return false;}
        default boolean canExchangeItems(){return false;}
        default void exchangeItem(Long id,Consumer<Boolean> completion){completion.accept(false);}
        default void finalizePrice(Long id,Consumer<Boolean> completion){completion.accept(false);}
        default boolean canEditOrder() { return false; }
        default void loadEditDraft(Long id,Consumer<JsonObject> completion) {}
        default void editOrder(Long id,JsonObject draft,List<Long> scope,Consumer<Boolean> completion) { completion.accept(false); }
        default void refundOverpayment(Long id,BigDecimal amount,String method,String reference,String reason,Consumer<Boolean> completion) { completion.accept(false); }
        default void refundPendingDeposit(Long id,String method,String reference,Consumer<Boolean> completion){completion.accept(false);}
        default boolean canReversePayments(){return false;}
        default void reversePayment(Long id,JsonObject payment,Consumer<Boolean> completion){completion.accept(false);}
        boolean canRefundPayments();
        boolean canDeliverOrderLines();
        boolean canUpdateProduction();
        void previewOrderSlip(String orderNumber);
        void printOrderSlip(String orderNumber);
        default void openMedia(Long orderId, Component parent) { }
        void reprintOrderLabels(String orderNumber);
        void refreshRelatedOrders();
    }

    record LineReturnOption(
            Long lineId,
            String itemName,
            String variantName,
            BigDecimal lineTotal,
            BigDecimal returnedAmount,
            BigDecimal remainingAmount
    ) {
    }

    record LineReturnRequest(
            Long lineId,
            BigDecimal refundAmount,
            boolean partial,
            String restockAction
    ) {
    }

    private record RefundRequest(List<LineReturnRequest> lines, String reason) {
    }

    record LineDeliveryOption(
            Long lineId,
            String itemName,
            String variantName,
            String deliveryStatus,
            String returnStatus
    ) {
    }

    record ProductionLineOption(
            Long lineId,
            String itemName,
            String variantName,
            String productionStatus,
            String deliveryStatus
    ) {
    }

    private record LineDeliveryRequest(List<Long> lineIds, String status, String notes) {
    }

    private record ProductionUpdateRequest(List<Long> lineIds, String status, String notes) {
    }
}

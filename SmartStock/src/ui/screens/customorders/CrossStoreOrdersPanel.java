package ui.screens.customorders;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import services.LanApiClient;
import ui.design.DeckersPalette;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Shows cross-store orders with their complete store-qualified identity. */
final class CrossStoreOrdersPanel extends JPanel {
    private final List<JsonObject> orders = new ArrayList<>();
    private final DefaultTableModel model = new DefaultTableModel(
            new String[]{"Order", "Customer", "Original store", "Assigned store", "Status", "Balance due"},0) {
        @Override public boolean isCellEditable(int row,int column) { return false; }
    };
    private final JTable table = new JTable(model) {
        @Override public Component prepareRenderer(javax.swing.table.TableCellRenderer renderer,int row,int column) {
            Component component=super.prepareRenderer(renderer,row,column);
            component.setBackground(isRowSelected(row)?getSelectionBackground():new Color(245,238,249));
            component.setForeground(isRowSelected(row)?getSelectionForeground():DeckersPalette.PURPLE);
            return component;
        }
    };
    private final JTextArea details = new JTextArea();
    private final JLabel status = new JLabel(" ");
    private final JButton deliver = new JButton("Record delivery");
    private final JButton production = new JButton("Update production");
    private final JButton files = new JButton("Order files");
    private final JButton register = new JButton("Register actions");
    private final JButton stock = new JButton("Stock sources");
    private final java.util.function.Predicate<String> permission;
    private final boolean canDeliver;
    private final boolean canUpdateProduction;
    private JsonObject opened;
    private int selectionToken;
    private int localStore;
    private services.ManagerApprovalService.OverrideContext remoteOverride;

    private services.ManagerApprovalService.OverrideContext overrideFor(JsonObject order) {
        String target = text(order,"originStoreId") + ":" + text(order,"orderId");
        if (remoteOverride == null || !target.equals(remoteOverride.target())) {
            closeOverride();
            remoteOverride = new services.ManagerApprovalService.OverrideContext("CUSTOM_ORDER", target);
        }
        return remoteOverride;
    }

    void closeOverride() {
        if (remoteOverride != null) remoteOverride.endInBackground();
    }

    CrossStoreOrdersPanel(boolean canDeliver,boolean canUpdateProduction,java.util.function.Predicate<String> permission) {
        super(new BorderLayout(8,8));
        this.canDeliver=canDeliver;
        this.canUpdateProduction=canUpdateProduction;
        this.permission=permission;
        var sorter=new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(26);
        table.getSelectionModel().addListSelectionListener(event -> {
            if(!event.getValueIsAdjusting()) openSelected();
        });
        JTextField search=new JTextField();
        search.getAccessibleContext().setAccessibleName("Search cross-store orders");
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent event) { filter(); }
            public void removeUpdate(javax.swing.event.DocumentEvent event) { filter(); }
            public void changedUpdate(javax.swing.event.DocumentEvent event) { filter(); }
            private void filter() {
                sorter.setRowFilter(RowFilter.regexFilter("(?i)"+Pattern.quote(search.getText().trim())));
            }
        });
        search.addActionListener(event->{
            if(table.getRowCount()==1)table.setRowSelectionInterval(0,0);
        });
        JButton reload=new JButton("Refresh");
        reload.addActionListener(event->refresh());
        JPanel top=new JPanel(new BorderLayout(8,0));
        top.add(new JLabel("Search"),BorderLayout.WEST);
        top.add(search);
        top.add(reload,BorderLayout.EAST);
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        JSplitPane split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,new JScrollPane(table),new JScrollPane(details));
        split.setResizeWeight(.6);
        JPanel bottom=new JPanel(new BorderLayout(8,0));
        bottom.add(status);
        deliver.setEnabled(false);
        deliver.setVisible(canDeliver);
        deliver.addActionListener(event->updateLines(false));
        production.setEnabled(false);
        production.setVisible(canUpdateProduction);
        production.addActionListener(event->updateLines(true));
        files.setEnabled(false);
        files.addActionListener(event->openFile());
        JPanel actions=new JPanel();
        actions.add(files);
        register.setEnabled(false);
        register.addActionListener(event->{
            int row=table.getSelectedRow();
            if (opened != null && row >= 0) {
                var order = orders.get(table.convertRowIndexToModel(row));
                CrossStoreOrderRegisterDialog.show(SwingUtilities.getWindowAncestor(this),order,opened,
                        this.permission,this::openSelected,overrideFor(order));
            }
        });
        actions.add(register);
        JButton endOverride = new JButton("End Override");
        endOverride.addActionListener(event -> {
            if (remoteOverride == null || remoteOverride.id() == null) {
                status.setText("No override code is attached.");
                return;
            }
            var context = remoteOverride;
            UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this),"custom-orders.cross-store-override-end",()->{
                context.end();
                return Boolean.TRUE;
            },ignored->status.setText("Override ended."),failure->status.setText(failure.getMessage()));
        });
        actions.add(endOverride);
        stock.setEnabled(false);
        stock.addActionListener(event->{
            int row=table.getSelectedRow();
            if(row>=0){
                var order=orders.get(table.convertRowIndexToModel(row));
                assign(SwingUtilities.getWindowAncestor(this),order.get("orderId").getAsLong(),
                        order.get("originStoreId").getAsInt(),this::openSelected);
            }
        });
        actions.add(stock);
        actions.add(production);
        actions.add(deliver);
        bottom.add(actions,BorderLayout.EAST);
        add(top,BorderLayout.NORTH);
        add(split);
        add(bottom,BorderLayout.SOUTH);
        setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
    }

    void refresh() {
        status.setText("Loading cross-store orders…");
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this),"custom-orders.cross-store-list",()->LanApiClient.crossStoreOrder(request("LIST")),
                response->{
                    localStore=response.get("localStoreId").getAsInt();
                    table.clearSelection();
                    model.setRowCount(0);
                    orders.clear();
                    for(JsonElement item:response.getAsJsonArray("orders")) {
                        JsonObject order=item.getAsJsonObject();
                        orders.add(order);
                        model.addRow(new Object[]{text(order,"orderNumber"),text(order,"customer"),text(order,"originStore"),
                                text(order,"assignedStore"),text(order,"status")+(flag(order,"stale")?" · Last synced":""),
                                text(order,"balance")});
                    }
                    status.setText(orders.size()+" cross-store orders");
                }, failure->status.setText(failure.getMessage()));
    }

    private void openSelected() {
        int token=++selectionToken;
        int selection=table.getSelectedRow();
        deliver.setEnabled(false);
        production.setEnabled(false);
        register.setEnabled(false);
        stock.setEnabled(false);
        files.setEnabled(false);
        opened=null;
        details.setText("");
        if(selection<0) return;
        JsonObject row=orders.get(table.convertRowIndexToModel(selection));
        overrideFor(row);
        status.setText("Loading order…");
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this),"custom-orders.cross-store-details",()->LanApiClient.crossStoreOrder(forOrder("DETAILS",row)),
                result->{
                    if(token!=selectionToken)return;
                    opened=result;
                    details.setText(text(result,"originStore")+" → "+text(result,"assignedStore")+"\n\n"+text(result,"details"));
                    details.setCaretPosition(0);
                    status.setText(flag(result,"stale")?"The other store is offline. Showing the last synced details.":" ");
                    deliver.setEnabled(canDeliver&&!flag(result,"stale")&&!pendingLines(result).isEmpty());
                    production.setEnabled(canUpdateProduction&&!flag(result,"stale")&&!pendingLines(result).isEmpty());
                    files.setEnabled(!flag(result,"stale")&&!attachments(result).isEmpty());
                    var till=result.getAsJsonObject("localTill");
                    String state=text(till,"state");
                    boolean pending=List.of("QUEUED","POSTED").contains(state);
                    if(pending)status.setText("A register transaction is pending confirmation.");
                    if("REJECTED".equals(state))status.setText(text(till,"rejected"));
                    String stockState=text(result.getAsJsonObject("stockChange"),"state");
                    if("QUEUED".equals(stockState))status.setText("A stock change is pending confirmation.");
                    if("REJECTED".equals(stockState))status.setText(text(result.getAsJsonObject("stockChange"),"error"));
                    boolean usable=!flag(result,"stale")&&!pending&&!"QUEUED".equals(stockState);
                    register.setEnabled(row.get("originStoreId").getAsInt()!=localStore&&usable);
                    stock.setEnabled(usable&&(permission.test("MANAGE_CUSTOM_ORDERS")||permission.test("CUSTOM_ORDER_OVERRIDES")));
                }, failure->{if(token==selectionToken)status.setText(failure.getMessage());});
    }

    private record FileOption(String id,String name,boolean proof,String summary) {
        @Override public String toString() { return summary; }
    }

    private static List<FileOption> attachments(JsonObject result) {
        var options=new ArrayList<FileOption>();
        JsonObject data=result.getAsJsonObject("orderDetails");
        for(var item:data.getAsJsonArray("files")) {
            var file=item.getAsJsonObject();
            String name=text(file,"filename");
            options.add(new FileOption(text(file,"file_id"),name,false,name));
        }
        for(var item:data.getAsJsonArray("proofs")) {
            var proof=item.getAsJsonObject();
            String name=text(proof,"filename");
            options.add(new FileOption(text(proof,"proof_id"),name,true,
                    name+" · Proof "+text(proof,"revision")+" · "+text(proof,"status")));
        }
        return options;
    }

    private void openFile() {
        if(opened==null||table.getSelectedRow()<0)return;
        var options=attachments(opened);
        var choice=(FileOption)JOptionPane.showInputDialog(this,"Select an attachment or proof","Order files",
                JOptionPane.PLAIN_MESSAGE,null,options.toArray(),null);
        if(choice==null)return;
        JsonObject order=orders.get(table.convertRowIndexToModel(table.getSelectedRow()));
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this),"custom-orders.cross-store-file",()->{
            var path=CustomOrderMediaDialog.download(choice.name(),offset->{
                JsonObject request=forOrder("FILE",order);
                request.addProperty("fileId",choice.id());
                request.addProperty("proof",choice.proof());
                request.addProperty("offset",offset);
                request.addProperty("length",524288);
                return LanApiClient.crossStoreOrder(request);
            });
            java.awt.Desktop.getDesktop().open(path.toFile());
            return path;
        },result->status.setText("File opened."),failure->status.setText(failure.getMessage()));
    }

    private void updateLines(boolean updateProduction) {
        if(opened==null||table.getSelectedRow()<0)return;
        JsonObject row=orders.get(table.convertRowIndexToModel(table.getSelectedRow()));
        JsonArray ids=new JsonArray();
        JPanel choices=new JPanel();
        choices.setLayout(new BoxLayout(choices,BoxLayout.Y_AXIS));
        var lines=pendingLines(opened);
        var checks=new ArrayList<JCheckBox>();
        for(JsonObject line:lines) {
            JCheckBox checkbox=new JCheckBox(text(line,"item_name")+" "+text(line,"variant_name"));
            choices.add(checkbox);
            checks.add(checkbox);
        }
        JScrollPane scroll=new JScrollPane(choices);
        scroll.setPreferredSize(new java.awt.Dimension(410,Math.min(320,40+26*lines.size())));
        JComboBox<String> stages=new JComboBox<>(services.CustomOrderProductionStages.CODES.stream()
                .map(services.CustomOrderProductionStages::label).toArray(String[]::new));
        Object prompt=updateProduction?new Object[]{"Production stage",stages,"Select items",scroll}:scroll;
        if(JOptionPane.showConfirmDialog(this,prompt,updateProduction?"Update production":"Select the items delivered",
                JOptionPane.OK_CANCEL_OPTION)
                !=JOptionPane.OK_OPTION)return;
        JsonObject expected=new JsonObject();
        for(int i=0;i<lines.size();i++)if(checks.get(i).isSelected()){
            var line=lines.get(i);
            var id=line.get("custom_order_line_id");
            ids.add(id);
            String stage=text(line,"production_status");
            expected.addProperty(id.getAsString(),stage.isBlank()?"NOT_STARTED":stage);
        }
        if(ids.isEmpty())return;
        JsonObject request=forOrder(updateProduction?"PRODUCTION":"DELIVER",row);
        if(updateProduction){
            request.addProperty("status",services.CustomOrderProductionStages.CODES.get(stages.getSelectedIndex()));
            request.add("expectedStages",expected);
        }
        request.add("lineIds",ids);
        JButton button=updateProduction?production:deliver;
        button.setEnabled(false);
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this),"custom-orders.cross-store-change",()->LanApiClient.crossStoreOrder(request),
                result->openSelected(),failure->{status.setText(failure.getMessage());button.setEnabled(true);});
    }

    private static List<JsonObject> pendingLines(JsonObject data) {
        List<JsonObject> lines=new ArrayList<>();
        JsonObject order=data.getAsJsonObject("orderDetails");
        if(order==null||List.of("CANCELLED","DELIVERED").contains(text(order.getAsJsonObject("summary"),"status")))return lines;
        for(JsonElement value:order.getAsJsonArray("lines")) {
            JsonObject item=value.getAsJsonObject();
            if(!"DELIVERED".equals(text(item,"delivery_status"))&&!"FULL".equals(text(item,"return_status")))lines.add(item);
        }
        return lines;
    }

    static void assign(java.awt.Window parent,long order,Runnable saved) {
        assign(parent,order,null,saved);
    }

    private static void assign(java.awt.Window parent,long order,Integer originStore,Runnable saved) {
        JsonObject options=request("OPTIONS");
        options.addProperty("orderId",order);
        if(originStore!=null)options.addProperty("originStoreId",originStore);
        UiTaskRunner.submit(parent,"custom-orders.cross-store-options",()->LanApiClient.crossStoreOrder(options),
                result->{
                    var pending=result.getAsJsonObject("stockChange");
                    if("QUEUED".equals(text(pending,"state"))){
                        JOptionPane.showMessageDialog(parent,"Waiting for the other store to confirm the stock change.");
                        return;
                    }
                    if("REJECTED".equals(text(pending,"state")))
                        JOptionPane.showMessageDialog(parent,text(pending,"error"),"Stock assignment",JOptionPane.WARNING_MESSAGE);
                    record Store(int id,String name) { @Override public String toString() { return name; } }
                    JComboBox<Store> choices=new JComboBox<>();
                    int origin=result.get("originStoreId").getAsInt();
                    var original=new Store(origin,text(result,"originStore"));
                    if(!result.get("assignedStoreId").isJsonNull()){
                        choices.addItem(new Store(result.get("assignedStoreId").getAsInt(),text(result,"assignedStore")));
                        choices.setEnabled(false);
                    }else{
                        for(JsonElement item:result.getAsJsonArray("stores")) {
                            JsonObject store=item.getAsJsonObject();
                            choices.addItem(new Store(store.get("locationId").getAsInt(),text(store,"name")));
                        }
                    }
                    if(choices.getItemCount()==0) {
                        JOptionPane.showMessageDialog(parent,"No connected stores are available.");
                        return;
                    }
                    record Selection(JsonObject line,JComboBox<Store> field){}
                    var selections=new ArrayList<Selection>();
                    JPanel lines=new JPanel();
                    lines.setLayout(new BoxLayout(lines,BoxLayout.Y_AXIS));
                    for(var item:result.getAsJsonArray("stockLines")){
                        var line=item.getAsJsonObject();
                        JPanel row=new JPanel(new BorderLayout(8,0));
                        row.add(new JLabel(text(line,"name")+" "+text(line,"variant")),BorderLayout.WEST);
                        if(flag(line,"usesStock")){
                            var field=new JComboBox<Store>();
                            field.setEnabled(flag(line,"canChange"));
                            row.add(field,BorderLayout.EAST);
                            selections.add(new Selection(line,field));
                        }else row.add(new JLabel("No store stock"),BorderLayout.EAST);
                        lines.add(row);
                    }
                    Runnable fill=()->{
                        Store assigned=(Store)choices.getSelectedItem();
                        for(var selection:selections){
                            selection.field.removeAllItems();
                            selection.field.addItem(original);selection.field.addItem(assigned);
                            selection.field.setSelectedIndex(selection.line.get("sourceStoreId").getAsInt()==assigned.id?1:0);
                        }
                    };
                    choices.addActionListener(event->fill.run());fill.run();
                    JScrollPane scroll=new JScrollPane(lines);
                    scroll.setPreferredSize(new java.awt.Dimension(510,Math.min(340,40+28*lines.getComponentCount())));
                    Object[] controls={"Assigned store",choices,"Inventory store for each item",scroll};
                    if(JOptionPane.showConfirmDialog(parent,controls,"Assign to another store",JOptionPane.OK_CANCEL_OPTION)
                            !=JOptionPane.OK_OPTION)return;
                    JsonObject request=request("ASSIGN");
                    request.addProperty("orderId",order);
                    request.addProperty("originStoreId",origin);
                    request.addProperty("assignedStoreId",((Store)choices.getSelectedItem()).id());
                    var sources=new JsonObject();
                    for(var selection:selections)if(selection.field.isEnabled())
                        sources.addProperty(selection.line.get("id").getAsString(),((Store)selection.field.getSelectedItem()).id());
                    request.add("stockSources",sources);
                    UiTaskRunner.submit(parent,"custom-orders.cross-store-assign",()->LanApiClient.crossStoreOrder(request),
                            response->{
                                if("QUEUED".equals(text(response,"state")))
                                    JOptionPane.showMessageDialog(parent,"Waiting for the other store to confirm stock. Check the order again.");
                                saved.run();
                            },failure->JOptionPane.showMessageDialog(parent,failure.getMessage()));
                },failure->JOptionPane.showMessageDialog(parent,failure.getMessage()));
    }

    private static JsonObject request(String operation) {
        JsonObject request=new JsonObject();
        request.addProperty("operation",operation);
        return request;
    }

    private static JsonObject forOrder(String operation,JsonObject order) {
        JsonObject request=request(operation);
        request.add("originStoreId",order.get("originStoreId"));
        request.add("orderId",order.get("orderId"));
        return request;
    }

    private static boolean flag(JsonObject value,String key) {
        return value.has(key)&&!value.get(key).isJsonNull()&&value.get(key).getAsBoolean();
    }

    private static String text(JsonObject value,String key) {
        return value==null||!value.has(key)||value.get(key).isJsonNull()?"":value.get(key).getAsString();
    }
}

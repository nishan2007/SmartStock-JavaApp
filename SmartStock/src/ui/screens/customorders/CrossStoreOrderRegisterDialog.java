package ui.screens.customorders;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import services.LanApiClient;
import services.ManagerApprovalService;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import java.awt.Window;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

final class CrossStoreOrderRegisterDialog {
    private CrossStoreOrderRegisterDialog() {}

    private record Action(String code,String label) {
        @Override public String toString(){return label;}
    }
    private record Row(JsonObject data,String label) {
        @Override public String toString(){return label;}
    }

    static void show(Window owner,JsonObject order,JsonObject detail,Predicate<String> permission,Runnable refresh,
                     ManagerApprovalService.OverrideContext remoteOverride) {
        var data=detail.getAsJsonObject("orderDetails");
        var header=data.getAsJsonObject("summary");
        var options=new ArrayList<Action>();
        boolean cancelled="CANCELLED".equals(text(header,"status"));
        boolean delivered="DELIVERED".equals(text(header,"status"));
        boolean pending="PENDING".equals(text(header,"pricing_state"));
        boolean override=permission.test("CUSTOM_ORDER_OVERRIDES");
        boolean manage=permission.test("MANAGE_CUSTOM_ORDERS")||override;
        boolean refund=permission.test("CUSTOM_ORDER_LINE_RETURNS")||permission.test("CUSTOM_ORDER_REFUNDS")||override;
        if(!cancelled&&(manage||permission.test("CUSTOM_ORDER_PAYMENTS")||permission.test("CREATE_CUSTOM_ORDER")))
            options.add(new Action("PAYMENT","Take payment"));
        if(!cancelled&&permission.test("REVERSE_CUSTOM_ORDER_PAYMENTS"))
            options.add(new Action("REVERSE_PAYMENT","Reverse a received payment"));
        if(!cancelled&&refund){
            if(pending)options.add(new Action("DEPOSIT_REFUND","Refund deposit"));
            else{
                options.add(new Action("LINE_RETURN","Return or refund an item"));
                if(money(header,"balance_due").signum()<0)options.add(new Action("OVERPAYMENT_REFUND","Refund overpayment"));
            }
        }
        if(!cancelled&&!delivered&&override)options.add(new Action("CANCEL_ORDER","Cancel order"));
        if(!cancelled&&!delivered&&manage)options.add(new Action("EDIT_DETAILS","Edit due date and notes"));
        if(!cancelled&&!delivered&&manage)options.add(new Action("EDIT_ITEMS","Edit order items"));
        if(!cancelled&&pending&&permission.test("MANAGE_CUSTOM_ORDERS"))
            options.add(new Action("FINALIZE_PRICE","Finalize price"));
        if(options.isEmpty()){
            JOptionPane.showMessageDialog(owner,"No register actions are available for this order.");
            return;
        }
        var action=(Action)JOptionPane.showInputDialog(owner,"Select an action",text(header,"order_number"),
                JOptionPane.PLAIN_MESSAGE,null,options.toArray(),options.get(0));
        if(action==null)return;
        JsonObject request=new JsonObject();
        request.addProperty("operation","TILL");
        request.addProperty("operationId",UUID.randomUUID().toString());
        request.add("originStoreId",order.get("originStoreId"));
        request.add("orderId",order.get("orderId"));
        request.addProperty("action",action.code);
        if("EDIT_ITEMS".equals(action.code)){
            var edit=request.deepCopy();edit.addProperty("operation","AMENDMENT");
            UiTaskRunner.submit(owner,"custom-orders.cross-store-amendment",()->LanApiClient.crossStoreOrder(edit),
                    draft->{if(itemForm(owner,request,draft))submit(owner,request,refresh,remoteOverride);},
                    error->JOptionPane.showMessageDialog(owner,error.getMessage()));
            return;
        }
        if("FINALIZE_PRICE".equals(action.code)){
            var pricing=new JsonObject();
            pricing.addProperty("operation","PRICING");
            pricing.add("orderId",request.get("orderId"));pricing.add("originStoreId",request.get("originStoreId"));
            UiTaskRunner.submit(owner,"custom-orders.cross-store-pricing",()->LanApiClient.crossStoreOrder(pricing),result->{
                var details=services.LanJson.create().fromJson(result,services.CustomOrderPricingService.PricingDetails.class);
                JsonObject changes=CustomOrderPricingDialog.prompt(owner,order.get("orderId").getAsLong(),details,true);
                if(changes==null)return;
                for(String key:List.of("lines","authorization","orderNotes","originalOrderNotes"))request.add(key,changes.get(key));
                submit(owner,request,refresh,remoteOverride);
            },error->JOptionPane.showMessageDialog(owner,error.getMessage()));
            return;
        }
        try{
            if(!form(owner,action,request,data))return;
        }catch(IllegalArgumentException invalid){
            JOptionPane.showMessageDialog(owner,invalid.getMessage(),action.label,JOptionPane.ERROR_MESSAGE);
            return;
        }
        submit(owner,request,refresh,remoteOverride);
    }

    private static boolean itemForm(Window owner,JsonObject request,JsonObject draft){
        var choices=new ArrayList<Row>();
        for(var value:draft.getAsJsonArray("lines")){
            var line=value.getAsJsonObject();
            if(!line.get("editable").getAsBoolean())continue;
            var item=line.getAsJsonObject("request");
            choices.add(new Row(line,text(item,"itemName")+" "+text(item,"variantName")));
        }
        if(choices.isEmpty()){
            JOptionPane.showMessageDialog(owner,"No items can be edited at their current production stage.");
            return false;
        }
        var items=new JComboBox<>(choices.toArray(Row[]::new));
        var modes=new JComboBox<>(new Action[]{new Action("UPDATE","Change item instructions"),
                new Action("ADD_UNIT","Add another unit"),new Action("REMOVE","Remove item")});
        var instructions=new JTextArea(4,32);
        Runnable load=()->instructions.setText(text(((Row)items.getSelectedItem()).data.getAsJsonObject("request"),"orderInstructions"));
        items.addActionListener(event->load.run());load.run();
        modes.addActionListener(event->instructions.setEnabled(!"REMOVE".equals(((Action)modes.getSelectedItem()).code)));
        var reason=new JTextField(28);
        if(JOptionPane.showConfirmDialog(owner,new Object[]{"Item",items,"Change",modes,"Instructions",
                new JScrollPane(instructions),"Reason",reason},"Edit order items",JOptionPane.OK_CANCEL_OPTION)
                !=JOptionPane.OK_OPTION)return false;
        if(reason.getText().isBlank()){
            JOptionPane.showMessageDialog(owner,"Enter a reason for the change.");
            return false;
        }
        var selected=((Row)items.getSelectedItem()).data;
        var edit=new JsonObject();
        edit.add("id",selected.get("id"));edit.add("version",selected.get("version"));
        String mode=((Action)modes.getSelectedItem()).code;
        edit.addProperty("mode",mode);edit.addProperty("instructions",instructions.getText());
        request.add("lineEdit",edit);request.add("version",draft.get("version"));
        request.addProperty("reason",reason.getText());
        if("ADD_UNIT".equals(mode)&&draft.get("requiresAuthorization").getAsBoolean()&&!draft.get("pending").getAsBoolean()){
            var authorization=ui.helpers.CustomerChargeAuthorizationDialog.capture(owner,text(draft,"customerName"));
            if(authorization==null)return false;
            request.add("authorization",services.LanJson.create().toJsonTree(authorization));
        }
        return true;
    }

    private static boolean form(Window owner,Action action,JsonObject request,JsonObject data){
        var header=data.getAsJsonObject("summary");
        if("EDIT_DETAILS".equals(action.code)){
            String oldDate=text(header,"due_date"),oldNotes=text(header,"order_notes");
            JTextField date=new JTextField(oldDate,18),reason=new JTextField(28);
            JTextArea notes=new JTextArea(oldNotes,5,34);
            if(JOptionPane.showConfirmDialog(owner,new Object[]{"Due date (YYYY-MM-DD)",date,"Order notes",
                    new JScrollPane(notes),"Reason for change",reason},action.label,JOptionPane.OK_CANCEL_OPTION)
                    !=JOptionPane.OK_OPTION)return false;
            String value=date.getText().trim();
            try{request.addProperty("dueDate",value.isBlank()?"":java.time.LocalDate.parse(value).toString());}
            catch(java.time.DateTimeException invalid){throw new IllegalArgumentException("Enter the due date as YYYY-MM-DD.");}
            request.addProperty("expectedDueDate",oldDate);request.addProperty("expectedNotes",oldNotes);
            request.addProperty("notes",notes.getText());request.addProperty("reason",reason.getText().trim());
            return true;
        }
        var controls=new ArrayList<Object>();
        boolean reverse="REVERSE_PAYMENT".equals(action.code);
        boolean lineReturn="LINE_RETURN".equals(action.code);
        boolean cancel="CANCEL_ORDER".equals(action.code);
        boolean payment="PAYMENT".equals(action.code);
        List<Row> eligible=new ArrayList<>();
        if(reverse){
            for(var entry:data.getAsJsonArray("payments")){
                var row=entry.getAsJsonObject();
                if(!"PAYMENT".equals(text(row,"payment_action"))||"true".equals(text(row,"reversed"))
                        ||!text(row,"voided_at").isBlank())continue;
                eligible.add(new Row(row,text(row,"payment_method")+" · "+text(row,"payment_amount")+" · "+text(row,"created_at")));
            }
        }else if(lineReturn||cancel){
            for(var entry:data.getAsJsonArray("lines")){
                var row=entry.getAsJsonObject();
                if("FULL".equals(text(row,"return_status")))continue;
                eligible.add(new Row(row,text(row,"item_name")+" "+text(row,"variant_name")+" · "+remaining(row)));
            }
        }
        if((reverse||lineReturn)&&eligible.isEmpty())throw new IllegalArgumentException("There are no eligible payments or items.");
        var rows=new JComboBox<>(eligible.toArray(Row[]::new));
        if(reverse||lineReturn){controls.add(reverse?"Payment to reverse":"Item to return");controls.add(rows);}
        var amount=new JTextField(18);
        if(!reverse&&!cancel){
            if(payment&&money(header,"balance_due").signum()>0)amount.setText(money(header,"balance_due").toPlainString());
            if(lineReturn&&!eligible.isEmpty()){
                amount.setText(remaining(eligible.get(0).data).toPlainString());
                rows.addActionListener(event->amount.setText(remaining(((Row)rows.getSelectedItem()).data).toPlainString()));
            }
            controls.add("Amount");controls.add(amount);
        }
        var method=new JComboBox<>(new String[]{"CASH","CARD","CHEQUE","MMG"});
        if(!reverse){controls.add(payment?"Payment method":"Refund method");controls.add(method);}
        var reference=new JTextField(20);
        controls.add("Reference");controls.add(reference);
        var reason=new JTextField(28);
        if(!payment){controls.add("Reason");controls.add(reason);}
        var restock=new JComboBox<>(new String[]{"NO_RESTOCK","RESTOCK","DAMAGED","CUSTOMER_KEPT","WASTE"});
        if(lineReturn||cancel){
            controls.add("Stock action (restock only when items are back at their stock source)");
            controls.add(restock);
        }
        if(JOptionPane.showConfirmDialog(owner,controls.toArray(),action.label,JOptionPane.OK_CANCEL_OPTION)
                !=JOptionPane.OK_OPTION)return false;
        if(!payment&&reason.getText().isBlank())throw new IllegalArgumentException("Enter a reason.");
        request.addProperty("reference",reference.getText().trim());
        request.addProperty("reason",reason.getText().trim());
        if(reverse){
            request.add("paymentId",((Row)rows.getSelectedItem()).data.get("custom_order_payment_id"));
            return true;
        }
        request.addProperty("method",(String)method.getSelectedItem());
        if(lineReturn||cancel){
            var returns=new JsonArray();
            var chosen=cancel?eligible:List.of((Row)rows.getSelectedItem());
            for(var line:chosen){
                BigDecimal rest=remaining(line.data);
                BigDecimal value=cancel?rest:CustomOrders.parseOrderPaymentAmount(amount.getText());
                JsonObject entry=new JsonObject();
                entry.add("lineId",line.data.get("custom_order_line_id"));
                entry.addProperty("amount",value);
                entry.addProperty("partial",value.compareTo(rest)<0);
                entry.addProperty("restockAction",(String)restock.getSelectedItem());
                returns.add(entry);
            }
            request.add("returns",returns);
        }else request.addProperty("amount",CustomOrders.parseOrderPaymentAmount(amount.getText()));
        return true;
    }

    private static void submit(Window owner,JsonObject request,Runnable refresh,
                               ManagerApprovalService.OverrideContext remoteOverride){
        UiTaskRunner.submit(owner,"custom-orders.cross-store-register",()->LanApiClient.crossStoreOrder(request),
                result->{
                    String state=text(result,"state");
                    String message=switch(state){
                        case "COMPLETE" -> "Order updated. Any payment or refund is recorded at this register.";
                        case "REJECTED" -> text(result,"rejected");
                        default -> "The transaction is pending confirmation. Reopen the order to check the result before repeating it.";
                    };
                    JOptionPane.showMessageDialog(owner,message);
                    refresh.run();
                },
                error->{
                    if(error instanceof LanApiClient.LanApiException api&&"APPROVAL_REQUIRED".equals(api.code())){
                        var approval=ManagerApprovalService.requestApproval(owner,remoteOverride,"CUSTOM_ORDER_REFUND_APPROVAL",
                                "Custom Order Refund Approval","Reason for custom order refund approval:");
                        if(approval==null)return;
                        request.addProperty("approvalToken",approval.lanApprovalToken());
                        request.addProperty("approvalReason",approval.reason());
                        submit(owner,request,refresh,remoteOverride);
                    }else{
                        JOptionPane.showMessageDialog(owner,error.getMessage(),"Order transaction",JOptionPane.ERROR_MESSAGE);
                        refresh.run();
                    }
                });
    }

    private static BigDecimal remaining(JsonObject line){
        return money(line,"line_total").subtract(money(line,"returned_amount")).max(BigDecimal.ZERO);
    }

    private static BigDecimal money(JsonObject row,String key){
        return row.has(key)&&!row.get(key).isJsonNull()?row.get(key).getAsBigDecimal():BigDecimal.ZERO;
    }

    private static String text(JsonObject row,String key){
        return row==null||!row.has(key)||row.get(key).isJsonNull()?"":row.get(key).getAsString();
    }
}

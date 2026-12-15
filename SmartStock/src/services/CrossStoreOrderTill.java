package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import models.CashDrawerContext;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Durable register requests and the corresponding once-only order mutations. */
final class CrossStoreOrderTill {
    static final String PENDING = "The order transaction is pending confirmation. Check the order again before taking or issuing the money.";
    private static final ThreadLocal<Posting> POSTING = new ThreadLocal<>();
    private static final List<String> ACTIONS = List.of("PAYMENT","REVERSE_PAYMENT","OVERPAYMENT_REFUND",
            "DEPOSIT_REFUND","LINE_RETURN","CANCEL_ORDER","SET_DUE_DATE","EDIT_DETAILS","EDIT_ITEMS","FINALIZE_PRICE");
    private static final List<String> FIELDS = List.of("action","orderId","amount","paymentId","method",
            "reason","reference","returns","dueDate","notes","expectedNotes","expectedDueDate","lines",
            "authorization","allowPriceOverride","allowDiscount","orderNotes","originalOrderNotes","lineEdit","version");

    private CrossStoreOrderTill() {}

    static Integer paymentStore() {
        Posting posting=POSTING.get();
        return posting==null?null:posting.store;
    }

    static boolean remoteCashAllowed() {
        return POSTING.get().cashAllowed;
    }

    static void recorded(BigDecimal amount,String method,String action,String reference) {
        Posting posting=POSTING.get();
        if(posting==null)return;
        if(posting.result.has("amount"))throw new IllegalStateException("The order operation generated multiple tender movements.");
        posting.result.addProperty("amount",amount);
        posting.result.addProperty("method",method);
        posting.result.addProperty("paymentAction",action);
        posting.result.addProperty("reference",reference);
    }

    static JsonObject queue(Connection c,int local,int origin,int actor,String name,UUID device,
                            UUID operation,JsonObject input)throws Exception {
        if(local==origin)throw CrossStoreOrders.rejected("Use this store's order payment screen.");
        String action=text(input,"action");
        if(!ACTIONS.contains(action))throw CrossStoreOrders.rejected("This order operation is unavailable.");
        long order=input.get("orderId").getAsLong();
        JsonObject request=new JsonObject();
        for(String field:FIELDS)if(input.has(field))request.add(field,input.get(field).deepCopy());
        // A retry reuses the original drawer and authenticated employee identity.
        try(var p=c.prepareStatement("""
                SELECT request::text,result::text,state FROM cross_store_order_till_requests
                WHERE operation_id=? AND origin_store_id=? AND order_id=? AND local_store_id=?
                """)) {
            p.setObject(1,operation);p.setInt(2,origin);p.setLong(3,order);p.setInt(4,local);
            try(var r=p.executeQuery()) {
                if(r.next()) {
                    var saved=json(r.getString(1));
                    for(String field:FIELDS)if(!("authorization".equals(field)&&!"QUEUED".equals(r.getString(3)))
                            &&!java.util.Objects.equals(saved.get(field),request.get(field)))
                        throw CrossStoreOrders.rejected("This operation ID was already used for a different request.");
                    if(!device.toString().equals(text(saved,"device")))
                        throw new SecurityException("The transaction belongs to another register.");
                    return reply(r.getString(2),r.getString(3));
                }
            }
        }
        try(var p=c.prepareStatement("SELECT auth_user_id FROM users WHERE user_id=? AND is_active")) {
            p.setInt(1,actor);
            try(var r=p.executeQuery()){
                if(!r.next()||r.getObject(1)==null)throw CrossStoreOrders.rejected("Sign in with a linked employee account.");
                request.addProperty("actor",r.getString(1));
            }
        }
        request.addProperty("operationId",operation.toString());
        request.addProperty("device",device.toString());
        Long drawer=List.of("SET_DUE_DATE","EDIT_DETAILS","EDIT_ITEMS","FINALIZE_PRICE").contains(action)?null:lockDrawer(c,local,device);
        if("CASH".equals(text(input,"method"))&&drawer==null)
            throw CrossStoreOrders.rejected("This register needs an active assigned cash drawer.");
        request.addProperty("cashAllowed",drawer!=null);
        try(var p=c.prepareStatement("""
                INSERT INTO cross_store_order_till_requests(operation_id,local_store_id,origin_store_id,order_id,
                    drawer_session_id,actor_name,request)
                VALUES(?,?,?,?,?,?,?::jsonb) ON CONFLICT DO NOTHING
                """)) {
            p.setObject(1,operation);p.setInt(2,local);p.setInt(3,origin);p.setLong(4,order);
            p.setObject(5,drawer);p.setString(6,name);p.setString(7,request.toString());
            if(p.executeUpdate()!=1)throw CrossStoreOrders.rejected(PENDING);
        }
        return reply(null,"QUEUED");
    }

    static Long lockDrawer(Connection c,int local,UUID device)throws SQLException {
        CashDrawerContext drawer=CashDrawerService.resolveDrawerForDevice(c,local,device.toString());
        if(!drawer.hasActiveSession())return null;
        try(var p=c.prepareStatement("""
                SELECT cash_drawer_session_id FROM cash_drawer_sessions
                WHERE cash_drawer_session_id=? AND location_id=? AND status='OPEN' FOR UPDATE
                """)) {
            p.setLong(1,drawer.sessionId());p.setInt(2,local);
            try(var r=p.executeQuery()){return r.next()?r.getLong(1):null;}
        }
    }

    static void requireDrawerSettled(Connection c,long drawer)throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT 1 FROM cross_store_order_till_requests WHERE drawer_session_id=? AND state='QUEUED'
                """)) {
            p.setLong(1,drawer);
            try(var r=p.executeQuery()){if(r.next())throw new SQLException(PENDING,"22023");}
        }
    }

    static JsonObject serve(Connection c,int origin,int actingStore,String route,JsonObject request)throws Exception {
        long order=request.get("orderId").getAsLong();
        UUID operation=UUID.fromString(text(request,"operationId"));
        CrossStoreOrders.requireShared(c,origin,actingStore,order,true);
        if("TILL_ACK".equals(route)){
            try(var p=c.prepareStatement("""
                    UPDATE cross_store_order_till_results SET acknowledged_at=COALESCE(acknowledged_at,now())
                    WHERE operation_id=? AND order_id=? AND acting_store_id=?
                    """)){
                p.setObject(1,operation);p.setLong(2,order);p.setInt(3,actingStore);
                if(p.executeUpdate()!=1)throw CrossStoreOrders.rejected("The order transaction was not found.");
            }
            return reply(null,"COMPLETE");
        }
        String hash=canonicalHash(request);
        try(var p=c.prepareStatement("""
                SELECT order_id,acting_store_id,request_sha256,result::text
                FROM cross_store_order_till_results WHERE operation_id=?
                """)){
            p.setObject(1,operation);
            try(var r=p.executeQuery()){
                if(r.next()){
                    if(r.getLong(1)!=order||r.getInt(2)!=actingStore||!hash.equals(r.getString(3)))
                        throw CrossStoreOrders.rejected("This operation ID was already used.");
                    return json(r.getString(4));
                }
            }
        }
        try(var p=c.prepareStatement("""
                SELECT 1 FROM cross_store_order_till_results WHERE order_id=? AND acknowledged_at IS NULL
                """)){
            p.setLong(1,order);
            try(var r=p.executeQuery()){if(r.next())throw CrossStoreOrderPeer.unavailable();}
        }
        JsonObject result=new JsonObject();
        var point=c.setSavepoint();
        POSTING.set(new Posting(actingStore,request.get("cashAllowed").getAsBoolean(),result));
        try {
            execute(c,origin,order,request);
        } catch(IllegalArgumentException invalid) {
            c.rollback(point);
            result=new JsonObject();
            result.addProperty("rejected",invalid.getMessage());
        } catch(SQLException e) {
            if(e.getSQLState()!=null&&!"22023".equals(e.getSQLState()))throw e;
            c.rollback(point);
            result=new JsonObject();
            result.addProperty("rejected",e.getMessage());
        } finally {
            POSTING.remove();
        }
        try(var p=c.prepareStatement("""
                INSERT INTO cross_store_order_till_results
                    (operation_id,order_id,acting_store_id,request_sha256,result,acknowledged_at)
                VALUES(?,?,?,?,?::jsonb,CASE WHEN ? THEN NULL ELSE now() END)
                """)){
            p.setObject(1,operation);p.setLong(2,order);p.setInt(3,actingStore);
            p.setString(4,hash);p.setString(5,result.toString());p.setBoolean(6,result.has("amount"));
            p.executeUpdate();
        }
        return result;
    }

    private static void execute(Connection c,int origin,long order,JsonObject request)throws SQLException {
        UUID auth=UUID.fromString(text(request,"actor"));
        int actor;
        String name;
        try(var p=c.prepareStatement("SELECT user_id,full_name FROM users WHERE auth_user_id=? AND is_active")){
            p.setObject(1,auth);
            try(var r=p.executeQuery()){
                if(!r.next())throw new SQLException("The employee account is unavailable at the original store.");
                actor=r.getInt(1);name=r.getString(2);
            }
        }
        String device=UUID.fromString(text(request,"device")).toString();
        String register="Cross-store register ("+paymentStore()+")";
        String method=text(request,"method"),reference=text(request,"reference"),reason=text(request,"reason");
        var amount=request.has("amount")?request.get("amount").getAsBigDecimal():null;
        if(amount!=null&&(amount.precision()>14||amount.scale()>2))
            throw new SQLException("Enter a valid currency amount.");
        switch(text(request,"action")){
            case "PAYMENT" -> LanCustomOrderWorkflowService.payment(c,order,amount,method,reference,
                    origin,actor,name,device,register);
            case "REVERSE_PAYMENT" -> LanCustomOrderWorkflowService.reversePayment(c,order,
                    request.get("paymentId").getAsLong(),reference,reason,origin,actor,name,device,register);
            case "OVERPAYMENT_REFUND" -> LanCustomOrderWorkflowService.refundOverpayment(c,order,amount,
                    method,reference,reason,origin,actor,name,device,register);
            case "DEPOSIT_REFUND" -> LanCustomOrderWorkflowService.refundPendingDeposit(c,order,amount,
                    method,reference,reason,origin,actor,name,device,register);
            case "SET_DUE_DATE" -> LanCustomOrderWorkflowService.setMissingDueDate(c,order,text(request,"dueDate"),
                    origin,actor,name,device,register);
            case "EDIT_DETAILS" -> editDetails(c,origin,order,request,actor,name,device,register);
            case "EDIT_ITEMS" -> editItems(c,origin,order,request,actor,name,device,register);
            case "FINALIZE_PRICE" -> finalizePrice(c,origin,order,request,actor,name,device,register);
            case "LINE_RETURN", "CANCEL_ORDER" -> {
                var lines=LanJson.create().fromJson(request.get("returns"),LanCustomOrderWorkflowService.ReturnRequest[].class);
                var returns=lines==null?List.<LanCustomOrderWorkflowService.ReturnRequest>of():List.of(lines);
                if("CANCEL_ORDER".equals(text(request,"action")))
                    LanCustomOrderWorkflowService.returnAndCancel(c,order,returns,method,reference,reason,origin,actor,name,device,register);
                else LanCustomOrderWorkflowService.lineReturn(c,order,returns,method,reference,reason,origin,actor,name,device,register);
            }
            default -> throw new SQLException("Invalid order operation.");
        }
    }

    private static void editItems(Connection c,int origin,long order,JsonObject request,int actor,String name,
                                  String device,String register)throws SQLException {
        var draft=CustomOrderAmendmentService.read(c,order,origin,true);
        var edit=request.getAsJsonObject("lineEdit");
        long id=edit.get("id").getAsLong();
        var item=draft.lines().stream().filter(line->line.id()==id).findFirst()
                .orElseThrow(()->new SQLException("The order item was removed."));
        if(!item.editable()||!item.version().equals(text(edit,"version")))
            throw new SQLException("The item changed or has entered production.");
        String mode=text(edit,"mode"),reason=text(request,"reason"),instructions=text(edit,"instructions");
        if(!List.of("UPDATE","ADD_UNIT","REMOVE").contains(mode)||reason.isBlank()||reason.length()>2000||instructions.length()>4000)
            throw new SQLException("Enter a valid item change and reason.");
        var selected="ADD_UNIT".equals(mode)?List.<CustomOrderAmendmentService.Selection>of():
                List.of(new CustomOrderAmendmentService.Selection(id,item.version()));
        var changes=new ArrayList<CustomOrderAmendmentService.Change>();
        if(!"REMOVE".equals(mode)){
            var saved=LanJson.create().toJsonTree(item.request()).getAsJsonObject();
            saved.addProperty("orderInstructions",instructions);
            var line=LanJson.create().fromJson(saved,ServerCustomOrderDataService.OrderLineRequest.class);
            changes.add(new CustomOrderAmendmentService.Change("ADD_UNIT".equals(mode)?null:id,line));
        }
        var scope=CustomOrderAmendmentService.validate(draft,text(request,"version"),selected,changes);
        var subtotal=changes.isEmpty()?BigDecimal.ZERO:utils.CurrencyFormatter.normalize(item.request().unitPrice());
        var authorization=LanJson.create().fromJson(request.get("authorization"),CustomerChargeAuthorizationService.Authorization.class);
        CustomOrderAmendmentService.save(c,order,origin,draft,scope,changes,subtotal,reason,null,authorization,actor,name,device,
                register,CustomOrderCredit::reject);
    }

    private static void editDetails(Connection c,int origin,long order,JsonObject request,int actor,String name,
                                    String device,String register)throws SQLException {
        var draft=CustomOrderAmendmentService.read(c,order,origin,true);
        if(!draft.notes().equals(text(request,"expectedNotes"))
                ||!java.util.Objects.toString(draft.dueDate(),"").equals(text(request,"expectedDueDate")))
            throw new SQLException("The order details changed. Reopen the order and try again.");
        String notes=text(request,"notes"),reason=text(request,"reason"),date=text(request,"dueDate");
        if(notes.length()>10000||reason.isBlank()||reason.length()>2000)throw new SQLException("Enter valid order details and a reason.");
        java.time.LocalDate when;
        try{when=date.isBlank()?null:java.time.LocalDate.parse(date);}
        catch(java.time.DateTimeException invalid){throw new SQLException("Enter a valid due date.");}
        CustomOrderAmendmentService.save(c,order,origin,draft,java.util.Map.of(),List.of(),BigDecimal.ZERO,
                reason,new CustomOrderAmendmentService.OrderDetails(when,notes),null,actor,name,device,register,
                CustomOrderCredit::reject);
    }

    private static void finalizePrice(Connection c,int origin,long order,JsonObject request,int actor,String name,
                                      String device,String register)throws SQLException {
        var old=CustomOrderPricingService.details(c,order,origin);
        var supplied=LanJson.create().fromJson(request.get("lines"),CustomOrderPricingService.PricingLine[].class);
        if(supplied==null||supplied.length!=old.lines().size())throw new SQLException("Price every saved order item.");
        var saved=new java.util.HashMap<Long,CustomOrderPricingService.Snapshot>();
        old.lines().forEach(line->saved.put(line.lineId(),line));
        var work=new ArrayList<CustomOrderPricingService.AuthorizedLine>();
        for(var line:supplied){
            var item=line==null?null:saved.remove(line.lineId());
            if(item==null||line.rate()==null)throw new SQLException("A saved item changed. Reopen the price dialog.");
            if(!java.util.Objects.equals(item.addons(),line.addons()))
                throw new SQLException("Make changes to print add-ons at the original store before finalizing.");
            boolean discount=line.discountPercent()!=null&&line.discountPercent().signum()>0;
            boolean override=item.configuredRate()!=null&&line.rate().compareTo(item.configuredRate())!=0;
            if(discount&&(!request.get("allowDiscount").getAsBoolean()||java.util.Objects.toString(line.discountReason(),"").isBlank()))
                throw new SQLException("A permitted employee and a reason are required for the discount.");
            if(override&&(!request.get("allowPriceOverride").getAsBoolean()||java.util.Objects.toString(line.priceOverrideReason(),"").isBlank()))
                throw new SQLException("A permitted employee and a reason are required for a price override.");
            var amount=CustomOrderPricingService.calculate(item,line,old.customerDiscountPercent(),old.roundToNearestTwenty());
            work.add(new CustomOrderPricingService.AuthorizedLine(item,line,amount,discount?actor:null,discount?name:null,
                    override?actor:null,override?name:null));
        }
        var authorization=LanJson.create().fromJson(request.get("authorization"),CustomerChargeAuthorizationService.Authorization.class);
        if(request.has("orderNotes"))CustomOrderPricingService.updatePendingNotes(c,order,origin,text(request,"originalOrderNotes"),
                text(request,"orderNotes"),actor,name,device,register);
        CustomOrderPricingService.finalizePrice(c,order,origin,old,work,authorization,actor,name,device,register);
    }

    static JsonObject process(Connection c,int local,UUID id)throws Exception {
        int origin;
        long order;
        String state;
        JsonObject result;
        try(var p=c.prepareStatement("""
                SELECT origin_store_id,order_id,state,request::text,result::text
                FROM cross_store_order_till_requests WHERE operation_id=? AND local_store_id=? FOR UPDATE
                """)){
            p.setObject(1,id);p.setInt(2,local);
            try(var r=p.executeQuery()){
                if(!r.next())throw CrossStoreOrders.rejected("The pending transaction was not found.");
                origin=r.getInt(1);order=r.getLong(2);state=r.getString(3);
                if("QUEUED".equals(state)){
                    result=CrossStoreOrderPeer.request(origin,"TILL",json(r.getString(4)));
                    state=result.has("rejected")?"REJECTED":result.has("amount")?"POSTED":"COMPLETE";
                    update(c,id,result,state);
                }else result=json(r.getString(5));
            }
        }
        c.commit();
        if("POSTED".equals(state)){
            var ack=new JsonObject();ack.addProperty("orderId",order);ack.addProperty("operationId",id.toString());
            CrossStoreOrderPeer.request(origin,"TILL_ACK",ack);
            state="COMPLETE";
            update(c,id,result,state);
            c.commit();
        }
        return reply(result.toString(),state);
    }

    static void reconcile(Connection c,int local)throws SQLException {
        var operations=new ArrayList<UUID>();
        try(var p=c.prepareStatement("""
                SELECT operation_id FROM cross_store_order_till_requests WHERE local_store_id=?
                AND state IN ('QUEUED','POSTED') ORDER BY created_at LIMIT 10
                """)){
            p.setInt(1,local);
            try(var r=p.executeQuery()){while(r.next())operations.add(r.getObject(1,UUID.class));}
        }
        c.setAutoCommit(false);
        try{
            for(UUID operation:operations)try{
                process(c,local,operation);
            }catch(Exception retry){
                c.rollback();
            }
        }finally{c.setAutoCommit(true);}
    }

    static JsonObject latest(Connection c,int local,int origin,long order)throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT state,result::text FROM cross_store_order_till_requests
                WHERE local_store_id=? AND origin_store_id=? AND order_id=? ORDER BY created_at DESC LIMIT 1
                """)){
            p.setInt(1,local);p.setInt(2,origin);p.setLong(3,order);
            try(var r=p.executeQuery()){return r.next()?reply(r.getString(2),r.getString(1)):new JsonObject();}
        }
    }

    static void update(Connection c,UUID id,JsonObject result,String state)throws SQLException {
        try(var p=c.prepareStatement("""
                UPDATE cross_store_order_till_requests SET state=?,result=?::jsonb,request=request-'authorization',
                    posted_at=CASE WHEN ?='POSTED' THEN COALESCE(posted_at,now()) ELSE posted_at END
                WHERE operation_id=?
                """)){
            p.setString(1,state);p.setString(2,result.toString());p.setString(3,state);p.setObject(4,id);p.executeUpdate();
        }
    }

    private static JsonObject reply(String result,String state){
        JsonObject reply=result==null?new JsonObject():json(result);
        reply.addProperty("state",state);
        return reply;
    }

    private static JsonObject json(String value){return JsonParser.parseString(value).getAsJsonObject();}
    private static String text(JsonObject request,String key){
        return !request.has(key)||request.get(key).isJsonNull()?"":request.get(key).getAsString();
    }
    private static String canonicalHash(JsonObject request){
        JsonObject sorted=new JsonObject();
        request.keySet().stream().sorted().forEach(key->sorted.add(key,request.get(key)));
        return LanSecurity.sha256(sorted.toString());
    }
    private record Posting(int store,boolean cashAllowed,JsonObject result){}
}

package services;

import utils.CurrencyFormatter;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import models.CashDrawerContext;

/** Server-owned custom-order lookup, detail, payment, return, production, and delivery workflows. */
public final class LanCustomOrderWorkflowService {
    private LanCustomOrderWorkflowService(){}
    // Read-only projection for older orders whose header still says READY or COMPLETED.
    // A credit limit alone is insufficient. The balance must already be on the account.
    static final String ORDERS_WITH_DELIVERY_STATUS = """
            (SELECT o.*,
                CASE WHEN o.status IN ('DELIVERED','CANCELLED') THEN o.status
                     WHEN o.pricing_state='FINAL'
                      AND (o.balance_due<=0 OR (o.customer_id IS NOT NULL AND o.payment_method='ACCOUNT'))
                      AND EXISTS (SELECT 1 FROM custom_order_lines l
                          WHERE l.custom_order_id=o.custom_order_id AND l.delivery_status='DELIVERED')
                      AND NOT EXISTS (SELECT 1 FROM custom_order_lines l
                          WHERE l.custom_order_id=o.custom_order_id
                            AND l.delivery_status IS DISTINCT FROM 'DELIVERED'
                            AND l.return_status IS DISTINCT FROM 'FULL')
                     THEN 'DELIVERED' ELSE o.status END AS display_status,
                COALESCE(o.delivered_at, (SELECT max(l.delivered_at) FROM custom_order_lines l
                    WHERE l.custom_order_id=o.custom_order_id AND l.delivery_status='DELIVERED')) AS display_delivered_at
             FROM custom_orders o)
            """;

    static java.time.LocalDate parseDueDate(String value)throws SQLException {
        try { return java.time.LocalDate.parse(value); }
        catch (java.time.format.DateTimeParseException | NullPointerException invalid) {
            throw new SQLException("Choose a valid due date in YYYY-MM-DD format.");
        }
    }

    public static void setMissingDueDate(Connection c,long orderId,String value,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        java.time.LocalDate date=parseDueDate(value);
        try(PreparedStatement ps=c.prepareStatement("UPDATE custom_orders SET due_date=?,updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=? AND location_id=? AND due_date IS NULL AND status NOT IN ('CANCELLED','DELIVERED')")) {
            ps.setDate(1,Date.valueOf(date));ps.setLong(2,orderId);ps.setInt(3,locationId);
            if(ps.executeUpdate()!=1)throw new SQLException("The order already has a due date or is no longer available. Refresh the order.");
        }
        audit(c,orderId,"DUE_DATE","due_date",null,date,"Due date set from Orders",actorId,actorName,deviceId,deviceName);
    }

    private static void rejectInvoiceBilledFinance(Connection c,long id,int location)throws SQLException{
        try(PreparedStatement ps=c.prepareStatement("SELECT invoice_billed FROM custom_orders WHERE custom_order_id=? AND location_id=?")){
            ps.setLong(1,id);ps.setInt(2,location);
            try(ResultSet rs=ps.executeQuery()){
                if(!rs.next())throw new SQLException("Order was not found for this store.");
                if(rs.getBoolean(1))throw new SQLException("This production order is billed through its linked invoice; record financial changes from Quotations & Invoices.");
            }
        }
    }

    public static List<OrderRow> currentAssignedOrders(Connection c,int locationId,int userId)throws SQLException {
        return orders(c,locationId,userId,"",500,true);
    }

    public static List<OrderRow> allOrders(Connection c,int locationId,String search)throws SQLException {
        return orders(c,locationId,null,search,Integer.MAX_VALUE,false,true);
    }

    public static List<OrderRow> lookupOrders(Connection c,int locationId,String search,int limit)throws SQLException {
        return orders(c,locationId,null,search,limit,search==null||search.isBlank());
    }
    public static List<OrderRow>orders(Connection c,int locationId,Integer assignedUser,String search,int limit)throws SQLException {
        return orders(c,locationId,assignedUser,search,limit,false);
    }
    private static List<OrderRow>orders(Connection c,int locationId,Integer assignedUser,String search,int limit,boolean currentOnly)throws SQLException{
        return orders(c,locationId,assignedUser,search,limit,currentOnly,false);
    }
    private static List<OrderRow>orders(Connection c,int locationId,Integer assignedUser,String search,int limit,boolean currentOnly,boolean chronological)throws SQLException{
        String q=search==null?"":search.trim(),p="%"+q+"%";List<OrderRow>out=new ArrayList<>();String sql="""
                SELECT custom_order_id,order_number,display_status,customer_name,COALESCE(customer_phone,''),due_date,total_amount,amount_paid,balance_due,
                       CASE WHEN invoice_billed THEN 'INVOICE' ELSE COALESCE(payment_method,'') END,COALESCE(payment_reference,''),CASE WHEN invoice_billed THEN 'BILLED ON INVOICE' ELSE COALESCE(payment_status,'') END,COALESCE(assigned_to_name,''),COALESCE(taken_by_name,''),created_at,pricing_state,
                       (SELECT string_agg(DISTINCT COALESCE(l.production_status,'NOT_STARTED'),',') FROM custom_order_lines l WHERE l.custom_order_id=custom_orders.custom_order_id AND COALESCE(l.return_status,'NONE')<>'FULL') AS production_states,
                       (SELECT string_agg(DISTINCT COALESCE(l.delivery_status,'PENDING'),',') FROM custom_order_lines l WHERE l.custom_order_id=custom_orders.custom_order_id AND COALESCE(l.return_status,'NONE')<>'FULL') AS delivery_states,assigned_to_user_id
                FROM %s custom_orders WHERE location_id=? AND order_type='CUSTOM' AND (? IS NULL OR assigned_to_user_id=?)
                  %s
                  AND (?='' OR order_number ILIKE ? OR customer_name ILIKE ? OR COALESCE(customer_phone,'') ILIKE ?)
                ORDER BY CASE WHEN ? IS NULL THEN 0 ELSE CASE display_status WHEN 'ASSIGNED' THEN 1 WHEN 'IN_PROGRESS' THEN 2 WHEN 'READY' THEN 3 WHEN 'COMPLETED' THEN 4 WHEN 'DELIVERED' THEN 5 WHEN 'CANCELLED' THEN 6 ELSE 7 END END,%s LIMIT ?
                """.formatted(ORDERS_WITH_DELIVERY_STATUS, currentOnly ? "AND status<>'CANCELLED' AND (display_status<>'DELIVERED' OR (COALESCE(balance_due,0)>0 AND COALESCE(payment_method,'')<>'ACCOUNT') OR COALESCE(balance_due,0)<0 OR pricing_state='PENDING')" : "", chronological ? "created_at DESC,custom_order_id DESC" : "due_date NULLS LAST,created_at DESC");try(PreparedStatement ps=c.prepareStatement(sql)){ps.setInt(1,locationId);if(assignedUser==null){ps.setNull(2,java.sql.Types.INTEGER);ps.setNull(3,java.sql.Types.INTEGER);ps.setNull(8,java.sql.Types.INTEGER);}else{ps.setInt(2,assignedUser);ps.setInt(3,assignedUser);ps.setInt(8,assignedUser);}ps.setString(4,q);ps.setString(5,p);ps.setString(6,p);ps.setString(7,p);ps.setInt(9,chronological ? Integer.MAX_VALUE : Math.max(1,Math.min(limit,500)));try(ResultSet rs=ps.executeQuery()){while(rs.next()){Date due=rs.getDate(6);Timestamp at=rs.getTimestamp(15);out.add(new OrderRow(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),due==null?null:due.toLocalDate(),money(rs.getBigDecimal(7)),money(rs.getBigDecimal(8)),money(rs.getBigDecimal(9)),rs.getString(10),rs.getString(11),rs.getString(12),rs.getString(13),rs.getString(14),at==null?0:at.getTime(),rs.getString(16),rs.getString(17),rs.getString(18),(Integer)rs.getObject(19)));}}}return out;
    }
    public static List<ReturnLine>returnLines(Connection c,long orderId,int locationId)throws SQLException{List<ReturnLine>out=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("""
            SELECT l.custom_order_line_id,l.item_name,CONCAT_WS(' / ',NULLIF(l.variant_name,''),CASE WHEN NULLIF(l.item_size,'') IS NULL THEN NULL ELSE 'Size: '||l.item_size END,CASE WHEN NULLIF(l.item_color,'') IS NULL THEN NULL ELSE 'Color: '||l.item_color END),COALESCE(l.line_total,l.unit_price,0),COALESCE(l.returned_amount,0),GREATEST(COALESCE(l.line_total,l.unit_price,0)-COALESCE(l.returned_amount,0),0)
            FROM custom_order_lines l JOIN custom_orders o ON o.custom_order_id=l.custom_order_id WHERE l.custom_order_id=? AND o.location_id=? AND GREATEST(COALESCE(l.line_total,l.unit_price,0)-COALESCE(l.returned_amount,0),0)>0 ORDER BY l.sort_order,l.custom_order_line_id
            """)){ps.setLong(1,orderId);ps.setInt(2,locationId);try(ResultSet rs=ps.executeQuery()){while(rs.next())out.add(new ReturnLine(rs.getLong(1),rs.getString(2),rs.getString(3),money(rs.getBigDecimal(4)),money(rs.getBigDecimal(5)),money(rs.getBigDecimal(6))));}}return out;}
    public static List<DeliveryLine>deliveryLines(Connection c,long orderId,int locationId)throws SQLException{List<DeliveryLine>out=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("""
            SELECT l.custom_order_line_id,l.item_name,CONCAT_WS(' / ',NULLIF(l.variant_name,''),CASE WHEN NULLIF(l.item_size,'') IS NULL THEN NULL ELSE 'Size: '||l.item_size END,CASE WHEN NULLIF(l.item_color,'') IS NULL THEN NULL ELSE 'Color: '||l.item_color END),COALESCE(l.delivery_status,'PENDING'),COALESCE(l.return_status,'NONE') FROM custom_order_lines l JOIN custom_orders o ON o.custom_order_id=l.custom_order_id WHERE l.custom_order_id=? AND o.location_id=? AND COALESCE(l.delivery_status,'PENDING')<>'DELIVERED' AND COALESCE(l.return_status,'NONE')<>'FULL' ORDER BY l.sort_order,l.custom_order_line_id
            """)){ps.setLong(1,orderId);ps.setInt(2,locationId);try(ResultSet rs=ps.executeQuery()){while(rs.next())out.add(new DeliveryLine(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5)));}}return out;}
    public static List<ProductionLine>productionLines(Connection c,long orderId,int locationId)throws SQLException{List<ProductionLine>out=new ArrayList<>();try(PreparedStatement ps=c.prepareStatement("""
            SELECT l.custom_order_line_id,l.item_name,CONCAT_WS(' / ',NULLIF(l.variant_name,''),CASE WHEN NULLIF(l.item_size,'') IS NULL THEN NULL ELSE 'Size: '||l.item_size END,CASE WHEN NULLIF(l.item_color,'') IS NULL THEN NULL ELSE 'Color: '||l.item_color END),COALESCE(l.production_status,'NOT_STARTED'),COALESCE(l.delivery_status,'PENDING') FROM custom_order_lines l JOIN custom_orders o ON o.custom_order_id=l.custom_order_id WHERE l.custom_order_id=? AND o.location_id=? AND COALESCE(l.return_status,'NONE')<>'FULL' ORDER BY l.sort_order,l.custom_order_line_id
            """)){ps.setLong(1,orderId);ps.setInt(2,locationId);try(ResultSet rs=ps.executeQuery()){while(rs.next())out.add(new ProductionLine(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5)));}}return out;}
    public static String details(Connection c,long orderId,int locationId)throws SQLException{StringBuilder b=new StringBuilder();try(PreparedStatement ps=c.prepareStatement("""
            SELECT o.order_number,o.customer_name,COALESCE(o.customer_phone,''),o.display_status,o.due_date,COALESCE(o.assigned_to_name,'Unassigned'),COALESCE(o.payment_method,''),COALESCE(o.payment_status,''),COALESCE(o.payment_reference,''),o.total_amount,o.amount_paid,o.balance_due,COALESCE(o.order_notes,''),l.item_name,CONCAT_WS(' / ',NULLIF(l.variant_name,''),CASE WHEN NULLIF(l.item_size,'') IS NULL THEN NULL ELSE 'Size: '||l.item_size END,CASE WHEN NULLIF(l.item_color,'') IS NULL THEN NULL ELSE 'Color: '||l.item_color END),l.line_total,COALESCE(l.production_status,'NOT_STARTED'),COALESCE(l.delivery_status,'PENDING'),COALESCE(l.return_status,'NONE'),COALESCE(l.returned_amount,0),CONCAT_WS(E'\\n',NULLIF(l.customization_details,''),(SELECT string_agg(CONCAT_WS(' | ',a.print_material_name,NULLIF(a.print_size_name,''),NULLIF(a.print_description,''),CASE WHEN o.pricing_state='PENDING' THEN 'Price pending' ELSE 'Price: $'||a.print_charge::text END),E'\\n' ORDER BY a.sort_order,a.custom_order_line_print_addon_id) FROM custom_order_line_print_addons a WHERE a.custom_order_line_id=l.custom_order_line_id)),COALESCE(l.order_instructions,''),o.pricing_state
            FROM %s o LEFT JOIN custom_order_lines l ON l.custom_order_id=o.custom_order_id WHERE o.custom_order_id=? AND o.location_id=? ORDER BY l.sort_order,l.custom_order_line_id
            """.formatted(ORDERS_WITH_DELIVERY_STATUS))){ps.setLong(1,orderId);ps.setInt(2,locationId);try(ResultSet rs=ps.executeQuery()){boolean header=false;int n=1;while(rs.next()){if(!header){b.append(rs.getString(1)).append('\n').append(rs.getString(2)).append(" - ").append(rs.getString(3)).append('\n').append("Status: ").append(rs.getString(4)).append("\nDue: ").append(rs.getDate(5)==null?"":rs.getDate(5)).append("\nAssigned: ").append(rs.getString(6)).append("\nPayment: ").append(rs.getString(7)).append(rs.getString(8).isBlank()?"":" / "+rs.getString(8)).append(rs.getString(9).isBlank()?"":"\nPayment Reference: "+rs.getString(9)).append("\nTotal: ").append(("PENDING".equals(rs.getString(23))?"Price pending":fmt(rs.getBigDecimal(10)))).append("\nPaid: ").append(fmt(rs.getBigDecimal(11))).append("\nBalance Due: ").append(("PENDING".equals(rs.getString(23))?"Price pending":fmt(rs.getBigDecimal(12))));if(!rs.getString(13).isBlank())b.append("\nNotes: ").append(rs.getString(13));b.append("\n\nItems\n");header=true;}if(rs.getString(14)!=null){b.append(n++).append(". ").append(rs.getString(14));if(!rs.getString(15).isBlank())b.append(" / ").append(rs.getString(15));b.append(" - ").append(("PENDING".equals(rs.getString(23))?"Price pending":fmt(rs.getBigDecimal(16)))).append(" [Production: ").append(rs.getString(17)).append("] [Delivery: ").append(rs.getString(18)).append("]");if(!"NONE".equals(rs.getString(19)))b.append(" [Return: ").append(rs.getString(19)).append(" ").append(fmt(rs.getBigDecimal(20))).append("]");b.append('\n');if(!rs.getString(21).isBlank())b.append(rs.getString(21)).append('\n');if(!rs.getString(22).isBlank())b.append("Notes: ").append(rs.getString(22)).append('\n');}}}}
        appendHistory(c,b,"Payments","SELECT p.created_at,COALESCE(p.payment_action,'PAYMENT'),p.payment_amount,CONCAT_WS(' / ',p.payment_method,l.name),COALESCE(p.payment_reference,''),COALESCE(p.taken_by_name,''),COALESCE(p.void_reason,'') FROM custom_order_payments p LEFT JOIN locations l ON l.location_id=p.payment_store_id WHERE p.custom_order_id=? ORDER BY p.created_at",orderId);
        appendHistory(c,b,"Line Returns","SELECT created_at,return_type,refund_amount,COALESCE(restock_action,''),COALESCE(item_name,''),COALESCE(created_by_name,''),COALESCE(reason,'') FROM custom_order_line_returns WHERE custom_order_id=? ORDER BY created_at",orderId);
        appendHistory(c,b,"Line Deliveries","SELECT d.delivered_at,'DELIVERED',0,CONCAT_WS(' / ',l.name,NULLIF(d.device_name,'')),COALESCE(d.item_name,''),COALESCE(d.delivered_by_name,''),COALESCE(d.delivery_notes,'') FROM custom_order_line_deliveries d LEFT JOIN locations l ON l.location_id=d.delivery_store_id WHERE d.custom_order_id=? ORDER BY d.delivered_at",orderId);
        appendHistory(c,b,"Production History","SELECT created_at,COALESCE(old_status,'')||' -> '||COALESCE(new_status,''),0,COALESCE(device_name,''),COALESCE(item_name,''),COALESCE(updated_by_name,''),COALESCE(notes,'') FROM custom_order_line_production_history WHERE custom_order_id=? ORDER BY created_at",orderId);
        appendAuthorization(c,b,orderId);
        appendHistory(c,b,"Audit History","SELECT created_at,action_type,0,COALESCE(field_name,''),COALESCE(old_value,'')||' -> '||COALESCE(new_value,''),COALESCE(user_name,''),COALESCE(reason,'') FROM custom_order_audit_log WHERE custom_order_id=? ORDER BY created_at DESC LIMIT 50",orderId);return b.toString();}
    private static void appendAuthorization(Connection c,StringBuilder b,long orderId)throws SQLException{CustomerChargeAuthorizationService.purgeExpired(c);try(PreparedStatement ps=c.prepareStatement("SELECT representative_name,CASE WHEN signature_png IS NOT NULL THEN 'Signature captured' WHEN signature_purged_at IS NOT NULL THEN 'Image expired' ELSE 'Unsigned: '||COALESCE(unsigned_reason,'') END,captured_at,COALESCE(captured_by_name,''),COALESCE(device_name,'') FROM customer_charge_authorizations WHERE document_type='CUSTOM_ORDER' AND document_id=?")){ps.setLong(1,orderId);try(ResultSet rs=ps.executeQuery()){if(rs.next())b.append("\nAccount Authorization\nRepresentative: ").append(rs.getString(1)).append("\nStatus: ").append(rs.getString(2)).append("\nCaptured: ").append(rs.getTimestamp(3)).append("\nCashier: ").append(rs.getString(4)).append(rs.getString(5).isBlank()?"":" / "+rs.getString(5)).append('\n');}}catch(SQLException e){if(!List.of("42P01","42703").contains(e.getSQLState()))throw e;}}
    private static void appendHistory(Connection c,StringBuilder b,String title,String sql,long id)throws SQLException{try(PreparedStatement ps=c.prepareStatement(sql)){ps.setLong(1,id);try(ResultSet rs=ps.executeQuery()){boolean h=false;while(rs.next()){if(!h){b.append('\n').append(title).append('\n');h=true;}b.append(rs.getTimestamp(1)).append(" - ").append(rs.getString(2));BigDecimal amount=rs.getBigDecimal(3);if(amount!=null&&amount.signum()!=0)b.append(" ").append(fmt(amount));for(int i=4;i<=7;i++){String value=rs.getString(i);if(value!=null&&!value.isBlank())b.append(i==4?" / ":i==5?" - ":i==6?" By: ":" Reason: ").append(value);}b.append('\n');}}}catch(SQLException e){if(!List.of("42P01","42703").contains(e.getSQLState()))throw e;}}

    /** Returns and cancellation are committed together by the server transaction. */
    public static void returnAndCancel(Connection c,long orderId,List<ReturnRequest> requests,String method,String reference,String reason,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        if(blank(reason))throw new SQLException("A cancellation reason is required.");
        OrderLock state=readOrderLock(c,orderId,locationId);
        if("CANCELLED".equals(state.status()))return;
        if("DELIVERED".equals(state.status()))throw new SQLException("Delivered orders must use the return workflow.");
        OrderFinancial cancellationFinance=lockFinancial(c,orderId,locationId);
        if(CustomOrderPricingService.pending(c,orderId,locationId)&&cancellationFinance.paid().signum()>0)throw new SQLException("Refund the pending-order deposit before cancelling.");
        List<ReturnLine> expected=cancellationLines(c,orderId,locationId);
        validateCancellationReturns(expected,requests);
        List<ReturnRequest> charged=new ArrayList<>();
        for(ReturnRequest request:requests) {
            if(request.amount().signum()>0){charged.add(request);continue;}
            try(PreparedStatement ps=c.prepareStatement("SELECT custom_item_id,custom_variant_id,item_name,variant_name FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=? FOR UPDATE")) {
                ps.setLong(1,orderId);ps.setLong(2,request.lineId());
                try(ResultSet rs=ps.executeQuery()) {
                    if(!rs.next())throw new SQLException("An order line was not found.");
                    Long item=nullableLong(rs,1);
                    if("RESTOCK".equals(request.restockAction()))CustomOrderInventoryService.restock(c,orderId,request.lineId(),locationId,actorId,actorName,deviceId,deviceName,reason);
                    if(item!=null&&"RESTOCK".equals(request.restockAction())&&hasInventoryReservation(c,orderId,request.lineId()))
                        restock(c,new ReturnWork(request.lineId(),item,nullableLong(rs,2),rs.getString(3),rs.getString(4),BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,false,"RESTOCK"),orderId,locationId,null,"",reason,actorId,actorName,deviceId,deviceName);
                }
            }
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_line_returns(custom_order_id,custom_order_line_id,custom_item_id,custom_variant_id,item_name,variant_name,return_type,restock_action,refund_amount,balance_reduction,payout_amount,reason,created_by_user_id,created_by_name,device_id,device_name) SELECT custom_order_id,custom_order_line_id,custom_item_id,custom_variant_id,item_name,variant_name,'FULL',?,0,0,0,?,?,?,?,? FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=?")) {
                ps.setString(1,request.restockAction());ps.setString(2,reason);ps.setInt(3,actorId);ps.setString(4,actorName);ps.setString(5,deviceId);ps.setString(6,deviceName);ps.setLong(7,orderId);ps.setLong(8,request.lineId());ps.executeUpdate();
            }
            try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_lines SET return_status='FULL' WHERE custom_order_line_id=?")){ps.setLong(1,request.lineId());ps.executeUpdate();}
            audit(c,orderId,"LINE_RETURN","stock_action",null,request.restockAction(),reason,actorId,actorName,deviceId,deviceName);
        }
        if(!charged.isEmpty())lineReturn(c,orderId,charged,method,reference,"Customer Cancelled: "+reason,locationId,actorId,actorName,deviceId,deviceName);
        cancel(c,orderId,reason,locationId,actorId,actorName,deviceId,deviceName);
    }

    private static boolean hasInventoryReservation(Connection c,long orderId,long lineId)throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT 1 FROM custom_order_inventory_reservations WHERE custom_order_id=? AND custom_order_line_id=? AND status='RESERVED'")) {
            ps.setLong(1,orderId);ps.setLong(2,lineId);try(ResultSet rs=ps.executeQuery()){return rs.next();}
        }
    }

    static void validateCancellationReturns(List<ReturnLine> expected,List<ReturnRequest> requests)throws SQLException {
        if(requests==null||expected.size()!=requests.size())throw new SQLException("Cancellation must return all remaining order lines. Reload the order and try again.");
        java.util.Map<Long,ReturnLine> lines=new java.util.HashMap<>();
        for(ReturnLine line:expected)lines.put(line.lineId(),line);
        for(ReturnRequest request:requests) {
            ReturnLine line=lines.remove(request.lineId());
            if(line==null||request.partial()||request.amount()==null||request.amount().compareTo(line.remaining())!=0)
                throw new SQLException("Cancellation must return each remaining line in full. Reload the order and try again.");
            if(request.restockAction()==null||!List.of("NO_RESTOCK","RESTOCK","DAMAGED","CUSTOMER_KEPT","WASTE").contains(request.restockAction()))throw new SQLException("Select a valid stock action.");
        }
    }

    public static List<ReturnLine> cancellationLines(Connection c,long orderId,int locationId)throws SQLException {
        List<ReturnLine> lines=new ArrayList<>();
        try(PreparedStatement ps=c.prepareStatement("SELECT l.custom_order_line_id,l.item_name,COALESCE(l.variant_name,''),COALESCE(l.line_total,l.unit_price,0),COALESCE(l.returned_amount,0),GREATEST(COALESCE(l.line_total,l.unit_price,0)-COALESCE(l.returned_amount,0),0) FROM custom_order_lines l JOIN custom_orders o ON o.custom_order_id=l.custom_order_id WHERE l.custom_order_id=? AND o.location_id=? AND COALESCE(l.return_status,'NONE')<>'FULL' ORDER BY l.sort_order,l.custom_order_line_id")) {
            ps.setLong(1,orderId);ps.setInt(2,locationId);
            try(ResultSet rs=ps.executeQuery()){while(rs.next())lines.add(new ReturnLine(rs.getLong(1),rs.getString(2),rs.getString(3),money(rs.getBigDecimal(4)),money(rs.getBigDecimal(5)),money(rs.getBigDecimal(6))));}
        }
        return lines;
    }

    /** Finalizes cancellation once the return workflow has settled finances and stock. */
    public static void cancel(Connection c,long orderId,String reason,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        if(blank(reason))throw new SQLException("A cancellation reason is required.");
        OrderLock state=readOrderLock(c,orderId,locationId);
        if("CANCELLED".equals(state.status()))return;
        if("DELIVERED".equals(state.status()))throw new SQLException("Delivered orders must use the return workflow.");
        OrderFinancial financial=lockFinancial(c,orderId,locationId);
        if(financial.paid().signum()>0||financial.balance().signum()>0||financial.total().signum()>0)
            throw new SQLException("Use Refund to return all order lines and settle payments before cancelling. Choose whether to restock each line there.");
        try(PreparedStatement ps=c.prepareStatement("SELECT 1 FROM custom_order_lines WHERE custom_order_id=? AND COALESCE(return_status,'NONE')<>'FULL' LIMIT 1")) {
            ps.setLong(1,orderId);
            try(ResultSet rs=ps.executeQuery()){if(rs.next())throw new SQLException("Return all order lines before cancelling so their inventory is accounted for.");}
        }
        try(PreparedStatement ps=c.prepareStatement("UPDATE custom_orders SET status='CANCELLED',cancelled_at=CURRENT_TIMESTAMP,cancelled_by_user_id=?,cancelled_by_name=?,cancellation_reason=?,updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?")) {
            ps.setInt(1,actorId);ps.setString(2,actorName);ps.setString(3,reason);ps.setLong(4,orderId);ps.executeUpdate();
        }
        try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_inventory_reservations r SET status=CASE WHEN EXISTS(SELECT 1 FROM custom_order_line_returns t WHERE t.custom_order_line_id=r.custom_order_line_id AND t.restock_action='RESTOCK') THEN 'RELEASED' ELSE 'CONSUMED' END,released_qty=CASE WHEN EXISTS(SELECT 1 FROM custom_order_line_returns t WHERE t.custom_order_line_id=r.custom_order_line_id AND t.restock_action='RESTOCK') THEN reserved_qty ELSE released_qty END,released_at=CURRENT_TIMESTAMP,release_reason=? WHERE custom_order_id=? AND status='RESERVED'")) {
            ps.setString(1,reason);ps.setLong(2,orderId);ps.executeUpdate();
        }
        statusAudit(c,orderId,state.status(),"CANCELLED",reason,actorId,actorName,deviceId,deviceName);
    }

    public static void payment(Connection c,long orderId,BigDecimal amount,String method,String reference,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException{
        rejectInvoiceBilledFinance(c,orderId,locationId);
        lockOrder(c,orderId,locationId);boolean pending=CustomOrderPricingService.pending(c,orderId,locationId);method=paymentMethod(method);if("ACCOUNT".equals(method))throw new SQLException("Choose a received payment method or use Charge Balance to Credit.");if(amount==null||amount.signum()<=0)throw new SQLException("Payment amount must be greater than zero.");if(needsReference(method)&&blank(reference))throw new SQLException("A payment reference is required for this method.");BigDecimal balance;Integer customer;String number;try(PreparedStatement ps=c.prepareStatement("SELECT customer_id,order_number,COALESCE(balance_due,total_amount) FROM custom_orders WHERE custom_order_id=? AND location_id=? FOR UPDATE")){ps.setLong(1,orderId);ps.setInt(2,locationId);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("Order was not found for this store.");customer=(Integer)rs.getObject(1);number=rs.getString(2);balance=money(rs.getBigDecimal(3));}}if(!pending&&amount.compareTo(balance)>0)throw new SQLException("Payment cannot be more than the balance due.");CashDrawerContext drawer=cashDrawer(c,method,locationId,deviceId);
        try(PreparedStatement ps=c.prepareStatement("UPDATE custom_orders SET amount_paid=COALESCE(amount_paid,0)+?,balance_due=CASE WHEN pricing_state='PENDING' THEN 0 ELSE GREATEST(COALESCE(balance_due,total_amount)-?,0) END,payment_method=CASE WHEN payment_method='ACCOUNT' THEN payment_method ELSE ? END,payment_reference=?,payment_status=CASE WHEN pricing_state='PENDING' THEN 'PRICE_PENDING' WHEN GREATEST(COALESCE(balance_due,total_amount)-?,0)<=0 THEN 'PAID' ELSE 'PARTIAL' END,updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?")){ps.setBigDecimal(1,amount);ps.setBigDecimal(2,amount);ps.setString(3,method);ps.setString(4,nullIfBlank(reference));ps.setBigDecimal(5,amount);ps.setLong(6,orderId);ps.executeUpdate();}
        insertPayment(c,orderId,amount,method,reference,"PAYMENT",null,actorId,actorName,deviceId,deviceName,drawer);accountTransaction(c,customer,orderId,amount.negate(),pending?"CUSTOM_ORDER_DEPOSIT":"CUSTOM_ORDER_PAYMENT","Custom order payment applied. order_number="+number,actorName,deviceId,deviceName,method,reference,drawer);audit(c,orderId,"PAYMENT","amount_paid",null,amount,"Payment applied",actorId,actorName,deviceId,deviceName);
        if (customer != null && chargedToAccount(c,orderId)) {
            PhoneMinutesService.lockCustomer(c,customer,false);
            CustomerAccountLedgerService.repairCustomerBalance(c,customer);
        }
        reconcileSettledDelivery(c,orderId,locationId,actorId,actorName,deviceId,deviceName);
    }
    static void requireDiscountAdmin(Connection c,int actor)throws SQLException {
        try (var p=c.prepareStatement("""
                SELECT 1 FROM users u JOIN roles r ON r.role_id=u.role_id
                WHERE u.user_id=? AND u.is_active AND upper(r.role_name)='ADMIN'
                """)) {
            p.setInt(1,actor);
            try (var rows=p.executeQuery()) {
                if (!rows.next()) throw new SQLException("Only an administrator can discount the remaining balance.","42501");
            }
        }
    }

    static void discountBalance(Connection c,long id,int location,BigDecimal expectedBalance,BigDecimal expectedTotal,
            String reason,int actor,String name,String device,String deviceName)throws SQLException {
        requireDiscountAdmin(c,actor);
        if (c.getAutoCommit()) throw new SQLException("A balance discount requires a transaction.");
        if (blank(reason) || reason.trim().length()>500)
            throw new SQLException("Balance discount requires a reason of up to 500 characters.","22023");
        OrderFinancial order=lockFinancial(c,id,location);
        if (CustomOrderPricingService.pending(c,id,location) || CustomOrderStoreExpense.METHOD.equals(order.method()))
            throw new SQLException("Balance discount requires a finalized customer order.","22023");
        BigDecimal amount=order.balance();
        if (amount.signum()<=0 || expectedBalance==null || expectedTotal==null
                || amount.compareTo(expectedBalance)!=0 || order.total().compareTo(expectedTotal)!=0
                || order.paid().signum()<0 || order.total().subtract(amount).compareTo(order.paid())!=0)
            throw new SQLException("The order changed or has no eligible balance. Reload it before discounting.","22023");
        try (var p=c.prepareStatement("""
                UPDATE custom_orders SET total_amount=amount_paid,balance_due=0,payment_status='PAID',
                    updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=? AND location_id=? AND order_type='CUSTOM'
                """)) {
            p.setLong(1,id);
            p.setInt(2,location);
            if (p.executeUpdate()!=1) throw new SQLException("Order was not found for this store.");
        }
        if (order.customerId()!=null && chargedToAccount(c,id)) {
            PhoneMinutesService.lockCustomer(c,order.customerId(),false);
            CustomerAccountLedgerService.repairCustomerBalance(c,order.customerId());
        }
        audit(c,id,"BALANCE_DISCOUNT","total_amount",order.total(),order.paid(),reason.trim(),actor,name,device,deviceName);
        reconcileSettledDelivery(c,id,location,actor,name,device,deviceName);
        SyncOutboxService.recordEvent(c,"CUSTOM_ORDER_BALANCE_DISCOUNT",
                java.util.Map.of("custom_order_id",id,"discount_amount",amount,"total_amount",order.paid(),
                        "balance_due",BigDecimal.ZERO),location,device,actor);
    }

    static void reconcileSettledDelivery(Connection c,long orderId,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        OrderLock order=readOrderLock(c,orderId,locationId);
        if(List.of("CANCELLED","DELIVERED").contains(order.status()))return;
        boolean outstanding = order.balance().signum() > 0;
        if (outstanding && !chargedToAccount(c,orderId)) return;
        try(PreparedStatement ps=c.prepareStatement("""
                UPDATE custom_orders o SET status='DELIVERED',
                    delivered_at=COALESCE(o.delivered_at,(SELECT MAX(l.delivered_at) FROM custom_order_lines l WHERE l.custom_order_id=o.custom_order_id)),
                    updated_at=CURRENT_TIMESTAMP
                WHERE o.custom_order_id=? AND o.location_id=? AND o.pricing_state='FINAL'
                  AND EXISTS(SELECT 1 FROM custom_order_lines l WHERE l.custom_order_id=o.custom_order_id AND l.delivery_status='DELIVERED')
                  AND NOT EXISTS(SELECT 1 FROM custom_order_lines l WHERE l.custom_order_id=o.custom_order_id
                      AND COALESCE(l.delivery_status,'PENDING')<>'DELIVERED' AND COALESCE(l.return_status,'NONE')<>'FULL')
                """)) {
            ps.setLong(1,orderId);ps.setInt(2,locationId);
            if(ps.executeUpdate()>0)statusAudit(c,orderId,order.status(),"DELIVERED",
                    outstanding ? "All order lines delivered and balance charged to account"
                                : "All order lines delivered and final balance settled",
                    actorId,actorName,deviceId,deviceName);
        }
    }

    /** Full payment refund; caller owns the transaction and authorization. */
    public static void reversePayment(Connection c,long orderId,long paymentId,String reference,String reason,
            int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        if(c.getAutoCommit())throw new SQLException("Payment reversal requires a transaction.");
        lockOrder(c,orderId,locationId);
        rejectInvoiceBilledFinance(c,orderId,locationId);
        if(blank(reason))throw new SQLException("A payment reversal reason is required.");
        BigDecimal amount;String method;
        try(var p=c.prepareStatement("SELECT payment_amount,payment_method FROM custom_order_payments WHERE custom_order_id=? AND custom_order_payment_id=? AND COALESCE(payment_action,'PAYMENT')='PAYMENT' AND voided_at IS NULL FOR UPDATE")) {
            p.setLong(1,orderId);p.setLong(2,paymentId);
            try(var r=p.executeQuery()){if(!r.next())throw new SQLException("Select an active received payment to reverse.");amount=r.getBigDecimal(1);method=r.getString(2);}
        }
        if(amount==null||amount.signum()<=0)throw new SQLException("This payment has no refundable amount.");
        if(!List.of("CASH","CARD","CHEQUE","MMG","BANK_TRANSFER").contains(method))
            throw new SQLException("Account credit is not a received payment and cannot be refunded here.");
        try(var p=c.prepareStatement("SELECT 1 FROM custom_order_audit_log WHERE custom_order_id=? AND action_type='PAYMENT_REVERSAL' AND field_name='custom_order_payment_id' AND old_value=?")) {
            p.setLong(1,orderId);p.setString(2,Long.toString(paymentId));
            try(var r=p.executeQuery()){if(r.next())throw new SQLException("This payment has already been reversed.");}
        }
        boolean pending=CustomOrderPricingService.pending(c,orderId,locationId);
        Integer customer;BigDecimal paid,balance;
        try(var p=c.prepareStatement("SELECT customer_id,COALESCE(amount_paid,0),COALESCE(balance_due,0) FROM custom_orders WHERE custom_order_id=?")) {
            p.setLong(1,orderId);try(var r=p.executeQuery()){r.next();customer=(Integer)r.getObject(1);paid=r.getBigDecimal(2);balance=r.getBigDecimal(3);}
        }
        if(amount.compareTo(paid)>0)throw new SQLException("This payment exceeds the remaining paid amount; it may already have been refunded.");
        if(needsReference(method)&&blank(reference))throw new SQLException("Enter the refund transaction reference.");
        CashDrawerContext drawer=cashDrawer(c,method,locationId,deviceId);
        BigDecimal newPaid=paid.subtract(amount),newBalance=pending?BigDecimal.ZERO:balance.add(amount);
        try(var p=c.prepareStatement("UPDATE custom_orders SET amount_paid=?,balance_due=?,payment_status=?,updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?")) {
            p.setBigDecimal(1,newPaid);p.setBigDecimal(2,newBalance);p.setString(3,pending?"PRICE_PENDING":newPaid.signum()==0?"UNPAID":"PARTIAL");p.setLong(4,orderId);p.executeUpdate();
        }
        String note="Reversal of payment #"+paymentId+": "+reason.trim();
        insertPayment(c,orderId,amount,method,reference,"REFUND",note,actorId,actorName,deviceId,deviceName,drawer);
        if (customer != null && chargedToAccount(c,orderId)) {
            PhoneMinutesService.lockCustomer(c,customer,false);
            CustomerAccountLedgerService.repairCustomerBalance(c,customer);
        }
        accountTransaction(c,customer,orderId,amount,"CUSTOM_ORDER_PAYMENT",note,actorName,deviceId,deviceName,method,reference,drawer);
        audit(c,orderId,"PAYMENT_REVERSAL","custom_order_payment_id",Long.toString(paymentId),null,note,actorId,actorName,deviceId,deviceName);
    }


    static void refundOverpayment(Connection c,long orderId,BigDecimal amount,String method,String reference,
            String reason,int locationId,int actorId,String actorName,String deviceId,String deviceName) throws SQLException {
        OrderFinancial order = lockFinancial(c,orderId,locationId);
        method = paymentMethod(method);
        if ("ACCOUNT".equals(method)) throw new SQLException("Choose a refund payment method.");
        if (amount==null || amount.signum()<=0 || amount.compareTo(CurrencyFormatter.normalize(amount))!=0)
            throw new SQLException("Enter a positive whole-dollar refund amount.");
        if (amount.compareTo(order.balance().negate())>0 || amount.compareTo(order.paid())>0)
            throw new SQLException("Refund cannot exceed the overpayment. Reload the order to confirm the current balance.");
        if (needsReference(method) && blank(reference)) throw new SQLException("A refund reference is required.");
        CashDrawerContext drawer = cashDrawer(c,method,locationId,deviceId);
        BigDecimal paid = order.paid().subtract(amount), balance = order.balance().add(amount);
        try (var p = c.prepareStatement("UPDATE custom_orders SET amount_paid=?,balance_due=?,payment_status=?,updated_at=now() WHERE custom_order_id=?")) {
            p.setBigDecimal(1,paid);
            p.setBigDecimal(2,balance);
            p.setString(3,CustomOrderAmendmentService.paymentStatus(paid,balance));
            p.setLong(4,orderId);
            p.executeUpdate();
        }
        insertPayment(c,orderId,amount,method,reference,"REFUND",reason,actorId,actorName,deviceId,deviceName,drawer);
        accountTransaction(c,order.customerId(),orderId,amount,"CUSTOM_ORDER_OVERPAYMENT_REFUND",
                reason,actorName,deviceId,deviceName,method,reference,drawer);
        audit(c,orderId,"OVERPAYMENT_REFUND","balance_due",order.balance(),balance,reason,actorId,actorName,deviceId,deviceName);
    }

    public static void refundPendingDeposit(Connection c,long orderId,BigDecimal amount,String method,String reference,String reason,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        lockOrder(c,orderId,locationId);rejectInvoiceBilledFinance(c,orderId,locationId);
        if(!CustomOrderPricingService.pending(c,orderId,locationId))throw new SQLException("Use the regular refund workflow for a priced order.");
        method=paymentMethod(method);if("ACCOUNT".equals(method))throw new SQLException("Choose a refund payment method.");
        if(amount==null||amount.signum()<=0||amount.compareTo(CurrencyFormatter.normalize(amount))!=0)throw new SQLException("Enter a positive whole-dollar refund amount.");
        if(blank(reason))throw new SQLException("A deposit refund reason is required.");if(needsReference(method)&&blank(reference))throw new SQLException("A refund reference is required.");
        Integer customer;BigDecimal paid;
        try(var p=c.prepareStatement("SELECT customer_id,amount_paid FROM custom_orders WHERE custom_order_id=? AND location_id=? FOR UPDATE")){p.setLong(1,orderId);p.setInt(2,locationId);try(var r=p.executeQuery()){if(!r.next())throw new SQLException("Order was not found.");customer=(Integer)r.getObject(1);paid=money(r.getBigDecimal(2));}}
        if(amount.compareTo(paid)>0)throw new SQLException("Refund cannot exceed deposits received.");
        CashDrawerContext drawer=cashDrawer(c,method,locationId,deviceId);
        try(var p=c.prepareStatement("UPDATE custom_orders SET amount_paid=amount_paid-?,payment_status='PRICE_PENDING',updated_at=now() WHERE custom_order_id=?")){p.setBigDecimal(1,amount);p.setLong(2,orderId);p.executeUpdate();}
        insertPayment(c,orderId,amount,method,reference,"REFUND",reason,actorId,actorName,deviceId,deviceName,drawer);
        accountTransaction(c,customer,orderId,amount,"CUSTOM_ORDER_DEPOSIT_REFUND",reason,actorName,deviceId,deviceName,method,reference,drawer);
        audit(c,orderId,"DEPOSIT_REFUND","amount_paid",paid,paid.subtract(amount),reason,actorId,actorName,deviceId,deviceName);
    }
    public static void production(Connection c,long orderId,List<Long>lineIds,String status,String notes,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException{status=productionStatus(status);lockOrder(c,orderId,locationId);if(lineIds==null||lineIds.isEmpty())throw new SQLException("Select at least one order line.");for(Long lineId:lineIds){if("PRINTED".equals(status)&&!CustomOrderMediaService.approvedOrNoProof(c,lineId))throw new SQLException("Customer design approval is required before marking this line printed.");try(PreparedStatement ps=c.prepareStatement("SELECT custom_item_id,custom_variant_id,item_name,variant_name,COALESCE(production_status,'NOT_STARTED') FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=? FOR UPDATE")){ps.setLong(1,orderId);ps.setLong(2,lineId);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("An order line was not found.");Long item=nullableLong(rs,1),variant=nullableLong(rs,2);String itemName=rs.getString(3),variantName=rs.getString(4),old=rs.getString(5);try(PreparedStatement u=c.prepareStatement("UPDATE custom_order_lines SET production_status=?,production_updated_at=CURRENT_TIMESTAMP,production_updated_by_user_id=?,production_updated_by_name=? WHERE custom_order_line_id=?")){u.setString(1,status);u.setInt(2,actorId);u.setString(3,actorName);u.setLong(4,lineId);u.executeUpdate();}try(PreparedStatement h=c.prepareStatement("INSERT INTO custom_order_line_production_history(custom_order_id,custom_order_line_id,custom_item_id,custom_variant_id,item_name,variant_name,old_status,new_status,notes,updated_by_user_id,updated_by_name,device_id,device_name) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")){h.setLong(1,orderId);h.setLong(2,lineId);setLong(h,3,item);setLong(h,4,variant);h.setString(5,itemName);h.setString(6,variantName);h.setString(7,old);h.setString(8,status);h.setString(9,nullIfBlank(notes));h.setInt(10,actorId);h.setString(11,actorName);h.setString(12,deviceId);h.setString(13,deviceName);h.executeUpdate();}}}}refreshProductionOrderStatus(c,orderId,locationId,actorId,actorName,deviceId,deviceName);audit(c,orderId,"PRODUCTION_STEP","production_status",null,status,blank(notes)?"Production updated":notes,actorId,actorName,deviceId,deviceName);}
    static void validateCallStatus(String status)throws SQLException {
        if (!List.of("CALLED","CALLED_NO_ANSWER").contains(status==null?"":status))
            throw new SQLException("Choose Called or Called - No Answer.");
    }

    public static void recordLineCall(Connection c,long orderId,List<Long> lineIds,String status,String notes,
                                      int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        validateCallStatus(status);
        OrderLock order=lockOrder(c,orderId,locationId);
        if ("DELIVERED".equals(order.status())) throw new SQLException("Delivered orders cannot have their call status changed.");
        if (lineIds==null||lineIds.isEmpty()) throw new SQLException("Select at least one order line.");
        for (Long lineId:new java.util.LinkedHashSet<>(lineIds)) {
            if(lineId==null)throw new SQLException("An order line was not found.");
            String previous;
            try(PreparedStatement p=c.prepareStatement("SELECT COALESCE(delivery_status,'PENDING'),COALESCE(return_status,'NONE') FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=? FOR UPDATE")) {
                p.setLong(1,orderId);p.setLong(2,lineId);
                try(ResultSet r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("An order line was not found.");
                    previous=r.getString(1);
                    if("DELIVERED".equals(previous)||"FULL".equals(r.getString(2)))throw new SQLException("Delivered or fully returned lines cannot have their call status changed.");
                }
            }
            try(PreparedStatement p=c.prepareStatement("UPDATE custom_order_lines SET delivery_status=? WHERE custom_order_id=? AND custom_order_line_id=?")) {
                p.setString(1,status);p.setLong(2,orderId);p.setLong(3,lineId);p.executeUpdate();
            }
            audit(c,orderId,"CUSTOMER_CALL","delivery_status",previous,status,
                    "Line #"+lineId+(blank(notes)?"":" - "+notes),actorId,actorName,deviceId,deviceName);
        }
        try(PreparedStatement p=c.prepareStatement("UPDATE custom_orders SET updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?")) {
            p.setLong(1,orderId);p.executeUpdate();
        }
    }
    public static void deliver(Connection c,long orderId,List<Long>lineIds,String notes,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {deliver(c,orderId,lineIds,notes,locationId,actorId,actorName,deviceId,deviceName,false);}
    public static void deliver(Connection c,long orderId,List<Long>lineIds,String notes,int locationId,int actorId,String actorName,String deviceId,String deviceName,boolean unpricedApproved)throws SQLException {
        deliver(c,orderId,lineIds,notes,locationId,actorId,actorName,deviceId,deviceName,unpricedApproved,CustomOrderCredit::reject);
    }

    static <E extends Exception> void deliver(Connection c,long orderId,List<Long> lineIds,String notes,int locationId,
            int actorId,String actorName,String deviceId,String deviceName,boolean unpricedApproved,
            CustomOrderCredit.Approver<E> approver) throws SQLException,E {
        deliverAtStore(c,orderId,lineIds,notes,locationId,locationId,actorId,actorName,deviceId,deviceName,unpricedApproved,false,approver);
    }

    static void deliverShared(Connection c,long orderId,List<Long> lineIds,String notes,int locationId,
                              int deliveryStore,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        OrderLock order=lockOrder(c,orderId,locationId);
        if(order.balance().signum()>0&&!chargedToAccount(c,orderId))
            throw new SQLException("This order still has a balance due.","22023");
        try(var p=c.prepareStatement("SELECT assigned_store_id FROM custom_orders WHERE custom_order_id=? AND location_id=? AND order_type='CUSTOM'")) {
            p.setLong(1,orderId);p.setInt(2,locationId);
            try(var r=p.executeQuery()) {
                if(!r.next()||r.getObject(1)==null||(deliveryStore!=locationId&&deliveryStore!=r.getInt(1)))
                    throw new SQLException("This order is not shared with the delivering store.","22023");
            }
        }
        deliverAtStore(c,orderId,lineIds.stream().distinct().toList(),notes,locationId,deliveryStore,
                actorId,actorName,deviceId,deviceName,false,true,CustomOrderCredit::reject);
    }

    private static <E extends Exception> void deliverAtStore(Connection c,long orderId,List<Long> lineIds,String notes,int locationId,
                                       int deliveryStore,int actorId,String actorName,String deviceId,
                                       String deviceName,boolean unpricedApproved,boolean shared,CustomOrderCredit.Approver<E> approver)throws SQLException,E {
        OrderLock order=lockOrder(c,orderId,locationId);
        requireDeliveryPricing(c,orderId,locationId,unpricedApproved);
        if(lineIds==null||lineIds.isEmpty())throw new SQLException("Select at least one order line.");
        boolean changed=false;
        for(Long lineId:lineIds) {
            try(var line=c.prepareStatement("""
                    SELECT custom_item_id,custom_variant_id,item_name,variant_name,
                           COALESCE(delivery_status,'PENDING'),COALESCE(return_status,'NONE')
                    FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=? FOR UPDATE
                    """)) {
                line.setLong(1,orderId);
                line.setLong(2,lineId);
                try(var row=line.executeQuery()) {
                    if(!row.next())throw new SQLException("An order line was not found.","22023");
                    if("FULL".equals(row.getString(6))||"DELIVERED".equals(row.getString(5)))continue;
                    if(shared&&!CustomOrderMediaService.approvedOrNoProof(c,lineId))
                        throw new SQLException("Customer design approval is required before delivery.","22023");
                    readyForDelivery(c,orderId,lineId,locationId,actorId,actorName,deviceId,deviceName);
                    try(var update=c.prepareStatement("""
                            UPDATE custom_order_lines SET delivery_status='DELIVERED',delivered_at=CURRENT_TIMESTAMP,
                                   delivered_by_user_id=?,delivered_by_name=? WHERE custom_order_line_id=?
                            """)) {
                        update.setInt(1,actorId);
                        update.setString(2,actorName);
                        update.setLong(3,lineId);
                        update.executeUpdate();
                    }
                    try(var history=c.prepareStatement("""
                            INSERT INTO custom_order_line_deliveries (
                                custom_order_id,custom_order_line_id,custom_item_id,custom_variant_id,item_name,
                                variant_name,delivered_by_user_id,delivered_by_name,delivery_notes,device_id,device_name,
                                delivery_store_id
                            ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                            """)) {
                        history.setLong(1,orderId);
                        history.setLong(2,lineId);
                        setLong(history,3,nullableLong(row,1));
                        setLong(history,4,nullableLong(row,2));
                        history.setString(5,row.getString(3));
                        history.setString(6,row.getString(4));
                        history.setInt(7,actorId);
                        history.setString(8,actorName);
                        history.setString(9,nullIfBlank(notes));
                        history.setString(10,deviceId);
                        history.setString(11,deviceName);
                        history.setInt(12,deliveryStore);
                        history.executeUpdate();
                        changed=true;
                    }
                }
            }
        }
        if(!changed)return;
        int remaining;
        try(var p=c.prepareStatement("""
                SELECT COUNT(*) FROM custom_order_lines WHERE custom_order_id=?
                   AND COALESCE(delivery_status,'PENDING')<>'DELIVERED' AND COALESCE(return_status,'NONE')<>'FULL'
                """)) {
            p.setLong(1,orderId);
            try(var rows=p.executeQuery()){rows.next();remaining=rows.getInt(1);}
        }
        if(remaining==0 && (order.balance().signum()<=0 ||
                chargeOnDelivery(c,orderId,locationId,actorId,actorName,deviceId,deviceName,approver))) {
            try(var p=c.prepareStatement("""
                    UPDATE custom_orders SET status='DELIVERED',delivered_at=CURRENT_TIMESTAMP,
                           updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?
                    """)) {
                p.setLong(1,orderId);
                p.executeUpdate();
            }
            statusAudit(c,orderId,order.status(),"DELIVERED","All order lines delivered",actorId,actorName,deviceId,deviceName);
        }
        audit(c,orderId,"LINE_DELIVERY","delivery_status",null,"DELIVERED",
                blank(notes)?"Order lines delivered":notes,actorId,actorName,deviceId,deviceName);
    }

    static void reverseInvoiceDelivery(Connection c, long orderId, java.util.Map<java.util.UUID, String> previousStatuses,
            String reason, int actorId, String actorName, String deviceId, String deviceName) throws SQLException {
        try (var update = c.prepareStatement("""
                UPDATE custom_order_lines
                SET delivery_status = ?, delivered_at = NULL, delivered_by_user_id = NULL, delivered_by_name = NULL
                WHERE sync_uuid = ? AND custom_order_id = ? AND delivery_status = 'DELIVERED'
                """)) {
            for (var unit : previousStatuses.entrySet()) {
                update.setString(1, unit.getValue());
                update.setObject(2, unit.getKey());
                update.setLong(3, orderId);
                if (update.executeUpdate() != 1)
                    throw new SQLException("Delivery status changed on a linked custom order item.", "22023");
            }
        }
        // Delivery marks these units ready for pickup. A void changes delivery, not production.
        try (var update = c.prepareStatement("""
                UPDATE custom_orders SET status = 'READY', delivered_at = NULL, updated_at = CURRENT_TIMESTAMP
                WHERE custom_order_id = ? AND status = 'DELIVERED'
                """)) {
            update.setLong(1, orderId);
            if (update.executeUpdate() == 1)
                statusAudit(c, orderId, "DELIVERED", "READY", reason, actorId, actorName, deviceId, deviceName);
        }
        audit(c, orderId, "INVOICE_DELIVERY_CANCELLED", "delivery_status", "DELIVERED", null,
                reason, actorId, actorName, deviceId, deviceName);
    }

    static void readyForDelivery(Connection c,long orderId,Long lineId,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        List<Long> pending = new ArrayList<>();
        String sql = "SELECT custom_order_line_id FROM custom_order_lines WHERE custom_order_id=? AND COALESCE(return_status,'NONE')<>'FULL' AND COALESCE(production_status,'NOT_STARTED')<>'READY'"
                + (lineId == null ? "" : " AND custom_order_line_id=?") + " ORDER BY custom_order_line_id FOR UPDATE";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1,orderId);
            if (lineId != null) ps.setLong(2,lineId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) pending.add(rs.getLong(1)); }
        }
        if (!pending.isEmpty()) production(c,orderId,pending,"READY","Automatically marked ready when delivered",locationId,actorId,actorName,deviceId,deviceName);
    }
    public static void markOrderDelivered(Connection c,long orderId,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException {markOrderDelivered(c,orderId,locationId,actorId,actorName,deviceId,deviceName,false);}
    public static void markOrderDelivered(Connection c,long orderId,int locationId,int actorId,String actorName,String deviceId,String deviceName,boolean unpricedApproved)throws SQLException{
        markOrderDelivered(c,orderId,locationId,actorId,actorName,deviceId,deviceName,unpricedApproved,CustomOrderCredit::reject);
    }
    static <E extends Exception> void markOrderDelivered(Connection c,long orderId,int locationId,int actorId,
            String actorName,String deviceId,String deviceName,boolean unpricedApproved,
            CustomOrderCredit.Approver<E> approver)throws SQLException,E {
        OrderLock o=lockOrder(c,orderId,locationId);
        requireDeliveryPricing(c,orderId,locationId,unpricedApproved);
        if (o.balance().signum()>0 && !chargeOnDelivery(c,orderId,locationId,actorId,actorName,deviceId,deviceName,approver))
            throw new SQLException("This order still has a balance due.");
        readyForDelivery(c,orderId,null,locationId,actorId,actorName,deviceId,deviceName);
        try (var ps=c.prepareStatement("""
                UPDATE custom_orders SET status='DELIVERED',delivered_at=CURRENT_TIMESTAMP,
                    updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?
                """)) {
            ps.setLong(1,orderId);
            ps.executeUpdate();
        }
        if (!"DELIVERED".equals(o.status())) statusAudit(c,orderId,o.status(),"DELIVERED",
                "Delivered from order lookup",actorId,actorName,deviceId,deviceName);
    }
    public static void lineReturn(Connection c,long orderId,List<ReturnRequest>requests,String method,String reference,String reason,int locationId,int actorId,String actorName,String deviceId,String deviceName)throws SQLException{
        if(requests==null||requests.isEmpty())throw new SQLException("Select at least one order line to return.");
        if(blank(reason))throw new SQLException("A return reason is required.");
        OrderFinancial order=lockFinancial(c,orderId,locationId);
        if(order.balance().signum()<0)throw new SQLException("Process the outstanding overpayment refund before returning or cancelling items.");
        boolean storeExpense=CustomOrderStoreExpense.METHOD.equals(order.method());
        if (storeExpense) {
            if (c.getAutoCommit()) throw new SQLException("Store expense returns require a transaction.");
            method=CustomOrderStoreExpense.METHOD;
            reference=order.reference();
        } else {
            method=paymentMethod(method);
            if(needsReference(method)&&blank(reference))throw new SQLException("A refund reference is required for this method.");
        }
        if(!storeExpense&&order.customerId()==null&&"ACCOUNT".equals(method))throw new SQLException("Choose a refund payment method for this one-time customer.");if(CustomOrderPricingService.pending(c,orderId,locationId))throw new SQLException("Refund the pending-order deposit before returning lines, or finalize its price first.");List<ReturnWork>work=new ArrayList<>();BigDecimal amount=BigDecimal.ZERO;
        var returnedLines=new java.util.HashSet<Long>();
        for(ReturnRequest request:requests){
            if (!returnedLines.add(request.lineId())) throw new SQLException("Select each return line only once.");
            if(request.amount()==null||request.amount().signum()<=0)throw new SQLException("Every refund amount must be greater than zero.");try(PreparedStatement ps=c.prepareStatement("SELECT custom_item_id,custom_variant_id,item_name,variant_name,COALESCE(line_total,unit_price,0),COALESCE(returned_amount,0),GREATEST(COALESCE(line_total,unit_price,0)-COALESCE(returned_amount,0),0),quick_pick_snapshot IS NOT NULL FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=? AND COALESCE(return_status,'NONE')<>'FULL' FOR UPDATE")){ps.setLong(1,orderId);ps.setLong(2,request.lineId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("An order line was not found.");BigDecimal remaining=money(rs.getBigDecimal(7));if(request.amount().compareTo(remaining)>0)throw new SQLException("Refund exceeds the remaining amount for "+rs.getString(3)+".");
            if ("RESTOCK".equals(restock(request.restockAction()))
                    && (request.partial() || request.amount().compareTo(remaining)!=0)
                    && (storeExpense || rs.getBoolean(8))) {
                throw new SQLException("Return the full remaining line to restock this item.");
            }
            work.add(new ReturnWork(request.lineId(),nullableLong(rs,1),nullableLong(rs,2),rs.getString(3),rs.getString(4),money(rs.getBigDecimal(5)),money(rs.getBigDecimal(6)),request.amount(),request.partial(),restock(request.restockAction())));amount=amount.add(request.amount());}}}boolean mistake=reason.trim().toLowerCase(java.util.Locale.ROOT).startsWith("payment mistake");
        if (storeExpense && mistake) throw new SQLException("Store expense orders have no received payment to reverse.");
        if(mistake&&amount.compareTo(order.paid())>0)throw new SQLException("Payment mistake refund cannot exceed the amount paid.");
        if(!storeExpense&&!mistake&&amount.compareTo(order.total())>0)throw new SQLException("Line return cannot exceed the order total.");
        BigDecimal balanceReduction=mistake?BigDecimal.ZERO:amount.min(order.balance()),payout=storeExpense?BigDecimal.ZERO:mistake?amount:amount.subtract(balanceReduction),newTotal=mistake?order.total():order.total().subtract(amount).max(BigDecimal.ZERO),newPaid=order.paid().subtract(payout).max(BigDecimal.ZERO),newBalance=mistake?order.balance().add(amount):order.balance().subtract(balanceReduction).max(BigDecimal.ZERO);try(PreparedStatement ps=c.prepareStatement("UPDATE custom_orders SET total_amount=?,amount_paid=?,balance_due=?,payment_method=CASE WHEN payment_method='ACCOUNT' THEN payment_method ELSE ? END,payment_reference=?,payment_status=CASE WHEN ?<=0 THEN 'PAID' WHEN ?<=0 THEN 'UNPAID' ELSE 'PARTIAL' END,updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=?")){ps.setBigDecimal(1,newTotal);ps.setBigDecimal(2,newPaid);ps.setBigDecimal(3,newBalance);ps.setString(4,method);ps.setString(5,nullIfBlank(reference));ps.setBigDecimal(6,newBalance);ps.setBigDecimal(7,newPaid);ps.setLong(8,orderId);ps.executeUpdate();}CashDrawerContext drawer=payout.signum()>0?cashDrawer(c,method,locationId,deviceId):new CashDrawerContext(null,null);if(payout.signum()>0)insertPayment(c,orderId,payout,method,reference,"REFUND",reason,actorId,actorName,deviceId,deviceName,drawer);if(mistake){adjustAccount(c,order.customerId(),amount);}else if(balanceReduction.signum()>0){adjustAccount(c,order.customerId(),balanceReduction.negate());}BigDecimal balanceLeft=balanceReduction;for(ReturnWork w:work){BigDecimal lineBalance=mistake?BigDecimal.ZERO:w.amount().min(balanceLeft),linePayout=storeExpense?BigDecimal.ZERO:w.amount().subtract(lineBalance);balanceLeft=balanceLeft.subtract(lineBalance).max(BigDecimal.ZERO);long returnId;try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_line_returns(custom_order_id,custom_order_line_id,custom_item_id,custom_variant_id,item_name,variant_name,return_type,restock_action,refund_amount,balance_reduction,payout_amount,reason,created_by_user_id,created_by_name,device_id,device_name) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING custom_order_line_return_id")){ps.setLong(1,orderId);ps.setLong(2,w.lineId());setLong(ps,3,w.itemId());setLong(ps,4,w.variantId());ps.setString(5,w.item());ps.setString(6,w.variant());ps.setString(7,w.partial()||w.returned().add(w.amount()).compareTo(w.total())<0?"PARTIAL":"FULL");ps.setString(8,w.restock());ps.setBigDecimal(9,w.amount());ps.setBigDecimal(10,lineBalance);ps.setBigDecimal(11,linePayout);ps.setString(12,reason);ps.setInt(13,actorId);ps.setString(14,actorName);ps.setString(15,deviceId);ps.setString(16,deviceName);try(ResultSet rs=ps.executeQuery()){rs.next();returnId=rs.getLong(1);}}if(!mistake){try(PreparedStatement ps=c.prepareStatement("UPDATE custom_order_lines SET returned_amount=LEAST(COALESCE(line_total,unit_price,0),COALESCE(returned_amount,0)+?),return_status=CASE WHEN COALESCE(returned_amount,0)+?>=COALESCE(line_total,unit_price,0) THEN 'FULL' ELSE 'PARTIAL' END WHERE custom_order_line_id=?")){ps.setBigDecimal(1,w.amount());ps.setBigDecimal(2,w.amount());ps.setLong(3,w.lineId());ps.executeUpdate();}if("RESTOCK".equals(w.restock()))restock(c,w,orderId,locationId,returnId,order.number(),reason,actorId,actorName,deviceId,deviceName);}}
        if (storeExpense) {
            try (var ps=c.prepareStatement("""
                    UPDATE custom_orders SET total_amount=0 WHERE custom_order_id=? AND NOT EXISTS (
                        SELECT 1 FROM custom_order_lines WHERE custom_order_id=? AND COALESCE(return_status,'NONE')<>'FULL'
                          AND COALESCE(line_total,unit_price,0)>COALESCE(returned_amount,0))
                    """)) {
                ps.setLong(1,orderId);
                ps.setLong(2,orderId);
                if (ps.executeUpdate()>0) newTotal=BigDecimal.ZERO;
            }
            CustomOrderStoreExpense.reduce(c,orderId,locationId,newTotal,actorId,deviceId);
        }
        accountTransaction(c,order.customerId(),orderId,mistake?amount:amount.negate(),"CUSTOM_ORDER_REFUND","Custom order line return. order_number="+order.number()+", reason="+reason,actorName,deviceId,deviceName,method,reference,drawer);audit(c,orderId,"LINE_RETURN","line_return_amount",null,amount,reason,actorId,actorName,deviceId,deviceName);}

    private static void restock(Connection c,ReturnWork w,long orderId,int location,Long returnId,String number,String reason,int uid,String user,String did,String dname)throws SQLException{if(CustomOrderInventoryService.restock(c,orderId,w.lineId(),location,uid,user,did,dname,reason))return;if(w.itemId()==null)return;BigDecimal one=BigDecimal.ONE;if(!CustomItemStockService.restock(c,w.itemId(),w.variantId(),location))return;try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_item_movements(custom_item_id,custom_variant_id,variant_name,location_id,change_qty,reason,note,user_name,user_id,device_id,device_name,custom_order_id,custom_order_line_id,custom_order_line_return_id) VALUES(?,?,?,?,?,'RETURN_RESTOCK',?,?,?,?,?,?,?,?)")){ps.setLong(1,w.itemId());setLong(ps,2,w.variantId());ps.setString(3,w.variant());ps.setInt(4,location);ps.setBigDecimal(5,one);ps.setString(6,"order_number="+number+"; reason="+reason);ps.setString(7,user);ps.setInt(8,uid);ps.setString(9,did);ps.setString(10,dname);ps.setLong(11,orderId);ps.setLong(12,w.lineId());setLong(ps,13,returnId);ps.executeUpdate();}}
    static void restockEditedLine(Connection c,long orderId,long lineId,ServerCustomOrderDataService.OrderLineRequest line,
            String number,String reason,int location,int actor,String name,String device,String deviceName) throws SQLException {
        ReturnWork original=new ReturnWork(lineId,line.customItemId(),line.customVariantId(),line.itemName(),
                line.variantName(),line.unitPrice(),BigDecimal.ZERO,BigDecimal.ZERO,false,"RESTOCK");
        restock(c,original,orderId,location,null,number,"Order edit: "+reason,actor,name,device,deviceName);
    }

    static CashDrawerContext cashDrawer(Connection c,String method,int location,String device)throws SQLException{if(!"CASH".equals(method))return new CashDrawerContext(null,null);if(CrossStoreOrderTill.paymentStore()!=null){
        if(!CrossStoreOrderTill.remoteCashAllowed())throw new SQLException("The other register needs an active assigned cash drawer.");
        return new CashDrawerContext(null,null,null);
    }CashDrawerContext d=CashDrawerService.resolveDrawerForDevice(c,location,device);if(!d.isAssigned()||!d.hasActiveSession())throw new SQLException("This register needs an active assigned cash drawer for cash payments or refunds.");return d;}
    static void insertPayment(Connection c,long order,BigDecimal amount,String method,String ref,String action,String reason,int uid,String user,String did,String dname,CashDrawerContext d)throws SQLException{Integer paymentStore=CrossStoreOrderTill.paymentStore();boolean separate=OverseasCashService.classify(c,order,method,d.sessionId(),amount,action);try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_payments(custom_order_id,payment_amount,payment_method,payment_reference,taken_by_user_id,taken_by_name,payment_action,void_reason,device_id,device_name,cash_drawer_id,cash_drawer_name,cash_drawer_session_id,overseas_cash_separate"+(paymentStore!=null?",payment_store_id":"")+") VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?"+(paymentStore!=null?",?":"")+")")){ps.setLong(1,order);ps.setBigDecimal(2,amount);ps.setString(3,method);ps.setString(4,nullIfBlank(ref));ps.setInt(5,uid);ps.setString(6,user);ps.setString(7,action);ps.setString(8,nullIfBlank(reason));ps.setString(9,did);ps.setString(10,dname);setLong(ps,11,d.cashDrawerId());ps.setString(12,d.drawerName());setLong(ps,13,d.sessionId());ps.setBoolean(14,separate);if(paymentStore!=null)ps.setInt(15,paymentStore);ps.executeUpdate();}CrossStoreOrderTill.recorded(amount,method,action,ref);}
    static void accountTransaction(Connection c,Integer customer,long order,BigDecimal amount,String type,String note,String user,String did,String dname,String method,String ref,CashDrawerContext d)throws SQLException{if(customer==null)return;try(PreparedStatement ps=c.prepareStatement("INSERT INTO customer_account_transactions(customer_id,custom_order_id,location_id,amount,transaction_type,note,user_name,device_id,device_name,payment_method,payment_reference,cash_drawer_id,cash_drawer_name,cash_drawer_session_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)")){ps.setInt(1,customer);ps.setLong(2,order);ps.setInt(3,locationForOrder(c,order));ps.setBigDecimal(4,amount);ps.setString(5,type);ps.setString(6,note);ps.setString(7,user);ps.setString(8,did);ps.setString(9,dname);ps.setString(10,method);ps.setString(11,nullIfBlank(ref));setLong(ps,12,d.cashDrawerId());ps.setString(13,d.drawerName());setLong(ps,14,d.sessionId());ps.executeUpdate();}}
    private static int locationForOrder(Connection c,long order)throws SQLException{try(PreparedStatement ps=c.prepareStatement("SELECT location_id FROM custom_orders WHERE custom_order_id=?")){ps.setLong(1,order);try(ResultSet rs=ps.executeQuery()){if(rs.next())return rs.getInt(1);}}throw new SQLException("Custom order location was not found.");}
    private static <E extends Exception> boolean chargeOnDelivery(Connection c,long orderId,int locationId,
            int actorId,String actorName,String deviceId,String deviceName,CustomOrderCredit.Approver<E> approver)
            throws SQLException,E {
        if (chargedToAccount(c,orderId)) return true;
        // The order is locked. Only a final, directly billed balance can move to customer credit.
        try (var p = c.prepareStatement("""
                SELECT 1 FROM custom_orders o JOIN customer_accounts a ON a.customer_id=o.customer_id
                WHERE o.custom_order_id=? AND o.location_id=? AND o.pricing_state='FINAL'
                  AND NOT COALESCE(o.invoice_billed,false) AND COALESCE(o.payment_method,'')<>'STORE_EXPENSE'
                  AND a.is_active AND a.credit_limit>0 FOR UPDATE OF a
                """)) {
            p.setLong(1,orderId);
            p.setInt(2,locationId);
            try (var rows=p.executeQuery()) { if (!rows.next()) return false; }
        }
        postAccountCharge(c,orderId,locationId,actorId,actorName,deviceId,deviceName,approver,true);
        return true;
    }

    static <E extends Exception> void chargeBalance(Connection c, long orderId, int locationId, int actorId,
            String actorName, String deviceId, String deviceName, CustomOrderCredit.Approver<E> approver)
            throws SQLException, E {
        postAccountCharge(c,orderId,locationId,actorId,actorName,deviceId,deviceName,approver,false);
        reconcileSettledDelivery(c,orderId,locationId,actorId,actorName,deviceId,deviceName);
    }

    private static <E extends Exception> void postAccountCharge(Connection c,long orderId,int locationId,int actorId,
            String actorName,String deviceId,String deviceName,CustomOrderCredit.Approver<E> approver,boolean onDelivery)
            throws SQLException,E {
        if (c.getAutoCommit()) throw new SQLException("Charging an order requires a transaction.");
        OrderFinancial order = lockFinancial(c,orderId,locationId);
        if (CustomOrderPricingService.pending(c,orderId,locationId) || order.balance().signum() <= 0) {
            throw new SQLException("Only a finalized order with an unpaid balance can be charged to credit.");
        }
        if (chargedToAccount(c, orderId)) return;
        CustomOrderCredit.Charge charge = CustomOrderCredit.check(c,order.customerId(),locationId,order.balance(),onDelivery,approver);
        if (charge == null) throw new SQLException("Select a linked business account with a positive credit limit.");
        if (CustomerChargeAuthorizationService.required(c,order.customerId())) {
            try (var p = c.prepareStatement("""
                    SELECT 1 FROM customer_charge_authorizations
                    WHERE document_type='CUSTOM_ORDER' AND document_id=? AND customer_id=?
                    """)) {
                p.setLong(1, orderId);
                p.setInt(2, order.customerId());
                try (var r = p.executeQuery()) {
                    if (!r.next()) throw new SQLException("Representative authorization is required for this customer account.");
                }
            }
        }
        try (var p = c.prepareStatement("UPDATE custom_orders SET payment_method='ACCOUNT',updated_at=now() WHERE custom_order_id=?")) {
            p.setLong(1, orderId);
            p.executeUpdate();
        }
        CustomerAccountLedgerService.repairCustomerBalance(c,order.customerId());
        audit(c,orderId,"ACCOUNT_CHARGE","balance_due",null,order.balance(),"Outstanding balance charged to credit",
                actorId,actorName,deviceId,deviceName);
        charge.audit(c,orderId,order.balance(),actorId,actorName,deviceId,deviceName);
        SyncOutboxService.recordEvent(c,"CUSTOM_ORDER_ACCOUNT_CHARGE",
                java.util.Map.of("custom_order_id",orderId,"customer_id",order.customerId(),"amount",order.balance()),
                locationId,deviceId,actorId);
    }

    static boolean chargedToAccount(Connection c,long orderId)throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT 1 FROM custom_orders WHERE custom_order_id=? AND customer_id IS NOT NULL AND payment_method='ACCOUNT' AND pricing_state='FINAL'")) {
            ps.setLong(1,orderId);try(ResultSet rs=ps.executeQuery()){return rs.next();}
        }
    }

    private static void requireDeliveryPricing(Connection c,long orderId,int locationId,boolean approved)
            throws SQLException {
        if (!CustomOrderPricingService.pending(c,orderId,locationId)) return;
        requirePricingBeforeHeldDelivery(c,orderId,locationId);
        if (!approved) throw new SQLException("Manager approval is required to deliver an order before pricing.");
    }

    static void requirePricingBeforeHeldDelivery(Connection c,long orderId,int locationId) throws SQLException {
        Integer customerId;
        try (var query = c.prepareStatement("""
                SELECT customer_id FROM custom_orders WHERE custom_order_id=? AND location_id=? FOR UPDATE
                """)) {
            query.setLong(1,orderId);
            query.setInt(2,locationId);
            try (var row = query.executeQuery()) {
                customerId = row.next() ? row.getObject(1,Integer.class) : null;
            }
        }
        if (customerId == null) return;
        PhoneMinutesService.lockCustomer(c,customerId,false);
        if (CustomerCreditHold.isOnHold(c,customerId)) {
            throw new CustomOrderCredit.DepositRequired(
                    "Credit is on hold. Finalize pricing and collect the required deposit before delivery.");
        }
    }

    private static void adjustAccount(Connection c,Integer customer,BigDecimal delta)throws SQLException{if(customer==null)return;try(PreparedStatement ps=c.prepareStatement("UPDATE customer_accounts SET current_balance=GREATEST(COALESCE(current_balance,0)+?,0) WHERE customer_id=?")){ps.setBigDecimal(1,delta);ps.setInt(2,customer);ps.executeUpdate();}}
    private static OrderLock lockOrder(Connection c,long id,int location)throws SQLException{OrderLock o=readOrderLock(c,id,location);if("CANCELLED".equals(o.status()))throw new SQLException("Cancelled orders cannot be changed.");return o;}
    private static OrderLock readOrderLock(Connection c,long id,int location)throws SQLException{try(PreparedStatement ps=c.prepareStatement("SELECT status,COALESCE(balance_due,0) FROM custom_orders WHERE custom_order_id=? AND location_id=? FOR UPDATE")){ps.setLong(1,id);ps.setInt(2,location);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("Order was not found for this store.");return new OrderLock(rs.getString(1),money(rs.getBigDecimal(2)));}}}
    private static OrderFinancial lockFinancial(Connection c,long id,int location)throws SQLException{lockOrder(c,id,location);rejectInvoiceBilledFinance(c,id,location);try(PreparedStatement ps=c.prepareStatement("SELECT order_number,customer_id,COALESCE(total_amount,0),COALESCE(amount_paid,0),COALESCE(balance_due,0),payment_method,payment_reference FROM custom_orders WHERE custom_order_id=? AND location_id=? FOR UPDATE")){ps.setLong(1,id);ps.setInt(2,location);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("Order was not found for this store.");return new OrderFinancial(rs.getString(1),(Integer)rs.getObject(2),money(rs.getBigDecimal(3)),money(rs.getBigDecimal(4)),money(rs.getBigDecimal(5)),rs.getString(6),rs.getString(7));}}}
    private static void audit(Connection c,long id,String action,String field,Object oldV,Object newV,String reason,int uid,String user,String did,String dname)throws SQLException{try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_audit_log(custom_order_id,action_type,field_name,old_value,new_value,reason,user_id,user_name,device_id,device_name) VALUES(?,?,?,?,?,?,?,?,?,?)")){ps.setLong(1,id);ps.setString(2,action);ps.setString(3,field);ps.setString(4,oldV==null?null:oldV.toString());ps.setString(5,newV==null?null:newV.toString());ps.setString(6,reason);ps.setInt(7,uid);ps.setString(8,user);ps.setString(9,did);ps.setString(10,dname);ps.executeUpdate();}}
    private static void statusAudit(Connection c,long id,String oldV,String newV,String reason,int uid,String user,String did,String dname)throws SQLException{try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_status_history(custom_order_id,old_status,new_status,reason,user_id,user_name,device_id,device_name) VALUES(?,?,?,?,?,?,?,?)")){ps.setLong(1,id);ps.setString(2,oldV);ps.setString(3,newV);ps.setString(4,reason);ps.setInt(5,uid);ps.setString(6,user);ps.setString(7,did);ps.setString(8,dname);ps.executeUpdate();}audit(c,id,"STATUS_CHANGE","status",oldV,newV,reason,uid,user,did,dname);}
    static String aggregateProductionStatus(String current, List<String> statuses) {
        if ("CANCELLED".equals(current) || "DELIVERED".equals(current) || statuses.isEmpty()) return current;
        if (statuses.stream().allMatch("READY"::equals)) return "READY";
        if (statuses.stream().allMatch(s -> List.of("FINISHED","QUALITY_CHECKED","READY").contains(s))) return "COMPLETED";
        if (statuses.stream().anyMatch(s -> !"NOT_STARTED".equals(s))) return "IN_PROGRESS";
        return current;
    }

    static void refreshProductionOrderStatus(Connection c,long orderId,int locationId,
            int actorId,String actorName,String deviceId,String deviceName)throws SQLException {
        OrderLock order=readOrderLock(c,orderId,locationId);
        List<String> statuses=new ArrayList<>();
        try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE(production_status,'NOT_STARTED') FROM custom_order_lines WHERE custom_order_id=? AND COALESCE(return_status,'NONE')<>'FULL' AND COALESCE(delivery_status,'PENDING')<>'DELIVERED'")) {
            ps.setLong(1,orderId);
            try(ResultSet rs=ps.executeQuery()){while(rs.next())statuses.add(rs.getString(1));}
        }
        String status=aggregateProductionStatus(order.status(),statuses);
        if(status.equals(order.status()))return;
        try(PreparedStatement ps=c.prepareStatement("UPDATE custom_orders SET status=?,updated_at=CURRENT_TIMESTAMP WHERE custom_order_id=? AND location_id=?")) {
            ps.setString(1,status);ps.setLong(2,orderId);ps.setInt(3,locationId);ps.executeUpdate();
        }
        statusAudit(c,orderId,order.status(),status,"Updated from order line production progress",
                actorId,actorName,deviceId,deviceName);
    }
    private static String paymentMethod(String v)throws SQLException{v=v==null?"":v.trim().toUpperCase().replace(' ','_');if(!List.of("CASH","CARD","CHEQUE","MMG","ACCOUNT").contains(v))throw new SQLException("Unsupported payment method.");return v;}private static boolean needsReference(String v){return List.of("CARD","CHEQUE","MMG").contains(v);}static String productionStatus(String v){v=CustomOrderProductionStages.code(v);return CustomOrderProductionStages.CODES.contains(v)?v:"DESIGN_APPROVED";}private static String restock(String v){v=v==null?"":v.trim().toUpperCase().replace(' ','_');return List.of("RESTOCK","DAMAGED","CUSTOMER_KEPT","WASTE").contains(v)?v:"NO_RESTOCK";}private static boolean blank(String v){return v==null||v.isBlank();}private static String nullIfBlank(String v){return blank(v)?null:v.trim();}private static void setLong(PreparedStatement ps,int i,Long v)throws SQLException{if(v==null)ps.setNull(i,java.sql.Types.BIGINT);else ps.setLong(i,v);}private static Long nullableLong(ResultSet rs,int i)throws SQLException{long v=rs.getLong(i);return rs.wasNull()?null:v;}
    private static BigDecimal money(BigDecimal v){return CurrencyFormatter.normalize(v==null?BigDecimal.ZERO:v);}private static String fmt(BigDecimal v){return CurrencyFormatter.format(v==null?BigDecimal.ZERO:v);}
    public record OrderRow(long orderId,String orderNumber,String status,String customer,String phone,java.time.LocalDate dueDate,BigDecimal total,BigDecimal paid,BigDecimal balance,String paymentMethod,String paymentReference,String paymentStatus,String assignedTo,String takenBy,long createdAtEpochMillis,String pricingState,String productionStates,String deliveryStates,Integer assignedUserId){
        public OrderRow(long orderId,String orderNumber,String status,String customer,String phone,java.time.LocalDate dueDate,BigDecimal total,BigDecimal paid,BigDecimal balance,String paymentMethod,String paymentReference,String paymentStatus,String assignedTo,String takenBy,long createdAtEpochMillis,String pricingState,String productionStates,String deliveryStates){this(orderId,orderNumber,status,customer,phone,dueDate,total,paid,balance,paymentMethod,paymentReference,paymentStatus,assignedTo,takenBy,createdAtEpochMillis,pricingState,productionStates,deliveryStates,null);}
        public OrderRow(long orderId,String orderNumber,String status,String customer,String phone,java.time.LocalDate dueDate,BigDecimal total,BigDecimal paid,BigDecimal balance,String paymentMethod,String paymentReference,String paymentStatus,String assignedTo,String takenBy,long createdAtEpochMillis,String pricingState){this(orderId,orderNumber,status,customer,phone,dueDate,total,paid,balance,paymentMethod,paymentReference,paymentStatus,assignedTo,takenBy,createdAtEpochMillis,pricingState,null,null);}
        public OrderRow(long orderId,String orderNumber,String status,String customer,String phone,java.time.LocalDate dueDate,BigDecimal total,BigDecimal paid,BigDecimal balance,String paymentMethod,String paymentReference,String paymentStatus,String assignedTo,String takenBy,long createdAtEpochMillis){this(orderId,orderNumber,status,customer,phone,dueDate,total,paid,balance,paymentMethod,paymentReference,paymentStatus,assignedTo,takenBy,createdAtEpochMillis,"FINAL");}
        public boolean pricePending(){return "PENDING".equals(pricingState);}
    }
    public record ReturnLine(long lineId,String item,String variant,BigDecimal lineTotal,BigDecimal returned,BigDecimal remaining){}public record DeliveryLine(long lineId,String item,String variant,String deliveryStatus,String returnStatus){}public record ProductionLine(long lineId,String item,String variant,String productionStatus,String deliveryStatus){}
    public record ReturnRequest(long lineId,BigDecimal amount,boolean partial,String restockAction){}private record OrderLock(String status,BigDecimal balance){}private record OrderFinancial(String number,Integer customerId,BigDecimal total,BigDecimal paid,BigDecimal balance,String method,String reference){}private record ReturnWork(long lineId,Long itemId,Long variantId,String item,String variant,BigDecimal total,BigDecimal returned,BigDecimal amount,boolean partial,String restock){}
}

package services;

import java.sql.*;
import java.util.*;

/** Structured, store-scoped read model; legacy text details remain available. */
public final class CustomOrderDetailsService {
    private CustomOrderDetailsService() {}
    public static Map<String,Object> read(Connection c,long id,int location)throws SQLException {
        return read(c,id,location,null);
    }

    static Map<String,Object> read(Connection c,long id,int location,Integer customer)throws SQLException {
        var summaries=rows(c,"SELECT created_at,delivered_at,completed_at,location_name,assigned_at,assigned_by_name,cancelled_at,cancelled_by_name,cancellation_reason,source_invoice_id,source_quotation_id,minimum_deposit_required,deposit_override_reason,deposit_override_by_name,custom_order_id,customer_id,loyalty_discount_amount,order_number,customer_name,customer_phone,taken_by_name,display_status AS status,due_date,assigned_to_user_id,assigned_to_name,payment_method,payment_status,payment_reference,total_amount,amount_paid,balance_due,order_notes,invoice_billed,pricing_state,pricing_defer_reason,pricing_defer_by_name,pricing_finalized_at,pricing_finalized_by_name FROM " + LanCustomOrderWorkflowService.ORDERS_WITH_DELIVERY_STATUS + " orders WHERE custom_order_id=? AND location_id=? AND (?::integer IS NULL OR customer_id=?)",id,location,customer,customer);
        if(summaries.isEmpty())throw new SQLException("Order was not found for this store.");
        Map<String,Object> result=new LinkedHashMap<>();result.put("summary",summaries.get(0));
        result.put("lines",rows(c,"SELECT custom_order_line_id,custom_item_id,custom_variant_id,width_value,length_value,dimension_unit,area_value,area_unit,area_price,item_name,variant_name,item_size,item_color,base_item_price,unit_price,line_total,production_status,delivery_status,return_status,returned_amount,customization_details,order_instructions FROM custom_order_lines WHERE custom_order_id=? ORDER BY sort_order,custom_order_line_id",id));
        result.put("files",rows(c,"SELECT file_id,custom_order_line_id,filename,content_type,byte_size,sha256 FROM custom_order_files WHERE custom_order_id=? AND removed_at IS NULL AND deleted_at IS NULL ORDER BY filename,sha256",id));
        if(customer!=null)result.put("proofs",orderProofs(c,id));
        result.put("addons",rows(c,"SELECT a.custom_order_line_id,a.print_material_name,a.print_size_name,a.print_description,a.print_charge FROM custom_order_line_print_addons a JOIN custom_order_lines l ON l.custom_order_line_id=a.custom_order_line_id WHERE l.custom_order_id=? ORDER BY a.sort_order,a.custom_order_line_print_addon_id",id));
        result.put("payments",rows(c,"SELECT p.custom_order_payment_id,p.created_at,p.payment_action,p.payment_amount,p.payment_method,p.payment_reference,p.taken_by_name,p.void_reason,p.voided_at,l.name AS payment_store,EXISTS(SELECT 1 FROM custom_order_audit_log a WHERE a.custom_order_id=p.custom_order_id AND a.action_type='PAYMENT_REVERSAL' AND a.field_name='custom_order_payment_id' AND a.old_value=p.custom_order_payment_id::text) AS reversed FROM custom_order_payments p LEFT JOIN locations l ON l.location_id=p.payment_store_id WHERE p.custom_order_id=? ORDER BY p.created_at DESC,p.custom_order_payment_id DESC",id));
        result.put("activity",rows(c,"SELECT created_at,action_type,field_name,old_value,new_value,user_name,reason FROM custom_order_audit_log WHERE custom_order_id=? ORDER BY created_at DESC",id));
        result.put("deliveries",rows(c,"SELECT d.delivered_at,d.item_name,d.device_name,d.delivered_by_name,d.delivery_notes,l.name AS delivery_store FROM custom_order_line_deliveries d LEFT JOIN locations l ON l.location_id=d.delivery_store_id WHERE d.custom_order_id=? ORDER BY d.delivered_at DESC",id));
        result.put("production",rows(c,"SELECT created_at,item_name,old_status,new_status,device_name,updated_by_name,notes FROM custom_order_line_production_history WHERE custom_order_id=? ORDER BY created_at DESC",id));
        result.put("returns",rows(c,"SELECT created_at,item_name,return_type,refund_amount,restock_action,created_by_name,reason FROM custom_order_line_returns WHERE custom_order_id=? ORDER BY created_at DESC",id));
        result.put("authorization",rows(c,"SELECT representative_name,captured_at,captured_by_name,device_name,unsigned_reason,signature_purged_at,signature_png IS NOT NULL AS has_signature FROM customer_charge_authorizations WHERE document_type='CUSTOM_ORDER' AND document_id=?",id));
        return result;
    }
    static List<Map<String,Object>> orderProofs(Connection c,long order)throws SQLException {
        return rows(c,"SELECT proof_id,custom_order_line_id,filename,revision,status,feedback,created_at,decided_at FROM custom_order_design_proofs WHERE custom_order_id=? AND deleted_at IS NULL ORDER BY custom_order_line_id,revision DESC",order);
    }
    private static List<Map<String,Object>> rows(Connection c,String sql,Object... args)throws SQLException {
        List<Map<String,Object>> rows=new ArrayList<>();try(var p=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);try(var r=p.executeQuery()){while(r.next()){Map<String,Object> row=new LinkedHashMap<>();for(int i=1;i<=r.getMetaData().getColumnCount();i++){Object value=r.getObject(i);if(value instanceof Timestamp t)value=t.toInstant().toString();else if(value instanceof java.sql.Date d)value=d.toString();row.put(r.getMetaData().getColumnLabel(i),value);}rows.add(row);}}}return rows;
    }
}

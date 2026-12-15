package services;

import com.google.gson.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static services.StorefrontService.*;

/** Private, live projection for one store. Never depends on or adds to public catalog snapshots. */
final class CustomerDashboard {
    private static final int PAGE_SIZE=50;
    private CustomerDashboard() {}

    static JsonObject read(Connection c, int location, JsonObject session) throws SQLException {
        return read(c,location,session,0);
    }

    static JsonObject read(Connection c, int location, JsonObject session,int beforeReceipt) throws SQLException {
        UUID auth=UUID.fromString(text(session,"id")), customer=UUID.fromString(text(session,"customerUuid"));
        var detail=one(rows(c,"""
            SELECT ca.customer_id, ca.current_balance AS balance
            FROM customer_accounts ca
            WHERE ca.sync_uuid=? AND ca.is_active AND ca.customer_id=public.canonical_customer_id(ca.customer_id)
              AND NOT EXISTS (SELECT 1 FROM storefront.customer_links l WHERE l.location_id=?
                AND ((l.auth_id=? AND l.customer_uuid<>?) OR (l.customer_uuid=? AND l.auth_id<>?)))
            """,customer,location,auth,customer,customer,auth));
        var store=one(rows(c,"""
            SELECT l.location_id AS "locationId",l.name,COALESCE(s.currency,'GYD') AS currency
            FROM locations l LEFT JOIN storefront.settings s ON s.location_id=l.location_id WHERE l.location_id=?
            """,location));
        String now=Instant.now().toString();
        store.addProperty("capturedAt",now);
        JsonObject result=new JsonObject(),profile=new JsonObject();
        result.addProperty("dashboardVersion",1);
        for(String key:List.of("name","phone","email","displayName","contactPhone","contactEmail"))
            if(session.has(key))profile.add(key,session.get(key));
        result.add("customer",profile);
        result.addProperty("capturedAt",now);
        var stores=new JsonArray();stores.add(store);result.add("stores",stores);
        for(String key:List.of("receipts","orders","quoteRequests","designApprovals","designApprovalHistory","favorites"))
            result.add(key,new JsonArray());
        if(!detail.has("customer_id")){
            store.addProperty("needsAttention",true);
            return result;
        }
        int customerId=integer(detail,"customer_id");
        result.add("receipts",receipts(c,location,customerId,store,now,beforeReceipt));
        if(beforeReceipt>0)return result;
        store.add("balance",detail.get("balance"));
        profile.add("balance",detail.get("balance"));
        result.add("orders",rows(c,"""
            SELECT order_id,status,quote,total,created_at,expires_at,receipt_number,location_id
            FROM storefront.orders WHERE auth_id=? AND customer_uuid=? AND location_id=?
            ORDER BY created_at DESC LIMIT 200
            """,auth,customer,location));
        result.add("quoteRequests",StorefrontQuoteRequests.customer(c,auth));
        result.add("designApprovals",StorefrontQuoteProofs.customer(c,auth));
        result.add("designApprovalHistory",StorefrontQuoteProofs.history(c,auth));
        result.add("favorites",StorefrontFavorites.list(c,location,auth));
        // The loyalty authority accounts for all stores. Never sum two copies of the same ledger.
        try{
            if(LoyaltyService.settings(c).enabled())result.add("rewards",rewards(LoyaltyService.balance(c,customerId,location)));
        }catch(Exception unavailable){
            var status=new JsonObject();status.addProperty("unavailable",true);result.add("rewards",status);
        }
        return result;
    }

    private static JsonArray receipts(Connection c,int location,int customerId,JsonObject store,String now,int beforeReceipt)throws SQLException{
        var receipts=rows(c,"""
            SELECT s.sale_id AS id,s.receipt_number AS number,s.created_at AS date,
              s.total_amount AS total,s.payment_status AS status,s.payment_method AS method,s.status AS "saleStatus",
              s.subtotal_amount AS subtotal,s.discount_amount AS discount,s.vat_amount AS vat,s.amount_paid AS paid,s.returned_amount AS returned,
              COALESCE((SELECT jsonb_agg(jsonb_build_object('name',COALESCE(NULLIF(si.item_name,''),p.name,'Item'),
                'quantity',si.quantity,'price',si.unit_price,'discount',si.discount_amount) ORDER BY si.sale_item_id)
                FROM sale_items si LEFT JOIN products p ON p.product_id=si.product_id WHERE si.sale_id=s.sale_id),'[]'::jsonb) AS lines
            FROM sales s WHERE s.location_id=? AND s.customer_id=?
              AND (?=0 OR (s.created_at,s.sale_id)<(
                SELECT p.created_at,p.sale_id FROM sales p WHERE p.sale_id=? AND p.location_id=? AND p.customer_id=?))
            ORDER BY s.created_at DESC,s.sale_id DESC LIMIT ?
            """,location,customerId,beforeReceipt,beforeReceipt,location,customerId,PAGE_SIZE+1);
        if(receipts.size()>PAGE_SIZE){
            receipts.remove(PAGE_SIZE);
            store.add("beforeReceipt",receipts.get(PAGE_SIZE-1).getAsJsonObject().get("id"));
        }
        for(var row:receipts){
            var receipt=row.getAsJsonObject();
            receipt.addProperty("locationId",location);receipt.addProperty("storeName",text(store,"name"));
            receipt.addProperty("currency",text(store,"currency"));receipt.addProperty("capturedAt",now);
        }
        return receipts;
    }

    static JsonObject rewards(JsonObject balance){
        var out=new JsonObject();
        for(String field:List.of("points","value","pendingPoints","reservedPoints","localPendingDocuments"))
            if(balance.has(field))out.add(field,balance.get(field));
        var history=new JsonArray();
        for(var entry:balance.getAsJsonArray("history")){
            var movement=new JsonObject();
            for(String field:List.of("kind","points"))movement.add(field,entry.getAsJsonObject().get(field));
            // Peers return PostgreSQL timestamps, which Safari cannot reliably parse.
            String at=text(entry.getAsJsonObject(),"at").replace(' ','T');
            try{movement.addProperty("at",java.time.OffsetDateTime.parse(at).toInstant().toString());}
            catch(java.time.format.DateTimeParseException invalid){movement.addProperty("at","");}
            history.add(movement);
        }
        out.add("history",history);
        return out;
    }
}

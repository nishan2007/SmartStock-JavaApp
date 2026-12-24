package services;

import com.google.gson.JsonObject;
import managers.ServerReceiptNumberManager.ReceiveNumber;
import services.LanApiClient.TransferCustom;
import services.LanApiClient.TransferLine;

import java.math.BigDecimal;
import java.sql.*;

final class TransferStock {
    private TransferStock() {}

    static final String INSERT = """
            INSERT INTO store_transfer_items(transfer_id,product_id,quantity,custom_item_id,custom_variant_id)
            VALUES(?,?,?,?,?)
            """;
    static final String SELECT = """
            SELECT product_id,quantity,custom_item_id,custom_variant_id FROM store_transfer_items
            WHERE transfer_id=? ORDER BY product_id,custom_item_id,custom_variant_id
            """;

    static TransferLine read(ResultSet rs) throws SQLException {
        return new TransferLine(rs.getInt(1),rs.getInt(2),custom(rs,3));
    }

    static TransferCustom custom(ResultSet rs,int index) throws SQLException {
        Long id=rs.getObject(index,Long.class);
        return id==null?null:new TransferCustom(id,rs.getObject(index+1,Long.class));
    }

    static void batch(PreparedStatement ps,long id,TransferLine line) throws SQLException {
        TransferCustom custom=line.custom();
        ps.setLong(1,id);
        ps.setObject(2,custom==null?line.productId():null);
        ps.setInt(3,line.quantity());
        ps.setObject(4,custom==null?null:custom.itemId());
        ps.setObject(5,custom==null?null:custom.variantId());
        ps.addBatch();
    }

    // Local IDs are only used on the source. Match the destination catalog by parent SKU, name and variant SKU.
    static JsonObject envelope(Connection c,TransferLine line,boolean requireActive) throws SQLException {
        JsonObject row=new JsonObject();
        row.addProperty("quantity",line.quantity());
        TransferCustom key=line.custom();
        if(key==null){
            row.addProperty("product_id",line.productId());
            return row;
        }
        try(var ps=c.prepareStatement("""
                SELECT i.sku,i.item_name,v.sku FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v ON v.custom_item_id=i.custom_item_id AND v.custom_variant_id=?
                WHERE i.custom_item_id=? AND (NOT ? OR (i.product_type='INVENTORY' AND i.is_active
                  AND i.has_variants=(v.custom_variant_id IS NOT NULL) AND COALESCE(v.is_active,true)))
                FOR SHARE OF i
                """)){
            ps.setObject(1,key.variantId());
            ps.setLong(2,key.itemId());
            ps.setBoolean(3,requireActive);
            try(var rs=ps.executeQuery()){
                if(!rs.next() || blank(rs.getString(1)) || (key.variantId()!=null && blank(rs.getString(3))))
                    throw new SQLException("Active custom inventory with a matching SKU is required.","22023");
                row.addProperty("custom_item_id",key.itemId());
                row.addProperty("custom_sku",rs.getString(1));
                row.addProperty("custom_name",rs.getString(2));
                if(key.variantId()!=null){
                    row.addProperty("custom_variant_id",key.variantId());
                    row.addProperty("variant_sku",rs.getString(3));
                }
            }
        }
        return row;
    }

    private static boolean blank(String value){return value==null || value.isBlank();}

    static TransferLine decode(Connection c,JsonObject row,boolean destination) throws SQLException {
        int qty=row.get("quantity").getAsInt();
        if(qty<1 || qty>1_000_000)throw new SQLException("Invalid transfer quantity.");
        if(!row.has("custom_item_id")){
            int product=row.get("product_id").getAsInt();
            if(product<=0)throw new SQLException("Invalid transfer product.");
            return new TransferLine(product,qty);
        }
        if(row.has("product_id") || row.has("variant_sku")!=row.has("custom_variant_id"))
            throw new SQLException("Invalid custom transfer identity.");
        TransferCustom key=new TransferCustom(row.get("custom_item_id").getAsLong(),
                row.has("custom_variant_id")?row.get("custom_variant_id").getAsLong():null);
        if(destination){
            try(var ps=c.prepareStatement("""
                    SELECT i.custom_item_id,v.custom_variant_id FROM custom_order_items i
                    LEFT JOIN custom_order_item_variants v ON v.custom_item_id=i.custom_item_id AND v.sku=?
                    WHERE i.sku=? AND i.item_name=? AND i.product_type='INVENTORY' AND i.is_active
                      AND i.has_variants=? AND (NOT i.has_variants OR v.is_active)
                    """)){
                ps.setString(1,key.variantId()==null?null:row.get("variant_sku").getAsString());
                ps.setString(2,row.get("custom_sku").getAsString());
                ps.setString(3,row.get("custom_name").getAsString());
                ps.setBoolean(4,key.variantId()!=null);
                try(var rs=ps.executeQuery()){
                    if(!rs.next())throw new SQLException("Matching custom inventory is unavailable locally.");
                    key=custom(rs,1);
                    if(rs.next())throw new SQLException("Ambiguous custom inventory SKU.");
                }
            }
        }
        return new TransferLine(0,qty,key);
    }

    static void move(Connection c,TransferCustom key,int location,int delta,String note,
                     String user,int userId,String device,ReceiveNumber receipt) throws SQLException {
        CustomItemStockService.move(c,key.itemId(),key.variantId(),location,BigDecimal.valueOf(delta),BigDecimal.ZERO,false);
        try(var ps=c.prepareStatement("""
                INSERT INTO custom_order_item_movements(custom_item_id,custom_variant_id,location_id,change_qty,
                    reason,note,user_name,user_id,device_id,receive_id,receive_device_id,receive_sequence,variant_name)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,(SELECT variant_name FROM custom_order_item_variants WHERE custom_variant_id=?))
                """)){
            ps.setLong(1,key.itemId());
            ps.setObject(2,key.variantId());
            ps.setInt(3,location);
            ps.setInt(4,delta);
            ps.setString(5,receipt==null?"TRANSFER_OUT":"INVENTORY_ENTRY");
            ps.setString(6,note);
            ps.setString(7,user);
            ps.setInt(8,userId);
            ps.setString(9,device);
            ps.setString(10,receipt==null?null:receipt.receiveId());
            ps.setString(11,receipt==null?null:receipt.deviceId());
            ps.setObject(12,receipt==null?null:receipt.sequence());
            ps.setObject(13,key.variantId());
            ps.executeUpdate();
        }
    }
}

package services;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;

/** Store-owned price validation and stock movements for regular products customized on an order. */
public final class CustomOrderInventoryService {
    private CustomOrderInventoryService() {}

    static final class InsufficientStock extends SQLException {
        InsufficientStock(String itemName, long requested, long available) {
            super("Insufficient stock for " + itemName + ". This order needs " + requested
                    + " and this store has " + available + " on hand. Update the order quantity or receive stock before saving.");
        }
    }

    public static ServerCustomOrderDataService.OrderLineRequest validate(Connection c,
            ServerCustomOrderDataService.OrderLineRequest line, boolean pending) throws SQLException {
        if (line == null || line.inventoryProductId() == null) return line;
        if (line.customerItem()!=null || line.customItemId()!=null || line.customVariantId()!=null || !"FIXED".equals(line.pricingType()))
            throw new SQLException("Inventory order lines must reference only a regular product.");
        try (var p=c.prepareStatement("SELECT name,price,size,color FROM products WHERE product_id=? AND is_active AND COALESCE(product_type,'INVENTORY') IN ('INVENTORY','SERVICE','NON_INVENTORY') FOR SHARE")) {
            p.setInt(1,line.inventoryProductId());
            try (var r=p.executeQuery()) {
                if (!r.next()) throw new SQLException("This inventory item is no longer available.");
                BigDecimal price=r.getBigDecimal(2);
                if (price==null || price.signum()<0) throw new SQLException("This inventory item needs a selling price.");
                BigDecimal entered=line.baseItemPrice();
                if (!pending && (entered==null || entered.signum()<0)) throw new SQLException("Enter a non-negative item price.");
                if (!pending && (entered==null || entered.compareTo(price)!=0)) {
                    if (line.priceOverridePrice()==null || line.priceOverridePrice().compareTo(entered)!=0 || line.priceOverrideReason()==null || line.priceOverrideReason().isBlank())
                        throw new SQLException("The inventory selling price changed. Select the item again or approve a price override.");
                }
                BigDecimal addons=BigDecimal.ZERO;
                for (var addon:line.printAddons()==null?java.util.List.<ServerCustomOrderDataService.PrintAddonRequest>of():line.printAddons()) {
                    if (addon==null || addon.printCharge()==null || addon.printCharge().signum()<0) throw new SQLException("Enter a valid add-on charge.");
                    addons=addons.add(addon.printCharge());
                }
                if (!pending && (line.originalLineTotal()==null || entered.add(addons).compareTo(line.originalLineTotal())!=0
                        || line.printCharge()==null || line.printCharge().compareTo(addons)!=0))
                    throw new SQLException("Inventory item total must equal its selling price plus add-ons.");
                var json=LanJson.create().toJsonTree(line).getAsJsonObject();
                json.addProperty("itemName",r.getString(1));json.addProperty("itemSize",r.getString(3));json.addProperty("itemColor",r.getString(4));
                json.addProperty("originalBasePrice",price);
                if (pending) {json.addProperty("baseItemPrice",price);json.addProperty("areaPrice",price);}
                return LanJson.create().fromJson(json,ServerCustomOrderDataService.OrderLineRequest.class);
            }
        }
    }

    static boolean tracksStock(Connection c, int product) throws SQLException {
        try (var p = c.prepareStatement("SELECT COALESCE(product_type,'INVENTORY') FROM products WHERE product_id=? FOR SHARE")) {
            p.setInt(1, product);
            try (var rows = p.executeQuery()) {
                if (!rows.next()) throw new SQLException("Product no longer exists.");
                return switch (rows.getString(1)) {
                    case "INVENTORY" -> true;
                    case "SERVICE", "NON_INVENTORY" -> false;
                    default -> throw new SQLException("Unsupported product type.");
                };
            }
        }
    }

    public static void consume(Connection c,long order,long line,Integer product,Integer location,Integer uid,String user,String device,String deviceName) throws SQLException {
        if(product==null || !tracksStock(c,product))return;
        consume(c,order,line,product,1,location,uid,user,device,deviceName,null);
    }

    static void consume(Connection c,long order,long line,int product,int quantity,int location,Integer uid,
                        String user,String device,String deviceName,String partName) throws SQLException {
        try(var p=c.prepareStatement("""
                UPDATE inventory SET quantity_on_hand=quantity_on_hand-?,updated_at=now()
                WHERE product_id=? AND location_id=? AND quantity_on_hand>=?
                """)) {
            p.setInt(1,quantity);p.setInt(2,product);p.setInt(3,location);p.setInt(4,quantity);
            if(p.executeUpdate()!=1) {
                if(partName!=null)throw new SQLException("Insufficient stock for "+partName+".","SS001");
                throw new SQLException("Insufficient inventory for this custom order. Refresh the item quantity.");
            }
        }
        movement(c,product,location,-quantity,order,line,uid,user,device,deviceName,"Custom order item issued");
    }

    /** Returns true for product lines, including lines already restocked by an earlier refund. */
    public static boolean restock(Connection c,long order,long line,int location,int uid,String user,String device,String deviceName,String reason) throws SQLException {
        Integer product;
        CustomOrderQuickPicks.Quote quickPick;
        try(var p=c.prepareStatement("SELECT inventory_product_id,inventory_restocked,quick_pick_snapshot,stock_source_store_id FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=? FOR UPDATE")) {
            p.setLong(1,order);p.setLong(2,line);
            try(var r=p.executeQuery()) {
                if(!r.next())return false;
                Integer source=r.getObject(4,Integer.class);
                if(source!=null&&source!=location){
                    if(!r.getBoolean(2))CrossStoreOrderStock.restock(c,order,line,location,source);
                    return true;
                }
                product=(Integer)r.getObject(1);
                quickPick=product==null?LanJson.create().fromJson(r.getString(3),CustomOrderQuickPicks.Quote.class):null;
                if(product==null&&quickPick==null)return false;
                if(r.getBoolean(2))return true;
            }
        }
        if(quickPick==null) {
            if(!tracksStock(c,product))return true;
            restore(c,order,line,product,1,location,uid,user,device,deviceName,reason);
        } else {
            for(var part:quickPick.parts())restore(c,order,line,part.productId(),part.quantity()*quickPick.quantity(),location,uid,user,device,deviceName,reason);
        }
        try(var p=c.prepareStatement("UPDATE custom_order_lines SET inventory_restocked=true WHERE custom_order_line_id=?")) {
            p.setLong(1,line);p.executeUpdate();
        }
        return true;
    }

    private static void restore(Connection c,long order,long line,int product,int quantity,int location,int uid,
                                String user,String device,String deviceName,String reason) throws SQLException {
        try(var p=c.prepareStatement("""
                INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES(?,?,?)
                ON CONFLICT(product_id,location_id) DO UPDATE
                  SET quantity_on_hand=inventory.quantity_on_hand+EXCLUDED.quantity_on_hand,updated_at=now()
                """)) {
            p.setInt(1,product);p.setInt(2,location);p.setInt(3,quantity);p.executeUpdate();
        }
        movement(c,product,location,quantity,order,line,uid,user,device,deviceName,reason);
    }

    private static void movement(Connection c,int product,int location,int quantity,long order,long line,Integer uid,String user,String device,String deviceName,String reason) throws SQLException {
        try(var p=c.prepareStatement("INSERT INTO inventory_movements(product_id,location_id,change_qty,reason,note,user_id,user_name,device_id,device_name) VALUES(?,?,?,?,?,?,?,?,?)")) {
            p.setInt(1,product);p.setInt(2,location);p.setInt(3,quantity);p.setString(4,quantity<0?"CUSTOM_ORDER":"RETURN_RESTOCK");
            p.setString(5,"custom_order_id="+order+"; custom_order_line_id="+line+"; "+reason);p.setObject(6,uid);p.setString(7,user);p.setString(8,device);p.setString(9,deviceName);p.executeUpdate();
        }
    }
}

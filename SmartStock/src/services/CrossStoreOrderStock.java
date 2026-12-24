package services;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Moves the original line deduction between store ledgers. */
final class CrossStoreOrderStock {
    record Part(String kind,String identity,String variant,String name,int quantity,long originItem,Long originVariant) {}
    record Line(long id,String item,String variant,boolean usesStock,int sourceStoreId,boolean canChange,List<Part> parts) {}
    record Move(long line, boolean toAssigned, List<Part> parts) {}
    record Job(UUID id,long order,int origin,int target,String action,JsonObject payload) {}
    private record Product(long id,Long variant) {}

    private CrossStoreOrderStock() {}

    static List<Line> lines(Connection c,int local,long order)throws SQLException {
        List<Line> out=new ArrayList<>();
        try(var p=c.prepareStatement("""
                SELECT l.custom_order_line_id,l.item_name,l.variant_name,l.inventory_product_id,l.quick_pick_snapshot::text,
                       i.sku,v.sku,i.item_name,i.product_type,COALESCE(l.stock_source_store_id,o.location_id),
                       COALESCE(l.production_status,'NOT_STARTED')='NOT_STARTED'
                         AND COALESCE(l.delivery_status,'PENDING')<>'DELIVERED'
                         AND COALESCE(l.return_status,'NONE')='NONE' AND NOT l.inventory_restocked,
                       i.custom_item_id,v.custom_variant_id
                FROM custom_order_lines l JOIN custom_orders o USING(custom_order_id)
                LEFT JOIN custom_order_items i ON i.custom_item_id=l.custom_item_id
                LEFT JOIN custom_order_item_variants v ON v.custom_variant_id=l.custom_variant_id
                WHERE o.location_id=? AND o.custom_order_id=? AND o.order_type='CUSTOM'
                ORDER BY l.sort_order,l.custom_order_line_id
                """)){
            p.setInt(1,local);p.setLong(2,order);
            try(var r=p.executeQuery()){
                while(r.next()){
                    List<Part> parts=new ArrayList<>();
                    Integer product=r.getObject(4,Integer.class);
                    String kit=r.getString(5);
                    if(product!=null){
                        if(CustomOrderInventoryService.tracksStock(c,product))parts.add(regular(c,product,1));
                    }
                    else if(kit!=null&&!"null".equals(kit)){
                        var quote=LanJson.create().fromJson(kit,CustomOrderQuickPicks.Quote.class);
                        for(var part:quote.parts())parts.add(regular(c,part.productId(),
                                Math.multiplyExact(part.quantity(),quote.quantity())));
                    }else if("INVENTORY".equals(r.getString(9))){
                        parts.add(new Part("CUSTOM",r.getString(6),r.getString(7),r.getString(8),1,
                                r.getLong(12),r.getObject(13,Long.class)));
                    }
                    out.add(new Line(r.getLong(1),r.getString(2),r.getString(3),!parts.isEmpty(),r.getInt(10),
                            r.getBoolean(11),List.copyOf(parts)));
                }
            }
        }
        return List.copyOf(out);
    }

    private static Part regular(Connection c,int id,int quantity)throws SQLException {
        try(var p=c.prepareStatement("SELECT catalog_uid,name FROM products WHERE product_id=?")){
            p.setInt(1,id);
            try(var r=p.executeQuery()){
                if(!r.next())throw new SQLException("An order item is missing from the inventory catalog.");
                return new Part("REGULAR",r.getString(1),null,r.getString(2),quantity,id,null);
            }
        }
    }

    static JsonObject queueAssignment(Connection c,int local,long order,int target,int actor,String name,
                                      String device,String deviceName,JsonObject selection)throws Exception {
        if(local==target||CrossStoreOrders.stores(c,local).stream().noneMatch(store->store.locationId()==target))
            throw CrossStoreOrders.rejected("Select a connected store.");
        int version=CrossStoreOrderPeer.request(target,"CAPABILITIES",new JsonObject()).get("version").getAsInt();
        if(version<2)throw CrossStoreOrders.rejected("Update Orders at the other store before changing stock sources.");
        return prepareAssignment(c,local,order,target,actor,name,device,deviceName,selection);
    }

    static JsonObject prepareAssignment(Connection c,int local,long order,int target,int actor,String name,
                                        String device,String deviceName,JsonObject selection)throws Exception {
        if(c.getAutoCommit())throw new IllegalStateException("Stock assignment requires a transaction.");
        try(var p=c.prepareStatement("""
                SELECT assigned_store_id,status FROM custom_orders
                WHERE custom_order_id=? AND location_id=? AND order_type='CUSTOM' FOR UPDATE
                """)){
            p.setLong(1,order);p.setInt(2,local);
            try(var r=p.executeQuery()){
                if(!r.next()||List.of("DELIVERED","CANCELLED").contains(r.getString(2)))
                    throw CrossStoreOrders.rejected("This order cannot be assigned.");
                Integer assigned=r.getObject(1,Integer.class);
                if(assigned!=null&&assigned!=target)throw CrossStoreOrders.rejected("The order is already assigned to another store.");
            }
        }
        if("QUEUED".equals(state(c,order).get("state").getAsString()))
            throw CrossStoreOrders.rejected("A stock assignment is already pending.");
        var current=lines(c,local,order);
        var moves=new ArrayList<Move>();
        int matched=0;
        for(Line line:current){
            var supplied=selection.get(Long.toString(line.id));
            if(supplied==null)continue;
            matched++;
            int store=supplied.getAsInt();
            if(!line.usesStock||(store!=local&&store!=target))
                throw CrossStoreOrders.rejected("Select a valid stock source for each item.");
            if(store==line.sourceStoreId)continue;
            if(!line.canChange)throw CrossStoreOrders.rejected("Stock sources can change only before production or delivery.");
            moves.add(new Move(line.id,store==target,line.parts));
        }
        if(matched!=selection.size())throw CrossStoreOrders.rejected("The items changed. Reload the order and try again.");
        if(moves.isEmpty()){
            CrossStoreOrders.saveAssignment(c,local,order,target,actor,name,device,deviceName);
            return stateValue("COMPLETE",null);
        }
        var payload=new JsonObject();
        payload.addProperty("actor",actor);payload.addProperty("name",name);
        payload.addProperty("device",device);payload.addProperty("deviceName",deviceName);
        payload.add("moves",LanJson.create().toJsonTree(moves));
        // Reserve stock that is moving back before the other store releases its deduction.
        for(Move move:moves)if(!move.toAssigned)apply(c,local,local,order,move,-1);
        enqueue(c,order,local,target,"ASSIGN",payload);
        return stateValue("QUEUED",null);
    }

    private static void enqueue(Connection c,long order,int origin,int target,String action,JsonObject payload)throws SQLException {
        UUID id=UUID.randomUUID();
        payload.addProperty("operationId",id.toString());
        payload.addProperty("orderId",order);
        payload.addProperty("stockAction",action);
        try(var p=c.prepareStatement("""
                INSERT INTO cross_store_order_stock_jobs(operation_id,order_id,origin_store_id,target_store_id,action,payload)
                VALUES(?,?,?,?,?,?::jsonb)
                """)){
            p.setObject(1,id);p.setLong(2,order);p.setInt(3,origin);p.setInt(4,target);p.setString(5,action);
            p.setString(6,payload.toString());p.executeUpdate();
        }
    }

    static void restock(Connection c,long order,long line,int local,int source)throws SQLException {
        var item=lines(c,local,order).stream().filter(candidate->candidate.id==line).findFirst().orElseThrow();
        if(!item.usesStock)throw new SQLException("The assigned stock item could not be resolved.");
        JsonObject payload=new JsonObject();
        payload.add("moves",LanJson.create().toJsonTree(List.of(new Move(line,false,item.parts))));
        enqueue(c,order,local,source,"RESTOCK",payload);
        try(var p=c.prepareStatement("UPDATE custom_order_lines SET inventory_restocked=true WHERE custom_order_line_id=?")){
            p.setLong(1,line);p.executeUpdate();
        }
    }

    static boolean remotelySourced(Connection c,long line,int local)throws SQLException {
        try(var p=c.prepareStatement("SELECT 1 FROM custom_order_lines WHERE custom_order_line_id=? AND stock_source_store_id<>?")){
            p.setLong(1,line);p.setInt(2,local);
            try(var r=p.executeQuery()){return r.next();}
        }
    }

    static JsonObject serve(Connection c,int local,int origin,JsonObject payload)throws Exception {
        UUID id=UUID.fromString(payload.get("operationId").getAsString());
        String hash=LanSecurity.sha256(payload.toString());
        long order=payload.get("orderId").getAsLong();
        try(var p=c.prepareStatement("SELECT pg_advisory_xact_lock(?)")){
            p.setLong(1,id.getMostSignificantBits());p.execute();
        }
        try(var p=c.prepareStatement("""
                SELECT origin_store_id,body_hash,error FROM cross_store_order_stock_receipts WHERE operation_id=?
                """)){
            p.setObject(1,id);
            try(var r=p.executeQuery()){
                if(r.next()){
                    if(r.getInt(1)!=origin||!hash.equals(r.getString(2)))throw new SecurityException("Stock operation mismatch.");
                    String error=r.getString(3);
                    return stateValue(error==null?"COMPLETE":"REJECTED",error);
                }
            }
        }
        String error=null;
        var savepoint=c.setSavepoint();
        try {
            String action=payload.get("stockAction").getAsString();
            if(!List.of("ASSIGN","RESTOCK").contains(action))throw new SQLException("Unknown stock operation.","22023");
            for(Move move:parseMoves(payload).stream().sorted(Comparator.comparing(Move::toAssigned)).toList()){
                if("RESTOCK".equals(action)&&move.toAssigned)throw new SQLException("Restock cannot remove inventory.","22023");
                apply(c,local,origin,order,move,move.toAssigned?-1:1);
            }
        }catch(SQLException invalid){
            if(!"22023".equals(invalid.getSQLState()))throw invalid;
            c.rollback(savepoint);
            error=invalid.getMessage();
        }
        try(var p=c.prepareStatement("INSERT INTO cross_store_order_stock_receipts(operation_id,origin_store_id,body_hash,error) VALUES(?,?,?,?)")){
            p.setObject(1,id);p.setInt(2,origin);p.setString(3,hash);p.setString(4,error);p.executeUpdate();
        }
        return stateValue(error==null?"COMPLETE":"REJECTED",error);
    }

    private static List<Move> parseMoves(JsonObject payload)throws SQLException {
        var moves=LanJson.create().fromJson(payload.get("moves"),Move[].class);
        if(moves==null||moves.length==0||moves.length>2000)throw new SQLException("Invalid stock change.","22023");
        return java.util.Arrays.stream(moves).sorted(Comparator.comparingLong(Move::line)).toList();
    }

    private static void apply(Connection c,int local,int origin,long order,Move move,int direction)throws SQLException {
        int index=0;
        for(Part part:move.parts){
            Product item;
            if(local==origin)item=new Product(part.originItem,part.originVariant);
            else if(direction>0)item=removeAllocation(c,origin,order,move.line,index,part);
            else{
                item=resolve(c,part,true);
                saveAllocation(c,origin,order,move.line,index,part,item);
            }
            index++;
            int delta=Math.multiplyExact(direction,part.quantity);
            String note="Order "+origin+"/"+order+", item "+move.line;
            if("REGULAR".equals(part.kind)){
                if(delta<0){
                    try(var p=c.prepareStatement("""
                            UPDATE inventory SET quantity_on_hand=quantity_on_hand+?,updated_at=now()
                            WHERE product_id=? AND location_id=? AND quantity_on_hand>=?
                            """)){
                        p.setInt(1,delta);p.setLong(2,item.id);p.setInt(3,local);p.setInt(4,-delta);
                        if(p.executeUpdate()!=1)throw new SQLException("Insufficient stock for "+part.name+".","22023");
                    }
                }else try(var p=c.prepareStatement("""
                        INSERT INTO inventory(product_id,location_id,quantity_on_hand) VALUES(?,?,?)
                        ON CONFLICT(product_id,location_id) DO UPDATE
                        SET quantity_on_hand=inventory.quantity_on_hand+excluded.quantity_on_hand,updated_at=now()
                        """)){
                    p.setLong(1,item.id);p.setInt(2,local);p.setInt(3,delta);p.executeUpdate();
                }
                try(var p=c.prepareStatement("""
                        INSERT INTO inventory_movements(product_id,location_id,change_qty,reason,note,user_name)
                        VALUES(?,?,?,'CUSTOM_ORDER',?,'Cross-store orders')
                        """)){
                    p.setLong(1,item.id);p.setInt(2,local);p.setInt(3,delta);p.setString(4,note);p.executeUpdate();
                }
            }else{
                if(delta<0&&CustomItemStockService.lock(c,item.id,item.variant,local).compareTo(BigDecimal.valueOf(-delta))<0)
                    throw new SQLException("Insufficient stock for "+part.name+".","22023");
                CustomItemStockService.move(c,item.id,item.variant,local,BigDecimal.valueOf(delta),BigDecimal.valueOf(-delta),delta<0);
                try(var p=c.prepareStatement("""
                        INSERT INTO custom_order_item_movements(custom_item_id,custom_variant_id,location_id,change_qty,reason,note,user_name)
                        VALUES(?,?,?,?,'CUSTOM_ORDER',?,'Cross-store orders')
                        """)){
                    p.setLong(1,item.id);p.setObject(2,item.variant);p.setInt(3,local);p.setInt(4,delta);
                    p.setString(5,note);p.executeUpdate();
                }
            }
        }
    }

    private static Product removeAllocation(Connection c,int origin,long order,long line,int index,Part part)throws SQLException {
        try(var p=c.prepareStatement("""
                DELETE FROM cross_store_order_stock_allocations
                WHERE origin_store_id=? AND order_id=? AND line_id=? AND part_index=? AND kind=? AND quantity=?
                RETURNING item_id,variant_id
                """)){
            p.setInt(1,origin);p.setLong(2,order);p.setLong(3,line);p.setInt(4,index);
            p.setString(5,part.kind);p.setInt(6,part.quantity);
            try(var r=p.executeQuery()){
                if(!r.next())throw new SQLException("The other store has no matching deduction to restore for "+part.name+".","22023");
                return new Product(r.getLong(1),r.getObject(2,Long.class));
            }
        }
    }

    private static void saveAllocation(Connection c,int origin,long order,long line,int index,Part part,Product item)throws SQLException {
        try(var p=c.prepareStatement("""
                INSERT INTO cross_store_order_stock_allocations
                    (origin_store_id,order_id,line_id,part_index,kind,item_id,variant_id,quantity)
                VALUES(?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """)){
            p.setInt(1,origin);p.setLong(2,order);p.setLong(3,line);p.setInt(4,index);p.setString(5,part.kind);
            p.setLong(6,item.id);p.setObject(7,item.variant);p.setInt(8,part.quantity);
            if(p.executeUpdate()!=1)throw new SQLException("The item already has an active stock deduction at this store.","22023");
        }
    }

    private static Product resolve(Connection c,Part part,boolean active)throws SQLException {
        if(part.identity==null||part.identity.isBlank()||part.quantity<=0)
            throw new SQLException("The inventory identity for "+part.name+" is missing.","22023");
        String sql=switch(part.kind){
            case "REGULAR" -> "SELECT product_id,NULL::bigint FROM products WHERE catalog_uid=? AND (NOT ? OR is_active)";
            case "CUSTOM" -> """
                    SELECT i.custom_item_id,v.custom_variant_id FROM custom_order_items i
                    LEFT JOIN custom_order_item_variants v ON v.custom_item_id=i.custom_item_id AND v.sku=?
                    WHERE i.sku=? AND i.item_name=? AND i.product_type='INVENTORY'
                       AND (?::text IS NULL OR v.custom_variant_id IS NOT NULL)
                       AND (NOT ? OR (i.is_active AND COALESCE(v.is_active,true)))
                    """;
            default -> throw new SQLException("Invalid inventory type.","22023");
        };
        try(var p=c.prepareStatement(sql)){
            if("REGULAR".equals(part.kind)){
                p.setObject(1,UUID.fromString(part.identity));p.setBoolean(2,active);
            }else{
                p.setString(1,part.variant);p.setString(2,part.identity);p.setString(3,part.name);
                p.setString(4,part.variant);p.setBoolean(5,active);
            }
            try(var r=p.executeQuery()){
                if(!r.next())throw new SQLException("No matching stock item for "+part.name+" at the selected store.","22023");
                Product item=new Product(r.getLong(1),r.getObject(2,Long.class));
                if(r.next())throw new SQLException("More than one stock item matches "+part.name+".","22023");
                return item;
            }
        }
    }

    static void reconcile(Connection c,int local)throws SQLException {
        List<Job> jobs=new ArrayList<>();
        try(var p=c.prepareStatement("""
                SELECT operation_id,order_id,origin_store_id,target_store_id,action,payload::text
                FROM cross_store_order_stock_jobs WHERE origin_store_id=? AND state='QUEUED'
                ORDER BY created_at LIMIT 10
                """)){
            p.setInt(1,local);
            try(var r=p.executeQuery()){
                while(r.next())jobs.add(new Job(r.getObject(1,UUID.class),r.getLong(2),r.getInt(3),
                        r.getInt(4),r.getString(5),JsonParser.parseString(r.getString(6)).getAsJsonObject()));
            }
        }
        for(Job job:jobs)try{
            var result=CrossStoreOrderPeer.request(job.target,"STOCK",job.payload);
            c.setAutoCommit(false);
            finish(c,job,result);
            c.commit();
        }catch(Exception retry){
            if(!c.getAutoCommit())c.rollback();
        }finally{c.setAutoCommit(true);}
    }

    static void finish(Connection c,Job job,JsonObject result)throws Exception {
        try(var lock=c.prepareStatement("SELECT 1 FROM custom_orders WHERE custom_order_id=? AND location_id=? FOR UPDATE")){
            lock.setLong(1,job.order);lock.setInt(2,job.origin);
            try(var r=lock.executeQuery()){if(!r.next())throw new SQLException("The shared order was not found.");}
        }
        try(var p=c.prepareStatement("UPDATE cross_store_order_stock_jobs SET state=?,error=? WHERE operation_id=? AND state='QUEUED'")){
            p.setString(1,result.get("state").getAsString());
            p.setString(2,result.has("error")?result.get("error").getAsString():null);
            p.setObject(3,job.id);
            if(p.executeUpdate()!=1)return;
        }
        if(!"ASSIGN".equals(job.action))return;
        if(!"COMPLETE".equals(result.get("state").getAsString())){
            for(Move move:parseMoves(job.payload))if(!move.toAssigned)apply(c,job.origin,job.origin,job.order,move,1);
            return;
        }
        for(Move move:parseMoves(job.payload)){
            if(move.toAssigned)apply(c,job.origin,job.origin,job.order,move,1);
            try(var p=c.prepareStatement("UPDATE custom_order_lines SET stock_source_store_id=? WHERE custom_order_id=? AND custom_order_line_id=?")){
                p.setObject(1,move.toAssigned?job.target:null);
                p.setLong(2,job.order);p.setLong(3,move.line);p.executeUpdate();
            }
        }
        int actor=job.payload.get("actor").getAsInt();
        String name=job.payload.get("name").getAsString(),device=job.payload.get("device").getAsString();
        String deviceName=job.payload.get("deviceName").getAsString();
        CrossStoreOrders.saveAssignment(c,job.origin,job.order,job.target,actor,name,device,deviceName);
        CustomOrderPricingService.audit(c,job.order,"STOCK_SOURCE","stock_source_store_id",null,job.target,
                "Stock sources updated for "+parseMoves(job.payload).size()+" item(s)",actor,name,device,deviceName);
    }

    static JsonObject state(Connection c,long order)throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT state,error FROM cross_store_order_stock_jobs
                WHERE order_id=? ORDER BY (state='QUEUED') DESC,created_at DESC LIMIT 1
                """)){
            p.setLong(1,order);
            try(var r=p.executeQuery()){return r.next()?stateValue(r.getString(1),r.getString(2)):stateValue("COMPLETE",null);}
        }
    }

    private static JsonObject stateValue(String state,String error){
        var data=new JsonObject();data.addProperty("state",state);
        if(error!=null)data.addProperty("error",error);
        return data;
    }
}

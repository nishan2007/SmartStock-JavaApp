package services;

import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Cross-store access to custom orders that remain owned by the originating server. */
final class CrossStoreOrders {
    private CrossStoreOrders() {}

    static List<CrossStoreInventoryService.Store> stores(Connection c, int local) throws SQLException {
        return CrossStoreOrderPeer.configured() ? CrossStoreInventoryService.stores(c, local) : List.of();
    }

    static JsonObject stockOptions(Connection c,int local,int origin,long order)throws Exception {
        if(local==origin)return stockOptions(c,local,order);
        var request=new JsonObject();request.addProperty("orderId",order);
        return CrossStoreOrderPeer.request(origin,"STOCK_OPTIONS",request);
    }

    static JsonObject pricing(Connection c,int local,int origin,long order)throws Exception {
        var request=new JsonObject();request.addProperty("orderId",order);
        return local==origin?LanJson.create().toJsonTree(CustomOrderPricingService.details(c,order,local)).getAsJsonObject()
                :CrossStoreOrderPeer.request(origin,"PRICING",request);
    }

    static JsonObject amendment(Connection c,int local,int origin,long order)throws Exception {
        var request=new JsonObject();request.addProperty("orderId",order);
        return local==origin?LanJson.create().toJsonTree(CustomOrderAmendmentService.read(c,order,local,false)).getAsJsonObject()
                :CrossStoreOrderPeer.request(origin,"AMENDMENT",request);
    }

    private static JsonObject stockOptions(Connection c,int origin,long order)throws SQLException {
        var header=snapshotOwner(c,origin,order);
        var choices=new com.google.gson.JsonArray();
        for(var line:CrossStoreOrderStock.lines(c,origin,order)){
            var data=new JsonObject();
            data.addProperty("id",line.id());data.addProperty("name",line.item());
            data.addProperty("variant",line.variant());data.addProperty("usesStock",line.usesStock());
            data.addProperty("sourceStoreId",line.sourceStoreId());data.addProperty("canChange",line.canChange());
            choices.add(data);
        }
        header.add("stockLines",choices);header.add("stockChange",CrossStoreOrderStock.state(c,order));
        header.add("stores",LanJson.create().toJsonTree(stores(c,origin)));
        return header;
    }

    static JsonObject assignStock(Connection c,int local,int origin,int target,long order,int actor,String name,
                                  UUID device,String deviceName,JsonObject selections)throws Exception {
        if(origin==local)return CrossStoreOrderStock.queueAssignment(c,local,order,target,actor,name,
                device.toString(),deviceName,selections);
        if(target!=local)throw rejected("Use one of the two participating stores.");
        var request=new JsonObject();
        request.addProperty("orderId",order);
        request.addProperty("actor",peerActor(c,actor).toString());
        request.addProperty("device",device.toString());
        request.add("stockSources",selections);
        return CrossStoreOrderPeer.request(origin,"STOCK_ASSIGN",request);
    }

    static void saveAssignment(Connection c, int local, long order, int target, int actor, String actorName,
                               String device, String deviceName) throws Exception {
        if (c.getAutoCommit()) throw new IllegalStateException("Store assignment requires a transaction.");
        if (local == target) throw rejected("Select a different store.");
        try (var p = c.prepareStatement("""
                SELECT assigned_store_id,status FROM custom_orders
                WHERE location_id=? AND custom_order_id=? AND order_type='CUSTOM' FOR UPDATE
                """)) {
            p.setInt(1, local);
            p.setLong(2, order);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw rejected("The custom order was not found at this store.");
                Integer previous = r.getObject(1, Integer.class);
                if (previous != null) {
                    if (previous == target) return;
                    throw rejected("This order is already shared with another store.");
                }
                if (List.of("DELIVERED", "CANCELLED").contains(r.getString(2)))
                    throw rejected("Delivered or cancelled orders cannot be assigned to a store.");
            }
        }
        try (var p = c.prepareStatement("""
                UPDATE custom_orders SET assigned_store_id=?,updated_at=now()
                WHERE location_id=? AND custom_order_id=?
                """)) {
            p.setInt(1, target);
            p.setInt(2, local);
            p.setLong(3, order);
            p.executeUpdate();
        }
        CustomOrderPricingService.audit(c, order, "ASSIGN_STORE", "assigned_store_id", null, target,
                "Shared with another store", actor, actorName, device, deviceName);
    }

    static JsonObject serve(Connection c, int local, int requestingStore, String action, JsonObject payload)
            throws Exception {
        if (local == requestingStore || CrossStoreInventoryService.stores(c, local).stream()
                .noneMatch(store -> store.locationId() == requestingStore))
            throw new SecurityException("This server is outside the store network.");
        return switch (action) {
            case "CAPABILITIES" -> LanJson.create().toJsonTree(Map.of("version", 2)).getAsJsonObject();
            case "LIST" -> {
                JsonObject result = new JsonObject();
                result.add("orders", LanJson.create().toJsonTree(rows(c, local, requestingStore)));
                yield result;
            }
            case "READ" -> {
                long order = payload.get("orderId").getAsLong();
                requireShared(c, local, requestingStore, order, false);
                yield snapshot(c, local, order);
            }
            case "FILE" -> {
                long order = payload.get("orderId").getAsLong();
                requireShared(c, local, requestingStore, order, false);
                yield file(c, order, payload);
            }
            case "DELIVER", "PRODUCTION" -> changeFromPeer(c, local, requestingStore, action, payload);
            case "TILL", "TILL_ACK" -> CrossStoreOrderTill.serve(c,local,requestingStore,action,payload);
            case "STOCK" -> CrossStoreOrderStock.serve(c,local,requestingStore,payload);
            case "PRICING" -> {
                long order=payload.get("orderId").getAsLong();
                requireShared(c,local,requestingStore,order,false);
                yield pricing(c,local,local,order);
            }
            case "AMENDMENT" -> {
                long order=payload.get("orderId").getAsLong();
                requireShared(c,local,requestingStore,order,false);
                yield amendment(c,local,local,order);
            }
            case "STOCK_OPTIONS" -> {
                long order=payload.get("orderId").getAsLong();
                requireShared(c,local,requestingStore,order,false);
                yield stockOptions(c,local,order);
            }
            case "STOCK_ASSIGN" -> {
                long order=payload.get("orderId").getAsLong();
                requireShared(c,local,requestingStore,order,true);
                try(var p=c.prepareStatement("SELECT user_id,full_name FROM users WHERE auth_user_id=? AND is_active")){
                    p.setObject(1,UUID.fromString(payload.get("actor").getAsString()));
                    try(var r=p.executeQuery()){
                        if(!r.next())throw rejected("The employee account is unavailable at the original store.");
                        yield CrossStoreOrderStock.prepareAssignment(c,local,order,requestingStore,r.getInt(1),
                                r.getString(2),UUID.fromString(payload.get("device").getAsString()).toString(),
                                "Shared Orders",payload.getAsJsonObject("stockSources"));
                    }
                }
            }
            default -> throw new IllegalArgumentException("Unknown cross-store order operation.");
        };
    }

    static JsonObject file(Connection c,int local,int origin,JsonObject payload)throws Exception {
        if(origin!=local)return CrossStoreOrderPeer.request(origin,"FILE",payload);
        long order=payload.get("orderId").getAsLong();
        if(snapshotOwner(c,local,order).get("assignedStoreId").isJsonNull())
            throw new SecurityException("This order has not been shared.");
        return file(c,order,payload);
    }

    private static JsonObject file(Connection c,long order,JsonObject payload)throws Exception {
        try {
            var chunk=CustomOrderFileRead.chunk(c,order,UUID.fromString(payload.get("fileId").getAsString()),
                    payload.has("proof")&&payload.get("proof").getAsBoolean(),
                    payload.get("offset").getAsLong(),payload.get("length").getAsInt());
            return LanJson.create().toJsonTree(chunk).getAsJsonObject();
        } catch(CustomOrderFileRead.Failure failure) {
            throw rejected(failure.getMessage());
        }
    }

    static void deliver(Connection c, int local, int origin, JsonObject payload, int actor, String name,
                        UUID device, String deviceName) throws Exception {
        change(c,local,origin,"DELIVER",payload,actor,name,device,deviceName);
    }

    static void production(Connection c,int local,int origin,JsonObject payload,int actor,String name,
                           UUID device,String deviceName)throws Exception {
        change(c,local,origin,"PRODUCTION",payload,actor,name,device,deviceName);
    }

    private static void change(Connection c,int local,int origin,String action,JsonObject payload,int actor,String name,
                               UUID device,String deviceName)throws Exception {
        if (origin == local) {
            changeLines(c,local,local,action,payload,actor,name,device,deviceName);
            return;
        }
        JsonObject forwarded = payload.deepCopy();
        forwarded.addProperty("actor", peerActor(c,actor).toString());
        forwarded.addProperty("device", device.toString());
        CrossStoreOrderPeer.request(origin, action, forwarded);
    }

    private static UUID peerActor(Connection c,int actor)throws Exception {
        try (var p = c.prepareStatement("SELECT auth_user_id FROM users WHERE user_id=? AND is_active")) {
            p.setInt(1, actor);
            try (var r = p.executeQuery()) {
                if (!r.next() || r.getObject(1) == null) throw rejected("Sign in with a linked employee account.");
                return r.getObject(1,UUID.class);
            }
        }
    }

    private static JsonObject changeFromPeer(Connection c,int local,int assigned,String action,JsonObject payload)throws Exception {
        long order = payload.get("orderId").getAsLong();
        UUID actor = UUID.fromString(payload.get("actor").getAsString());
        UUID device = UUID.fromString(payload.get("device").getAsString());
        requireShared(c, local, assigned, order, true);
        try (var p = c.prepareStatement("""
                SELECT user_id,COALESCE(NULLIF(full_name,''),username)
                FROM users WHERE auth_user_id=? AND is_active
                """)) {
            p.setObject(1, actor);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw rejected("The employee account is unavailable at the original store.");
                changeLines(c,local,assigned,action,payload,r.getInt(1),r.getString(2),device,"Shared Orders");
            }
        }
        JsonObject result = new JsonObject();
        result.addProperty("saved", true);
        return result;
    }

    private static void changeLines(Connection c,int origin,int actingStore,String action,JsonObject payload,
                                    int actor,String actorName,UUID device,String deviceName)throws Exception {
        long order=payload.get("orderId").getAsLong();
        var lines = LanJson.create().fromJson(payload.get("lineIds"), Long[].class);
        if (lines == null || lines.length == 0 || lines.length > 500 || java.util.Arrays.asList(lines).contains(null))
            throw rejected("Select the order items to update.");
        String notes = payload.has("notes") ? payload.get("notes").getAsString() : "";
        if (notes.length() > 3000) throw rejected("Order notes are too long.");
        try {
            if(action.equals("DELIVER")) {
                LanCustomOrderWorkflowService.deliverShared(c,order,List.of(lines),notes,origin,actingStore,
                        actor,actorName,device.toString(),deviceName);
            } else {
                productionLines(c,origin,order,payload.get("status").getAsString(),List.of(lines),
                        payload.getAsJsonObject("expectedStages"),notes,actor,actorName,device,deviceName);
            }
        } catch (SQLException invalid) {
            if ("22023".equals(invalid.getSQLState())) throw rejected(invalid.getMessage());
            throw invalid;
        }
    }

    private static void productionLines(Connection c,int origin,long order,String status,List<Long> requested,
                                        JsonObject expected,String notes,int actor,String actorName,UUID device,
                                        String deviceName)throws Exception {
        if(!CustomOrderProductionStages.CODES.contains(status)||expected==null)
            throw rejected("Select a valid production stage.");
        try(var p=c.prepareStatement("""
                SELECT 1 FROM custom_orders WHERE custom_order_id=? AND location_id=? AND order_type='CUSTOM'
                       AND assigned_store_id IS NOT NULL AND status NOT IN ('DELIVERED','CANCELLED') FOR UPDATE
                """)) {
            p.setLong(1,order);p.setInt(2,origin);
            try(var r=p.executeQuery()){if(!r.next())throw rejected("This shared order cannot be updated.");}
        }
        List<Long> changes=new ArrayList<>();
        try(var p=c.prepareStatement("""
                SELECT COALESCE(production_status,'NOT_STARTED')
                FROM custom_order_lines WHERE custom_order_id=? AND custom_order_line_id=?
                AND COALESCE(delivery_status,'PENDING')<>'DELIVERED' AND COALESCE(return_status,'NONE')<>'FULL'
                """)) {
            for(long line:requested.stream().distinct().toList()) {
                p.setLong(1,order);p.setLong(2,line);
                try(var r=p.executeQuery()){
                    if(!r.next())throw rejected("One of the selected items was delivered, returned, or removed.");
                    String current=r.getString(1);
                    if(status.equals(current))continue;
                    var previous=expected.get(Long.toString(line));
                    if(previous==null||previous.isJsonNull()||!current.equals(previous.getAsString()))
                        throw rejected("An item changed at the other store. Reopen the order and try again.");
                    changes.add(line);
                }
            }
        }
        if(!changes.isEmpty())LanCustomOrderWorkflowService.production(c,order,changes,status,notes,origin,actor,
                actorName,device.toString(),deviceName);
    }

    static void requireShared(Connection c, int local, int assigned, long order, boolean lock) throws SQLException {
        if (local == assigned) throw new SecurityException("The request must come from the assigned store.");
        try (var p = c.prepareStatement("""
                SELECT 1 FROM custom_orders WHERE custom_order_id=? AND location_id=?
                AND assigned_store_id=? AND order_type='CUSTOM'
                """ + (lock ? " FOR UPDATE" : ""))) {
            p.setLong(1, order);
            p.setInt(2, local);
            p.setInt(3, assigned);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new SecurityException("This order is not shared with the requesting store.");
            }
        }
    }

    static JsonObject snapshot(Connection c, int local, long order) throws SQLException {
        var data = snapshotOwner(c, local, order);
        if(data.get("assignedStoreId").isJsonNull())
            throw new SecurityException("This order has not been shared.");
        String legacyDetails = LanCustomOrderWorkflowService.details(c, order, local);
        var details = LanJson.create().toJsonTree(CustomOrderDetailsService.read(c, order, local)).getAsJsonObject();
        details.add("proofs",LanJson.create().toJsonTree(CustomOrderDetailsService.orderProofs(c,order)));
        describeStockSources(c,order,data,details,legacyDetails);
        data.add("stockChange",CrossStoreOrderStock.state(c,order));
        data.add("orderDetails", details);
        return data;
    }

    private static JsonObject snapshotOwner(Connection c,int local,long order)throws SQLException {
        var data = new JsonObject();
        try (var p = c.prepareStatement("""
                SELECT o.order_number,a.location_id,a.name,l.name
                FROM custom_orders o JOIN locations l ON l.location_id=o.location_id
                LEFT JOIN locations a ON a.location_id=o.assigned_store_id
                WHERE o.location_id=? AND o.custom_order_id=? AND o.order_type='CUSTOM'
                """)) {
            p.setInt(1, local);
            p.setLong(2, order);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new SecurityException("The custom order was not found at this store.");
                data.addProperty("orderNumber", r.getString(1));
                data.addProperty("originStoreId", local);
                data.addProperty("originStore", r.getString(4));
                data.addProperty("assignedStoreId", r.getObject(2, Integer.class));
                data.addProperty("assignedStore", r.getString(3));
            }
        }
        return data;
    }

    private static void describeStockSources(Connection c,long order,JsonObject data,JsonObject details,
                                              String legacyDetails)throws SQLException {
        try (var p = c.prepareStatement("""
                SELECT l.custom_order_line_id,
                       (l.inventory_product_id IS NOT NULL AND COALESCE(p.product_type,'INVENTORY')='INVENTORY')
                       OR l.quick_pick_snapshot IS NOT NULL
                       OR COALESCE(i.product_type='INVENTORY',false),s.name
                FROM custom_order_lines l
                LEFT JOIN custom_order_items i ON i.custom_item_id=l.custom_item_id
                LEFT JOIN products p ON p.product_id=l.inventory_product_id
                LEFT JOIN locations s ON s.location_id=l.stock_source_store_id
                WHERE l.custom_order_id=?
                """)) {
            p.setLong(1, order);
            var sources = new java.util.HashMap<Long,String>();
            try (var r = p.executeQuery()) {
                while (r.next()) sources.put(r.getLong(1),
                        r.getBoolean(2) ? java.util.Objects.toString(r.getString(3),data.get("originStore").getAsString()) : "No store stock");
            }
            StringBuilder stock = new StringBuilder();
            for (var item : details.getAsJsonArray("lines")) {
                var line = item.getAsJsonObject();
                String source = sources.get(line.get("custom_order_line_id").getAsLong());
                line.addProperty("stock_source_store", source);
                stock.append(line.get("item_name").getAsString());
                if (line.has("variant_name") && !line.get("variant_name").isJsonNull()
                        && !line.get("variant_name").getAsString().isBlank())
                    stock.append(" / ").append(line.get("variant_name").getAsString());
                stock.append(" — ").append(source).append('\n');
            }
            data.addProperty("details", stock.isEmpty() ? legacyDetails : "Stock sources\n" + stock + "\n" + legacyDetails);
        }
    }

    static List<Row> rows(Connection c, int local, Integer assigned) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (var p = c.prepareStatement("""
                SELECT o.custom_order_id,o.order_number,o.status,o.due_date,o.delivered_at,o.customer_name,
                       o.customer_phone,o.assigned_to_name,o.balance_due,o.pricing_state,l.name,a.location_id,a.name
                FROM custom_orders o JOIN locations l ON l.location_id=o.location_id
                JOIN locations a ON a.location_id=o.assigned_store_id
                WHERE o.location_id=? AND o.order_type='CUSTOM' AND (?::integer IS NULL OR o.assigned_store_id=?)
                ORDER BY o.created_at DESC,o.custom_order_id DESC
                """)) {
            p.setInt(1, local);
            p.setObject(2, assigned);
            p.setObject(3, assigned);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    var date = r.getDate(4);
                    var delivered = r.getTimestamp(5);
                    rows.add(new Row(local, r.getString(11), r.getInt(12), r.getString(13), r.getLong(1),
                            r.getString(2), r.getString(3), date == null ? null : date.toString(),
                            delivered == null ? null : delivered.toInstant().toEpochMilli(), r.getString(6),
                            r.getString(7), r.getString(8), r.getBigDecimal(9), r.getString(10), false));
                }
            }
        }
        return rows;
    }

    static EmployeeWebServer.WebError rejected(String message) {
        return new EmployeeWebServer.WebError(409, "ORDER_REJECTED", message);
    }

    record Row(int originStoreId, String originStore, int assignedStoreId, String assignedStore,
               long orderId, String orderNumber, String status, String dueDate, Long deliveredAtEpochMillis,
               String customer, String phone, String assigned, java.math.BigDecimal balance,
               String pricingState, boolean stale) {}
}

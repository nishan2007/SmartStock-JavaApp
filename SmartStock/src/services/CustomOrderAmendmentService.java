package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import utils.CurrencyFormatter;

/** Applies scoped amendments while retaining the order and its original payment history. */
final class CustomOrderAmendmentService {
    private static final Gson JSON = LanJson.create();

    record Line(long id, String version, int sort, boolean editable, String editBlock,
                ServerCustomOrderDataService.OrderLineRequest request) {}
    record Draft(String number, String version, boolean pending, BigDecimal total, BigDecimal paid, BigDecimal balance,
                 BigDecimal subtotal, boolean roundTotal, BigDecimal discountRate, Integer customerId, String customerName,
                 boolean requiresAuthorization, boolean account, LocalDate dueDate, String notes, List<Line> lines) {}
    record Selection(long id, String version) {}
    record Change(Long id, ServerCustomOrderDataService.OrderLineRequest request) {}
    record OrderDetails(LocalDate dueDate, String notes) {}

    private CustomOrderAmendmentService() {}

    static Draft read(Connection c, long orderId, int location, boolean lock) throws SQLException {
        String sql = """
                SELECT o.order_number,o.xmin::text,o.pricing_state,o.total_amount,o.amount_paid,o.balance_due,
                       COALESCE(cc.round_custom_orders_to_nearest_twenty,TRUE),o.customer_id,o.customer_name,
                       COALESCE(a.require_charge_authorization,FALSE),COALESCE(o.payment_method='ACCOUNT',FALSE),
                       CASE WHEN o.pricing_apply_customer_discount AND a.custom_order_discount_enabled
                            THEN COALESCE(a.custom_order_discount_percent,0) ELSE 0 END,
                       o.due_date,COALESCE(o.order_notes,'')
                FROM custom_orders o
                LEFT JOIN customer_accounts a ON a.customer_id=o.customer_id
                LEFT JOIN company_customization cc ON cc.location_id=o.location_id
                WHERE o.custom_order_id=? AND o.location_id=? AND o.order_type='CUSTOM'
                  AND o.status NOT IN ('CANCELLED','DELIVERED') AND NOT COALESCE(o.invoice_billed,FALSE)
                  AND o.payment_method IS DISTINCT FROM 'STORE_EXPENSE'
                """ + (lock ? " FOR UPDATE OF o" : "");
        try (var p = c.prepareStatement(sql)) {
            p.setLong(1, orderId);
            p.setInt(2, location);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new SQLException("Only open custom orders billed directly can be edited here.");
                var lines = lines(c, orderId, lock);
                BigDecimal subtotal = lines.stream().map(line -> line.request().unitPrice())
                        .map(CurrencyFormatter::normalize).reduce(BigDecimal.ZERO, BigDecimal::add);
                return new Draft(r.getString(1),r.getString(2),"PENDING".equals(r.getString(3)),
                        r.getBigDecimal(4),r.getBigDecimal(5),r.getBigDecimal(6),subtotal,r.getBoolean(7),
                        r.getBigDecimal(12),(Integer)r.getObject(8),r.getString(9),r.getBoolean(10),r.getBoolean(11),
                        r.getObject(13,LocalDate.class),r.getString(14),lines);
            }
        }
    }

    private static List<Line> lines(Connection c, long orderId, boolean lock) throws SQLException {
        String sql = """
                SELECT l.custom_order_line_id,l.xmin::text,l.sort_order,
                       CASE
                         WHEN COALESCE(l.return_status,'NONE')<>'NONE' THEN 'Returned'
                         WHEN l.delivery_status='DELIVERED' THEN 'Delivered'
                         WHEN COALESCE(l.production_status,'NOT_STARTED') NOT IN ('NOT_STARTED','STARTED','IN_PROGRESS')
                              THEN COALESCE(l.production_status,'NOT_STARTED')
                         WHEN EXISTS (SELECT 1 FROM custom_order_design_proofs p
                           WHERE p.custom_order_line_id=l.custom_order_line_id AND p.deleted_at IS NULL)
                              THEN 'Has a design proof'
                       END,
                       to_jsonb(l),
                       COALESCE((SELECT jsonb_agg(to_jsonb(a) ORDER BY a.sort_order,a.custom_order_line_print_addon_id)
                             FROM custom_order_line_print_addons a WHERE a.custom_order_line_id=l.custom_order_line_id),'[]'::jsonb)
                FROM custom_order_lines l WHERE l.custom_order_id=? AND COALESCE(l.return_status,'NONE')<>'FULL'
                ORDER BY l.sort_order,l.custom_order_line_id
                """ + (lock ? " FOR UPDATE OF l" : "");
        List<Line> lines = new ArrayList<>();
        try (var p = c.prepareStatement(sql)) {
            p.setLong(1, orderId);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    JsonObject stored = JsonParser.parseString(r.getString(5)).getAsJsonObject();
                    JsonObject line = camelCase(stored);
                    line.add("unitPrice",stored.get("line_total"));
                    line.add("quickPick",stored.get("quick_pick_snapshot"));
                    if ("Automatic customer discount".equals(string(line,"lineDiscountReason"))) {
                        line.addProperty("lineDiscountPercent",0);
                        line.addProperty("lineDiscountReason","");
                    }
                    restoreCustomerItem(line);
                    var addons = new com.google.gson.JsonArray();
                    for (var value : JsonParser.parseString(r.getString(6)).getAsJsonArray()) {
                        var addon = camelCase(value.getAsJsonObject());
                        addon.add("materialName",addon.get("printMaterialName"));
                        addons.add(addon);
                    }
                    if (addons.isEmpty() && !string(line,"printMaterialName").isBlank()) {
                        var addon = new JsonObject();
                        addon.add("printMaterialId",line.get("printMaterialId"));
                        addon.add("materialName",line.get("printMaterialName"));
                        addon.add("printSizePresetId",line.get("printSizePresetId"));
                        addon.addProperty("printSizeName",string(line,"printSizeName"));
                        addon.addProperty("pricingMode",line.get("printLineCount").getAsInt()>1?"PER_LINE":"FIXED_PRESET");
                        addon.add("printLineCount",line.get("printLineCount"));
                        addon.add("printCharge",line.get("printCharge"));
                        addons.add(addon);
                    }
                    line.add("printAddons",addons);
                    String editBlock = r.getString(4);
                    if (editBlock!=null && CustomOrderProductionStages.CODES.contains(editBlock))
                        editBlock=CustomOrderProductionStages.label(editBlock);
                    lines.add(new Line(r.getLong(1),r.getString(2),r.getInt(3),editBlock==null,editBlock,
                            JSON.fromJson(line,ServerCustomOrderDataService.OrderLineRequest.class)));
                }
            }
        }
        return lines;
    }

    private static JsonObject camelCase(JsonObject stored) {
        JsonObject result = new JsonObject();
        stored.entrySet().forEach(entry -> {
            String[] parts = entry.getKey().split("_");
            StringBuilder key = new StringBuilder(parts[0]);
            for (int i=1;i<parts.length;i++) key.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
            result.add(key.toString(),entry.getValue());
        });
        return result;
    }

    private static String string(JsonObject object, String key) {
        return !object.has(key) || object.get(key).isJsonNull() ? "" : object.get(key).getAsString();
    }

    private static void restoreCustomerItem(JsonObject line) {
        String details = string(line,"customizationDetails");
        if (!details.startsWith("Customer-supplied item | Item Type: ")) return;
        String[] parts = details.split(" \\| ", 3);
        String type = parts[1].substring("Item Type: ".length());
        String brand = "";
        int index = details.indexOf(" | Brand: ");
        if (index >= 0) brand = details.substring(index + " | Brand: ".length());
        line.add("customerItem",JSON.toJsonTree(new CustomerSuppliedItem(type,string(line,"itemColor"),string(line,"itemSize"),brand)));
    }

    static Map<Long,Line> validate(Draft draft, String version, List<Selection> selected, List<Change> changes)
            throws SQLException {
        if (!draft.version().equals(version)) throw new SQLException("The order changed. Reopen it before editing.");
        Map<Long,Line> scope = new LinkedHashMap<>();
        for (Selection selection : selected) {
            Line line = draft.lines().stream().filter(entry -> entry.id()==selection.id()).findFirst().orElse(null);
            if (line==null || !line.version().equals(selection.version()) || !line.editable()
                    || scope.putIfAbsent(line.id(),line)!=null)
                throw new SQLException("A selected line changed or has entered production. Reopen the order before editing.");
        }
        var used = new java.util.HashSet<Long>();
        for (Change change : changes) {
            if (change==null || (change.request()==null && change.id()==null) || (change.id()!=null
                    && (!scope.containsKey(change.id()) || !used.add(change.id()))))
                throw new SQLException("The edit contains an invalid order line.");
        }
        if (draft.lines().size()-scope.size()+changes.size()<1)
            throw new SQLException("Keep at least one item on the order, or use Cancel Order.");
        return scope;
    }

    static BigDecimal revisedTotal(BigDecimal total, BigDecimal subtotal, BigDecimal revisedSubtotal, boolean round) {
        return total.add(CurrencyFormatter.customOrderTotal(revisedSubtotal,round))
                .subtract(CurrencyFormatter.customOrderTotal(subtotal,round)).max(BigDecimal.ZERO);
    }

    static void validatePrice(Connection c, ServerCustomOrderDataService.OrderLineRequest line, boolean pending)
            throws SQLException {
        if (line==null) return;
        BigDecimal discount=line.lineDiscountPercent();
        if (discount!=null && (discount.signum()<0 || discount.compareTo(BigDecimal.valueOf(100))>0))
            throw new IllegalArgumentException("Discount must be between 0 and 100%.");
        if (line.quickPick()!=null) return; // Quick Pick pricing is rebuilt by the shared submission validator.
        BigDecimal addOnTotal = BigDecimal.ZERO;
        if (line.printAddons()!=null) for (var addon : line.printAddons()) {
            if (addon==null || addon.printCharge()==null || addon.printCharge().signum()<0 || addon.printLineCount()<1)
                throw new IllegalArgumentException("Enter a valid print add-on amount and line count.");
            addOnTotal=addOnTotal.add(addon.printCharge());
        }
        BigDecimal configured = null;
        BigDecimal maximumWidth = null;
        String dimension = null, areaUnit = null;
        if (line.customItemId()!=null) {
            try (var p = c.prepareStatement("""
                    SELECT i.pricing_type,i.has_variants,
                           CASE WHEN i.pricing_type='AREA' THEN i.area_price ELSE COALESCE(v.fixed_price,i.fixed_price) END,
                           i.max_width,i.dimension_unit,i.area_price_unit
                    FROM custom_order_items i LEFT JOIN custom_order_item_variants v
                      ON v.custom_item_id=i.custom_item_id AND v.custom_variant_id=? AND v.is_active
                    WHERE i.custom_item_id=? AND NOT i.is_archived
                      AND (CAST(? AS bigint) IS NULL OR v.custom_variant_id IS NOT NULL)
                    """)) {
                p.setObject(1,line.customVariantId());
                p.setLong(2,line.customItemId());
                p.setObject(3,line.customVariantId());
                try (var r=p.executeQuery()) {
                    if (!r.next() || !Objects.equals(r.getString(1),line.pricingType())
                            || (r.getBoolean(2) && line.customVariantId()==null))
                        throw new IllegalArgumentException("Select an available custom item and variant from the catalog.");
                    configured=r.getBigDecimal(3);
                    maximumWidth=r.getBigDecimal(4);
                    dimension=r.getString(5);
                    areaUnit=r.getString(6);
                }
            }
        }
        if (pending || line.inventoryProductId()!=null) return; // Regular inventory pricing is validated by CustomOrderInventoryService.
        BigDecimal base=line.baseItemPrice(), rate=line.areaPrice();
        if (base==null || base.signum()<0) throw new IllegalArgumentException("Enter a valid non-negative item price.");
        if ("AREA".equals(line.pricingType())) {
            if (rate==null || rate.signum()<0) throw new IllegalArgumentException("Enter a valid non-negative area price.");
            BigDecimal area=CustomOrderPricingService.billableArea(line.widthValue(),line.lengthValue(),maximumWidth,dimension,areaUnit);
            if (area.multiply(rate).setScale(2,java.math.RoundingMode.HALF_UP).compareTo(base)!=0)
                throw new IllegalArgumentException("The area price changed. Review the item's dimensions and rate.");
        } else {
            rate=base;
        }
        if (configured!=null && configured.compareTo(rate)!=0 && (line.priceOverridePrice()==null
                || line.priceOverridePrice().compareTo(rate)!=0 || line.priceOverrideReason()==null || line.priceOverrideReason().isBlank()))
            throw new IllegalArgumentException("Enter a price override reason for the change from the catalog price.");
        if (line.originalLineTotal()==null || base.add(addOnTotal).compareTo(line.originalLineTotal())!=0)
            throw new IllegalArgumentException("The line total must match the item and print add-on prices.");
    }

    static <E extends Exception> Map<String,Object> save(Connection c, long orderId, int location, Draft draft,
            Map<Long,Line> scope, List<Change> changes, BigDecimal changedSubtotal, String reason,
            OrderDetails details, CustomerChargeAuthorizationService.Authorization authorization, int actor, String name, String device,
            String deviceName, CustomOrderCredit.Approver<E> approver) throws SQLException, E {
        BigDecimal oldSubtotal = scope.values().stream().map(line -> CurrencyFormatter.normalize(line.request().unitPrice()))
                .reduce(BigDecimal.ZERO,BigDecimal::add);
        BigDecimal total = draft.pending() ? draft.total() : revisedTotal(draft.total(),draft.subtotal(),
                draft.subtotal().subtract(oldSubtotal).add(changedSubtotal),draft.roundTotal());
        BigDecimal balance = draft.pending() ? draft.balance() : draft.balance().add(total.subtract(draft.total()));
        BigDecimal debtDelta = balance.max(BigDecimal.ZERO).subtract(draft.balance().max(BigDecimal.ZERO));
        CustomOrderCredit.Charge credit = null;
        if (draft.customerId()!=null && debtDelta.signum()>0) {
            if (CustomerCreditHold.isOnHold(c,draft.customerId())) {
                if (draft.account()) throw new CustomerCreditHold.Rejected();
                CustomOrderCredit.requireDepositOnHold(draft.paid(),CustomOrderCredit.requiredDeposit(c,location,total));
            } else {
                credit = CustomOrderCredit.check(c,draft.customerId(),location,debtDelta,draft.account(),approver);
            }
            CustomerChargeAuthorizationService.validateRequired(c,draft.customerId(),authorization);
        }

        // Release changed stock before issuing replacements, so a group can swap variants atomically.
        Map<Long,Change> retained = new LinkedHashMap<>();
        for (Change change : changes) if (change.id()!=null) retained.put(change.id(),change);
        for (Line old : scope.values()) {
            Change replacement = retained.get(old.id());
            if (replacement==null || (replacement.request()!=null && !sameStock(old.request(),replacement.request()))) {
                if(CrossStoreOrderStock.remotelySourced(c,old.id(),location)){
                    CustomOrderInventoryService.restock(c,orderId,old.id(),location,actor,name,device,deviceName,reason);
                    if(replacement!=null)try(var p=c.prepareStatement(
                            "UPDATE custom_order_lines SET stock_source_store_id=NULL WHERE custom_order_line_id=?")){
                        p.setLong(1,old.id());p.executeUpdate();
                    }
                }else LanCustomOrderWorkflowService.restockEditedLine(c,orderId,old.id(),old.request(),draft.number(),
                            reason,location,actor,name,device,deviceName);
                try (var p = c.prepareStatement("UPDATE custom_order_inventory_reservations SET status='RELEASED' WHERE custom_order_line_id=? AND status='RESERVED'")) {
                    p.setLong(1,old.id());
                    p.executeUpdate();
                }
            }
            if (replacement==null) {
                try (var p = c.prepareStatement("UPDATE custom_order_lines SET return_status='FULL',returned_amount=COALESCE(line_total,0) WHERE custom_order_line_id=?")) {
                    p.setLong(1,old.id());
                    p.executeUpdate();
                }
                audit(c,orderId,old.id(),old.request(),null,reason,actor,name,device,deviceName);
            }
        }
        List<Long> ids = new ArrayList<>();
        int nextSort;
        try (var p = c.prepareStatement("SELECT COALESCE(MAX(sort_order),0)+1 FROM custom_order_lines WHERE custom_order_id=?")) {
            p.setLong(1,orderId);
            try (var r = p.executeQuery()) { r.next(); nextSort=r.getInt(1); }
        }
        for (Change change : changes) {
            Line old = change.id()==null ? null : scope.get(change.id());
            if (change.request()==null) {
                ids.add(old.id());
                continue;
            }
            boolean stockChanged = old==null || !sameStock(old.request(),change.request());
            long id = ServerCustomOrderDataService.writeLine(c,orderId,change.id(),old==null?nextSort++:old.sort(),
                    change.request(),draft.pending(),stockChanged);
            if (stockChanged)
                ServerCustomOrderDataService.consumeLineStock(c,orderId,id,change.request(),location,actor,name,device,deviceName);
            audit(c,orderId,id,old==null?null:old.request(),change.request(),reason,actor,name,device,deviceName);
            ids.add(id);
        }
        if (changes.stream().anyMatch(change -> change.request()!=null)) {
            CustomOrderDesignService.createForOrder(c,orderId);
        }
        boolean added = changes.stream().anyMatch(change -> change.id()==null);
        try (var p = c.prepareStatement("""
                UPDATE custom_orders SET total_amount=?,balance_due=?,payment_status=?,due_date=?,order_notes=?,
                  status=CASE WHEN ? AND status IN ('READY','COMPLETED') THEN 'IN_PROGRESS' ELSE status END,
                  completed_at=CASE WHEN ? THEN NULL ELSE completed_at END,updated_at=now()
                WHERE custom_order_id=?
                """)) {
            p.setBigDecimal(1,total);
            p.setBigDecimal(2,balance);
            p.setString(3,draft.pending()?"PRICE_PENDING":paymentStatus(draft.paid(),balance));
            p.setObject(4,details==null?draft.dueDate():details.dueDate());
            p.setString(5,details==null?draft.notes():details.notes());
            p.setBoolean(6,added);
            p.setBoolean(7,added);
            p.setLong(8,orderId);
            p.executeUpdate();
        }
        if (draft.customerId()!=null && debtDelta.signum()!=0) {
            recordBalanceAdjustment(c,orderId,location,draft,debtDelta,authorization,actor,name,device,deviceName,reason);
        }
        if (credit!=null) credit.audit(c,orderId,debtDelta,actor,name,device,deviceName);
        if (details!=null) {
            if (!Objects.equals(draft.dueDate(),details.dueDate()))
                CustomOrderPricingService.audit(c,orderId,"ORDER_EDIT","due_date",draft.dueDate(),details.dueDate(),reason,actor,name,device,deviceName);
            if (!Objects.equals(draft.notes(),details.notes()))
                CustomOrderPricingService.audit(c,orderId,"ORDER_EDIT","order_notes",draft.notes(),details.notes(),reason,actor,name,device,deviceName);
        }
        LanCustomOrderWorkflowService.refreshProductionOrderStatus(c,orderId,location,actor,name,device,deviceName);
        CustomOrderPricingService.audit(c,orderId,"ORDER_EDIT","total_amount",draft.total(),total,reason,actor,name,device,deviceName);
        SyncOutboxService.recordEvent(c,"CUSTOM_ORDER_EDITED",Map.of("custom_order_id",orderId,"total_amount",total,
                "balance_due",balance,"line_ids",ids),location,device,actor);
        return Map.of("lineIds",ids,"total",total,"balance",balance);
    }

    static String paymentStatus(BigDecimal paid, BigDecimal balance) {
        return balance.signum()<=0 ? "PAID" : paid.signum()==0 ? "UNPAID" : "PARTIAL";
    }

    private static boolean sameStock(ServerCustomOrderDataService.OrderLineRequest a,
                                     ServerCustomOrderDataService.OrderLineRequest b) {
        return Objects.equals(a.customItemId(),b.customItemId()) && Objects.equals(a.customVariantId(),b.customVariantId())
                && Objects.equals(a.inventoryProductId(),b.inventoryProductId())
                && Objects.equals(stockParts(a.quickPick()),stockParts(b.quickPick()));
    }

    private static Map<Integer,Integer> stockParts(CustomOrderQuickPicks.Quote quote) {
        Map<Integer,Integer> result = new java.util.HashMap<>();
        if (quote!=null) for (var part : quote.parts()) result.merge(part.productId(),part.quantity()*quote.quantity(),Integer::sum);
        return result;
    }

    private static void recordBalanceAdjustment(Connection c,long orderId,int location,Draft draft,BigDecimal delta,
            CustomerChargeAuthorizationService.Authorization authorization,int actor,String name,String device,
            String deviceName,String reason) throws SQLException {
        try (var p = c.prepareStatement("""
                INSERT INTO customer_account_transactions
                  (customer_id,custom_order_id,location_id,amount,transaction_type,note,user_name,device_id,device_name)
                VALUES (?,?,?,?,'CUSTOM_ORDER_BALANCE',?,?,?,?) RETURNING transaction_id
                """)) {
            p.setInt(1,draft.customerId());
            p.setLong(2,orderId);
            p.setInt(3,location);
            p.setBigDecimal(4,delta);
            p.setString(5,"Custom order edit. "+reason);
            p.setString(6,name);
            p.setString(7,device);
            p.setString(8,deviceName);
            try (var r = p.executeQuery()) {
                r.next();
                if (delta.signum()>0)
                    CustomerChargeAuthorizationService.insert(c,r.getLong(1),draft.customerId(),location,"CUSTOM_ORDER",
                            orderId,authorization,actor,name,java.util.UUID.fromString(device),deviceName);
            }
        }
        if (draft.account()) CustomerAccountLedgerService.repairCustomerBalance(c,draft.customerId());
    }

    private static void audit(Connection c,long orderId,long lineId,Object old,Object replacement,String reason,
            int actor,String name,String device,String deviceName) throws SQLException {
        CustomOrderPricingService.audit(c,orderId,"ORDER_LINE_EDIT","line:"+lineId,
                old==null?null:JSON.toJson(old),replacement==null?null:JSON.toJson(replacement),
                reason,actor,name,device,deviceName);
    }
}

package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import managers.ServerReceiptNumberManager;
import models.CashDrawerContext;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;

/** Server-only atomic checkout implementation. */
final class LanSalesService {
    private static final Gson GSON = new Gson();
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private LanSalesService() {
    }

    static Map<String, Object> checkout(Connection connection, JsonObject body, UUID deviceId,
                                        int userId, String userName, int locationId,
                                        ApprovalConsumer approvalConsumer) throws Exception {
        return checkoutLockedStorefront(connection,body,deviceId,userId,userName,locationId,approvalConsumer,null);
    }

    static Map<String,Object> checkoutLockedStorefront(Connection connection,JsonObject body,UUID deviceId,int userId,String userName,int locationId,ApprovalConsumer approvalConsumer,JsonObject lockedQuote)throws Exception {
        return checkoutInternal(connection,body,deviceId,userId,userName,locationId,approvalConsumer,lockedQuote,false);
    }
    static Map<String,Object> preview(Connection connection,JsonObject body,UUID deviceId,int userId,String userName,int locationId,ApprovalConsumer approvalConsumer)throws Exception {
        return checkoutInternal(connection,body,deviceId,userId,userName,locationId,approvalConsumer,null,true);
    }
    static Map<String,Object> checkoutSalesTask(Connection c,JsonObject body,UUID device,int user,String name,int location,ApprovalConsumer approvals,JsonObject quote,BigDecimal advance)throws Exception {
        return checkoutInternal(c,body,device,user,name,location,approvals,quote,false,advance,"SALES_TASK_COLLECT");
    }

    static Map<String,Object> previewSalesTask(Connection c,JsonObject body,UUID device,int user,String name,int location,ApprovalConsumer approvals)throws Exception {
        return checkoutInternal(c,body,device,user,name,location,approvals,null,true,null,"MANAGE_SALES_TASKS");
    }
    private static Map<String,Object> checkoutInternal(Connection connection,JsonObject body,UUID deviceId,int userId,String userName,int locationId,ApprovalConsumer approvalConsumer,JsonObject lockedQuote,boolean preview)throws Exception {
        return checkoutInternal(connection,body,deviceId,userId,userName,locationId,approvalConsumer,lockedQuote,preview,null,"MAKE_SALE");
    }
    private static Map<String,Object> checkoutInternal(Connection connection,JsonObject body,UUID deviceId,int userId,String userName,int locationId,ApprovalConsumer approvalConsumer,JsonObject lockedQuote,boolean preview,BigDecimal taskAdvance,String checkoutPermission)throws Exception {
        StorefrontService.lock(connection,locationId);
        CheckoutRequest request = GSON.fromJson(body, CheckoutRequest.class);
        validateRequest(request);
        Set<String> permissions = loadPermissions(connection, userId);
        requirePermission(permissions, checkoutPermission);

        CashDrawerContext drawer = CashDrawerService.resolveDrawerForDevice(
                connection, locationId, deviceId.toString());
        boolean cashPayment = "CASH".equals(request.paymentMethod()) && (taskAdvance==null || taskAdvance.compareTo(lockedQuote.get("total").getAsBigDecimal())<0);
        boolean accountPayment = "ACCOUNT".equals(request.paymentMethod());
        if (cashPayment) {
            if (!drawer.isAssigned()) {
                throw new RuleViolation(409, "CASH_DRAWER_REQUIRED",
                        "This register is not assigned to a cash drawer. An administrator must assign it in Company Preferences > Cash Drawer Manager, then open its draw from Operations > Balance Draw.", false);
            }
            if (!drawer.hasActiveSession()) {
                throw new RuleViolation(409, "CASH_SESSION_REQUIRED",
                        "No active draw session is open for " + drawer.drawerName()
                                + ". Open Operations > Balance Draw before taking cash.", false);
            }
        }

        SaleConfig config = loadConfig(connection, locationId);
        boolean canDiscount = permissions.contains("APPLY_SALE_DISCOUNT");
        boolean canChangePrice = permissions.contains("CHANGE_SALE_ITEM_PRICE");
        boolean canOverrideSaleDiscount = permissions.contains("SALE_DISCOUNT_OVERRIDE");
        boolean canAddMiscItem = permissions.contains("ADD_MISC_SALE_ITEM");
        BigDecimal manualSaleDiscount = percent(request.saleDiscountPercent());
        BigDecimal customerSaleDiscount=loadCustomerSaleDiscount(connection,request.customerId(),request.applyCustomerDiscount());
        if(lockedQuote!=null&&lockedQuote.has("customerDiscount"))customerSaleDiscount=lockedQuote.get("customerDiscount").getAsBigDecimal();
        BigDecimal saleDiscount=manualSaleDiscount.max(customerSaleDiscount);
        Approval saleApproval = null;
        if (lockedQuote==null && manualSaleDiscount.compareTo(config.discountLimit()) > 0) {
            if (!canOverrideSaleDiscount) {
                saleApproval = approvalConsumer.consume(request.saleDiscountApprovalToken(),
                        "SALE_DISCOUNT_OVERRIDE", "Sale Discount Override", request.saleDiscountOverrideReason());
            }
        } else if (lockedQuote==null && manualSaleDiscount.signum() > 0 && !canDiscount) {
            saleApproval = approvalConsumer.consume(request.saleDiscountApprovalToken(),
                    "APPLY_SALE_DISCOUNT", "Sale Discount Approval", request.saleDiscountOverrideReason());
        }

        // Lock all products in one deterministic order. Registers can submit
        // carts in any UI order without creating opposite-order lock cycles.
        List<Integer> productIds = new ArrayList<>();
        for (CheckoutLine requested : request.lines()) {
            if (!productIds.contains(requested.productId())) productIds.add(requested.productId());
        }
        productIds.sort(Integer::compareTo);
        Map<Integer, CatalogLine> catalogs = lockCatalogLines(connection, productIds);
        var access = ItemCustomerAccess.filter(connection, request.customerId());
        for (CatalogLine line : catalogs.values()) {
            if (!access.product(line.productId())) throw new RuleViolation(409,"ITEM_CUSTOMER_ACCESS",
                    ItemCustomerAccess.denied(line.name()).getMessage(),false);
        }
        if(taskAdvance!=null) {
            Map<Integer,Integer> quantities=new java.util.TreeMap<>();
            for(CheckoutLine line:request.lines())quantities.merge(line.productId(),line.quantity(),Integer::sum);
            for(var entry:quantities.entrySet()) {
                CatalogLine catalog=catalogs.get(entry.getKey());
                if(!"INVENTORY".equals(catalog.productType()))continue;
                if(catalog.customItemId()!=null)continue; // Custom stock is checked by its existing inventory workflow.
                try(var p=connection.prepareStatement("SELECT quantity_on_hand FROM inventory WHERE product_id=? AND location_id=? FOR UPDATE")) {
                    p.setInt(1,entry.getKey());p.setInt(2,locationId);
                    try(var r=p.executeQuery()){if(!r.next()||r.getBigDecimal(1).compareTo(BigDecimal.valueOf(entry.getValue()))<0)throw new SQLException("Insufficient stock to collect this task: "+catalog.name());}
                }
            }
        }

        List<ValidatedLine> lines = new ArrayList<>();
        BigDecimal grossSubtotal = BigDecimal.ZERO;
        BigDecimal afterLineDiscounts = BigDecimal.ZERO;
        BigDecimal vatBeforeSaleDiscount = BigDecimal.ZERO;
        for (CheckoutLine requested : request.lines()) {
            CatalogLine catalog = catalogs.get(requested.productId());
            String miscName = validateMiscLine(canAddMiscItem, requested, catalog);
            int quantity = requested.quantity();
            BigDecimal enteredPrice = normalizeCheckoutUnitPrice(requested.unitPrice(), requested.miscItem());
            BigDecimal lineDiscount = percent(requested.discountPercent());
            Approval priceApproval = null;
            Approval discountApproval = null;
            if (!requested.miscItem()
                    && enteredPrice.compareTo(normalizeCheckoutUnitPrice(catalog.catalogPrice(), false)) != 0
                    && !canChangePrice && lockedQuote==null) {
                priceApproval = approvalConsumer.consume(requested.priceApprovalToken(),
                        "CHANGE_SALE_ITEM_PRICE", "Price Override", requested.priceOverrideReason());
            }
            if (lineDiscount.signum() > 0 && !canDiscount && (lockedQuote==null || taskAdvance==null)) {
                discountApproval = approvalConsumer.consume(requested.discountApprovalToken(),
                        "APPLY_SALE_DISCOUNT", "Item Discount Override", requested.discountOverrideReason());
            }
            if("INVENTORY".equals(catalog.productType())) StorefrontAdminService.protectReservations(connection,locationId,catalog.productId(),quantity);
            BigDecimal gross = money(enteredPrice.multiply(BigDecimal.valueOf(quantity)));
            BigDecimal lineDiscountAmount = money(gross.multiply(lineDiscount).divide(HUNDRED, 2, RoundingMode.HALF_UP));
            BigDecimal net = money(gross.subtract(lineDiscountAmount).max(BigDecimal.ZERO));
            BigDecimal vatRate = requested.miscItem() ? BigDecimal.ZERO : config.vatEnabled()
                    ? (config.departmentVat() ? catalog.departmentVatRate() : config.fixedVatRate())
                    : BigDecimal.ZERO;
            if(lockedQuote!=null) for(var e:lockedQuote.getAsJsonArray("lines")) {
                var l=e.getAsJsonObject();if(l.get("id").getAsInt()==catalog.productId())vatRate=l.get("vatRate").getAsBigDecimal();
            }
            vatBeforeSaleDiscount = vatBeforeSaleDiscount.add(
                    money(net.multiply(vatRate).divide(HUNDRED, 2, RoundingMode.HALF_UP)));
            grossSubtotal = grossSubtotal.add(gross);
            afterLineDiscounts = afterLineDiscounts.add(net);
            lines.add(new ValidatedLine(catalog, quantity, enteredPrice, lineDiscount,
                    lineDiscountAmount, priceApproval, discountApproval, miscName, requested.miscItem()));
        }

        BigDecimal saleMultiplier = BigDecimal.ONE.subtract(saleDiscount.divide(HUNDRED, 6, RoundingMode.HALF_UP));
        BigDecimal saleDiscountAmount = money(afterLineDiscounts.multiply(saleDiscount)
                .divide(HUNDRED, 2, RoundingMode.HALF_UP));
        BigDecimal preVatTotal = money(afterLineDiscounts.subtract(saleDiscountAmount).max(BigDecimal.ZERO));
        BigDecimal vatAmount = money(vatBeforeSaleDiscount.multiply(saleMultiplier));
        UUID loyaltyDocument=request.loyaltyDocumentUuid()==null?UUID.randomUUID():request.loyaltyDocumentUuid();
        BigDecimal loyaltyEligible=BigDecimal.ZERO,eligibleVat=BigDecimal.ZERO;
        Set<Integer> eligibleProducts=new HashSet<>();
        for(ValidatedLine line:lines) if(LoyaltyCheckout.eligible(connection,line.catalog().productId())) {
            eligibleProducts.add(line.catalog().productId());
            BigDecimal net=money(line.enteredPrice().multiply(BigDecimal.valueOf(line.quantity())).subtract(line.lineDiscountAmount()).multiply(saleMultiplier));
            loyaltyEligible=loyaltyEligible.add(net);
            BigDecimal rate=config.vatEnabled()?(config.departmentVat()?line.catalog().departmentVatRate():config.fixedVatRate()):BigDecimal.ZERO;
            eligibleVat=eligibleVat.add(money(net.multiply(rate).divide(HUNDRED,2,RoundingMode.HALF_UP)));
        }
        if(lockedQuote!=null && request.loyaltyPoints()>0)throw new SQLException("Apply loyalty through the original order before payment.");
        if (!preview && accountPayment && request.loyaltyPoints() > 0 && request.customerId() != null) {
            // The loyalty authority can reserve points outside the checkout transaction.
            PhoneMinutesService.lockCustomer(connection, request.customerId(), true);
            CustomerCreditHold.requireCreditAvailable(connection, request.customerId());
        }
        BigDecimal loyaltyDiscount=LoyaltyCheckout.reserve(connection,loyaltyDocument,request.customerId(),request.loyaltyPoints(),loyaltyEligible,locationId,preview);
        BigDecimal loyaltyMultiplier=loyaltyEligible.signum()==0?BigDecimal.ONE:BigDecimal.ONE.subtract(loyaltyDiscount.divide(loyaltyEligible,12,RoundingMode.HALF_UP));
        preVatTotal=preVatTotal.subtract(loyaltyDiscount);
        if(loyaltyDiscount.signum()>0)vatAmount=vatAmount.subtract(money(eligibleVat.multiply(BigDecimal.ONE.subtract(loyaltyMultiplier))));
        BigDecimal unroundedTotal = money(preVatTotal.add(vatAmount));
        BigDecimal total = roundSaleTotal(unroundedTotal, config.roundToNearestTwenty());
        if(lockedQuote!=null) total=lockedQuote.get("total").getAsBigDecimal();
        if(preview) {
            List<Map<String,Object>> quoteLines=new ArrayList<>();
            for(ValidatedLine line:lines)quoteLines.add(Map.of("id",line.catalog().productId(),"vatRate",line.miscItem()?BigDecimal.ZERO:config.vatEnabled()?(config.departmentVat()?line.catalog().departmentVatRate():config.fixedVatRate()):BigDecimal.ZERO));
            return Map.of("total",total,"discount",loyaltyDiscount,"eligible",loyaltyEligible,"lines",quoteLines,"vat",vatAmount,"customerDiscount",customerSaleDiscount);
        }
        if (total.signum() <= 0) throw new SQLException("Sale total must be greater than zero.");
        BigDecimal settlement=taskAdvance==null?total:total.subtract(taskAdvance);
        if(settlement.signum()<0)throw new SQLException("Refund excess advances before collection.");
        BigDecimal cashCollected = money(request.cashCollected());
        if (cashPayment && cashCollected.compareTo(settlement) < 0) {
            throw new SQLException("Cash collected is less than the sale total.");
        }
        if (request.customerId() != null) {
            try (var ps = connection.prepareStatement("""
                    SELECT internal_expense_location_id FROM customer_accounts WHERE customer_id=? FOR SHARE
                    """)) {
                ps.setInt(1, request.customerId());
                try (var rs = ps.executeQuery()) {
                    if (rs.next() && rs.getObject(1) != null) {
                        throw new RuleViolation(409, "EXPENSE_ACCOUNT", "Select the store expense account from the checkout picker.", false);
                    }
                }
            }
        }
        if (accountPayment) {
            if (request.customerId() == null) throw new SQLException("Select a customer account for account payment.");
            CustomerChargeAuthorizationService.validateRequired(connection,request.customerId(),request.authorization());
            if(settlement.signum()>0)chargeCustomerAccount(connection, request.customerId(), settlement, userId, userName, deviceId, locationId);
        }

        ServerReceiptNumberManager.ReceiptNumber receipt = ServerReceiptNumberManager.nextReceipt(
                connection, locationId, deviceId);
        int saleId = insertSale(connection, request, deviceId, userId, userName, locationId, drawer,
                receipt, grossSubtotal, money(grossSubtotal.subtract(preVatTotal).add(vatAmount).subtract(vatAmount)),
                saleDiscount, vatAmount, total, saleApproval,customerSaleDiscount,loyaltyDocument,loyaltyDiscount);
        if(taskAdvance!=null)try(var p=connection.prepareStatement("UPDATE sales SET amount_paid=?,payment_status=? WHERE sale_id=?")) {
            p.setBigDecimal(1,accountPayment?taskAdvance:total);p.setString(2,accountPayment&&settlement.signum()>0?(taskAdvance.signum()>0?"PARTIAL":"UNPAID"):"PAID");p.setInt(3,saleId);p.executeUpdate();
        }
        insertSaleAudit(connection, saleId, null, request.customerId(), null, locationId, userId, userName,
                deviceId, "SALE_CREATED", "SALE", total,
                "receipt=" + receipt.receiptNumber() + "; payment_method=" + request.paymentMethod()+
                        "; customer_discount_applied="+(customerSaleDiscount.signum()>0)+"; customer_discount_percent="+customerSaleDiscount);

        BigDecimal loyaltyAllocated=BigDecimal.ZERO,eligibleCumulative=BigDecimal.ZERO,remainingNet=preVatTotal;
        int lineIndex=0;
        for (ValidatedLine line : lines) {
            BigDecimal chargedUnitPrice = money(line.enteredPrice()
                    .multiply(BigDecimal.ONE.subtract(line.discountPercent().divide(HUNDRED, 6, RoundingMode.HALF_UP)))
                    .multiply(saleMultiplier));
            BigDecimal lineAmount=money(chargedUnitPrice.multiply(BigDecimal.valueOf(line.quantity())));
            if(loyaltyDiscount.signum()>0){
            lineAmount=money(line.enteredPrice().multiply(BigDecimal.valueOf(line.quantity())).subtract(line.lineDiscountAmount()).multiply(saleMultiplier));
            if(eligibleProducts.contains(line.catalog().productId())){
                eligibleCumulative=eligibleCumulative.add(lineAmount);
                BigDecimal upto=loyaltyEligible.signum()==0?BigDecimal.ZERO:loyaltyDiscount.multiply(eligibleCumulative).divide(loyaltyEligible,2,RoundingMode.DOWN);
                lineAmount=lineAmount.subtract(upto.subtract(loyaltyAllocated));loyaltyAllocated=upto;
            }
            if(++lineIndex==lines.size())lineAmount=remainingNet;
            remainingNet=remainingNet.subtract(lineAmount);
            chargedUnitPrice=lineAmount.divide(BigDecimal.valueOf(line.quantity()),2,RoundingMode.HALF_UP);
            }
            int saleItemId = insertSaleItemAndAudit(connection, saleId, request.customerId(), line,
                    chargedUnitPrice, lineAmount, locationId, userId, userName, deviceId);
            try(var p=connection.prepareStatement("UPDATE sale_items SET loyalty_eligible=?,loyalty_net_amount=? WHERE sale_item_id=?")){p.setBoolean(1,eligibleProducts.contains(line.catalog().productId()));p.setBigDecimal(2,lineAmount);p.setInt(3,saleItemId);p.executeUpdate();}
            if ("INVENTORY".equals(line.catalog().productType())) {
                applyInventory(connection, saleId, saleItemId, line, locationId, userId, userName, deviceId);
            }
        }

        LoyaltyCheckout.record(connection,loyaltyDocument,request.loyaltyPoints(),loyaltyDiscount);
        LoyaltyWorker.captureLines(connection,loyaltyDocument);
        if (request.customerId() != null) {
            long accountTransactionId=insertCustomerTransaction(connection, request.customerId(), saleId,
                    accountPayment ? settlement : BigDecimal.ZERO,
                    accountPayment ? "SALE_CREDIT" : "SALE_PAID", userName, deviceId, locationId);
            if(accountPayment)CustomerChargeAuthorizationService.insert(connection,accountTransactionId,request.customerId(),locationId,
                    "SALE",saleId,request.authorization(),userId,userName,deviceId,null);
        }
        insertOutbox(connection, saleId, receipt.receiptNumber(), locationId, userId, deviceId,
                request.paymentMethod(), accountPayment && settlement.signum()>0 ? (taskAdvance!=null&&taskAdvance.signum()>0?"PARTIAL":"UNPAID") : "PAID", total, drawer.sessionId());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("saleId", saleId);
        result.put("receiptNumber", receipt.receiptNumber());
        result.put("total", total);
        result.put("cashCollected", cashPayment ? cashCollected : null);
        result.put("changeDue", cashPayment ? money(cashCollected.subtract(settlement)) : null);
        result.put("cashDrawerName", drawer.drawerName());
        result.put("autoPrintSaleReceipt", autoPrintSaleReceipt(connection, request.customerId()));
        return result;
    }

    private static boolean autoPrintSaleReceipt(Connection connection, Integer customerId) throws SQLException {
        if (customerId == null) return true;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT COALESCE(ct.auto_print_sale_receipt, TRUE)
                FROM customer_accounts ca
                LEFT JOIN customer_types ct ON ct.customer_type_id=ca.customer_type_id
                WHERE ca.customer_id=?
                """)) {
            ps.setInt(1, customerId);
            try (ResultSet rs = ps.executeQuery()) { return !rs.next() || rs.getBoolean(1); }
        }
    }

    private static BigDecimal loadCustomerSaleDiscount(Connection c,Integer customerId,boolean apply)throws SQLException{
        if(!apply||customerId==null)return BigDecimal.ZERO;
        try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE(sales_discount_enabled,FALSE),COALESCE(sales_discount_percent,0) FROM customer_accounts WHERE customer_id=? AND is_active=TRUE FOR SHARE")){ps.setInt(1,customerId);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("The selected customer account is not active.");return rs.getBoolean(1)?percent(rs.getBigDecimal(2)):BigDecimal.ZERO;}}
    }

    private static void validateRequest(CheckoutRequest request) throws SQLException {
        if (request == null || request.lines() == null || request.lines().isEmpty()) throw new SQLException("Cart is empty.");
        if (request.lines().size() > 200) throw new SQLException("Cart has too many lines.");
        String payment = request.paymentMethod() == null ? "" : request.paymentMethod().trim().toUpperCase();
        if (!List.of("CASH", "CARD", "MMG", "ACCOUNT", "CHEQUE", "BANK_TRANSFER").contains(payment)) {
            throw new SQLException("Unsupported payment method.");
        }
        if (requiresPaymentReference(payment) && blank(request.paymentReference())) {
            throw new SQLException("A card, cheque, or MMG reference is required.");
        }
        for (CheckoutLine line : request.lines()) {
            if (line.productId() == 0 || line.quantity() <= 0 || line.quantity() > 100_000) {
                throw new SQLException("Each cart line requires a valid product and quantity.");
            }
        }
    }

    private static String validateMiscLine(boolean canAddMiscItem, CheckoutLine line, CatalogLine catalog) throws SQLException {
        if (!line.miscItem()) {
            if ("SMARTSTOCK-MISC".equals(catalog.sku()))
                throw new SQLException("The miscellaneous item reference requires a misc sale item.");
            return null;
        }
        if (!canAddMiscItem)
            throw new SQLException("You do not have permission to add miscellaneous sale items.");
        if (!"SMARTSTOCK-MISC".equals(catalog.sku()) || !"NON_INVENTORY".equals(catalog.productType()))
            throw new SQLException("The miscellaneous item reference is invalid.");
        String name = text(line.miscItemName());
        if (name == null || name.length() > 200)
            throw new SQLException("Misc item name is required and must be 200 characters or fewer.");
        if (money(line.unitPrice()).signum() <= 0)
            throw new SQLException("Misc item price must be greater than zero.");
        return name;
    }

    private static SaleConfig loadConfig(Connection connection, int locationId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT COALESCE(vat_enabled, FALSE), COALESCE(vat_use_department_rates, FALSE),
                       COALESCE(vat_fixed_rate_percent, 0), COALESCE(sale_discount_limit_percent, 5),
                       COALESCE(round_sales_to_nearest_twenty, TRUE)
                FROM company_customization WHERE location_id = ?
                """)) {
            ps.setInt(1, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return new SaleConfig(rs.getBoolean(1), rs.getBoolean(2),
                        percent(rs.getBigDecimal(3)), percent(rs.getBigDecimal(4)), rs.getBoolean(5));
            }
        }
        return new SaleConfig(false, false, BigDecimal.ZERO, BigDecimal.valueOf(5), true);
    }

    static Map<Integer, CatalogLine> lockCatalogLines(Connection connection,
                                                               List<Integer> productIds) throws SQLException, RuleViolation {
        if (productIds.isEmpty()) throw new SQLException("Cart is empty.");
        String placeholders = String.join(",", java.util.Collections.nCopies(productIds.size(), "?"));
        Map<Integer, CatalogLine> catalogs = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT p.product_id, CASE WHEN variant.label IS NULL OR right(p.name,length(variant.label))=variant.label
                       THEN p.name ELSE p.name || ' — ' || variant.label END, COALESCE(p.price, 0),
                       CASE WHEN UPPER(COALESCE(p.product_type, 'INVENTORY')) IN ('SERVICE','NON_INVENTORY')
                            THEN UPPER(p.product_type) ELSE 'INVENTORY' END,
                       COALESCE(c.vat_rate_percent, 0),COALESCE(p.sku,''),p.is_active
                FROM products p LEFT JOIN categories c ON c.category_id = p.category_id
                LEFT JOIN LATERAL (
                    SELECT string_agg(p.variant_options->>opt.value, ' · ' ORDER BY opt.ordinality) label
                    FROM product_groups pg, jsonb_array_elements_text(pg.option_names) WITH ORDINALITY opt(value,ordinality)
                    WHERE pg.group_id=p.group_id
                ) variant ON true
                WHERE p.product_id IN (%s) ORDER BY p.product_id FOR UPDATE OF p
                """.formatted(placeholders))) {
            for (int i = 0; i < productIds.size(); i++) ps.setInt(i + 1, productIds.get(i));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String sku=rs.getString(6);
                    if(!rs.getBoolean(7)&&!"SMARTSTOCK-MISC".equals(sku))
                        throw new RuleViolation(409,"PRODUCT_ARCHIVED",
                                "A cart product was archived. Remove it before checkout.",false);
                    CatalogLine line = new CatalogLine(rs.getInt(1), rs.getString(2), money(rs.getBigDecimal(3)),
                            rs.getString(4), percent(rs.getBigDecimal(5)),sku,null,null,"", "", "");
                    catalogs.put(line.productId(), line);
                }
            }
        }
        lockCustomCatalogLines(connection,productIds,catalogs);
        if (catalogs.size() != productIds.size()) throw new SQLException("A cart product no longer exists or is not enabled for normal sales.");
        return catalogs;
    }

    private static void lockCustomCatalogLines(Connection c,List<Integer> ids,Map<Integer,CatalogLine> out)throws SQLException{
        for(int virtualId:ids){if(virtualId>=0)continue;boolean variant=virtualId<=-1_000_000_000;long id=variant?-(long)virtualId-1_000_000_000L:-(long)virtualId;
            String sql=variant?"""
                SELECT ci.custom_item_id,v.custom_variant_id,ci.item_name||' — '||v.variant_name,COALESCE(v.fixed_price,ci.fixed_price),v.sku,
                       COALESCE(vb.name,br.name,''),COALESCE(NULLIF(v.size,''),ci.size,''),COALESCE(NULLIF(v.color,''),ci.color,'')
                FROM custom_order_item_variants v JOIN custom_order_items ci ON ci.custom_item_id=v.custom_item_id
                LEFT JOIN item_brands br ON br.brand_id=ci.brand_id LEFT JOIN item_brands vb ON vb.brand_id=v.brand_id
                WHERE v.custom_variant_id=? AND ci.sell_in_pos AND ci.is_active AND ci.is_archived=FALSE AND v.is_active AND ci.product_type='INVENTORY' FOR UPDATE OF ci,v
                """:"""
                SELECT ci.custom_item_id,NULL::bigint,ci.item_name,ci.fixed_price,ci.sku,COALESCE(br.name,''),COALESCE(ci.size,''),COALESCE(ci.color,'')
                FROM custom_order_items ci LEFT JOIN item_brands br ON br.brand_id=ci.brand_id
                WHERE ci.custom_item_id=? AND ci.sell_in_pos AND ci.is_active AND ci.is_archived=FALSE AND NOT ci.has_variants AND ci.product_type='INVENTORY' FOR UPDATE OF ci
                """;
            try(PreparedStatement ps=c.prepareStatement(sql)){ps.setLong(1,id);try(ResultSet rs=ps.executeQuery()){if(rs.next())out.put(virtualId,new CatalogLine(virtualId,rs.getString(3),money(rs.getBigDecimal(4)),"INVENTORY",BigDecimal.ZERO,rs.getString(5),rs.getLong(1),variant?rs.getLong(2):null,rs.getString(6),rs.getString(7),rs.getString(8)));}}
        }
    }

    private static int insertSale(Connection c, CheckoutRequest r, UUID deviceId, int userId, String userName,
                                  int locationId, CashDrawerContext drawer, ServerReceiptNumberManager.ReceiptNumber receipt,
                                  BigDecimal subtotal, BigDecimal discountAmount, BigDecimal discountPercent,
                                  BigDecimal vat, BigDecimal total, Approval saleApproval,BigDecimal customerDiscount,UUID loyaltyDocument,BigDecimal loyaltyDiscount) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO sales (location_id,user_id,customer_id,total_amount,status,payment_method,payment_status,
                  amount_paid,user_name,receipt_number,receipt_device_id,receipt_sequence,subtotal_amount,
                  discount_percent,discount_amount,vat_amount,vat_rate_percent,vat_mode,payment_reference,
                  transaction_source,device_id,cash_drawer_id,cash_drawer_name,cash_drawer_session_id,
                  discount_override_reason,discount_override_by_user_id,discount_override_by_name,
                  customer_discount_percent,customer_discount_applied,sync_uuid,loyalty_discount_amount,completed_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
                """, Statement.RETURN_GENERATED_KEYS)) {
            int i = 1;
            ps.setInt(i++, locationId); ps.setInt(i++, userId); setInt(ps, i++, r.customerId());
            ps.setBigDecimal(i++, total); ps.setString(i++, "COMPLETED"); ps.setString(i++, r.paymentMethod());
            ps.setString(i++, "ACCOUNT".equals(r.paymentMethod()) ? "UNPAID" : "PAID");
            ps.setBigDecimal(i++, "ACCOUNT".equals(r.paymentMethod()) ? BigDecimal.ZERO : total);
            ps.setString(i++, userName); ps.setString(i++, receipt.receiptNumber());
            ps.setString(i++, receipt.deviceId()); ps.setInt(i++, receipt.sequence()); ps.setBigDecimal(i++, subtotal);
            ps.setBigDecimal(i++, discountPercent); ps.setBigDecimal(i++, discountAmount); ps.setBigDecimal(i++, vat);
            ps.setBigDecimal(i++, total.signum() == 0 ? BigDecimal.ZERO : vat.multiply(HUNDRED).divide(total, 2, RoundingMode.HALF_UP));
            ps.setString(i++, vat.signum() == 0 ? "" : "SERVER"); ps.setString(i++, text(r.paymentReference()));
            ps.setString(i++, "LAN_API"); ps.setString(i++, deviceId.toString()); setLong(ps, i++, drawer.cashDrawerId());
            ps.setString(i++, drawer.drawerName()); setLong(ps, i++, drawer.sessionId());
            ps.setString(i++, text(r.saleDiscountOverrideReason()));
            setInt(ps, i++, saleApproval == null ? null : saleApproval.approverUserId());
            ps.setString(i++, saleApproval == null ? null : saleApproval.approverName());
            ps.setBigDecimal(i++,customerDiscount);ps.setBoolean(i++,customerDiscount.signum()>0);ps.setObject(i++,loyaltyDocument);ps.setBigDecimal(i,loyaltyDiscount);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Failed to create sale.");
                return keys.getInt(1);
            }
        }
    }

    private static int insertSaleItemAndAudit(Connection c, int saleId, Integer customerId,
                                              ValidatedLine line, BigDecimal charged,
                                              BigDecimal lineAmount, int locationId, int userId,
                                              String userName, UUID deviceId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                WITH inserted AS (
                  INSERT INTO sale_items (sale_id,product_id,item_name,is_misc_item,quantity,unit_price,original_unit_price,
                    discount_percent,discount_amount,price_override_reason,price_override_by_user_id,
                    price_override_by_name,product_type,catalog_source,custom_item_id,custom_variant_id,sku_snapshot,brand_snapshot,size_snapshot,color_snapshot) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                  RETURNING sale_item_id,product_id
                )
                INSERT INTO sale_audit_log (sale_id,sale_item_id,customer_id,product_id,location_id,
                  action_type,action_scope,amount,note,user_id,user_name,device_id)
                SELECT ?,sale_item_id,?,product_id,?,'SALE_ITEM_ADDED','SALE_ITEM',?,?,?,?,? FROM inserted
                RETURNING sale_item_id
                """)) {
            ps.setInt(1, saleId); if(line.catalog().customItemId()==null)ps.setInt(2,line.catalog().productId());else ps.setNull(2,Types.INTEGER); ps.setString(3,line.displayName());
            ps.setBoolean(4,line.miscItem()); ps.setInt(5, line.quantity());
            ps.setBigDecimal(6, charged); ps.setBigDecimal(7, line.miscItem()?line.enteredPrice():line.catalog().catalogPrice());
            ps.setBigDecimal(8, line.discountPercent()); ps.setBigDecimal(9, line.lineDiscountAmount());
            ps.setString(10, line.priceApproval() == null ? null : line.priceApproval().reason());
            setInt(ps, 11, line.priceApproval() == null ? null : line.priceApproval().approverUserId());
            ps.setString(12, line.priceApproval() == null ? null : line.priceApproval().approverName());
            ps.setString(13, line.catalog().productType());
            ps.setString(14,line.catalog().customItemId()==null?"PRODUCT":line.catalog().customVariantId()==null?"CUSTOM_ITEM":"CUSTOM_VARIANT");setLong(ps,15,line.catalog().customItemId());setLong(ps,16,line.catalog().customVariantId());ps.setString(17,line.catalog().sku());ps.setString(18,line.catalog().brand());ps.setString(19,line.catalog().size());ps.setString(20,line.catalog().color());
            ps.setInt(21, saleId); setInt(ps,22,customerId); ps.setInt(23,locationId);
            ps.setBigDecimal(24,lineAmount);
            ps.setString(25,"product=" + line.displayName() + "; product_type="
                    + line.catalog().productType() + "; misc_item=" + line.miscItem());
            ps.setInt(26,userId); ps.setString(27,userName); ps.setString(28,deviceId.toString());
            try (ResultSet keys = ps.executeQuery()) {
                if (!keys.next()) throw new SQLException("Failed to create and audit sale item.");
                return keys.getInt(1);
            }
        }
    }

    private static void applyInventory(Connection c, int saleId, int saleItemId, ValidatedLine line,
                                       int locationId, int userId, String userName, UUID deviceId) throws SQLException {
        if(line.catalog().customItemId()!=null){applyCustomInventory(c,saleId,saleItemId,line,locationId,userId,userName,deviceId);return;}
        try (PreparedStatement statement = c.prepareStatement("""
                WITH adjusted AS (
                  INSERT INTO inventory (product_id,location_id,quantity_on_hand,reorder_level)
                  VALUES (?,?,?,0)
                  ON CONFLICT (product_id,location_id) DO UPDATE
                    SET quantity_on_hand=inventory.quantity_on_hand+EXCLUDED.quantity_on_hand
                  RETURNING product_id
                )
                INSERT INTO inventory_movements (product_id,location_id,change_qty,reason,note,user_name,
                  sale_id,sale_item_id,device_id,device_name,user_id)
                SELECT product_id,?,?,'SALE',?,?,?, ?,?,NULL,? FROM adjusted
                """)) {
            statement.setInt(1, line.catalog().productId());
            statement.setInt(2, locationId);
            statement.setInt(3, -line.quantity());
            statement.setInt(4, locationId);
            statement.setInt(5, -line.quantity());
            statement.setString(6, "sale_id=" + saleId);
            statement.setString(7, userName);
            statement.setInt(8, saleId);
            statement.setInt(9, saleItemId);
            statement.setString(10, deviceId.toString());
            statement.setInt(11, userId);
            statement.executeUpdate();
        }
    }

    private static void applyCustomInventory(Connection c,int saleId,int saleItemId,ValidatedLine line,int locationId,int userId,String userName,UUID deviceId)throws SQLException{
        CustomItemStockService.move(c,line.catalog().customItemId(),line.catalog().customVariantId(),locationId,BigDecimal.valueOf(-line.quantity()),BigDecimal.valueOf(line.quantity()),false);
        try(PreparedStatement ps=c.prepareStatement("INSERT INTO custom_order_item_movements(custom_item_id,custom_variant_id,location_id,change_qty,reason,note,user_name,user_id,device_id,sale_id,sale_item_id) VALUES(?,?,?,?,'SALE',?,?,?,?,?,?)")){ps.setLong(1,line.catalog().customItemId());setLong(ps,2,line.catalog().customVariantId());ps.setInt(3,locationId);ps.setInt(4,-line.quantity());ps.setString(5,"sale_id="+saleId);ps.setString(6,userName);ps.setInt(7,userId);ps.setString(8,deviceId.toString());ps.setInt(9,saleId);ps.setInt(10,saleItemId);ps.executeUpdate();}
    }

    private static void chargeCustomerAccount(Connection c, int customerId, BigDecimal amount, int userId,
                                              String userName, UUID deviceId, int locationId) throws SQLException {
        PhoneMinutesService.lockCustomer(c,customerId,true);
        CustomerCreditHold.requireCreditAvailable(c,customerId);
        CustomerAccountLedgerService.requireCurrentMultiStoreBalance(c,locationId);
        CustomerAccountLedgerService.repairCustomerBalance(c,customerId);
        try (PreparedStatement lock = c.prepareStatement("SELECT credit_limit,current_balance,customer_card_expires_on FROM customer_accounts WHERE customer_id=? AND is_active=TRUE AND internal_expense_location_id IS NULL FOR UPDATE")) {
            lock.setInt(1, customerId);
            try (ResultSet rs = lock.executeQuery()) {
                if (!rs.next()) throw new SQLException("Customer account is not active.");
                java.time.LocalDate expiry=rs.getObject(3,java.time.LocalDate.class);
                if(expiry!=null&&expiry.isBefore(java.time.LocalDate.now()))throw new SQLException("This customer card has expired. Renew it before charging this purchase to the account.");
                BigDecimal next = money(rs.getBigDecimal(2)).add(amount);
                if (next.subtract(PhoneMinutesService.minutesDue(c,customerId)).max(BigDecimal.ZERO).compareTo(money(rs.getBigDecimal(1))) > 0) throw new SQLException("Customer account credit limit would be exceeded.");
                try (PreparedStatement update = c.prepareStatement("UPDATE customer_accounts SET current_balance=? WHERE customer_id=?")) {
                    update.setBigDecimal(1, next); update.setInt(2, customerId); update.executeUpdate();
                }
            }
        }
    }

    private static long insertCustomerTransaction(Connection c, int customerId, int saleId, BigDecimal amount,
                                                  String type, String userName, UUID deviceId,
                                                  int locationId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO customer_account_transactions (customer_id,sale_id,location_id,transaction_type,amount,
                  note,user_name,device_id,created_at) VALUES (?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP) RETURNING transaction_id
                """)) {
            ps.setInt(1, customerId); ps.setInt(2, saleId); ps.setInt(3, locationId);
            ps.setString(4, type); ps.setBigDecimal(5, amount);
            ps.setString(6, type + ". sale_id=" + saleId); ps.setString(7, userName);
            ps.setString(8, deviceId.toString());try(ResultSet rs=ps.executeQuery()){if(rs.next())return rs.getLong(1);}
        }
        throw new SQLException("Failed to create the customer account transaction.");
    }

    private static void insertSaleAudit(Connection c, Integer saleId, Integer saleItemId, Integer customerId,
                                        Integer productId, int locationId, int userId, String userName, UUID deviceId,
                                        String action, String scope, BigDecimal amount, String note) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO sale_audit_log (sale_id,sale_item_id,customer_id,product_id,location_id,
                  action_type,action_scope,amount,note,user_id,user_name,device_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            setInt(ps,1,saleId); setInt(ps,2,saleItemId); setInt(ps,3,customerId); setInt(ps,4,productId);
            ps.setInt(5,locationId); ps.setString(6,action); ps.setString(7,scope); ps.setBigDecimal(8,amount);
            ps.setString(9,note); ps.setInt(10,userId); ps.setString(11,userName); ps.setString(12,deviceId.toString()); ps.executeUpdate();
        }
    }

    private static void insertOutbox(Connection c, int saleId, String receipt, int locationId, int userId,
                                     UUID deviceId, String payment, String status, BigDecimal total,
                                     Long drawerSessionId) throws SQLException {
        Map<String,Object> payload = new LinkedHashMap<>();
        payload.put("sale_id",saleId); payload.put("receipt_number",receipt); payload.put("location_id",locationId);
        payload.put("user_id",userId); payload.put("device_id",deviceId.toString()); payload.put("payment_method",payment);
        payload.put("payment_status",status); payload.put("total_amount",total);
        payload.put("cash_drawer_session_id",drawerSessionId == null ? "" : drawerSessionId);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO sync_outbox (event_type,location_id,device_id,user_id,payload,origin_location_id,origin_device_id)
                VALUES ('SALE_COMPLETED',?,?,?,?::jsonb,?,?)
                """)) {
            ps.setInt(1,locationId); ps.setString(2,deviceId.toString()); ps.setInt(3,userId); ps.setString(4,GSON.toJson(payload));
            ps.setInt(5,locationId); ps.setString(6,deviceId.toString()); ps.executeUpdate();
        }
    }

    private static Set<String> loadPermissions(Connection c, int userId) throws SQLException {
        Set<String> permissions = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT UPPER(p.permission_key) FROM users u
                JOIN role_permissions rp ON rp.role_id=u.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE u.user_id=?
                """)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) permissions.add(rs.getString(1));
            }
        }
        return permissions;
    }

    private static void requirePermission(Set<String> permissions, String key) throws SQLException {
        if (!permissions.contains(key)) throw new SQLException("You do not have permission for this operation.");
    }

    private static BigDecimal money(BigDecimal value) { return (value == null ? BigDecimal.ZERO : value).setScale(2,RoundingMode.HALF_UP); }
    static BigDecimal normalizeCheckoutUnitPrice(BigDecimal value, boolean miscItem) {
        return miscItem ? money(value) : utils.CurrencyFormatter.normalize(value);
    }
    private static BigDecimal percent(BigDecimal value) { return (value == null ? BigDecimal.ZERO : value).max(BigDecimal.ZERO).min(HUNDRED).setScale(2,RoundingMode.HALF_UP); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    static boolean requiresPaymentReference(String paymentMethod) {
        return "CARD".equals(paymentMethod)
                || "CHEQUE".equals(paymentMethod)
                || "MMG".equals(paymentMethod);
    }
    static BigDecimal roundSaleTotal(BigDecimal value, boolean enabled) {
        BigDecimal amount = money(value);
        return enabled ? utils.CurrencyFormatter.roundToNearestTwenty(amount) : amount;
    }
    private static String text(String value) { return blank(value) ? null : value.trim(); }
    private static void setInt(PreparedStatement ps,int i,Integer v)throws SQLException{if(v==null)ps.setNull(i,Types.INTEGER);else ps.setInt(i,v);}
    private static void setLong(PreparedStatement ps,int i,Long v)throws SQLException{if(v==null)ps.setNull(i,Types.BIGINT);else ps.setLong(i,v);}

    interface ApprovalConsumer { Approval consume(String token,String permission,String action,String reason)throws Exception; }
    static final class RuleViolation extends Exception {
        private final int status;
        private final String code;
        private final String safeMessage;
        private final boolean retryable;
        RuleViolation(int status,String code,String safeMessage,boolean retryable){super(safeMessage);this.status=status;this.code=code;this.safeMessage=safeMessage;this.retryable=retryable;}
        int status(){return status;} String code(){return code;} String safeMessage(){return safeMessage;} boolean retryable(){return retryable;}
    }
    record Approval(int approverUserId,String approverName,String reason) { }
    private record SaleConfig(boolean vatEnabled,boolean departmentVat,BigDecimal fixedVatRate,
                              BigDecimal discountLimit,boolean roundToNearestTwenty) { }
    record CatalogLine(int productId,String name,BigDecimal catalogPrice,String productType,BigDecimal departmentVatRate,String sku,Long customItemId,Long customVariantId,String brand,String size,String color) { }
    private record ValidatedLine(CatalogLine catalog,int quantity,BigDecimal enteredPrice,BigDecimal discountPercent,
                                 BigDecimal lineDiscountAmount,Approval priceApproval,Approval discountApproval,
                                 String miscItemName,boolean miscItem) {
        String displayName(){return miscItem?miscItemName:catalog.name();}
    }
    record CheckoutRequest(String paymentMethod,String paymentReference,Integer customerId,BigDecimal saleDiscountPercent,
                           BigDecimal cashCollected,String saleDiscountApprovalToken,String saleDiscountOverrideReason,
                           List<CheckoutLine> lines,CustomerChargeAuthorizationService.Authorization authorization,boolean applyCustomerDiscount,long loyaltyPoints,UUID loyaltyDocumentUuid) { }
    record CheckoutLine(int productId,int quantity,BigDecimal unitPrice,BigDecimal discountPercent,
                        String priceApprovalToken,String priceOverrideReason,String discountApprovalToken,
                        String discountOverrideReason,String miscItemName,boolean miscItem) { }
}

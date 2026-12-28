package services;

import data.DB;
import models.CashDrawerContext;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

public final class ServerCustomOrderDataService {
    private ServerCustomOrderDataService() {
    }

    public static List<CustomItemOption> listActiveItems() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return listActiveItems(conn);
        }
    }

    public static List<CustomItemOption> listActiveItems(Connection conn) throws SQLException {
        List<CustomItemOption> options = new ArrayList<>();
        String sql = """
                SELECT custom_item_id, item_name, COALESCE(size,'') size, COALESCE(color,'') color, sku, product_type, pricing_type, fixed_price,
                       area_price, area_price_unit, dimension_unit, max_width, max_length,
                       COALESCE(has_variants, FALSE) AS has_variants,
                       image_url, is_active
                FROM custom_order_items
                WHERE is_archived=FALSE
                ORDER BY is_active DESC, item_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                if (!rs.getBoolean("is_active")) {
                    continue;
                }
                BigDecimal fixedPrice = rs.getBigDecimal("fixed_price");
                BigDecimal areaPrice = fixedPrice == null ? rs.getBigDecimal("area_price") : fixedPrice;
                if (fixedPrice == null && "AREA".equals(rs.getString("pricing_type"))) {
                    fixedPrice = areaPrice;
                }
                options.add(new CustomItemOption(
                        rs.getLong("custom_item_id"),
                        rs.getString("item_name"),
                        rs.getString("size"),
                        rs.getString("color"),
                        rs.getString("sku"),
                        rs.getString("product_type"),
                        rs.getString("pricing_type"),
                        fixedPrice,
                        rs.getBoolean("has_variants"),
                        areaPrice,
                        rs.getString("area_price_unit"),
                        rs.getString("dimension_unit"),
                        rs.getBigDecimal("max_width"),
                        rs.getBigDecimal("max_length"), rs.getString("image_url")
                ));
            }
        }
        return options;
    }

    public static List<VariantOption> listActiveVariants(long customItemId) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return listActiveVariants(conn, customItemId);
        }
    }

    public static List<VariantOption> listActiveVariants(Connection conn, long customItemId) throws SQLException {
        List<VariantOption> variants = new ArrayList<>();
        String sql = """
                SELECT v.custom_variant_id, v.variant_name, COALESCE(v.size,'') size, COALESCE(v.color,'') color,
                       COALESCE(NULLIF(v.size,''),i.size,'') effective_size,
                       COALESCE(NULLIF(v.color,''),i.color,'') effective_color, v.sku, v.fixed_price, v.image_url
                FROM custom_order_item_variants v JOIN custom_order_items i ON i.custom_item_id=v.custom_item_id
                WHERE v.custom_item_id = ?
                  AND v.is_active = TRUE AND i.is_archived=FALSE
                ORDER BY v.variant_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, customItemId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    variants.add(new VariantOption(
                            rs.getLong("custom_variant_id"),
                            rs.getString("variant_name"),
                            rs.getString("size"),
                            rs.getString("color"),
                            rs.getString("effective_size"),
                            rs.getString("effective_color"),
                            rs.getString("sku"),
                            rs.getBigDecimal("fixed_price"), rs.getString("image_url")
                    ));
                }
            }
        }
        return variants;
    }


    public static List<PrintMaterialOption> listActivePrintMaterials() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return listActivePrintMaterials(conn);
        }
    }

    public static List<PrintMaterialOption> listActivePrintMaterials(Connection conn) throws SQLException {
        List<PrintMaterialOption> materials = new ArrayList<>();
        String sql = """
                SELECT print_material_id, material_name
                FROM custom_order_print_materials
                WHERE is_active = TRUE
                ORDER BY material_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                materials.add(new PrintMaterialOption(rs.getLong("print_material_id"), rs.getString("material_name")));
            }
        }
        return materials;
    }

    public static List<PrintSizePresetOption> listActivePrintSizePresets(long printMaterialId) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return listActivePrintSizePresets(conn, printMaterialId);
        }
    }

    public static List<PrintSizePresetOption> listActivePrintSizePresets(Connection conn, long printMaterialId) throws SQLException {
        List<PrintSizePresetOption> presets = new ArrayList<>();
        String sql = """
                SELECT print_size_preset_id, print_material_id, preset_name,
                       COALESCE(pricing_mode, 'FIXED_PRESET') AS pricing_mode, fixed_price
                FROM custom_order_print_size_presets
                WHERE is_active = TRUE
                  AND print_material_id = ?
                ORDER BY preset_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, printMaterialId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    presets.add(new PrintSizePresetOption(
                            rs.getLong("print_size_preset_id"),
                            rs.getLong("print_material_id"),
                            rs.getString("preset_name"),
                            rs.getString("pricing_mode"),
                            rs.getBigDecimal("fixed_price")
                    ));
                }
            }
        }
        return presets;
    }


    public static List<String> listActiveDesignPlacements() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return listActiveDesignPlacements(conn);
        }
    }

    public static List<String> listActiveDesignPlacements(Connection conn) throws SQLException {
        List<String> placements = new ArrayList<>();
        String sql = """
                SELECT placement_name
                FROM custom_order_design_placements
                WHERE is_active = TRUE
                ORDER BY sort_order, placement_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                placements.add(rs.getString("placement_name"));
            }
        }
        return placements;
    }

    public static List<CustomerOption> searchCustomers(String search) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return searchCustomers(conn, search);
        }
    }

    public static List<CustomerOption> searchCustomers(Connection conn, String search) throws SQLException {
        List<CustomerOption> customers = new ArrayList<>();
        String searchText = search == null ? "" : search;
        String sql = """
                SELECT customer_id, name, phone,
                       COALESCE(account_number,'') AS account_number,
                       COALESCE(email,'') AS email,COALESCE(require_charge_authorization,FALSE) AS require_charge_authorization,
                       COALESCE(custom_order_discount_enabled,FALSE),COALESCE(custom_order_discount_percent,0),
                       custom_order_deposit_exempt,
                       COALESCE((SELECT h.credit_on_hold FROM customer_credit_holds h WHERE h.customer_uuid=customer_accounts.sync_uuid),FALSE)
                FROM customer_accounts
                WHERE is_active = TRUE
                  AND (? = '' OR name ILIKE ? OR COALESCE(phone, '') ILIKE ? OR COALESCE(email,'') ILIKE ? OR COALESCE(account_number,'') ILIKE ?
                       OR (? ~ '^[+0-9(). -]+$' AND public.customer_phone_key(phone) = public.customer_phone_key(?)))
                ORDER BY name
                LIMIT 100
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            String pattern = "%" + searchText + "%";
            ps.setString(1, searchText);
            ps.setString(2, pattern);
            ps.setString(3, pattern);
            ps.setString(4, pattern);
            ps.setString(5, pattern);
            ps.setString(6, searchText);
            ps.setString(7, searchText);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    customers.add(new CustomerOption(
                            rs.getInt("customer_id"),
                            rs.getString("name"),
                            rs.getString("phone"),
                            rs.getString("account_number"),
                            rs.getString("email"),rs.getBoolean("require_charge_authorization"),rs.getBoolean(7),rs.getBigDecimal(8),rs.getBoolean(9),rs.getBoolean(10)
                    ));
                }
            }
        }
        return customers;
    }

    public static List<EmployeeOption> listActiveEmployees() throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return listActiveEmployees(conn, null);
        }
    }

    public static List<EmployeeOption> listActiveEmployees(Connection conn, Integer locationId) throws SQLException {
        List<EmployeeOption> employees = new ArrayList<>();
        String sql = """
                SELECT u.user_id, COALESCE(NULLIF(u.full_name, ''), u.username) AS employee_name
                FROM users u
                WHERE COALESCE(u.is_active, TRUE) = TRUE
                  AND (? IS NULL OR EXISTS (
                      SELECT 1 FROM user_locations ul
                      WHERE ul.user_id = u.user_id AND ul.location_id = ?
                  ) OR NOT EXISTS (SELECT 1 FROM user_locations any_ul WHERE any_ul.user_id = u.user_id))
                ORDER BY employee_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            setNullableInteger(ps, 1, locationId);
            setNullableInteger(ps, 2, locationId);
            try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                employees.add(new EmployeeOption(rs.getInt("user_id"), rs.getString("employee_name")));
            }
            }
        }
        return employees;
    }

    public static int resolveOrderCustomerId(Connection conn, CustomerOption selectedCustomer, String name, String phone) throws SQLException {
        try {
            phone = utils.CustomerPhoneNumber.normalize(phone);
        } catch (IllegalArgumentException ex) {
            throw new SQLException(ex.getMessage(), "22023", ex);
        }
        if (selectedCustomer != null && selectedCustomer.customerId() != null) {
            updateCustomerPhone(conn, selectedCustomer.customerId(), phone);
            return selectedCustomer.customerId();
        }
        // A typed contact is not a selection of an existing financial account.
        // Reject duplicates instead of silently creating (or charging) another account.
        CustomerPhoneOwnership.requireAvailable(conn, phone, null);
        return createGeneralCustomerAccount(conn, name, phone, selectedCustomer==null?null:selectedCustomer.email());
    }

    private static void updateCustomerPhone(Connection conn, int customerId, String phone) throws SQLException {
        CustomerPhoneOwnership.requireAvailable(conn, phone, customerId);
        String sql = "UPDATE customer_accounts SET phone = ? WHERE customer_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, phone);
            ps.setInt(2, customerId);
            ps.executeUpdate();
        }
    }

    public static String saveCustomOrder(OrderSaveRequest request) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String result = saveCustomOrder(conn, request);
                conn.commit();
                return result;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public static String saveCustomOrder(Connection conn, OrderSaveRequest request) throws SQLException {
        return saveCustomOrder(conn, request, false);
    }

    static String saveCustomOrder(Connection conn, OrderSaveRequest request, boolean oneTimeCustomer) throws SQLException {
        return saveCustomOrder(conn, request, oneTimeCustomer, CustomOrderCredit::reject, null);
    }

    static <E extends Exception> String saveCustomOrder(Connection conn, OrderSaveRequest request,
            boolean oneTimeCustomer, CustomOrderCredit.Approver<E> approver,
            CustomOrderStoreExpense.Authorization expenseAuthorization) throws SQLException, E {
        return saveCustomOrder(conn, request, oneTimeCustomer, approver, expenseAuthorization, false);
    }

    static String saveWebOrder(Connection conn, OrderSaveRequest request,
            CustomOrderStoreExpense.Authorization expenseAuthorization) throws SQLException {
        if (conn.getAutoCommit() || request.amountPaid().signum()!=0 || "PENDING".equals(request.pricingState()))
            throw new SQLException("Web orders require final pricing and zero upfront payment in a transaction.");
        if (expenseAuthorization == null && (request.paymentMethod()!=null || request.paymentReference()!=null
                || request.balanceDue().compareTo(request.total())!=0))
            throw new SQLException("Web orders require final pricing, no payment and the full balance due.");
        return saveCustomOrder(conn, request, false, message -> {throw new SQLException(message,"22023");},
                expenseAuthorization, true);
    }

    private static <E extends Exception> String saveCustomOrder(Connection conn, OrderSaveRequest request,
            boolean oneTimeCustomer, CustomOrderCredit.Approver<E> approver,
            CustomOrderStoreExpense.Authorization expenseAuthorization, boolean webIntake) throws SQLException, E {
        String orderNumber = generateOrderNumber();
        String orderSql = """
                INSERT INTO custom_orders (
                    order_number, customer_id, customer_name, customer_phone, status, due_date,
                    order_notes, total_amount, amount_paid, balance_due, payment_method,
                    payment_reference, payment_status, taken_by_user_id, taken_by_name,
                    location_id, location_name, device_id, device_name,
                    cash_drawer_id, cash_drawer_name, cash_drawer_session_id,
                    minimum_deposit_required, deposit_override_reason,
                    deposit_override_by_user_id, deposit_override_by_name,
                    customer_discount_percent,customer_discount_applied,customer_discount_amount,pricing_state,pricing_apply_customer_discount
                )
                VALUES (?, ?, ?, ?, 'NEW', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        String paymentSql = """
                INSERT INTO custom_order_payments (
                    custom_order_id, payment_amount, payment_method, payment_reference,
                    taken_by_user_id, taken_by_name, payment_action, device_id, device_name,
                    cash_drawer_id, cash_drawer_name, cash_drawer_session_id
                )
                VALUES (?, ?, ?, ?, ?, ?, 'PAYMENT', ?, ?, ?, ?, ?)
                """;
        String accountTransactionSql = """
                INSERT INTO customer_account_transactions (
                    customer_id, custom_order_id, location_id, amount, transaction_type, note, user_name, device_id, device_name,
                    payment_method, payment_reference, cash_drawer_id, cash_drawer_name, cash_drawer_session_id
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING transaction_id
                """;

        try (PreparedStatement orderPs = conn.prepareStatement(orderSql, Statement.RETURN_GENERATED_KEYS);
                 PreparedStatement paymentPs = conn.prepareStatement(paymentSql);
                 PreparedStatement accountTransactionPs = conn.prepareStatement(accountTransactionSql)) {
                if (!webIntake) DeviceContextService.requireOrdersAllowed(conn);
                lockInventoryForOrder(conn,request);
                ItemCustomerAccess.checkLines(conn, oneTimeCustomer || expenseAuthorization != null ||
                        request.selectedCustomer() == null ? null : request.selectedCustomer().customerId(), request.lines());
                boolean storeExpense = CustomOrderStoreExpense.METHOD.equals(request.paymentMethod());
                if (storeExpense != (expenseAuthorization != null)) throw new SQLException("Store expense authorization is required.");
                if (storeExpense && (conn.getAutoCommit() || oneTimeCustomer || !"FINAL".equals(request.pricingState())
                        || request.amountPaid().signum() != 0 || request.balanceDue().signum() != 0)) {
                    throw new SQLException("Store expenses require a final order with zero payment and balance due in a transaction.");
                }
                Integer customerId = oneTimeCustomer || storeExpense ? null
                        : resolveOrderCustomerId(conn, request.selectedCustomer(), request.customerName(), request.customerPhone());
                boolean explicitCharge = "ACCOUNT".equalsIgnoreCase(request.paymentMethod());
                boolean pendingPrice = "PENDING".equals(request.pricingState());
                if (explicitCharge && (customerId == null || pendingPrice || request.amountPaid().signum() != 0)) {
                    throw new SQLException("Account charges require a customer account, final pricing and zero upfront payment.");
                }
                boolean creditOnHold = !pendingPrice && customerId != null
                        && (request.balanceDue().signum() > 0 || request.amountPaid().signum() > 0)
                        && CustomerCreditHold.isOnHold(conn, customerId);
                BigDecimal minimumDeposit = defaultZero(request.minimumDepositRequired());
                if (creditOnHold) {
                    if (explicitCharge) throw new CustomerCreditHold.Rejected();
                    minimumDeposit = CustomOrderCredit.requiredDeposit(conn, request.locationId(), request.total());
                    CustomOrderCredit.requireDepositOnHold(request.amountPaid(), minimumDeposit);
                }
                CustomOrderCredit.Charge charge = pendingPrice || creditOnHold ? null : CustomOrderCredit.check(conn, customerId,
                        request.locationId(), request.balanceDue(), explicitCharge, approver);
                if (webIntake) charge = null;
                boolean hasAccountBalanceDue = customerId != null && request.balanceDue().signum() > 0;
                if(hasAccountBalanceDue)CustomerChargeAuthorizationService.validateRequired(conn,customerId,request.authorization());
                CashDrawerContext cashDrawer = new CashDrawerContext(null, null);
                boolean cashUpfrontPayment = request.amountPaid().compareTo(BigDecimal.ZERO) > 0
                        && "CASH".equalsIgnoreCase(blankToNull(request.paymentMethod()));
                if (cashUpfrontPayment) {
                    cashDrawer = CashDrawerService.requireActiveCashSession(conn);
                }
                orderPs.setString(1, orderNumber);
                setNullableInteger(orderPs, 2, customerId);
                orderPs.setString(3, storeExpense ? "Deckers " + request.locationName() : request.customerName());
                orderPs.setString(4, utils.CustomerPhoneNumber.normalize(request.customerPhone()));
                if (request.dueDate() == null) {
                    orderPs.setNull(5, Types.DATE);
                } else {
                    orderPs.setDate(5, Date.valueOf(request.dueDate()));
                }
                orderPs.setString(6, blankToNull(request.orderNotes()));
                orderPs.setBigDecimal(7, request.total());
                orderPs.setBigDecimal(8, request.amountPaid());
                orderPs.setBigDecimal(9, request.balanceDue());
                orderPs.setString(10, charge == null ? request.paymentMethod() : "ACCOUNT");
                orderPs.setString(11, blankToNull(request.paymentReference()));
                orderPs.setString(12, request.paymentStatus());
                setNullableInteger(orderPs, 13, request.takenByUserId());
                orderPs.setString(14, request.takenByName());
                setNullableInteger(orderPs, 15, request.locationId());
                orderPs.setString(16, blankToNull(request.locationName()));
                orderPs.setString(17, blankToNull(request.deviceId()));
                orderPs.setString(18, blankToNull(request.deviceName()));
                setNullableLong(orderPs, 19, cashDrawer.cashDrawerId());
                orderPs.setString(20, blankToNull(cashDrawer.drawerName()));
                setNullableLong(orderPs, 21, cashDrawer.sessionId());
                orderPs.setBigDecimal(22, minimumDeposit);
                orderPs.setString(23, blankToNull(request.depositOverrideReason()));
                setNullableInteger(orderPs, 24, request.depositOverrideByUserId());
                orderPs.setString(25, blankToNull(request.depositOverrideByName()));
                orderPs.setBigDecimal(26,defaultZero(request.customerDiscountPercent()));
                orderPs.setBoolean(27,request.customerDiscountPercent()!=null&&request.customerDiscountPercent().signum()>0);
                orderPs.setBigDecimal(28,defaultZero(request.customerDiscountAmount()));
                orderPs.setString(29,"PENDING".equals(request.pricingState())?"PENDING":"FINAL");
                orderPs.setBoolean(30,request.applyCustomerDiscount());
                orderPs.executeUpdate();

                long orderId;
                try (ResultSet rs = orderPs.getGeneratedKeys()) {
                    if (!rs.next()) {
                        throw new SQLException("Failed to get custom order ID.");
                    }
                    orderId = rs.getLong(1);
                }

                if (storeExpense) CustomOrderStoreExpense.post(conn, orderId, orderNumber, request, expenseAuthorization);

                if (request.amountPaid().compareTo(BigDecimal.ZERO) > 0) {
                    paymentPs.setLong(1, orderId);
                    paymentPs.setBigDecimal(2, request.amountPaid());
                    paymentPs.setString(3, request.paymentMethod());
                    paymentPs.setString(4, blankToNull(request.paymentReference()));
                    setNullableInteger(paymentPs, 5, request.takenByUserId());
                    paymentPs.setString(6, request.takenByName());
                    paymentPs.setString(7, blankToNull(request.deviceId()));
                    paymentPs.setString(8, blankToNull(request.deviceName()));
                    setNullableLong(paymentPs, 9, cashDrawer.cashDrawerId());
                    paymentPs.setString(10, blankToNull(cashDrawer.drawerName()));
                    setNullableLong(paymentPs, 11, cashDrawer.sessionId());
                    paymentPs.executeUpdate();
                }
                if (customerId != null) {
                    BigDecimal accountHistoryAmount = hasAccountBalanceDue ? request.balanceDue() : BigDecimal.ZERO;
                    String accountHistoryType = "PENDING".equals(request.pricingState()) ? "CUSTOM_ORDER_DEPOSIT" : hasAccountBalanceDue ? "CUSTOM_ORDER_BALANCE" : "CUSTOM_ORDER_PAID";
                    String accountHistoryNote = hasAccountBalanceDue
                            ? (charge == null ? "Balance due on custom order. payment_method="
                                              : "Custom order balance charged to account. payment_method=")
                            + blankToNull(request.paymentMethod())
                            + ", amount_paid=" + request.amountPaid()
                            + ", balance_due=" + request.balanceDue()
                            + ", custom_order_id=" + orderId
                            + ", order_number=" + orderNumber
                            : "Custom order recorded. payment_method=" + blankToNull(request.paymentMethod())
                            + ", payment_status=" + request.paymentStatus()
                            + ", custom_order_id=" + orderId
                            + ", order_number=" + orderNumber;
                    accountTransactionPs.setInt(1, customerId);
                    accountTransactionPs.setLong(2, orderId);
                    setNullableInteger(accountTransactionPs, 3, request.locationId());
                    accountTransactionPs.setBigDecimal(4, accountHistoryAmount);
                    accountTransactionPs.setString(5, accountHistoryType);
                    accountTransactionPs.setString(6, accountHistoryNote);
                    accountTransactionPs.setString(7, request.takenByName());
                    accountTransactionPs.setString(8, blankToNull(request.deviceId()));
                    accountTransactionPs.setString(9, blankToNull(request.deviceName()));
                    accountTransactionPs.setString(10, blankToNull(request.paymentMethod()));
                    accountTransactionPs.setString(11, blankToNull(request.paymentReference()));
                    setNullableLong(accountTransactionPs, 12, cashDrawer.cashDrawerId());
                    accountTransactionPs.setString(13, blankToNull(cashDrawer.drawerName()));
                    setNullableLong(accountTransactionPs, 14, cashDrawer.sessionId());
                    long transactionId;try(ResultSet transactionKeys=accountTransactionPs.executeQuery()){if(!transactionKeys.next())throw new SQLException("Customer account transaction was not created.");transactionId=transactionKeys.getLong(1);}
                    if(hasAccountBalanceDue)CustomerChargeAuthorizationService.insert(conn,transactionId,customerId,request.locationId(),"CUSTOM_ORDER",orderId,request.authorization(),request.takenByUserId(),request.takenByName(),request.deviceId()==null||request.deviceId().isBlank()?null:java.util.UUID.fromString(request.deviceId()),request.deviceName());
                }
                if (charge != null) {
                    CustomerAccountLedgerService.repairCustomerBalance(conn, customerId);
                    charge.audit(conn, orderId, request.balanceDue(), request.takenByUserId(), request.takenByName(),
                            request.deviceId(), request.deviceName());
                }
                CustomOrderAuditService.recordAudit(conn, orderId, "CREATE", "order", null, orderNumber, null);
                CustomOrderAuditService.recordStatus(conn, orderId, null, "NEW", "Order created");

                int sortOrder = 1;
                for (OrderLineRequest line : request.lines()) {
                    long lineId = writeLine(conn,orderId,null,sortOrder++,line,pendingPrice,true);
                    consumeLineStock(conn,orderId,lineId,line,request.locationId(),request.takenByUserId(),
                            request.takenByName(),request.deviceId(),request.deviceName());
                }
                CustomOrderDesignService.createForOrder(conn,orderId);
                SyncOutboxService.recordEvent(conn, "CUSTOM_ORDER_CREATED", customOrderEvent(customerId, Map.of(
                        "custom_order_id", orderId,
                        "order_number", orderNumber,
                        "location_id", request.locationId() == null ? "" : request.locationId(),
                        "device_id", String.valueOf(request.deviceId()),
                        "pricing_state", "PENDING".equals(request.pricingState())?"PENDING":"FINAL",
                        "total_amount", request.total(),
                        "amount_paid", request.amountPaid(),
                        "balance_due", request.balanceDue(),
                        "payment_status", request.paymentStatus()
                )));
                if (request.amountPaid().compareTo(BigDecimal.ZERO) > 0) {
                    SyncOutboxService.recordEvent(conn, "CUSTOM_ORDER_PAYMENT_CREATED", customOrderEvent(customerId, Map.of(
                            "custom_order_id", orderId,
                            "order_number", orderNumber,
                            "payment_amount", request.amountPaid(),
                            "payment_method", String.valueOf(request.paymentMethod()),
                            "location_id", request.locationId() == null ? "" : request.locationId(),
                            "device_id", String.valueOf(request.deviceId())
                    )));
                }
            return orderNumber;
        }
    }

    private static void lockInventoryForOrder(Connection conn, OrderSaveRequest request) throws SQLException {
        var quantities = new java.util.TreeMap<Integer,Long>();
        var inventoryItems = new java.util.TreeMap<Integer,OrderLineRequest>();
        var quickPickParts = new java.util.HashMap<Integer,String>();
        for (var line : request.lines()) {
            if (line.inventoryProductId() != null) {
                quantities.merge(line.inventoryProductId(), 1L, Long::sum);
                inventoryItems.put(line.inventoryProductId(), line);
            }
            if (line.quickPick() != null) {
                if (conn.getAutoCommit()) throw new SQLException("A Quick Pick must be saved in a transaction.");
                for (var part : line.quickPick().parts()) {
                    quantities.merge(part.productId(),(long)part.quantity()*line.quickPick().quantity(),Long::sum);
                    quickPickParts.put(part.productId(),part.name());
                }
            }
        }
        if (quantities.isEmpty() || conn.getAutoCommit()) return;
        for (int product : inventoryItems.keySet()) {
            if (!quickPickParts.containsKey(product) && !CustomOrderInventoryService.tracksStock(conn, product))
                quantities.remove(product);
        }
        inventoryItems.keySet().retainAll(quantities.keySet());
        if (quantities.isEmpty()) return;
        var available = new java.util.HashMap<Integer,Long>();
        try (var p = conn.prepareStatement("""
                SELECT product_id,quantity_on_hand FROM inventory WHERE location_id=? AND product_id=ANY(?)
                ORDER BY product_id FOR UPDATE
                """)) {
            p.setInt(1,request.locationId());
            var ids = conn.createArrayOf("integer",quantities.keySet().toArray());
            try {
                p.setArray(2,ids);
                try (var rows = p.executeQuery()) {
                    while (rows.next()) {
                        int product=rows.getInt(1);
                        available.put(product, rows.getLong(2));
                    }
                }
            } finally {
                ids.free();
            }
        }
        var shortQuickPickParts = new java.util.TreeSet<String>();
        for (var entry : quickPickParts.entrySet()) {
            if (available.getOrDefault(entry.getKey(), 0L) < quantities.get(entry.getKey())) {
                shortQuickPickParts.add(entry.getValue());
            }
        }
        if (!shortQuickPickParts.isEmpty()) {
            throw new SQLException("Insufficient stock for "+String.join(", ", shortQuickPickParts)+".","SS001");
        }
        for (var entry : inventoryItems.entrySet()) {
            int product = entry.getKey();
            long onHand = available.getOrDefault(product, 0L);
            long requested = quantities.get(product);
            if (onHand < requested) {
                var line = entry.getValue();
                String color = blankToNull(line.itemColor());
                String itemName = color == null ? line.itemName() : line.itemName() + " (" + color + ")";
                throw new CustomOrderInventoryService.InsufficientStock(itemName, requested, onHand);
            }
        }
    }

    private static Map<String,Object> customOrderEvent(Integer customerId, Map<String,Object> fields) {
        if (customerId == null) return fields;
        Map<String,Object> event = new java.util.LinkedHashMap<>(fields);
        event.put("customer_id", customerId);
        return event;
    }

    private static String generateOrderNumber() {
        return "CO-" + System.currentTimeMillis() + "-" + ThreadLocalRandom.current().nextInt(1000, 10000);
    }

    private static void setNullableInteger(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static ItemAttributes resolveItemAttributes(Connection conn, Long itemId, Long variantId, String requestedSize, String requestedColor) throws SQLException {
        String size=blankToNull(requestedSize),color=blankToNull(requestedColor);
        if(itemId==null||(size!=null&&color!=null))return new ItemAttributes(size,color);
        String sql="""
                SELECT COALESCE(NULLIF(BTRIM(v.size), ''), NULLIF(BTRIM(i.size), '')),
                       COALESCE(NULLIF(BTRIM(v.color), ''), NULLIF(BTRIM(i.color), ''))
                FROM custom_order_items i
                LEFT JOIN custom_order_item_variants v ON v.custom_variant_id=? AND v.custom_item_id=i.custom_item_id
                WHERE i.custom_item_id=?
                """;
        try(PreparedStatement ps=conn.prepareStatement(sql)){
            setNullableLong(ps,1,variantId);ps.setLong(2,itemId);
            try(ResultSet rs=ps.executeQuery()){if(rs.next()){if(size==null)size=blankToNull(rs.getString(1));if(color==null)color=blankToNull(rs.getString(2));}}
        }
        return new ItemAttributes(size,color);
    }

    private record ItemAttributes(String size,String color){}

    private static void setNullableBigDecimal(PreparedStatement ps, int index, BigDecimal value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.NUMERIC);
        } else {
            ps.setBigDecimal(index, value);
        }
    }

    private static final String LINE_COLUMNS = """
                    custom_order_id, custom_item_id, item_name, pricing_type, unit_price,
                    line_total, customization_details, order_instructions, sort_order,
                    custom_variant_id, variant_name,
                    width_value, length_value, dimension_unit, area_value, area_unit, area_price,
                    base_item_price, print_material_id, print_material_name,
                    print_size_preset_id, print_size_name, print_charge, print_line_count,
                    original_line_total, line_discount_percent, line_discount_amount,
                    line_discount_by_user_id, line_discount_by_name, line_discount_reason,
                    minimum_deposit_percent, original_base_price, price_override_price,
                    price_override_reason, price_override_by_user_id, price_override_by_name,
                    item_size, item_color, inventory_product_id, quick_pick_snapshot
                """;
    private static final String LINE_VALUES = "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb";

    static long writeLine(Connection conn, long orderId, Long existingLineId, int sortOrder,
            OrderLineRequest line, boolean pending, boolean stockChanged) throws SQLException {
        if(line.customItemId()!=null)try(PreparedStatement available=conn.prepareStatement("SELECT 1 FROM custom_order_items WHERE custom_item_id=? AND is_archived=FALSE FOR SHARE")){
            available.setLong(1,line.customItemId());
            try(ResultSet found=available.executeQuery()){if(!found.next())throw new SQLException("This custom item is archived or no longer available. Refresh the catalog.");}
        }
        CustomerSuppliedItem.validate(line,pending);
        ItemAttributes attributes = resolveItemAttributes(conn, line.customItemId(), line.customVariantId(), line.itemSize(), line.itemColor());
        String sql = existingLineId == null
                ? "INSERT INTO custom_order_lines (" + LINE_COLUMNS + ") VALUES (" + LINE_VALUES + ")"
                : "UPDATE custom_order_lines SET (" + LINE_COLUMNS + ") = (" + LINE_VALUES + ")"
                    + (stockChanged ? ", inventory_restocked=FALSE" : "")
                    + " WHERE custom_order_line_id=? AND custom_order_id=?";
        long lineId;
        try (PreparedStatement linePs = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            setNullableLong(linePs, 2, line.customItemId());
            linePs.setLong(1, orderId);
            linePs.setString(3, line.itemName());
            linePs.setString(4, line.pricingType());
            linePs.setBigDecimal(5, line.unitPrice());
            linePs.setBigDecimal(6, line.unitPrice());
            linePs.setString(7, line.customizationDetails());
            linePs.setString(8, blankToNull(line.orderInstructions()));
            linePs.setInt(9, sortOrder);
            setNullableLong(linePs, 10, line.customVariantId());
            linePs.setString(11, blankToNull(line.variantName()));
            setNullableBigDecimal(linePs, 12, line.widthValue());
            setNullableBigDecimal(linePs, 13, line.lengthValue());
            linePs.setString(14, blankToNull(line.dimensionUnit()));
            setNullableBigDecimal(linePs, 15, line.areaValue());
            linePs.setString(16, blankToNull(line.areaUnit()));
            setNullableBigDecimal(linePs, 17, line.areaPrice());
            setNullableBigDecimal(linePs, 18, line.baseItemPrice());
            setNullableLong(linePs, 19, line.printMaterialId());
            linePs.setString(20, blankToNull(line.printMaterialName()));
            setNullableLong(linePs, 21, line.printSizePresetId());
            linePs.setString(22, blankToNull(line.printSizeName()));
            setNullableBigDecimal(linePs, 23, line.printCharge());
            linePs.setInt(24, line.printLineCount());
            setNullableBigDecimal(linePs, 25, line.originalLineTotal());
            setNullableBigDecimal(linePs, 26, line.lineDiscountPercent());
            setNullableBigDecimal(linePs, 27, line.lineDiscountAmount());
            setNullableInteger(linePs, 28, line.lineDiscountByUserId());
            linePs.setString(29, blankToNull(line.lineDiscountByName()));
            linePs.setString(30, blankToNull(line.lineDiscountReason()));
            setNullableBigDecimal(linePs, 31, line.minimumDepositPercent());
            setNullableBigDecimal(linePs, 32, line.originalBasePrice());
            setNullableBigDecimal(linePs, 33, line.priceOverridePrice());
            linePs.setString(34, blankToNull(line.priceOverrideReason()));
            setNullableInteger(linePs, 35, line.priceOverrideByUserId());
            linePs.setString(36, blankToNull(line.priceOverrideByName()));
            linePs.setString(37, attributes.size());
            linePs.setString(38, attributes.color());
            setNullableInteger(linePs,39,line.inventoryProductId());
            linePs.setString(40,line.quickPick()==null?null:LanJson.create().toJson(line.quickPick()));
            if (existingLineId != null) {
                linePs.setLong(41,existingLineId);
                linePs.setLong(42,orderId);
            }
            if (linePs.executeUpdate()!=1) throw new SQLException("The order line could not be saved.");
            try (ResultSet keys = linePs.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Failed to get custom order line ID.");
                lineId=keys.getLong("custom_order_line_id");
            }
        }
        if (existingLineId != null) {
            try (var delete = conn.prepareStatement("DELETE FROM custom_order_line_print_addons WHERE custom_order_line_id=?")) {
                delete.setLong(1,lineId);
                delete.executeUpdate();
            }
        }
        String addonSql = """
                INSERT INTO custom_order_line_print_addons (
                    custom_order_line_id, print_material_id, print_material_name,
                    print_size_preset_id, print_size_name, pricing_mode,
                    print_description, print_charge, print_line_count, sort_order
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (var addonPs = conn.prepareStatement(addonSql)) {
            int addonSortOrder = 1;
            for (PrintAddonRequest addon : line.printAddons()) {
                addonPs.setLong(1, lineId);
                setNullableLong(addonPs, 2, addon.printMaterialId());
                addonPs.setString(3, addon.materialName());
                setNullableLong(addonPs, 4, addon.printSizePresetId());
                addonPs.setString(5, addon.printSizeName());
                addonPs.setString(6, addon.pricingMode());
                addonPs.setString(7, blankToNull(addon.printDescription()));
                addonPs.setBigDecimal(8, addon.printCharge());
                addonPs.setInt(9, addon.printLineCount());
                addonPs.setInt(10, addonSortOrder++);
                addonPs.addBatch();
            }

            addonPs.executeBatch();
        }
        return lineId;
    }

    static void consumeLineStock(Connection c,long orderId,long lineId,OrderLineRequest line,
            Integer location,Integer actor,String name,String device,String deviceName) throws SQLException {
        insertReservationIfInventory(c,orderId,lineId,line);
        CustomOrderInventoryService.consume(c,orderId,lineId,line.inventoryProductId(),location,actor,name,device,deviceName);
        if (line.quickPick()!=null) {
            for (var part : line.quickPick().parts()) {
                CustomOrderInventoryService.consume(c,orderId,lineId,part.productId(),part.quantity()*line.quickPick().quantity(),
                        location,actor,name,device,deviceName,part.name());
            }
        }
        if (line.customItemId()!=null) CustomItemStockService.consume(c,line.customItemId(),line.customVariantId(),location);
    }

    private static void insertReservationIfInventory(Connection conn, long orderId, long lineId, OrderLineRequest line) throws SQLException {
        if (line.customItemId() == null) {
            return;
        }
        String sql = """
                INSERT INTO custom_order_inventory_reservations (
                    custom_order_id, custom_order_line_id, custom_item_id, custom_variant_id,
                    item_name, variant_name, reserved_qty, status
                )
                SELECT ?, ?, coi.custom_item_id, ?, ?, ?, 1, 'RESERVED'
                FROM custom_order_items coi
                WHERE coi.custom_item_id = ?
                  AND COALESCE(coi.product_type, 'INVENTORY') = 'INVENTORY'
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orderId);
            ps.setLong(2, lineId);
            setNullableLong(ps, 3, line.customVariantId());
            ps.setString(4, line.itemName());
            ps.setString(5, blankToNull(line.variantName()));
            ps.setLong(6, line.customItemId());
            ps.executeUpdate();
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static int createGeneralCustomerAccount(Connection conn, String name, String phone,String email) throws SQLException {
        String sql = """
                INSERT INTO customer_accounts (
                    name, customer_type_id, phone, credit_limit,
                    current_balance, is_active, email
                )
                VALUES (?, ?, ?, 0, 0, TRUE, ?)
                RETURNING customer_id
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, name);
            ps.setInt(2, 1);
            ps.setString(3, phone);
            ps.setString(4,blankToNull(email));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("Failed to create customer account.");
                }
                return rs.getInt("customer_id");
            }
        }
    }

    private static BigDecimal defaultZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    public static LookupResult lookupCustomItem(String search) throws SQLException {
        try (Connection conn = DB.getConnection()) {
            return lookupCustomItem(conn, search);
        }
    }

    public static LookupResult lookupCustomItem(Connection conn, String search) throws SQLException {
        List<ItemSearchOption> matches = searchCustomItems(conn, search);
        var exact = matches.stream().filter(ItemSearchOption::exactCode).toList();
        if (!exact.isEmpty()) matches = exact;
        if (matches.size() != 1 || BarcodeNormalizer.reusedLabel(search)) return null;
        return new LookupResult(matches.get(0).customItemId(), matches.get(0).customVariantId());
    }

    public record ItemSearchOption(Long customItemId, Long customVariantId, String label, String imageUrl, boolean exactCode) {
        public ItemSearchOption(Long customItemId, Long customVariantId, String label, String imageUrl) {
            this(customItemId,customVariantId,label,imageUrl,false);
        }
        public ItemSearchOption(Long customItemId, Long customVariantId, String label) { this(customItemId,customVariantId,label,null); } }

    public static List<ItemSearchOption> searchCustomItems(Connection conn, String search) throws SQLException {
        String value = search == null ? "" : search.trim();
        if (value.isEmpty()) {
            return List.of();
        }
        String sql = """
                WITH matches AS (
                    SELECT coi.custom_item_id,
                           NULL::BIGINT AS custom_variant_id,
                           20 AS rank
                    FROM custom_order_items coi
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND REGEXP_REPLACE(UPPER(COALESCE(coi.sku, '')), '[[:space:]-]+', '', 'g') = ANY (?::text[])
                    UNION ALL
                    SELECT coiv.custom_item_id,
                           coiv.custom_variant_id,
                           10 AS rank
                    FROM custom_order_item_variants coiv
                    JOIN custom_order_items coi ON coi.custom_item_id = coiv.custom_item_id
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND coiv.is_active = TRUE
                      AND REGEXP_REPLACE(UPPER(COALESCE(coiv.sku, '')), '[[:space:]-]+', '', 'g') = ANY (?::text[])
                    UNION ALL
                    SELECT coi.custom_item_id,
                           NULL::BIGINT AS custom_variant_id,
                           30 AS rank
                    FROM custom_order_items coi
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND REGEXP_REPLACE(UPPER(COALESCE(coi.barcode, '')), '[[:space:]-]+', '', 'g') = ANY (?::text[])
                    UNION ALL
                    SELECT coib.custom_item_id,
                           NULL::BIGINT AS custom_variant_id,
                           40 AS rank
                    FROM custom_order_item_barcodes coib
                    JOIN custom_order_items coi ON coi.custom_item_id = coib.custom_item_id
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND REGEXP_REPLACE(UPPER(coib.barcode), '[[:space:]-]+', '', 'g') = ANY (?::text[])
                    UNION ALL
                    SELECT coiv.custom_item_id,
                           coiv.custom_variant_id,
                           15 AS rank
                    FROM custom_order_item_variants coiv
                    JOIN custom_order_items coi ON coi.custom_item_id = coiv.custom_item_id
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND coiv.is_active = TRUE
                      AND REGEXP_REPLACE(UPPER(COALESCE(coiv.barcode, '')), '[[:space:]-]+', '', 'g') = ANY (?::text[])
                    UNION ALL
                    SELECT coiv.custom_item_id,
                           coiv.custom_variant_id,
                           16 AS rank
                    FROM custom_order_item_variant_barcodes coivb
                    JOIN custom_order_item_variants coiv ON coiv.custom_variant_id=coivb.custom_variant_id
                    JOIN custom_order_items coi ON coi.custom_item_id=coiv.custom_item_id
                    WHERE coi.is_active=TRUE AND coi.is_archived=FALSE AND coiv.is_active=TRUE
                      AND REGEXP_REPLACE(UPPER(coivb.barcode), '[[:space:]-]+', '', 'g') = ANY (?::text[])
                    UNION ALL
                    SELECT coi.custom_item_id,
                           NULL::BIGINT AS custom_variant_id,
                           60 AS rank
                    FROM custom_order_items coi
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND NOT EXISTS (SELECT 1 FROM custom_order_item_variants v
                                      WHERE v.custom_item_id=coi.custom_item_id AND v.is_active)
                      AND %s
                    UNION ALL
                    SELECT coiv.custom_item_id,
                           coiv.custom_variant_id,
                           50 AS rank
                    FROM custom_order_item_variants coiv
                    JOIN custom_order_items coi ON coi.custom_item_id = coiv.custom_item_id
                    WHERE coi.is_active = TRUE AND coi.is_archived=FALSE
                      AND coiv.is_active = TRUE
                      AND %s
                )
                SELECT m.custom_item_id, m.custom_variant_id, m.rank < 50 AS exact_code, coi.item_name,
                       coiv.variant_name,
                       (SELECT ib.name FROM item_brands ib WHERE ib.brand_id=COALESCE(coiv.brand_id,coi.brand_id)) AS brand,
                       COALESCE(NULLIF(coiv.size,''),coi.size,'') AS size,
                       COALESCE(NULLIF(coiv.color,''),coi.color,'') AS color,
                       COALESCE(NULLIF(coiv.sku,''),coi.sku,'') AS sku,
                       COALESCE(NULLIF(coiv.image_url,''),coi.image_url) AS image_url
                FROM (SELECT custom_item_id, custom_variant_id, MIN(rank) AS rank
                      FROM matches GROUP BY custom_item_id, custom_variant_id) m
                JOIN custom_order_items coi ON coi.custom_item_id=m.custom_item_id
                LEFT JOIN custom_order_item_variants coiv ON coiv.custom_variant_id=m.custom_variant_id
                ORDER BY m.rank, coi.item_name, coiv.variant_name, m.custom_item_id, m.custom_variant_id
                LIMIT 20
                """.formatted(
                        CustomCatalogSearch.predicate(ProductSearchHelper.customItemSearchableTextExpression("coi"), value),
                        CustomCatalogSearch.predicate(ProductSearchHelper.customVariantText("coi", "coiv"), value));
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setQueryTimeout(10);
            for (int i = 1; i <= 6; i++) {
                ps.setArray(i, conn.createArrayOf("text", (i<=2&&!BarcodeNormalizer.normalize(value).isEmpty()?List.of(BarcodeNormalizer.normalize(value)):BarcodeNormalizer.lookupCandidates(value)).toArray(String[]::new)));
            }
            int parameterIndex = CustomCatalogSearch.bind(ps, 7, value);
            CustomCatalogSearch.bind(ps, parameterIndex, value);
            try (ResultSet rs = ps.executeQuery()) {
                List<ItemSearchOption> options = new ArrayList<>();
                while (rs.next()) {
                    long itemId = rs.getLong("custom_item_id");
                    long variantId = rs.getLong("custom_variant_id");
                    Long variant = rs.wasNull() ? null : variantId;
                    String name = rs.getString("item_name");
                    String variantName = rs.getString("variant_name");
                    if (variant != null && variantName != null && !variantName.isBlank()) name += " / " + variantName;
                    String label = attributeLabel(name, rs.getString("size"), rs.getString("color"));
                    String brand = rs.getString("brand");
                    if (brand != null && !brand.isBlank()) label += " · " + brand;
                    String sku = rs.getString("sku");
                    if (sku != null && !sku.isBlank()) label += " [" + sku + "]";
                    options.add(new ItemSearchOption(itemId, variant, label, rs.getString("image_url"),rs.getBoolean("exact_code")));
                }
                return options;
            }
        }
    }

    public record CustomItemOption(Long customItemId, String name, String size, String color, String sku, String productType, String pricingType,
                                   BigDecimal fixedPrice, boolean hasVariants, BigDecimal areaPrice,
                                   String areaPriceUnit, String dimensionUnit, BigDecimal maxWidth,
                                   BigDecimal maxLength, String imageUrl) {
        public CustomItemOption(Long customItemId, String name, String size, String color, String sku, String productType, String pricingType,
                                   BigDecimal fixedPrice, boolean hasVariants, BigDecimal areaPrice,
                                   String areaPriceUnit, String dimensionUnit, BigDecimal maxWidth,
                                   BigDecimal maxLength) { this(customItemId, name, size, color, sku, productType, pricingType, fixedPrice, hasVariants, areaPrice, areaPriceUnit, dimensionUnit, maxWidth, maxLength, null); }
        @Override
        public String toString() {
            String label = attributeLabel(name,size,color);
            if (sku != null && !sku.isBlank()) label += " [" + sku + "]";
            if (hasVariants) {
                return label + " (variants)";
            }
            if ("FIXED".equals(pricingType) && fixedPrice != null) {
                return label + " ($" + fixedPrice + ")";
            }
            if ("AREA".equals(pricingType)) {
                return label + " (area)";
            }
            return label + " (variable)";
        }
    }

    public record VariantOption(Long variantId, String name, String size, String color, String effectiveSize, String effectiveColor, String sku, BigDecimal fixedPrice, String imageUrl) {
        public VariantOption(Long variantId, String name, String size, String color, String effectiveSize, String effectiveColor, String sku, BigDecimal fixedPrice) { this(variantId, name, size, color, effectiveSize, effectiveColor, sku, fixedPrice, null); }
        @Override
        public String toString() {
            String label = attributeLabel(name,effectiveSize,effectiveColor);
            if (sku != null && !sku.isBlank()) label += " [" + sku + "]";
            return fixedPrice == null ? label : label + " ($" + fixedPrice + ")";
        }
    }

    private static String attributeLabel(String name,String size,String color){StringBuilder out=new StringBuilder(name==null?"":name);if(size!=null&&!size.isBlank())out.append(" / ").append(size);if(color!=null&&!color.isBlank())out.append(" / ").append(color);return out.toString();}

    public record LookupResult(Long customItemId, Long customVariantId) {
    }

    public record PrintMaterialOption(Long printMaterialId, String materialName) {
        @Override
        public String toString() {
            return materialName;
        }
    }

    public record PrintSizePresetOption(Long printSizePresetId, Long printMaterialId, String presetName,
                                        String pricingMode, BigDecimal fixedPrice) {
        @Override
        public String toString() {
            String suffix = "PER_LINE".equals(pricingMode) ? " / line" : "";
            return fixedPrice == null ? presetName : presetName + " ($" + fixedPrice + suffix + ")";
        }
    }

    public record CustomerOption(Integer customerId, String name, String phone, String accountNumber, String email,boolean requireChargeAuthorization,boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent,boolean customOrderDepositExempt,boolean creditOnHold) {
        public CustomerOption(Integer customerId,String name,String phone,String accountNumber,String email,boolean requireChargeAuthorization,boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent,boolean customOrderDepositExempt){this(customerId,name,phone,accountNumber,email,requireChargeAuthorization,customOrderDiscountEnabled,customOrderDiscountPercent,customOrderDepositExempt,false);}
        public CustomerOption(Integer customerId,String name,String phone,String accountNumber,String email,boolean requireChargeAuthorization,boolean customOrderDiscountEnabled,BigDecimal customOrderDiscountPercent){this(customerId,name,phone,accountNumber,email,requireChargeAuthorization,customOrderDiscountEnabled,customOrderDiscountPercent,false);}
        public CustomerOption(Integer customerId,String name,String phone,String accountNumber,String email){this(customerId,name,phone,accountNumber,email,false,false,BigDecimal.ZERO);}
        public CustomerOption(Integer customerId,String name,String phone,String accountNumber,String email,boolean requireChargeAuthorization){this(customerId,name,phone,accountNumber,email,requireChargeAuthorization,false,BigDecimal.ZERO);}
        @Override
        public String toString() {
            if (customerId == null) {
                return name;
            }
            String account=accountNumber==null||accountNumber.isBlank()?"":accountNumber+" - ";
            String contact=email!=null&&!email.isBlank()?email:phone;
            return account+name+(contact == null || contact.isBlank() ? "" : " - " + contact);
        }
    }

    public record EmployeeOption(Integer userId, String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    public record OrderSaveRequest(
            CustomerOption selectedCustomer,
            String customerName,
            String customerPhone,
            LocalDate dueDate,
            BigDecimal total,
            BigDecimal amountPaid,
            BigDecimal balanceDue,
            String paymentMethod,
            String paymentReference,
            String paymentStatus,
            Integer takenByUserId,
            String takenByName,
            Integer locationId,
            String locationName,
            String deviceId,
            String deviceName,
            BigDecimal minimumDepositRequired,
            String depositOverrideReason,
            Integer depositOverrideByUserId,
            String depositOverrideByName,
            String orderNotes,
            List<OrderLineRequest> lines,
            String depositApprovalToken,
            CustomerChargeAuthorizationService.Authorization authorization,boolean applyCustomerDiscount,
            BigDecimal customerDiscountPercent,BigDecimal customerDiscountAmount
    , String pricingState, String pricingDeferReason, String pricingDeferApprovalToken) {
        public OrderSaveRequest(CustomerOption selectedCustomer,
            String customerName,
            String customerPhone,
            LocalDate dueDate,
            BigDecimal total,
            BigDecimal amountPaid,
            BigDecimal balanceDue,
            String paymentMethod,
            String paymentReference,
            String paymentStatus,
            Integer takenByUserId,
            String takenByName,
            Integer locationId,
            String locationName,
            String deviceId,
            String deviceName,
            BigDecimal minimumDepositRequired,
            String depositOverrideReason,
            Integer depositOverrideByUserId,
            String depositOverrideByName,
            String orderNotes,
            List<OrderLineRequest> lines,
            String depositApprovalToken,
            CustomerChargeAuthorizationService.Authorization authorization,boolean applyCustomerDiscount,
            BigDecimal customerDiscountPercent,BigDecimal customerDiscountAmount) { this(selectedCustomer,customerName,customerPhone,dueDate,total,amountPaid,balanceDue,paymentMethod,paymentReference,paymentStatus,takenByUserId,takenByName,locationId,locationName,deviceId,deviceName,minimumDepositRequired,depositOverrideReason,depositOverrideByUserId,depositOverrideByName,orderNotes,lines,depositApprovalToken,authorization,applyCustomerDiscount,customerDiscountPercent,customerDiscountAmount,null,null,null); }

        public OrderSaveRequest(CustomerOption selectedCustomer,String customerName,String customerPhone,LocalDate dueDate,BigDecimal total,BigDecimal amountPaid,BigDecimal balanceDue,String paymentMethod,String paymentReference,String paymentStatus,Integer takenByUserId,String takenByName,Integer locationId,String locationName,String deviceId,String deviceName,BigDecimal minimumDepositRequired,String depositOverrideReason,Integer depositOverrideByUserId,String depositOverrideByName,String orderNotes,List<OrderLineRequest>lines,String depositApprovalToken){this(selectedCustomer,customerName,customerPhone,dueDate,total,amountPaid,balanceDue,paymentMethod,paymentReference,paymentStatus,takenByUserId,takenByName,locationId,locationName,deviceId,deviceName,minimumDepositRequired,depositOverrideReason,depositOverrideByUserId,depositOverrideByName,orderNotes,lines,depositApprovalToken,null,true,BigDecimal.ZERO,BigDecimal.ZERO);}
        public OrderSaveRequest(CustomerOption selectedCustomer,String customerName,String customerPhone,LocalDate dueDate,BigDecimal total,BigDecimal amountPaid,BigDecimal balanceDue,String paymentMethod,String paymentReference,String paymentStatus,Integer takenByUserId,String takenByName,Integer locationId,String locationName,String deviceId,String deviceName,BigDecimal minimumDepositRequired,String depositOverrideReason,Integer depositOverrideByUserId,String depositOverrideByName,String orderNotes,List<OrderLineRequest>lines,String depositApprovalToken,CustomerChargeAuthorizationService.Authorization authorization){this(selectedCustomer,customerName,customerPhone,dueDate,total,amountPaid,balanceDue,paymentMethod,paymentReference,paymentStatus,takenByUserId,takenByName,locationId,locationName,deviceId,deviceName,minimumDepositRequired,depositOverrideReason,depositOverrideByUserId,depositOverrideByName,orderNotes,lines,depositApprovalToken,authorization,true,BigDecimal.ZERO,BigDecimal.ZERO);}
    }

    public record OrderLineRequest(
            Long customItemId,
            Long customVariantId,
            String itemName,
            String variantName,
            String pricingType,
            BigDecimal unitPrice,
            String customizationDetails,
            String orderInstructions,
            BigDecimal widthValue,
            BigDecimal lengthValue,
            String dimensionUnit,
            BigDecimal areaValue,
            String areaUnit,
            BigDecimal areaPrice,
            BigDecimal baseItemPrice,
            Long printMaterialId,
            String printMaterialName,
            Long printSizePresetId,
            String printSizeName,
            BigDecimal printCharge,
            int printLineCount,
            BigDecimal originalLineTotal,
            BigDecimal lineDiscountPercent,
            BigDecimal lineDiscountAmount,
            Integer lineDiscountByUserId,
            String lineDiscountByName,
            String lineDiscountReason,
            BigDecimal minimumDepositPercent,
            BigDecimal originalBasePrice,
            BigDecimal priceOverridePrice,
            String priceOverrideReason,
            Integer priceOverrideByUserId,
            String priceOverrideByName,
            List<PrintAddonRequest> printAddons,
            String lineDiscountApprovalToken,
            String priceOverrideApprovalToken,
            String itemSize,
            String itemColor
    , CustomerSuppliedItem customerItem, Integer inventoryProductId, CustomOrderQuickPicks.Quote quickPick) {
        public OrderLineRequest(
            Long customItemId,
            Long customVariantId,
            String itemName,
            String variantName,
            String pricingType,
            BigDecimal unitPrice,
            String customizationDetails,
            String orderInstructions,
            BigDecimal widthValue,
            BigDecimal lengthValue,
            String dimensionUnit,
            BigDecimal areaValue,
            String areaUnit,
            BigDecimal areaPrice,
            BigDecimal baseItemPrice,
            Long printMaterialId,
            String printMaterialName,
            Long printSizePresetId,
            String printSizeName,
            BigDecimal printCharge,
            int printLineCount,
            BigDecimal originalLineTotal,
            BigDecimal lineDiscountPercent,
            BigDecimal lineDiscountAmount,
            Integer lineDiscountByUserId,
            String lineDiscountByName,
            String lineDiscountReason,
            BigDecimal minimumDepositPercent,
            BigDecimal originalBasePrice,
            BigDecimal priceOverridePrice,
            String priceOverrideReason,
            Integer priceOverrideByUserId,
            String priceOverrideByName,
            List<PrintAddonRequest> printAddons,
            String lineDiscountApprovalToken,
            String priceOverrideApprovalToken,
            String itemSize,
            String itemColor, CustomerSuppliedItem customerItem, Integer inventoryProductId) {
            this(customItemId, customVariantId, itemName, variantName, pricingType, unitPrice, customizationDetails, orderInstructions, widthValue, lengthValue, dimensionUnit, areaValue, areaUnit, areaPrice, baseItemPrice, printMaterialId, printMaterialName, printSizePresetId, printSizeName, printCharge, printLineCount, originalLineTotal, lineDiscountPercent, lineDiscountAmount, lineDiscountByUserId, lineDiscountByName, lineDiscountReason, minimumDepositPercent, originalBasePrice, priceOverridePrice, priceOverrideReason, priceOverrideByUserId, priceOverrideByName, printAddons, lineDiscountApprovalToken, priceOverrideApprovalToken, itemSize, itemColor, customerItem, inventoryProductId, null);
        }
        public OrderLineRequest(
            Long customItemId,
            Long customVariantId,
            String itemName,
            String variantName,
            String pricingType,
            BigDecimal unitPrice,
            String customizationDetails,
            String orderInstructions,
            BigDecimal widthValue,
            BigDecimal lengthValue,
            String dimensionUnit,
            BigDecimal areaValue,
            String areaUnit,
            BigDecimal areaPrice,
            BigDecimal baseItemPrice,
            Long printMaterialId,
            String printMaterialName,
            Long printSizePresetId,
            String printSizeName,
            BigDecimal printCharge,
            int printLineCount,
            BigDecimal originalLineTotal,
            BigDecimal lineDiscountPercent,
            BigDecimal lineDiscountAmount,
            Integer lineDiscountByUserId,
            String lineDiscountByName,
            String lineDiscountReason,
            BigDecimal minimumDepositPercent,
            BigDecimal originalBasePrice,
            BigDecimal priceOverridePrice,
            String priceOverrideReason,
            Integer priceOverrideByUserId,
            String priceOverrideByName,
            List<PrintAddonRequest> printAddons,
            String lineDiscountApprovalToken,
            String priceOverrideApprovalToken,
            String itemSize,
            String itemColor
    , CustomerSuppliedItem customerItem) { this(customItemId,customVariantId,itemName,variantName,pricingType,unitPrice,customizationDetails,orderInstructions,widthValue,lengthValue,dimensionUnit,areaValue,areaUnit,areaPrice,baseItemPrice,printMaterialId,printMaterialName,printSizePresetId,printSizeName,printCharge,printLineCount,originalLineTotal,lineDiscountPercent,lineDiscountAmount,lineDiscountByUserId,lineDiscountByName,lineDiscountReason,minimumDepositPercent,originalBasePrice,priceOverridePrice,priceOverrideReason,priceOverrideByUserId,priceOverrideByName,printAddons,lineDiscountApprovalToken,priceOverrideApprovalToken,itemSize,itemColor,customerItem,null); }
        public OrderLineRequest(
            Long customItemId,
            Long customVariantId,
            String itemName,
            String variantName,
            String pricingType,
            BigDecimal unitPrice,
            String customizationDetails,
            String orderInstructions,
            BigDecimal widthValue,
            BigDecimal lengthValue,
            String dimensionUnit,
            BigDecimal areaValue,
            String areaUnit,
            BigDecimal areaPrice,
            BigDecimal baseItemPrice,
            Long printMaterialId,
            String printMaterialName,
            Long printSizePresetId,
            String printSizeName,
            BigDecimal printCharge,
            int printLineCount,
            BigDecimal originalLineTotal,
            BigDecimal lineDiscountPercent,
            BigDecimal lineDiscountAmount,
            Integer lineDiscountByUserId,
            String lineDiscountByName,
            String lineDiscountReason,
            BigDecimal minimumDepositPercent,
            BigDecimal originalBasePrice,
            BigDecimal priceOverridePrice,
            String priceOverrideReason,
            Integer priceOverrideByUserId,
            String priceOverrideByName,
            List<PrintAddonRequest> printAddons,
            String lineDiscountApprovalToken,
            String priceOverrideApprovalToken,
            String itemSize,
            String itemColor
    ) { this(customItemId,customVariantId,itemName,variantName,pricingType,unitPrice,customizationDetails,orderInstructions,widthValue,lengthValue,dimensionUnit,areaValue,areaUnit,areaPrice,baseItemPrice,printMaterialId,printMaterialName,printSizePresetId,printSizeName,printCharge,printLineCount,originalLineTotal,lineDiscountPercent,lineDiscountAmount,lineDiscountByUserId,lineDiscountByName,lineDiscountReason,minimumDepositPercent,originalBasePrice,priceOverridePrice,priceOverrideReason,priceOverrideByUserId,priceOverrideByName,printAddons,lineDiscountApprovalToken,priceOverrideApprovalToken,itemSize,itemColor,null); }
    }

    public record PrintAddonRequest(
            Long printMaterialId,
            String materialName,
            Long printSizePresetId,
            String printSizeName,
            String pricingMode,
            String printDescription,
            int printLineCount,
            BigDecimal printCharge
    ) {
    }
}

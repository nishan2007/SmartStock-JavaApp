package services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "smartstock.test.creditHoldDatabase",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/customer_credit_hold_test")
class CustomerCreditHoldDatabaseTest {
    private static final int STORE = 990;
    private static final int ADMIN = 990;
    private static final int CLERK = 991;
    private static final int CUSTOMER = 990;
    private static final int RACE_CUSTOMER = 992;
    private static final UUID DEVICE = UUID.fromString("00000000-0000-0000-0000-000000000990");
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000009900");

    @BeforeAll static void installAndUpgrade() throws Exception {
        try (var c = open(); var sql = c.createStatement()) {
            sql.execute("DROP SCHEMA IF EXISTS storefront CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public");
            c.commit();
            c.setAutoCommit(true);
            SchemaContractService.installLocalBaseline(c);
            assertTrue(SchemaContractService.validateLocal(c).ready());
            sql.execute("DROP TABLE customer_credit_holds");
            SchemaContractService.ensureCustomerCreditHoldsUpgrade(c);
            assertTrue(SchemaContractService.validateLocal(c).ready());
            sql.execute("""
                    INSERT INTO locations(location_id,name) VALUES (990,'Credit hold test store');
                    INSERT INTO roles(role_id,role_name) VALUES (991,'Credit test clerk');
                    INSERT INTO role_permissions(role_id,permission_id)
                      SELECT 991,permission_id FROM permissions WHERE permission_key='CUSTOMER_ACCOUNTS';
                    INSERT INTO users(user_id,username,full_name,role_id,is_active) VALUES
                      (990,'credit-admin','Credit Admin',1,true),(991,'credit-clerk','Credit Clerk',991,true);
                    INSERT INTO company_customization(location_id,round_sales_to_nearest_twenty) VALUES (990,false);
                    INSERT INTO customer_accounts(customer_id,name,customer_type_id,credit_limit,current_balance,sync_uuid)
                      SELECT 990,'Credit fixture',customer_type_id,1000,100,'00000000-0000-0000-0000-000000009900'
                      FROM customer_types WHERE name='Business';
                    INSERT INTO customer_accounts(customer_id,name,credit_limit) VALUES (992,'Credit race fixture',1000);
                    INSERT INTO customer_account_transactions(customer_id,location_id,amount,transaction_type)
                      VALUES (990,990,100,'MANUAL_CHARGE');
                    INSERT INTO devices(device_id,installation_id,last_store_id,is_approved,allow_sales,allow_orders)
                      VALUES ('00000000-0000-0000-0000-000000000990','credit-hold-test',990,true,true,true);
                    INSERT INTO products(product_id,name,sku,price,product_type)
                      VALUES (990,'Credit test product','CREDIT-TEST',100,'NON_INVENTORY');
                    """);
        }
    }

    @Test void legacyMacChargePreservesTheExplanationAndStillHonorsCreditHolds() throws Exception {
        try (var c = open()) {
            var request = json("""
                    {"customerId":990,"amount":20,"action":"CHARGE","note":"Badge printing","allocations":[]}
                    """);
            LanCustomerAccountService.adjust(c, request, DEVICE, ADMIN, "Credit Admin", STORE);
            assertEquals(1, scalar(c, """
                    SELECT COUNT(*) FROM customer_account_transactions
                    WHERE customer_id=990 AND transaction_type='MANUAL_CHARGE' AND amount=20 AND note='Badge printing'
                    """));
            LanCustomerAccountService.setCreditHold(c, CUSTOMER, true, DEVICE, ADMIN, STORE);
            blocked(c, () -> LanCustomerAccountService.adjust(c, request, DEVICE, ADMIN, "Credit Admin", STORE));
            c.rollback();
        }
    }

    @Test void blocksNewCreditAcrossPostingPathsAndAllowsPayment() throws Exception {
        try (var c = open()) {
            ServerRequestIdentity.bind(ADMIN, STORE, "Credit hold test store", "Credit Admin",
                    DEVICE.toString(), "Test register");
            try {
                long alreadyCharged = invoice(c);
                ServerQuotationInvoiceService.chargeInvoiceToAccount(c, alreadyCharged, "Prior charge");
                long unpaid = invoice(c);
                long order;
                try (var sql = c.createStatement();
                     var row = sql.executeQuery("""
                             INSERT INTO custom_orders(order_number,customer_id,location_id,customer_name,customer_phone,
                                 total_amount,amount_paid,balance_due,pricing_state,payment_method)
                             VALUES ('HOLD-TEST',990,990,'Credit fixture','',100,0,100,'FINAL','CARD')
                             RETURNING custom_order_id
                             """)) {
                    assertTrue(row.next());
                    order = row.getLong(1);
                }
                var before = LanCustomerAccountService.details(c, CUSTOMER, ADMIN, STORE);
                assertEquals(false, before.get("creditOnHold"));
                var denial = assertThrows(LanCustomerAccountService.RuleViolation.class,
                        () -> LanCustomerAccountService.setCreditHold(c, CUSTOMER, true, DEVICE, CLERK, STORE));
                assertEquals(403, denial.status());
                assertEquals(true, LanCustomerAccountService.setCreditHold(c, CUSTOMER, true, DEVICE, ADMIN, STORE)
                        .get("creditOnHold"));
                var held = LanCustomerAccountService.details(c, CUSTOMER, ADMIN, STORE);
                assertEquals(true, held.get("creditOnHold"));
                assertEquals(before.get("creditLimit"), held.get("creditLimit"));
                assertEquals(before.get("currentBalance"), held.get("currentBalance"));

                blocked(c, () -> checkout(c, "ACCOUNT"));
                blocked(c, () -> PhoneMinutesService.create(c,
                        json("{\"customerId\":990,\"amount\":20,\"method\":\"CREDIT\"}"),
                        DEVICE, ADMIN, "Credit Admin", STORE));
                blocked(c, () -> LanCustomerAccountService.adjust(c,
                        json("{\"customerId\":990,\"amount\":20,\"action\":\"CHARGE\",\"description\":\"Fixture\"}"),
                        DEVICE, ADMIN, "Credit Admin", STORE));
                blocked(c, () -> CustomOrderCredit.check(c, CUSTOMER, STORE, BigDecimal.TEN, false,
                        message -> fail("A hold must take precedence over credit approval")));
                blocked(c, () -> LanCustomOrderWorkflowService.chargeBalance(c, order, STORE, ADMIN,
                        "Credit Admin", DEVICE.toString(), "Test register", CustomOrderCredit::reject));
                blocked(c, () -> ServerQuotationInvoiceService.chargeInvoiceToAccount(c, unpaid, "Test charge", true, "Override"));
                blocked(c, () -> ServerQuotationInvoiceService.recordPayment(c, unpaid,
                        BigDecimal.TEN, "CARD", "partial", true, "Override"));

                assertEquals(0, scalar(c, "SELECT COUNT(*) FROM sales WHERE customer_id=990"));
                assertEquals(0, scalar(c, "SELECT COUNT(*) FROM phone_minutes_sales WHERE customer_id=990"));
                assertEquals(2, scalar(c, "SELECT COUNT(*) FROM customer_account_transactions WHERE customer_id=990"));
                assertEquals(200, scalar(c, "SELECT current_balance FROM customer_accounts WHERE customer_id=990"));

                assertNotNull(ServerQuotationInvoiceService.recordPayment(c, alreadyCharged, BigDecimal.TEN, "CARD", "repayment"));
                assertNotNull(ServerQuotationInvoiceService.recordPayment(c, unpaid, new BigDecimal("100"), "CARD", "paid in full"));
                int paidSale = ((Number) checkout(c, "CARD").get("saleId")).intValue();
                int soldLine = scalar(c, "SELECT sale_item_id FROM sale_items WHERE sale_id=" + paidSale);
                var refund = json("""
                        {"refundMethod":"CARD","reason":"Credit hold refund","lines":[{"quantity":1}]}
                        """);
                refund.addProperty("saleId", paidSale);
                refund.getAsJsonArray("lines").get(0).getAsJsonObject().addProperty("saleItemId", soldLine);
                assertNotNull(LanRefundService.refund(c, refund, DEVICE, ADMIN, "Credit Admin", STORE,
                        (token, permission, action, reason, amount) -> fail("Unexpected refund approval")));
                assertEquals(190, scalar(c, "SELECT current_balance FROM customer_accounts WHERE customer_id=990"));
                assertEquals(false, LanCustomerAccountService.setCreditHold(c, CUSTOMER, false, DEVICE, ADMIN, STORE)
                        .get("creditOnHold"));
                assertEquals(190, scalar(c, "SELECT current_balance FROM customer_accounts WHERE customer_id=990"));
                assertEquals(1000, scalar(c, "SELECT credit_limit FROM customer_accounts WHERE customer_id=990"));
                assertNotNull(checkout(c, "ACCOUNT").get("saleId"));
                assertNotNull(PhoneMinutesService.create(c,
                        json("{\"customerId\":990,\"amount\":20,\"method\":\"CREDIT\"}"),
                        DEVICE, ADMIN, "Credit Admin", STORE).get("minutesId"));
            } finally {
                ServerRequestIdentity.clear();
                c.rollback();
            }
        }
    }

    @Test void heldCustomOrdersTakeTheMinimumDepositAndKeepTheBalanceOnTheOrder() throws Exception {
        try (var c = open(); var sql = c.createStatement()) {
            ServerRequestIdentity.bind(ADMIN, STORE, "Credit hold test store", "Credit Admin",
                    DEVICE.toString(), "Test register");
            try {
                sql.execute("""
                        UPDATE company_customization SET custom_order_minimum_deposit_percent=50,
                            round_custom_orders_to_nearest_twenty=false WHERE location_id=990;
                        UPDATE customer_accounts SET custom_order_deposit_exempt=true WHERE customer_id=990;
                        """);
                LanCustomerAccountService.setCreditHold(c, CUSTOMER, true, DEVICE, ADMIN, STORE);
                var body = json("""
                        {"selectedCustomer":{"customerId":990},"customerName":"Credit fixture",
                         "customerPhone":"6000190","total":100,"amountPaid":49,"balanceDue":51,
                         "minimumDepositRequired":0,"paymentMethod":"CARD","paymentReference":"deposit",
                         "paymentStatus":"PARTIAL","locationId":990,"pricingState":"FINAL","orderNotes":"Fixture",
                         "takenByUserId":990,"takenByName":"Credit Admin",
                         "lines":[{"itemName":"Custom item","customizationDetails":"Fixture","pricingType":"FIXED","unitPrice":100,"baseItemPrice":100,
                         "originalLineTotal":100,"printCharge":0,"printLineCount":0,"printAddons":[],
                         "lineDiscountPercent":0,"lineDiscountAmount":0,"minimumDepositPercent":0}]}
                        """);
                body.addProperty("deviceId", DEVICE.toString());
                var gson = LanJson.create();
                var rejected = c.setSavepoint();
                assertThrows(CustomOrderCredit.DepositRequired.class, () -> ServerCustomOrderDataService.saveCustomOrder(
                        c, gson.fromJson(body, ServerCustomOrderDataService.OrderSaveRequest.class)));
                c.rollback(rejected);
                assertEquals(0, scalar(c, "SELECT COUNT(*) FROM custom_orders WHERE customer_id=990"));

                body.addProperty("amountPaid", 50);
                body.addProperty("balanceDue", 50);
                ServerCustomOrderDataService.saveCustomOrder(c, gson.fromJson(body, ServerCustomOrderDataService.OrderSaveRequest.class));
                assertEquals(1, scalar(c, """
                        SELECT COUNT(*) FROM custom_orders WHERE customer_id=990 AND payment_method='CARD'
                        AND minimum_deposit_required=50 AND amount_paid=50 AND balance_due=50
                        """));
                assertEquals(100, scalar(c, "SELECT current_balance FROM customer_accounts WHERE customer_id=990"));

                sql.execute("""
                        INSERT INTO custom_orders(custom_order_id,order_number,customer_id,customer_name,customer_phone,
                            location_id,pricing_state,payment_status)
                        VALUES(998,'HOLD-PENDING',990,'Credit fixture','6000190',990,'PENDING','PRICE_PENDING');
                        INSERT INTO custom_order_lines(custom_order_line_id,custom_order_id,item_name,pricing_type,unit_price,
                            line_total,customization_details)
                        VALUES(998,998,'Pending custom item','FIXED',0,0,'Fixture');
                        """);
                assertThrows(CustomOrderCredit.DepositRequired.class,
                        () -> LanCustomOrderWorkflowService.markOrderDelivered(c, 998, STORE, ADMIN,
                                "Credit Admin", DEVICE.toString(), "Test register", true));
                assertThrows(CustomOrderCredit.DepositRequired.class,
                        () -> LanCustomOrderWorkflowService.deliver(c, 998, List.of(998L), null, STORE, ADMIN,
                                "Credit Admin", DEVICE.toString(), "Test register", true));
                var initial = CustomOrderPricingService.details(c, 998, STORE);
                assertThrows(CustomOrderCredit.DepositRequired.class, () -> finalizeHeldOrder(c, initial));
                assertEquals(1, scalar(c, "SELECT COUNT(*) FROM custom_orders WHERE custom_order_id=998 AND pricing_state='PENDING'"));
                LanCustomOrderWorkflowService.payment(c, 998, new BigDecimal("50"), "CARD", "pending deposit",
                        STORE, ADMIN, "Credit Admin", DEVICE.toString(), "Test register");
                finalizeHeldOrder(c, CustomOrderPricingService.details(c, 998, STORE));
                assertEquals(1, scalar(c, """
                        SELECT COUNT(*) FROM custom_orders WHERE custom_order_id=998 AND payment_method='CARD'
                        AND minimum_deposit_required=50 AND amount_paid=50 AND balance_due=50 AND pricing_state='FINAL'
                        """));
                assertEquals(100, scalar(c, "SELECT current_balance FROM customer_accounts WHERE customer_id=990"));
            } finally {
                ServerRequestIdentity.clear();
                c.rollback();
            }
        }
    }

    private static void finalizeHeldOrder(Connection c, CustomOrderPricingService.PricingDetails details) throws SQLException {
        var work = details.lines().stream().map(line -> {
            var input = new CustomOrderPricingService.PricingLine(line.lineId(), null, null, new BigDecimal("100"),
                    List.of(), BigDecimal.ZERO, "", null, "", null);
            return new CustomOrderPricingService.AuthorizedLine(line, input,
                    CustomOrderPricingService.calculate(line, input, BigDecimal.ZERO, false), null, null, null, null);
        }).toList();
        CustomOrderPricingService.finalizePrice(c, 998, STORE, details, work, null, ADMIN, "Credit Admin",
                DEVICE.toString(), "Test register");
    }

    @Test void mergingACustomerKeepsTheHoldOnTheSurvivor() throws Exception {
        try (var c = open(); var sql = c.createStatement()) {
            sql.execute("""
                    ALTER TABLE customer_accounts DISABLE TRIGGER customer_phone_ownership_guard;
                    INSERT INTO customer_accounts(customer_id,name,phone,credit_limit) VALUES
                      (994,'Credit merge fixture','6900194',500),(995,'Credit merge fixture','6900194',800);
                    ALTER TABLE customer_accounts ENABLE TRIGGER customer_phone_ownership_guard;
                    """);
            LanCustomerAccountService.setCreditHold(c, 995, true, DEVICE, ADMIN, STORE);
            var preview = CustomerAccountMergeService.preview(c, ADMIN);
            assertEquals(994, preview.groups().get(0).survivorId());
            assertEquals(1, CustomerAccountMergeService.merge(c, ADMIN, preview.fingerprint()).accountsRetired());
            blocked(c, () -> CustomerCreditHold.requireCreditAvailable(c, 994));
            LanCustomerAccountService.setCreditHold(c, 994, false, DEVICE, ADMIN, STORE);
            CustomerCreditHold.requireCreditAvailable(c, 994);
            assertEquals(500, scalar(c, "SELECT credit_limit FROM customer_accounts WHERE customer_id=994"));
            c.rollback();
        }
    }

    @Test void referenceSyncAppliesNewerChangesAndIgnoresStaleMessages() throws Exception {
        try (var c = open()) {
            var hold = reference(true, "2026-11-30T13:00:00+00:00");
            var resume = reference(false, "2026-11-30T13:01:00+00:00");
            CrossStoreReferenceSyncService.applyPayload(c, hold);
            blocked(c, () -> CustomerCreditHold.requireCreditAvailable(c, CUSTOMER));
            CrossStoreReferenceSyncService.applyPayload(c, resume);
            CrossStoreReferenceSyncService.applyPayload(c, hold);
            CustomerCreditHold.requireCreditAvailable(c, CUSTOMER);
            assertEquals(1000, scalar(c, "SELECT credit_limit FROM customer_accounts WHERE customer_id=990"));
            assertEquals(100, scalar(c, "SELECT current_balance FROM customer_accounts WHERE customer_id=990"));
            c.rollback();
        }
    }

    @Test void aChargeWaitingOnTheAccountLockSeesTheCommittedHold() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try (var holding = open()) {
            LanCustomerAccountService.setCreditHold(holding, RACE_CUSTOMER, true, DEVICE, ADMIN, STORE);
            var chargeBackend = new CompletableFuture<Integer>();
            var charge = executor.submit(() -> {
                try (var c = open()) {
                    chargeBackend.complete(scalar(c, "SELECT pg_backend_pid()"));
                    PhoneMinutesService.lockCustomer(c, RACE_CUSTOMER, true);
                    assertThrows(CustomerCreditHold.Rejected.class,
                            () -> CustomerCreditHold.requireCreditAvailable(c, RACE_CUSTOMER));
                    c.rollback();
                }
                return null;
            });
            int backend = chargeBackend.get(5, TimeUnit.SECONDS);
            String blockerCount = "SELECT cardinality(pg_blocking_pids(" + backend + "))";
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (scalar(holding, blockerCount) == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(scalar(holding, blockerCount) > 0);
            holding.commit();
            charge.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    private static long invoice(Connection c) throws SQLException {
        BigDecimal price = new BigDecimal("100");
        var lines = List.of(new ServerQuotationInvoiceService.QuotationLineInput(null, "Credit test invoice", null, 1,
                price, price, BigDecimal.ZERO, "PICKUP", null, null, null, null, null, null));
        var quote = ServerQuotationInvoiceService.createQuotation(c, CUSTOMER, LocalDate.now().plusDays(30), null, "", lines);
        ServerQuotationInvoiceService.issueQuotation(c, quote.quotationId());
        return ServerQuotationInvoiceService.acceptQuotation(c, quote.quotationId()).invoiceId();
    }

    private static java.util.Map<String,Object> checkout(Connection c, String method) throws Exception {
        var request = json("""
                {"customerId":990,"paymentReference":"test","saleDiscountPercent":0,
                 "lines":[{"productId":990,"quantity":1,"unitPrice":100,"discountPercent":0}]}
                """);
        request.addProperty("paymentMethod", method);
        return LanSalesService.checkout(c, request, DEVICE, ADMIN, "Credit Admin", STORE,
                (token, permission, action, reason) -> fail("Unexpected approval"));
    }

    private static void blocked(Connection c, org.junit.jupiter.api.function.Executable action) throws SQLException {
        var before = c.setSavepoint();
        assertEquals(CustomerCreditHold.MESSAGE, assertThrows(CustomerCreditHold.Rejected.class, action).getMessage());
        c.rollback(before);
    }

    private static JsonObject reference(boolean held, String time) {
        var row = new JsonObject();
        row.addProperty("customer_uuid", ACCOUNT.toString());
        row.addProperty("credit_on_hold", held);
        row.addProperty("updated_at", time);
        var payload = new JsonObject();
        payload.addProperty("table_name", "customer_credit_holds");
        payload.addProperty("operation", "UPSERT");
        payload.add("row_data", row);
        return payload;
    }

    private static int scalar(Connection c, String query) throws SQLException {
        try (var sql = c.createStatement(); var row = sql.executeQuery(query)) {
            assertTrue(row.next());
            return row.getInt(1);
        }
    }

    private static JsonObject json(String value) {
        return JsonParser.parseString(value).getAsJsonObject();
    }

    private static Connection open() throws SQLException {
        var c = DriverManager.getConnection(System.getProperty("smartstock.test.creditHoldDatabase"), "postgres", "");
        c.setAutoCommit(false);
        return c;
    }
}

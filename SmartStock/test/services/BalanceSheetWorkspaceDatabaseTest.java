package services;

import com.google.gson.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Dedicated disposable cluster only. Does not use configured store connections. */
@EnabledIfSystemProperty(named="smartstock.test.balanceSheetJdbc",matches="jdbc:postgresql://127\\.0\\.0\\.1:55449/postgres")
class BalanceSheetWorkspaceDatabaseTest {
    private Connection c;
    private static Connection connect()throws SQLException{return DriverManager.getConnection(System.getProperty("smartstock.test.balanceSheetJdbc"),"balance_sheet_test","");}
    @BeforeAll static void install()throws Exception {
        try(var c=connect();var s=c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS storefront CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public");
            SchemaContractService.installLocalBaseline(c);
            s.execute("INSERT INTO locations(location_id,name,timezone,receipt_store_code) VALUES(994,'Balance test','America/Guyana','0994'),(995,'Other balance store','America/Guyana','0995')");
            s.execute("INSERT INTO roles(role_id,role_name) VALUES(994,'Balance no permissions')");
            s.execute("INSERT INTO users(user_id,username,full_name,role_id,is_active) VALUES(994,'balance-test','Balance Tester',1,true),(995,'balance-no-access','No access',994,true)");
            s.execute("INSERT INTO user_locations(user_id,location_id) VALUES(994,994)");
            SchemaContractService.requireLocalReady(c);
        }
    }
    @BeforeEach void begin()throws Exception {c=connect();c.setAutoCommit(false);bind(994,994,"test-browser");}
    @AfterEach void end()throws Exception {c.rollback();c.close();ServerRequestIdentity.clear();}
    private void bind(int user,int location,String device){ServerRequestIdentity.bind(user,location,"Balance test","Balance Tester",device,"Test browser");}
    private JsonObject json(String value){return JsonParser.parseString(value).getAsJsonObject();}
    private JsonObject execute(String action,JsonObject b)throws Exception{return LanJson.create().toJsonTree(BalanceSheetWorkspaceService.execute(c,action,b)).getAsJsonObject();}
    private JsonObject open()throws Exception{return execute("OPEN",json("{from:'2026-10-25',to:'2026-10-25'}"));}
    private JsonObject request(JsonObject workspace){JsonObject b=new JsonObject();b.add("workspaceId",workspace.get("workspaceId"));return b;}
    private JsonObject capture(JsonObject w,String form,long revision,String type,String value)throws Exception {
        JsonObject b=request(w);b.addProperty("eventKey",UUID.randomUUID().toString());b.addProperty("formId",form);b.addProperty("formRevision",revision);b.addProperty("eventType",type);b.addProperty("capturedAt","2026-10-25T12:00:00Z");b.add("content",json("{kind:'ADD_EXPENSE',status:'editing',values:{amount:'"+value+"'}}"));return b;
    }
    private long scalar(String query)throws SQLException {try(var s=c.createStatement();var r=s.executeQuery(query)){r.next();return r.getLong(1);}}

    @Test void olderDrawsShowLocalClosingDatesAndCashiersWithoutRewritingTheSubmission() throws Exception {
        try (var s = c.createStatement()) {
            s.execute("""
                    INSERT INTO devices (device_id, installation_id, receipt_device_code)
                    VALUES ('00000000-0000-0000-0000-000000000994', 'balance-test-register', '0994');
                    INSERT INTO cash_drawers (cash_drawer_id, location_id, drawer_name) VALUES (994,994,'DRAW 1');
                    INSERT INTO cash_drawer_sessions
                        (cash_drawer_session_id,cash_drawer_id,location_id,device_id,device_name,drawer_name,
                         opened_at,closed_at,closed_by_name,status,opening_cash,cash_to_remove)
                    SELECT id,994,994,'00000000-0000-0000-0000-000000000994','POS-01','DRAW 1',
                           closed - interval '1 hour',closed,cashier,'CLOSED',0,10
                    FROM (VALUES (995,TIMESTAMPTZ '2026-10-26 01:00Z','Maya'),
                                 (994,TIMESTAMPTZ '2026-10-27 01:00Z','Alex')) AS v(id,closed,cashier);
                    INSERT INTO balance_sheet_submissions
                        (balance_sheet_submission_id,location_id,period_start,period_end,store_timezone,drawer_cash_lines,cash_in_hand)
                    VALUES (994,994,'2026-10-25','2026-10-26','America/Guyana',
                            E'POS-01 / DRAW 1 CIH\\t10\\nPOS-01 / DRAW 1 CIH\\t10.00',20);
                    INSERT INTO balance_sheet_drawer_sessions
                        (balance_sheet_submission_id,cash_drawer_session_id,snapshot_label,snapshot_amount)
                    VALUES (994,994,'POS-01 / DRAW 1 CIH',10),(994,995,'POS-01 / DRAW 1 CIH',10);
                    """);
            var sheet = ServerBalanceSheetService.loadSubmission(c, 994);
            assertEquals("POS-01 / DRAW 1 CIH · 2026-10-25 · Maya", sheet.drawerCash().get(0).label());
            assertEquals("POS-01 / DRAW 1 CIH · 2026-10-26 · Alex", sheet.drawerCash().get(1).label());
            assertEquals(new BigDecimal("20.00"), sheet.cashInHand());
            for (int i = 0; i < 2; i++) {
                assertEquals(995L-i, sheet.drawerCash().get(i).drawerSessionId());
                var options = ServerBalanceSheetService.drawerHistoryOptions(c,994L,sheet.drawerCash().get(i).label(),
                        sheet.periodStart(),sheet.periodEnd(),"America/Guyana");
                assertEquals(1, options.size());
                assertEquals(995-i, options.get(0).sessionId());
                assertFalse(options.get(0).inferred());
            }
            assertEquals(1, scalar("SELECT count(*) FROM balance_sheet_submissions WHERE drawer_cash_lines NOT LIKE '%Maya%'"));
            s.execute("DELETE FROM balance_sheet_drawer_sessions WHERE balance_sheet_submission_id=994");
            var unlinked = ServerBalanceSheetService.loadSubmission(c,994).drawerCash();
            for (int i = 0; i < 2; i++) {
                assertEquals(sheet.drawerCash().get(i).label(), unlinked.get(i).label());
                assertNull(unlinked.get(i).drawerSessionId());
            }
        }
    }

    @Test void chequeDepositLeavesDraftCfUnchangedAndCanBeRemovedFromSubmittedCfByRevision() throws Exception {
        LocalDate depositDate = LocalDate.now();
        var cheque = new ServerBalanceSheetService.ChequeDepositOption("SALE", "994", depositDate.atStartOfDay(),
                "Sale 994", "Customer", "CHK-994", new BigDecimal("45.00"));
        var before = ServerBalanceSheetService.loadBalanceSheet(c, depositDate, depositDate, "America/Guyana", List.of());
        ServerBalanceSheetService.markChequeDeposited(c, cheque, null);
        var draft = ServerBalanceSheetService.loadBalanceSheet(c, depositDate, depositDate, "America/Guyana", List.of());
        assertEquals(before.balanceCf(), draft.balanceCf());
        assertEquals(1L, scalar("SELECT count(*) FROM cheque_bank_deposits WHERE source_id = '994'"));
        assertEquals(1, draft.bankTransactions().size());
        var bankLine = draft.bankTransactions().get(0);
        assertEquals("CHEQUE_DEPOSIT", bankLine.sourceType());
        assertEquals(new BigDecimal("45.00"), bankLine.amount());

        var workspace = execute("OPEN", json("{from:'" + depositDate + "',to:'" + depositDate + "'}"));
        long id = execute("MUTATE", mutation(workspace, "SUBMIT", new JsonObject())).get("submissionId").getAsLong();
        assertEquals(draft.bankTransactions(), ServerBalanceSheetService.loadSubmission(c, id).bankTransactions());

        // Recreate a submission made before bank source types were stored and deposits were excluded.
        try (var statement = c.prepareStatement("""
                UPDATE balance_sheet_submissions SET bank_transaction_lines = ?, balance_cf = balance_cf + ?
                WHERE balance_sheet_submission_id = ?
                """)) {
            statement.setString(1, bankLine.transaction() + "\tRECEIVED\t45.00");
            statement.setBigDecimal(2, bankLine.amount());
            statement.setLong(3, id);
            assertEquals(1, statement.executeUpdate());
        }

        var edit = ServerBalanceSheetService.loadEditContext(c, id);
        var revised = ServerBalanceSheetService.reviseSubmission(c, new ServerBalanceSheetService.EditRequest(id,
                edit.eligibility().currentRevision(), edit.notes(), "Exclude deposited cheque from CF",
                edit.expenses(), edit.otherIncome()));
        assertEquals(1, revised.revisionNo());
        assertEquals(0, draft.balanceCf().compareTo(ServerBalanceSheetService.loadSubmission(c, id).balanceCf()));
        assertEquals(bankLine.amount(), revised.sheet().bankTransactions().get(0).amount());
        assertEquals(1, ServerBalanceSheetService.loadRevisionHistory(c, id).size());
        LocalDate nextDay = depositDate.plusDays(1);
        var nextSheet = ServerBalanceSheetService.loadBalanceSheet(c, nextDay, nextDay, "America/Guyana", List.of());
        assertEquals(0, revised.sheet().balanceCf().compareTo(nextSheet.balanceBf()));
    }

    @Test void receivablesShowEveryCustomerWithAnOutstandingAccountBalance() throws Exception {
        try (var statement = c.createStatement()) {
            statement.execute("""
                    INSERT INTO customer_accounts (customer_id, name, credit_limit)
                    VALUES (994, 'Charge account', 10000),
                           (995, 'Credit customer with cash order', 10000),
                           (996, 'Phone minutes only', 0),
                           (997, 'Paid account', 10000),
                           (998, 'Cash customer', 0);
                    INSERT INTO customer_accounts (customer_id, name, credit_limit, current_balance)
                    SELECT id, 'Other credit customer ' || id, 1000, 1 FROM generate_series(1001, 1035) id;
                    INSERT INTO custom_orders
                        (custom_order_id, order_number, customer_id, customer_name, customer_phone, status, location_id,
                         payment_method, payment_status, invoice_billed, pricing_state, total_amount, balance_due)
                    VALUES (994, 'BS-ACCOUNT', 994, 'Charge account', '', 'NEW', 994, 'ACCOUNT', 'UNPAID', FALSE, 'FINAL', 4800, 4800),
                           (995, 'BS-UNPAID', 995, 'Credit customer with cash order', '', 'NEW', 994, 'CASH', 'UNPAID', FALSE, 'FINAL', 1500, 1500),
                           (996, 'BS-CASH', 998, 'Cash customer', '', 'NEW', 994, 'CASH', 'UNPAID', FALSE, 'FINAL', 700, 700);
                    INSERT INTO phone_minutes_sales
                        (minutes_id, location_id, customer_id, destination_phone, amount, amount_paid,
                         payment_method, user_id, user_name, device_id, reversed_at, reversal_reason)
                    VALUES (994, 994, 994, '', 400, 200, 'CREDIT', 994, 'Tester', 'test-browser', NULL, NULL),
                           (995, 994, 996, '', 300, 0, 'CREDIT', 994, 'Tester', 'test-browser', NULL, NULL),
                           (996, 994, 996, '', 200, 0, 'CREDIT', 994, 'Tester', 'test-browser', now(), 'Returned'),
                           (997, 994, 996, '', 700, 700, 'CASH', 994, 'Tester', 'test-browser', NULL, NULL);
                    INSERT INTO customer_account_transactions
                        (customer_id, location_id, transaction_type, amount, credit_applied_amount, custom_order_id, minutes_id)
                    VALUES (994, 994, 'MANUAL_CHARGE', 900, 0, NULL, NULL),
                           (994, 994, 'MINUTES_CREDIT', 400, 0, NULL, 994),
                           (994, 994, 'PAYMENT', -1000, 200, NULL, NULL),
                           (994, 994, 'CUSTOM_ORDER_CREDIT', 4800, 0, 994, NULL),
                           (994, 994, 'CUSTOM_ORDER_REFUND', -250, 0, 994, NULL),
                           (996, 994, 'MINUTES_CREDIT', 300, 0, NULL, 995),
                           (996, 994, 'MINUTES_CREDIT', 200, 0, NULL, 996),
                           (996, 994, 'MINUTES_REVERSAL', -200, 0, NULL, 996),
                           (996, 994, 'MINUTES_PAID', 700, 0, NULL, 997),
                           (997, 994, 'MANUAL_CHARGE', 550, 0, NULL, NULL),
                           (997, 994, 'PAYMENT', -550, 550, NULL, NULL);
                    INSERT INTO sync_cross_store_customer_history_cache
                        (source_location_id, event_key, customer_id, event_type, source_id, store_name, payment_method, amount, document_balance)
                    VALUES (995, 'LEDGER:994', 994, 'MANUAL_CHARGE', NULL, 'Other store', NULL, 150, 0),
                           (995, 'LEDGER:995', 994, 'MINUTES_CREDIT', 995, 'Other store', 'CREDIT', 100, 0),
                           (995, 'MINUTES:995', 994, 'MINUTES', 995, 'Other store', 'CREDIT', 100, 100),
                           (995, 'LEDGER:996', 994, 'CUSTOM_ORDER_CREDIT', 996, 'Other store', 'ACCOUNT', 2500, 0),
                           (995, 'CUSTOM_ORDER:996', 994, 'CUSTOM_ORDER', 996, 'Other store', 'ACCOUNT', 2500, 2500)
                    """);
        }
        try (var update = c.prepareStatement("UPDATE customer_accounts SET current_balance=? WHERE customer_id=?")) {
            for (int customerId : List.of(994, 995, 996, 997, 998)) {
                update.setBigDecimal(1, CustomerAccountLedgerService.calculateCustomerBalance(c, customerId));
                update.setInt(2, customerId);
                update.executeUpdate();
            }
        }

        JsonObject draft = open();
        JsonObject sheet = draft.getAsJsonObject("sheet");
        JsonArray receivables = sheet.getAsJsonArray("receivables");
        assertEquals(37, receivables.size());
        assertEquals(json("{label:'Charge account',amount:8650.00}"), receivables.get(0));
        assertEquals(json("{label:'Phone minutes only',amount:300.00}"), receivables.get(1));
        assertEquals(json("{label:'Other credit customer 1035',amount:1.00}"), receivables.get(36));
        assertEquals(new BigDecimal("8985.00"), sheet.get("totalReceivables").getAsBigDecimal());

        long id = execute("MUTATE", mutation(draft, "SUBMIT", new JsonObject())).get("submissionId").getAsLong();
        assertEquals(new BigDecimal("8985.00"), ServerBalanceSheetService.loadSubmission(c, id).totalReceivables());
        assertEquals(8650L, scalar("SELECT current_balance FROM customer_accounts WHERE customer_id=994"));
    }

    @Test void defaultDraftOpensAfterTheLatestCoveredDayAtThisStore() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("America/Guyana"));
        recordSubmittedPeriod(995, today);
        assertPeriod(execute("OPEN", new JsonObject()), today, today);

        recordSubmittedPeriod(994, today.minusDays(4));
        recordSubmittedPeriod(994, today.minusDays(7));
        assertPeriod(execute("OPEN", new JsonObject()), today.minusDays(3), today);

        recordSubmittedPeriod(994, today.minusDays(1));
        JsonObject draft = execute("OPEN", new JsonObject());
        assertPeriod(draft, today, today);
        execute("MUTATE", mutation(draft, "SUBMIT", new JsonObject()));
        assertPeriod(execute("OPEN", new JsonObject()), today.plusDays(1), today.plusDays(1));
        assertPeriod(open(), LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 25));
    }

    private void recordSubmittedPeriod(int locationId, LocalDate date) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT INTO balance_sheet_submissions (location_id, period_start, period_end)
                VALUES (?, ?, ?)
                """)) {
            statement.setInt(1, locationId);
            statement.setObject(2, date);
            statement.setObject(3, date);
            statement.executeUpdate();
        }
    }

    private static void assertPeriod(JsonObject draft, LocalDate from, LocalDate to) {
        assertEquals(from.toString(), draft.get("from").getAsString());
        assertEquals(to.toString(), draft.get("to").getAsString());
    }

    @Test void capturesChangedRemovedAndCancelledInputWithoutPostingMoney()throws Exception {
        JsonObject w=open();String form=UUID.randomUUID().toString();
        execute("CAPTURE",capture(w,form,0,"ADD","12x"));execute("CAPTURE",capture(w,form,1,"INPUT","120"));execute("CAPTURE",capture(w,form,2,"REMOVE",""));execute("CAPTURE",capture(w,form,3,"CANCEL",""));
        assertEquals(0,scalar("SELECT count(*) FROM expenses WHERE location_id=994"));
        var events=execute("HISTORY",request(w)).getAsJsonArray("events");assertEquals(5,events.size());
        JsonObject select=request(w);select.add("eventId",events.get(3).getAsJsonObject().get("eventId"));var snapshot=execute("EVENT",select);
        assertEquals("12x",snapshot.getAsJsonObject("after").getAsJsonArray("drafts").get(0).getAsJsonObject().getAsJsonObject("content").getAsJsonObject("values").get("amount").getAsString());
        assertEquals("Balance Tester",events.get(0).getAsJsonObject().get("employee").getAsString());
    }
    @Test void retriesAreIdempotentAndConflictingRetryDoesNotOverwrite()throws Exception {
        JsonObject w=open(),b=capture(w,UUID.randomUUID().toString(),0,"INPUT","500");
        assertEquals(execute("CAPTURE",b),execute("CAPTURE",b));assertEquals(2,scalar("SELECT count(*) FROM balance_sheet_workspace_events"));
        b.getAsJsonObject("content").addProperty("amount","900");assertThrows(BalanceSheetWorkspaceService.Conflict.class,()->execute("CAPTURE",b));
    }
    @Test void draftOwnershipAndStaleRevisionAreEnforced()throws Exception {
        JsonObject w=open();String form=UUID.randomUUID().toString();execute("CAPTURE",capture(w,form,0,"INPUT","500"));
        assertThrows(BalanceSheetWorkspaceService.Conflict.class,()->execute("CAPTURE",capture(w,form,0,"INPUT","700")));
        bind(994,994,"other-browser");assertThrows(SecurityException.class,()->execute("CAPTURE",capture(w,form,1,"INPUT","700")));
        bind(994,995,"test-browser");assertThrows(SecurityException.class,()->execute("POLL",request(w)));
        bind(995,994,"test-browser");assertThrows(SecurityException.class,()->execute("OPEN",json("{from:'2026-10-25',to:'2026-10-25'}")));
    }

    @Test void anotherEmployeeCanSeeAndUpdateSharedFieldsWithoutReplacingOtherFields() throws Exception {
        try (var statement = c.createStatement()) {
            statement.execute("UPDATE users SET role_id=1 WHERE user_id=995");
            statement.execute("INSERT INTO user_locations(user_id,location_id) VALUES (995,994)");
        }
        JsonObject first = open();
        JsonObject oldWeb = capture(first, UUID.randomUUID().toString(), 0, "INPUT", "");
        oldWeb.add("content", json("{kind:'SHEET',status:'editing',values:{notes:'Earlier notes',cf_2000:'2'}}"));
        execute("CAPTURE", oldWeb);
        JsonObject oldSwing = capture(first, UUID.randomUUID().toString(), 0, "INPUT", "");
        oldSwing.add("content", json("{kind:'CASH_CHECKS',status:'editing',values:{'cash checks.0':[{Qty:'4'}]}}"));
        execute("CAPTURE", oldSwing);
        assertEquals(json("{notes:'Earlier notes',cf_2000:'2',cf_5000:'4'}"),
                execute("POLL", request(first)).get("sharedFields"));
        String form = first.get("workspaceId").getAsString();
        JsonObject original = capture(first, form, 0, "INPUT", "");
        original.add("content", json("{kind:'SHARED_SHEET',values:{notes:'Cash is ready',cf_1000:'3'}}"));
        execute("CAPTURE", original);

        bind(995, 994, "other-register");
        JsonObject second = open();
        assertEquals(json("{notes:'Cash is ready',cf_1000:'3',cf_2000:'2',cf_5000:'4'}"), second.get("sharedFields"));
        JsonObject otherCount = capture(second, form, 0, "INPUT", "");
        otherCount.add("content", json("{kind:'SHARED_SHEET',values:{cf_500:'2',overseasReason:'Recounted'}}"));
        execute("CAPTURE", otherCount);
        JsonObject newPeriod = execute("OPEN", json("{from:'2026-10-26',to:'2026-10-26'}"));
        assertEquals(new JsonObject(), newPeriod.get("sharedFields"));

        bind(994, 994, "test-browser");
        assertEquals(execute("CAPTURE", original), execute("CAPTURE", original));
        assertEquals(json("{notes:'Cash is ready',cf_1000:'3',cf_500:'2',overseasReason:'Recounted',cf_2000:'2',cf_5000:'4'}"),
                execute("POLL", request(first)).get("sharedFields"));
    }

    @Test void anotherEmployeeCanResumeAndPostASharedExpenseOnce() throws Exception {
        try (var statement = c.createStatement()) {
            statement.execute("UPDATE users SET role_id=1 WHERE user_id=995");
            statement.execute("INSERT INTO user_locations(user_id,location_id) VALUES (995,994)");
        }
        JsonObject first = open();
        String form = UUID.randomUUID().toString();
        JsonObject original = capture(first, form, 0, "INPUT", "12x");
        original.getAsJsonObject("content").addProperty("editor", "web");
        execute("CAPTURE", original);
        assertEquals(0, scalar("SELECT count(*) FROM expenses WHERE location_id=994"));

        bind(995, 994, "other-register");
        JsonObject other = open();
        JsonObject shared = other.getAsJsonArray("drafts").get(0).getAsJsonObject();
        assertEquals("12x", shared.getAsJsonObject("content").getAsJsonObject("values").get("amount").getAsString());
        JsonObject resumed = capture(other, form, shared.get("revision").getAsLong(), "INPUT", "500");
        resumed.getAsJsonObject("content").addProperty("editor", "web");
        execute("CAPTURE", resumed);
        JsonObject changed = execute("POLL", request(other));
        JsonObject post = mutation(changed, "ADD_EXPENSE", expense());
        post.addProperty("formId", form);
        JsonObject posted = execute("MUTATE", post);
        assertEquals(posted, execute("MUTATE", post));
        assertEquals(1, scalar("SELECT count(*) FROM expenses WHERE location_id=994"));

        bind(994, 994, "test-browser");
        JsonObject stale = capture(first, form, 1, "INPUT", "600");
        stale.getAsJsonObject("content").addProperty("editor", "web");
        assertThrows(BalanceSheetWorkspaceService.Conflict.class, () -> execute("CAPTURE", stale));
    }
    private JsonObject mutation(JsonObject w,String change,JsonObject payload){JsonObject b=request(w);b.add("expectedRevision",w.get("revision"));b.addProperty("eventKey",UUID.randomUUID().toString());b.addProperty("change",change);b.add("payload",payload);return b;}
    private JsonObject expense(){return json("{expense:{expenseDate:'2026-10-25',category:'Other',payee:'Test',description:'Test row',amount:500,paymentMethod:'CASH',status:'PAID'}}");}
    @Test void postedWebExpenseAppearsInRegisterAndWebPoll() throws Exception {
        JsonObject web = open();
        bind(994,994,"register");
        JsonObject register = execute("OPEN",json("{from:'2026-10-24',to:'2026-10-25'}"));
        bind(994,994,"test-browser");
        String form = UUID.randomUUID().toString();
        JsonObject draft = capture(web,form,0,"ADD","50000");
        draft.getAsJsonObject("content").addProperty("editor","web");
        JsonObject captured = execute("CAPTURE",draft);
        web.add("revision",captured.get("revision"));
        JsonObject payload = expense();
        payload.getAsJsonObject("expense").addProperty("amount","50000");
        payload.getAsJsonObject("expense").addProperty("paymentMethod","BANK");
        JsonObject outside = payload.deepCopy();
        outside.getAsJsonObject("expense").addProperty("expenseDate","2026-10-26");
        assertThrows(BalanceSheetWorkspaceService.Validation.class,()->execute("MUTATE",mutation(web,"ADD_EXPENSE",outside)));
        assertEquals(0,scalar("SELECT count(*) FROM expenses WHERE location_id=994"));
        JsonObject post = mutation(web,"ADD_EXPENSE",payload);
        post.addProperty("formId",form);
        assertTrue(execute("MUTATE",post).get("expenseId").getAsLong()>0);
        assertEquals(50000,execute("POLL",request(web)).getAsJsonObject("sheet").get("totalExpenses").getAsInt());
        bind(994,994,"register");
        JsonObject sheet = execute("POLL",request(register)).getAsJsonObject("sheet");
        assertEquals(50000,sheet.get("totalExpenses").getAsInt());
        assertEquals("Other - Test",sheet.getAsJsonArray("expenses").get(0).getAsJsonObject().get("label").getAsString());
    }

    @Test void mutationAndAuditCommitTogetherAndRetryDoesNotDuplicateMoney()throws Exception {
        JsonObject w=open(),b=mutation(w,"ADD_EXPENSE",expense());var result=execute("MUTATE",b);assertEquals(result,execute("MUTATE",b));
        assertEquals(1,scalar("SELECT count(*) FROM expenses WHERE location_id=994"));assertEquals(1,scalar("SELECT count(*) FROM balance_sheet_workspace_events WHERE event_type='ADD_EXPENSE'"));
        assertThrows(BalanceSheetWorkspaceService.Conflict.class,()->execute("MUTATE",mutation(w,"ADD_EXPENSE",expense())));
        var history=execute("HISTORY",request(w)).getAsJsonArray("events");var event=request(w);event.add("eventId",history.get(0).getAsJsonObject().get("eventId"));
        assertEquals(1,execute("EVENT",event).getAsJsonObject("after").getAsJsonArray("manualExpenses").size());
    }
    @Test void rejectedAuditInsertRollsBackAccountingChange()throws Exception {
        JsonObject w=open();Savepoint point=c.setSavepoint();
        try(var s=c.createStatement()) {s.execute("CREATE FUNCTION test_reject_balance_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test failure'; END; $$; CREATE TRIGGER test_reject_balance_event BEFORE INSERT ON balance_sheet_workspace_events FOR EACH ROW EXECUTE FUNCTION test_reject_balance_event()");}
        assertThrows(SQLException.class,()->execute("MUTATE",mutation(w,"ADD_EXPENSE",expense())));c.rollback(point);
        assertEquals(0,scalar("SELECT count(*) FROM expenses WHERE location_id=994"));assertEquals(1,scalar("SELECT count(*) FROM balance_sheet_workspace_events"));
    }
    @Test void historyCannotBeUpdatedDeletedOrTruncated()throws Exception {
        open();for(String sql:List.of("UPDATE balance_sheet_workspace_events SET event_type='HIDDEN'","DELETE FROM balance_sheet_workspace_events","TRUNCATE balance_sheet_workspace_events","UPDATE balance_sheet_workspace_snapshots SET content='{}'","DELETE FROM balance_sheet_workspace_snapshots")) {
            Savepoint point=c.setSavepoint();assertThrows(SQLException.class,()->{try(var s=c.createStatement()){s.execute(sql);}});c.rollback(point);
        }
    }
    @Test void pollRecordsAutomaticChangesAndStablePollDoesNotGrowHistory()throws Exception {
        JsonObject w=open();execute("POLL",request(w));assertEquals(1,scalar("SELECT count(*) FROM balance_sheet_workspace_events"));
        ServerBalanceSheetService.addManualExpense(c,LanJson.create().fromJson(expense().get("expense"),ServerBalanceSheetService.ExpenseEntry.class));
        execute("POLL",request(w));assertEquals(1,scalar("SELECT count(*) FROM balance_sheet_workspace_events WHERE event_type='SYSTEM_REFRESH' AND changed_by_user_id IS NULL"));
    }
    @Test void correctedBalanceBfAppearsOnOtherDevicesAndIsUsedOnSubmission() throws Exception {
        JsonObject prior = execute("OPEN", json("{from:'2026-10-24',to:'2026-10-24'}"));
        execute("MUTATE", mutation(prior, "SET_BALANCE_BF", json("{amount:1250.00}")));
        prior = execute("POLL", request(prior));
        long priorId = execute("MUTATE", mutation(prior, "SUBMIT", new JsonObject())).get("submissionId").getAsLong();

        JsonObject draft = open();
        bind(994, 994, "other-register");
        JsonObject otherDraft = execute("OPEN", json("{from:'2026-10-25',to:'2026-10-26'}"));
        assertEquals(new BigDecimal("1250.00"), otherDraft.getAsJsonObject("sheet").get("balanceBf").getAsBigDecimal());

        bind(994, 994, "test-browser");
        execute("MUTATE", mutation(draft, "SET_BALANCE_BF", json("{amount:850.00}")));
        bind(994, 994, "other-register");
        JsonObject refreshed = execute("POLL", request(otherDraft));
        assertTrue(refreshed.get("revision").getAsLong() > otherDraft.get("revision").getAsLong());
        assertEquals(new BigDecimal("850.00"), refreshed.getAsJsonObject("sheet").get("balanceBf").getAsBigDecimal());

        try (var statement = c.createStatement()) {
            statement.execute("""
                    INSERT INTO bank_transactions (location_id, transaction_date, transaction_name, transaction_direction, amount)
                    VALUES (994, DATE '2026-10-25', 'Bank receipt', 'RECEIVED', 200),
                           (994, DATE '2026-10-26', 'Bank payment', 'PAID', 50);
                    INSERT INTO customer_accounts (customer_id, name) VALUES (994, 'Cash reconciliation test');
                    INSERT INTO customer_account_transactions
                            (transaction_id, customer_id, location_id, transaction_type, payment_method, amount, created_at)
                    VALUES (994, 994, 994, 'PAYMENT', 'CASH', -30, TIMESTAMPTZ '2026-10-25 12:00:00Z'),
                           (995, 994, 994, 'PAYMENT', 'BANK_TRANSFER', -25, TIMESTAMPTZ '2026-10-25 12:00:00Z');
                    INSERT INTO custom_orders (custom_order_id, order_number, customer_name, customer_phone, location_id)
                    VALUES (994, 'CF-994', 'Cash reconciliation test', '', 994);
                    INSERT INTO custom_order_payments
                            (custom_order_id, payment_amount, payment_method, payment_reference, created_at)
                    VALUES (994, 20, 'CASH', NULL, TIMESTAMPTZ '2026-10-25 12:00:00Z'),
                           (994, 30, 'CASH', 'Account payment transaction #994', TIMESTAMPTZ '2026-10-25 12:00:00Z'),
                           (994, 70, 'ACCOUNT', NULL, TIMESTAMPTZ '2026-10-25 12:00:00Z')
                    """);
        }
        var selectedDrawer = ServerBalanceSheetService.loadBalanceSheet(c, LocalDate.parse("2026-10-25"),
                LocalDate.parse("2026-10-26"), "America/Guyana", List.of(994L));
        assertEquals(new BigDecimal("1025.00"), selectedDrawer.balanceCf());

        refreshed = execute("POLL", request(otherDraft));
        execute("MUTATE", mutation(refreshed, "ADD_EXPENSE", expense()));
        refreshed = execute("POLL", request(otherDraft));
        JsonObject payable = expense();
        payable.getAsJsonObject("expense").addProperty("status", "UNPAID");
        execute("MUTATE", mutation(refreshed, "ADD_EXPENSE", payable));
        refreshed = execute("POLL", request(otherDraft));
        assertEquals(new BigDecimal("525.00"), refreshed.getAsJsonObject("sheet").get("balanceCf").getAsBigDecimal());
        JsonObject next = execute("OPEN", json("{from:'2026-10-27',to:'2026-10-27'}"));
        execute("MUTATE", mutation(next, "SET_BALANCE_BF", json("{amount:850.00}")));
        try (var statement = c.createStatement()) {
            statement.execute("""
                    UPDATE balance_sheet_bf_overrides
                    SET updated_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
                    WHERE location_id = 994 AND period_start = DATE '2026-10-27'
                    """);
        }

        long correctedId = execute("MUTATE", mutation(refreshed, "SUBMIT", new JsonObject())).get("submissionId").getAsLong();
        var corrected = ServerBalanceSheetService.loadSubmission(c, correctedId);
        assertEquals(new BigDecimal("850.00"), corrected.balanceBf());
        assertEquals(new BigDecimal("525.00"), corrected.balanceCf());
        assertEquals(new BigDecimal("1250.00"), ServerBalanceSheetService.loadSubmission(c, priorId).balanceCf());

        next = execute("POLL", request(next));
        assertEquals(new BigDecimal("525.00"), next.getAsJsonObject("sheet").get("balanceBf").getAsBigDecimal());

        execute("MUTATE", mutation(next, "SET_BALANCE_BF", json("{amount:600.00}")));
        next = execute("POLL", request(next));
        assertEquals(new BigDecimal("600.00"), next.getAsJsonObject("sheet").get("balanceBf").getAsBigDecimal());
    }
    @Test void countedCashFromShortAndOverDrawersCarriesForward() throws Exception {
        try (var statement = c.createStatement()) {
            statement.execute("""
                    INSERT INTO devices (device_id, installation_id, receipt_device_code)
                    VALUES ('00000000-0000-0000-0000-000000000994', 'balance-test-register', '0994');
                    INSERT INTO cash_drawers (cash_drawer_id, location_id, drawer_name)
                    VALUES (994, 994, 'Drawer 1'), (995, 994, 'Drawer 2');
                    INSERT INTO cash_drawer_sessions
                        (cash_drawer_session_id, cash_drawer_id, location_id, device_id, drawer_name, opened_at,
                         closed_at, status, opening_cash, expected_cash, counted_cash, cash_to_remove, variance)
                    VALUES (994, 994, 994, '00000000-0000-0000-0000-000000000994', 'Drawer 1',
                            TIMESTAMPTZ '2026-10-25 12:00:00Z', TIMESTAMPTZ '2026-10-25 15:00:00Z',
                            'CLOSED', 200, 1200, 1100, 900, -100),
                           (995, 995, 994, '00000000-0000-0000-0000-000000000994', 'Drawer 2',
                            TIMESTAMPTZ '2026-10-25 12:00:00Z', TIMESTAMPTZ '2026-10-25 15:00:00Z',
                            'CLOSED', 200, 1200, 1250, NULL, 50);
                    INSERT INTO sales (location_id, cash_drawer_session_id, total_amount, amount_paid, created_at)
                    VALUES (994, 994, 1000, 1000, TIMESTAMPTZ '2026-10-25 13:00:00Z'),
                           (994, 995, 1000, 1000, TIMESTAMPTZ '2026-10-25 13:00:00Z');
                    """);
        }

        JsonObject shortDrawer = execute("OPEN", json("{from:'2026-10-25',to:'2026-10-25',cashDrawerSessionIds:[994]}"));
        JsonObject overDrawer = execute("OPEN", json("{from:'2026-10-25',to:'2026-10-25',cashDrawerSessionIds:[995]}"));
        assertEquals(new BigDecimal("900.00"), shortDrawer.getAsJsonObject("sheet").get("balanceCf").getAsBigDecimal());
        assertEquals(new BigDecimal("1050.00"), overDrawer.getAsJsonObject("sheet").get("balanceCf").getAsBigDecimal());

        JsonObject draft = open();
        JsonObject sheet = draft.getAsJsonObject("sheet");
        assertEquals(new BigDecimal("2000.00"), sheet.get("totalIncome").getAsBigDecimal());
        assertEquals(new BigDecimal("1950.00"), sheet.get("cashInHand").getAsBigDecimal());
        assertEquals(new BigDecimal("1950.00"), sheet.get("balanceCf").getAsBigDecimal());

        long id = execute("MUTATE", mutation(draft, "SUBMIT", new JsonObject())).get("submissionId").getAsLong();
        assertEquals(new BigDecimal("1950.00"), ServerBalanceSheetService.loadSubmission(c, id).balanceCf());
        JsonObject next = execute("OPEN", json("{from:'2026-10-26',to:'2026-10-26'}"));
        assertEquals(new BigDecimal("1950.00"), next.getAsJsonObject("sheet").get("balanceBf").getAsBigDecimal());
        assertEquals(-100, scalar("SELECT variance FROM cash_drawer_sessions WHERE cash_drawer_session_id=994"));
        assertEquals(50, scalar("SELECT variance FROM cash_drawer_sessions WHERE cash_drawer_session_id=995"));
    }

    @Test void historyRequiresItsOwnPermissionAndDurableTablesHaveRecoveryOwnership()throws Exception {
        JsonObject w=open();
        try(var s=c.createStatement()){s.execute("DELETE FROM role_permissions WHERE role_id=1 AND permission_id=(SELECT permission_id FROM permissions WHERE permission_key='VIEW_BALANCE_SHEET_HISTORY')");}
        execute("POLL",request(w));assertThrows(SecurityException.class,()->execute("HISTORY",request(w)));
        for(String table:List.of("balance_sheet_workspaces","balance_sheet_workspace_snapshots","balance_sheet_workspace_events")) {
            assertTrue(ReferenceDataSyncService.cloudPullOrderForApi().contains(table));
            assertTrue(CloudRowMirrorService.countScopedRows(c,994,table)>0);
            assertEquals(0,CloudRowMirrorService.countScopedRows(c,995,table));
        }
        assertFalse(ReferenceDataSyncService.cloudMirrorTablesForApi().contains("balance_sheet_workspace_drafts"));
    }
    @Test void timelinePaginationDoesNotSkipEvents()throws Exception {
        JsonObject w=open();String form=UUID.randomUUID().toString();for(int i=0;i<53;i++)execute("CAPTURE",capture(w,form,i,"INPUT",Integer.toString(i)));
        JsonObject first=execute("HISTORY",request(w));assertEquals(50,first.getAsJsonArray("events").size());assertTrue(first.get("hasMore").getAsBoolean());
        JsonObject next=request(w);next.add("before",first.getAsJsonArray("events").get(49).getAsJsonObject().get("eventId"));
        JsonObject second=execute("HISTORY",next);assertEquals(4,second.getAsJsonArray("events").size());assertFalse(second.get("hasMore").getAsBoolean());
    }
    @Test void splitExpenseOnJustSubmittedSheetKeepsTotalAndRecordsBothRows() throws Exception {
        JsonObject w = open();
        long expenseId = execute("MUTATE", mutation(w, "ADD_EXPENSE", expense())).get("expenseId").getAsLong();
        w = execute("POLL", request(w));
        long id = execute("MUTATE", mutation(w, "SUBMIT", new JsonObject())).get("submissionId").getAsLong();
        var original = ServerBalanceSheetService.loadSubmission(c, id);
        JsonObject nextDraft = execute("OPEN", new JsonObject());
        JsonObject payload = json("""
                {edit:{expectedRevision:0,reason:'Split combined expense',expenses:[
                    {expenseDate:'2026-10-25',category:'Other',payee:'Test',amount:300,paymentMethod:'CASH',status:'PAID'},
                    {expenseDate:'2026-10-25',category:'Other',payee:'Second',amount:200,paymentMethod:'CASH',status:'PAID'}
                ],otherIncome:[]}}
                """);
        JsonObject edit = payload.getAsJsonObject("edit");
        edit.addProperty("submissionId", id);
        edit.getAsJsonArray("expenses").get(0).getAsJsonObject().addProperty("expenseId", expenseId);
        assertThrows(BalanceSheetWorkspaceService.Validation.class,
                () -> execute("MUTATE", mutation(nextDraft, "REVISE", payload)));
        var gson = LanJson.create();
        var context = gson.fromJson(gson.toJsonTree(ServerBalanceSheetService.loadEditContext(c, id)),
                BalanceSheetService.EditContext.class);
        w = execute("OPEN", context.workspaceRange());
        String form = UUID.randomUUID().toString();
        JsonObject capture = capture(w, form, 0, "LEAVE", "200");
        capture.getAsJsonObject("content").addProperty("kind", "Edit Latest Submitted Balance Sheet");
        w.add("revision", execute("CAPTURE", capture).get("revision"));
        JsonObject revision = mutation(w, "REVISE", payload);
        revision.addProperty("formId", form);
        assertEquals(1, execute("MUTATE", revision).get("revisionNo").getAsInt());
        var revised = ServerBalanceSheetService.loadSubmission(c, id);
        assertEquals(2, revised.expenses().size());
        assertEquals(List.of(200, 300), revised.expenses().stream().map(line -> line.amount().intValueExact()).sorted().toList());
        assertEquals(500, revised.totalExpenses().intValueExact());
        assertEquals(original.balanceCf(), revised.balanceCf());
        assertEquals(2, ServerBalanceSheetService.loadEditContext(c, id).expenses().size());
    }

    @Test void submittedSnapshotSurvivesRevisionAndExpiredEditWindowIsEnforced()throws Exception {
        JsonObject w=open(),submitted=execute("MUTATE",mutation(w,"SUBMIT",json("{notes:'Original notes'}")));
        long id=submitted.get("submissionId").getAsLong();
        JsonObject originalEvent=execute("HISTORY",request(w)).getAsJsonArray("events").get(0).getAsJsonObject();
        w=execute("POLL",request(w));var context=ServerBalanceSheetService.loadEditContext(c,id);assertTrue(context.eligibility().editable());
        JsonObject payload=json("{edit:{submissionId:"+id+",expectedRevision:0,notes:'Revised notes',reason:'Corrected notes',expenses:[],otherIncome:[]}}");
        execute("MUTATE",mutation(w,"REVISE",payload));assertEquals("Revised notes",ServerBalanceSheetService.loadSubmission(c,id).notes());
        JsonObject select=request(w);select.add("eventId",originalEvent.get("eventId"));
        assertEquals("Original notes",execute("EVENT",select).getAsJsonObject("after").getAsJsonObject("submittedSheet").get("notes").getAsString());
        try(var p=c.prepareStatement("UPDATE balance_sheet_submissions SET submitted_at=now()-interval '49 hours' WHERE balance_sheet_submission_id=?")){p.setLong(1,id);p.executeUpdate();}
        assertFalse(ServerBalanceSheetService.loadEditContext(c,id).eligibility().editable());
        JsonObject latest=execute("POLL",request(w));payload.getAsJsonObject("edit").addProperty("expectedRevision",1);
        assertThrows(BalanceSheetWorkspaceService.Validation.class,()->execute("MUTATE",mutation(latest,"REVISE",payload)));
    }
    @Test void fullBackupRestoresJournalAndReenablesHistoryProtection()throws Exception {
        open();var backup=CompanyBackupService.buildBackupData(c);String sql=backup.sql();
        assertTrue(sql.contains("DISABLE TRIGGER USER"));assertTrue(sql.contains("ENABLE TRIGGER USER"));
        // Keep this restore inside the disposable test transaction, rather than committing fixtures.
        SqlScriptRunner.runSql(c,sql.replace("BEGIN;\n","").replace("COMMIT;\n",""));
        assertEquals(1,scalar("SELECT count(*) FROM balance_sheet_workspace_events"));
        Savepoint point=c.setSavepoint();assertThrows(SQLException.class,()->{try(var s=c.createStatement()){s.execute("DELETE FROM balance_sheet_workspace_events");}});c.rollback(point);
    }
}

package services;

import org.junit.jupiter.api.Test;
import java.sql.*;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OrdersManagementReportTest {
    @Test void readsStoreLocalHistoryAndPreservesLanContract() throws Exception {
        String url=System.getProperty("custom.stock.test.admin","");
        assumeTrue(!url.isEmpty());
        assertEquals("jdbc:postgresql://127.0.0.1:55439/postgres",url);
        try(var c=DriverManager.getConnection(url,"custom_stock_test",""); var st=c.createStatement()) {
            c.setAutoCommit(false);
            st.execute("""
                CREATE TEMP TABLE custom_orders(custom_order_id bigint,location_id int,order_type text,order_number text,
                    customer_name text,assigned_to_name text,status text,created_at timestamptz,due_date date,
                    completed_at timestamptz,delivered_at timestamptz,pricing_state text,total_amount numeric,
                    amount_paid numeric,balance_due numeric,cancelled_at timestamptz,cancelled_by_name text,cancellation_reason text);
                ALTER TABLE custom_orders ADD COLUMN payment_method text, ADD COLUMN assigned_to_user_id integer, ADD COLUMN customer_id integer;
                CREATE TEMP TABLE custom_order_lines(custom_order_id bigint,production_status text,production_updated_at timestamptz,return_status text,
                    delivery_status text,delivered_at timestamptz);
                CREATE TEMP TABLE custom_order_status_history(custom_order_id bigint,created_at timestamptz,old_status text,new_status text);
                CREATE TEMP TABLE custom_order_audit_log(custom_order_id bigint,created_at timestamptz,action_type text,field_name text,old_value text,
                    new_value text,user_name text,device_name text,device_id text,reason text);
                CREATE TEMP TABLE custom_order_payments(custom_order_id bigint,created_at timestamptz,payment_action text,payment_amount numeric,
                    taken_by_name text,void_reason text,payment_reference text);
                INSERT INTO custom_orders VALUES
                    (1,1,'CUSTOM','A','Example','Ada','READY','2025-01-02 03:30+00','2025-01-04',null,null,'FINAL',50,20,30),
                    (2,2,'CUSTOM','B','Other','Bob','NEW',now(),null,null,null,'FINAL',20,0,20);
                INSERT INTO custom_order_lines VALUES(1,'READY',now(),null),(1,'STARTED',now(),'FULL');
                INSERT INTO custom_order_status_history VALUES
                    (1,'2025-01-02 15:00+00','IN_PROGRESS','COMPLETED'),(1,'2025-01-03 15:00+00','COMPLETED','READY');
                INSERT INTO custom_order_payments VALUES(1,'2025-01-04 03:00+00','REFUND',5),(2,'2025-01-03 15:00+00','REFUND',6);
                INSERT INTO custom_order_audit_log VALUES(1,'2025-01-03 13:00+00','ORDER_EDIT','due_date','2025-01-02','2025-01-04');
                """);
            var date=LocalDate.of(2025,1,1);
            var report=OrdersManagementReport.load(c,1,ZoneId.of("America/Guyana"),date,date.plusDays(2));
            assertEquals(1,report.jobs().size());
            assertEquals(0,report.periodDelta());
            st.execute("INSERT INTO custom_order_status_history VALUES (1,'2025-01-03 16:00+00','READY','NEW')");
            assertEquals(1,OrdersManagementReport.load(c,1,ZoneId.of("America/Guyana"),date,date.plusDays(2)).periodDelta());
            st.execute("INSERT INTO custom_order_status_history VALUES (1,'2025-01-03 17:00+00','NEW','CANCELLED')");
            assertEquals(0,OrdersManagementReport.load(c,1,ZoneId.of("America/Guyana"),date,date.plusDays(2)).periodDelta());
            var job=report.jobs().get(0);
            assertEquals(date,job.created());
            assertEquals(date.plusDays(1),job.finished());
            assertEquals(date.plusDays(2),job.ready());
            assertEquals(1,job.extensions());
            assertEquals("READY",job.stage());
            assertEquals(1,report.audit().size());
            assertEquals(1,report.exceptions().size());
            var gson=LanJson.create();
            assertEquals(report,gson.fromJson(gson.toJson(report),OrdersManagementReport.class));
            st.execute("""
                UPDATE custom_orders SET customer_id=10,payment_method='ACCOUNT' WHERE custom_order_id=1;
                UPDATE custom_order_lines SET delivery_status='DELIVERED',delivered_at='2025-01-03 03:00+00' WHERE return_status IS NULL;
                INSERT INTO custom_order_lines VALUES(1,'READY',now(),null,'DELIVERED','2025-01-04 03:00+00');
                """);
            var delivered=OrdersManagementReport.load(c,1,ZoneId.of("America/Guyana"),date,date.plusDays(2)).jobs();
            assertEquals(1,delivered.size());
            assertEquals("DELIVERED",delivered.get(0).status());
            assertFalse(delivered.get(0).active());
            assertEquals(date.plusDays(2),delivered.get(0).delivered());
            assertEquals(date.plusDays(1),delivered.get(0).finished());
            assertTrue(delivered.get(0).onAccount());
            assertEquals(30,delivered.get(0).balance().intValueExact());
            c.rollback();
        }
    }
}

package services;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CustomerAccountOpenBalancesIntegrationTest {
    @Test void excludesUnchargedInvoicesAndInvoiceBilledOrdersButPreservesManualCharges()throws Exception{
        String url=System.getProperty("smartstock.test.statementJdbc","");
        assumeTrue(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/statement_test"));
        try(var c=DriverManager.getConnection(url,"postgres","")){
            c.setAutoCommit(false);
            try(var s=c.createStatement()){
                s.execute("CREATE TEMP TABLE sales(sale_id int,customer_id int,receipt_number text,created_at timestamptz,total_amount numeric,returned_amount numeric,amount_paid numeric,payment_method text,payment_status text)");
                s.execute("CREATE TEMP TABLE invoices(invoice_id bigint,customer_id int,invoice_number text,created_at timestamptz,total_amount numeric,amount_paid numeric,balance_due numeric,payment_status text,status text)");
                s.execute("CREATE TEMP TABLE custom_orders(custom_order_id bigint,customer_id int,order_number text,created_at timestamptz,total_amount numeric,amount_paid numeric,balance_due numeric,payment_status text,status text,order_type text,invoice_billed boolean)");
                s.execute("ALTER TABLE custom_orders ADD COLUMN payment_method text, ADD COLUMN pricing_state text DEFAULT 'FINAL', ADD COLUMN delivered_at timestamptz");
                s.execute("CREATE TEMP TABLE custom_order_lines(custom_order_id bigint,delivery_status text,return_status text,delivered_at timestamptz)");
                s.execute("CREATE TEMP TABLE customer_account_transactions(customer_id int,invoice_id bigint,transaction_type text)");
                s.execute("CREATE TEMP TABLE phone_minutes_sales(minutes_id bigint,customer_id int,destination_phone text,created_at timestamptz,amount numeric,amount_paid numeric,payment_method text,reversed_at timestamptz)");
                s.execute("INSERT INTO sales VALUES(1,5,'SCHOOL-PURCHASE',now(),24160,0,0,'ACCOUNT','UNPAID'),(2,5,'PAID',now(),100,0,100,'ACCOUNT','PAID')");
                // Actual regression: an OPEN invoice with no account charge added 279,000.11.
                s.execute("INSERT INTO invoices VALUES(9,5,'UNCHARGED-279000',now(),279000.11,0,279000.11,'UNPAID','OPEN')");
                var school=LanCustomerAccountService.readOpenBalances(c,5,new BigDecimal("24160"));
                assertEquals(List.of("SCHOOL-PURCHASE"),school.stream().map(r->r.get("documentNumber")).toList());
                assertEquals(0,new BigDecimal("24160").compareTo(total(school)));
                s.execute("INSERT INTO invoices VALUES(10,5,'CHARGED-PARTIAL',now(),500,100,400,'PARTIAL','OPEN'),(11,5,'CANCELLED',now(),900,0,900,'UNPAID','CANCELLED')");
                s.execute("INSERT INTO customer_account_transactions VALUES(5,10,'INVOICE_CREDIT'),(5,10,'INVOICE_CREDIT'),(5,11,'INVOICE_CREDIT'),(999,9,'INVOICE_CREDIT')");
                s.execute("INSERT INTO custom_orders VALUES(1,5,'BILLED-ON-INVOICE',now(),500,0,500,'UNPAID','PENDING','CUSTOM',true),(2,5,'CUSTOM-PARTIAL',now(),100,25,75,'PARTIAL','PENDING','CUSTOM',false),(3,5,'CANCELLED-ORDER',now(),500,0,500,'UNPAID','CANCELLED','CUSTOM',false)");
                var rows=LanCustomerAccountService.readOpenBalances(c,5,new BigDecimal("24660"));
                assertEquals(4,rows.size());
                assertTrue(rows.stream().noneMatch(r->Boolean.TRUE.equals(r.get("delivered"))));
                assertEquals(1,rows.stream().filter(r->"CHARGED-PARTIAL".equals(r.get("documentNumber"))).count());
                assertTrue(rows.stream().noneMatch(r->r.get("documentNumber").toString().contains("CANCELLED")||r.get("documentNumber").equals("BILLED-ON-INVOICE")));
                assertEquals("ACCOUNT",rows.get(0).get("documentType"));
                assertEquals(0,new BigDecimal("100").compareTo((BigDecimal)rows.get(0).get("balanceDue")));
                assertEquals(0,new BigDecimal("24735").compareTo(total(rows)));
                s.execute("INSERT INTO phone_minutes_sales VALUES(1,5,'6600101',now(),100,25,'CREDIT',null),(2,5,'6600102',now(),500,0,'CREDIT',now())");
                var withMinutes = LanCustomerAccountService.readOpenBalances(c,5,new BigDecimal("24660"));
                assertEquals(0, new BigDecimal("25").compareTo((BigDecimal)withMinutes.get(0).get("balanceDue")));
                assertEquals(1, withMinutes.stream().filter(r -> "MINUTES".equals(r.get("documentType"))).count());
                assertEquals(0, new BigDecimal("24735").compareTo(total(withMinutes)));
                s.execute("CREATE TEMP TABLE products(product_id int,name text)");
                s.execute("CREATE TEMP TABLE sale_items(sale_item_id int,sale_id int,product_id int,item_name text,quantity int,unit_price numeric,loyalty_net_amount numeric)");
                s.execute("CREATE TEMP TABLE sale_return_items(sale_item_id int,quantity int)");
                s.execute("CREATE TEMP TABLE invoice_lines(invoice_line_id bigint,invoice_id bigint,item_name text,quantity_invoiced int,line_total numeric,sort_order int)");
                s.execute("ALTER TABLE custom_order_lines ADD COLUMN custom_order_line_id bigint, ADD COLUMN item_name text, ADD COLUMN variant_name text, ADD COLUMN quick_pick_snapshot jsonb, ADD COLUMN line_total numeric, ADD COLUMN returned_amount numeric, ADD COLUMN sort_order int");
                s.execute("INSERT INTO sale_items VALUES(1,1,NULL,'Books',3,12500,36240),(2,2,NULL,'Paid item',1,100,NULL)");
                s.execute("INSERT INTO sale_return_items VALUES(1,1)");
                s.execute("UPDATE sales SET total_amount=36240,returned_amount=12080 WHERE sale_id=1");
                s.execute("INSERT INTO invoice_lines VALUES(1,10,'Folders',5,500,1)");
                s.execute("INSERT INTO custom_order_lines(custom_order_id,item_name,quick_pick_snapshot,line_total) VALUES(2,'Prints',jsonb_build_object('quantity',4),100)");
                var detailed=LanCustomerAccountService.readOpenBalances(c,5,new BigDecimal("24660"),true);
                var gson=LanJson.create();
                var entries=gson.fromJson(gson.toJson(detailed),LanApiClient.CustomerOpenBalance[].class);
                String bill=Receipt.AccountStatementFormatter.itemized("Shop","School","123",List.of(entries),
                        java.time.Instant.EPOCH,java.time.ZoneOffset.UTC);
                assertTrue(bill.contains("3 x Books"));
                assertTrue(bill.contains("Returned: 1"));
                assertTrue(bill.contains("5 x Folders"));
                assertTrue(bill.contains("4 x Prints"));
                assertTrue(bill.contains("1 x Phone minutes"));
                assertFalse(bill.contains("Paid item"));
                assertTrue(bill.contains(utils.CurrencyFormatter.format(24735)));
                assertEquals(0,total(withMinutes).compareTo(total(detailed)));
            }finally{c.rollback();}
        }
    }
    private static BigDecimal total(List<Map<String,Object>> rows){return rows.stream().map(r->(BigDecimal)r.get("balanceDue")).reduce(BigDecimal.ZERO,BigDecimal::add);}
}

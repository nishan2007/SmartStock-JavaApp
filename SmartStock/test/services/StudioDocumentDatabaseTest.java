package services;

import com.google.gson.*;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static services.StorefrontService.*;
import static services.StudioDocumentTest.*;
import static services.StudioUploadTransfer.*;

class StudioDocumentDatabaseTest {
    @TempDir Path root;
    private static JsonObject input(Object...fields){
        var object=new JsonObject();
        for(int i=0;i<fields.length;i+=2)object.add(fields[i].toString(),JSON.toJsonTree(fields[i+1]));
        return object;
    }
    @Test void serverQueueAndPrivateDashboard()throws Exception{
        String admin=System.getProperty("storefront.test.admin","");
        assumeTrue(!admin.isBlank());
        if(!admin.equals("jdbc:postgresql://127.0.0.1:55439/postgres"))throw new IllegalArgumentException("Use the isolated test cluster.");
        String database="smartstock_documents_test_"+UUID.randomUUID().toString().replace("-","");
        try(var server=DriverManager.getConnection(admin,"storefront_test","")){
            execute(server,"CREATE DATABASE "+database);
            try(var c=DriverManager.getConnection(admin.replace("/postgres","/"+database),"storefront_test","")){
                SchemaContractService.installLocalBaseline(c);
                StorefrontSchema.ensure(c);StudioIntakeSchema.ensure(c);
                assertTrue(rows(c,"SELECT 1 FROM information_schema.role_table_grants WHERE table_schema='studio_intake' AND grantee='PUBLIC'").isEmpty());
                execute(c,"INSERT INTO locations(location_id,name) VALUES(1,'Skeldon'),(2,'Rose Hall') ON CONFLICT DO NOTHING");
                UUID auth=UUID.randomUUID(),customer=UUID.randomUUID();
                execute(c,"INSERT INTO customer_accounts(sync_uuid,name,email,phone) VALUES(?,?,NULL,?)",customer,"Phone customer","6234567");
                c.setAutoCommit(false);
                StorefrontAdminService.linkCustomer(c,auth,customer,"test@example.test",1,true);
                var session=input("id",auth,"customerUuid",customer,"name","Test","email","test@example.test");
                execute(c,"""
                    INSERT INTO sales(location_id,customer_id,receipt_number,total_amount)
                      SELECT 1,customer_id,'REC-'||n,250 FROM customer_accounts CROSS JOIN generate_series(1,52) n
                      WHERE sync_uuid=? ORDER BY n
                    """,customer);
                execute(c,"INSERT INTO products(name,sku) VALUES('Notebook','HISTORY-52')");
                execute(c,"INSERT INTO sale_items(sale_id,product_id,item_name,unit_price) SELECT sale_id,product_id,'Notebook',250 FROM sales CROSS JOIN products WHERE receipt_number='REC-52' AND sku='HISTORY-52'");
                var dashboard=CustomerDashboard.read(c,1,session);
                var receipts=dashboard.getAsJsonArray("receipts");
                assertEquals(50,receipts.size());
                assertEquals("Notebook",text(receipts.get(0).getAsJsonObject().getAsJsonArray("lines").get(0).getAsJsonObject(),"name"));
                int cursor=integer(dashboard.getAsJsonArray("stores").get(0).getAsJsonObject(),"beforeReceipt");
                assertTrue(cursor>0);
                assertEquals(2,CustomerDashboard.read(c,1,session,cursor).getAsJsonArray("receipts").size());
                assertEquals(0,CustomerDashboard.read(c,2,session,cursor).getAsJsonArray("receipts").size());
                assertTrue(dashboard.getAsJsonObject("customer").has("balance"));
                assertFalse(dashboard.has("rewards"));
                execute(c,"INSERT INTO loyalty_settings(version,enabled,authority_location_id,spend_per_award,points_per_award,point_value,minimum_redemption,redemption_cap_percent) VALUES(1,true,1,100,1,1,100,20)");
                var award=input("documentUuid",UUID.randomUUID(),"customerUuid",customer,"revision",1,
                    "settingsVersion",1,"earnedPoints",325,"restoredPoints",0,"pendingPoints",12);
                LoyaltyService.apply(c,award,1);
                var rewards=CustomerDashboard.read(c,1,session).getAsJsonObject("rewards");
                assertEquals(325,integer(rewards,"points"));assertEquals(12,integer(rewards,"pendingPoints"));
                var event=rewards.getAsJsonArray("history").get(0).getAsJsonObject();
                assertDoesNotThrow(()->Instant.parse(text(event,"at")));
                assertEquals(Set.of("at","kind","points"),event.keySet());
                assertFalse(rewards.has("settings"));
                session.addProperty("id",UUID.randomUUID().toString());
                var conflicting=CustomerDashboard.read(c,1,session);
                assertFalse(conflicting.getAsJsonObject("customer").has("balance"));
                assertFalse(conflicting.has("rewards"));assertTrue(conflicting.getAsJsonArray("receipts").isEmpty());
                c.commit();
                var queue=new StudioDocumentQueue(root,CLOCK);
                UUID archived=UUID.randomUUID(),temporary=UUID.randomUUID();
                for(UUID id:List.of(archived,temporary)){
                    Batch batch=parse(manifest(id),id,1,CLOCK);
                    var checks=receive(root,batch,CLOCK,(i,p,n)->PDF,StudioUploadScanner::matches);
                    queue.accept(c,batch,checks);queue.accept(c,batch,checks);
                }
                c.commit();
                var list=input("action","LIST","query","letter.pdf");
                assertEquals(2,queue.request(c,1,3,list).getAsJsonArray("items").size());
                assertEquals(0,queue.request(c,2,3,list).getAsJsonArray("items").size());
                var read=input("action","READ","id",temporary,"offset",0,"index",0);
                assertThrows(IllegalStateException.class,()->queue.request(c,2,3,read));
                assertArrayEquals(PDF,Base64.getDecoder().decode(text(queue.request(c,1,3,read),"bytes")));
                var move=input("action","STATUS","id",archived,"revision",1,"status","IN_PROGRESS");
                queue.request(c,1,3,move);
                assertThrows(IllegalStateException.class,()->queue.request(c,1,3,move));
                queue.request(c,1,3,input("action","ARCHIVE","id",archived,"revision",2));c.commit();
                try(var reader=DriverManager.getConnection(c.getMetaData().getURL(),"storefront_test","")){
                    reader.setAutoCommit(false);
                    queue.request(reader,1,3,input("action","READ","id",archived,"offset",0,"index",0));
                    assertFalse(queue.finishArchive(c,1,archived),"Never release originals when another workstation holds a read lock");
                    c.commit();
                    assertTrue(Files.isRegularFile(queue.path(1,false,archived).resolve("0.bin")));
                    reader.commit();
                }
                assertTrue(queue.finishArchive(c,1,archived));c.commit();
                assertFalse(queue.finishArchive(c,1,archived));
                var near=new StudioDocumentQueue(root,Clock.offset(CLOCK,Duration.ofDays(11)));
                assertEquals(1,near.request(c,1,3,input("action","LIST","filter","EXPIRING")).getAsJsonArray("items").size());
                var later=new StudioDocumentQueue(root,Clock.offset(CLOCK,Duration.ofDays(14)));
                assertThrows(IllegalStateException.class,()->later.request(c,1,3,read));
                later.cleanup(c,1);c.commit();
                assertFalse(Files.exists(queue.path(1,false,temporary)));assertFalse(queue.contains(c,1,temporary));
                read.addProperty("id",archived.toString());
                assertArrayEquals(PDF,Base64.getDecoder().decode(text(later.request(c,1,3,read),"bytes")));
                later.request(c,1,3,input("action","DELETE_ARCHIVE","id",archived,"revision",4));
                later.cleanup(c,1);c.commit();
                assertFalse(Files.exists(queue.path(1,true,archived)));assertFalse(queue.contains(c,1,archived));
                assertEquals(2,rows(c,"SELECT * FROM studio_intake.events WHERE action='RECEIVED'").size());
                assertTrue(rows(c,"SELECT * FROM studio_intake.files").isEmpty());
            }finally{execute(server,"DROP DATABASE "+database+" WITH (FORCE)");}
        }
    }
}

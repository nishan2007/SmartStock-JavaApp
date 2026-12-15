package services;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.sql.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="smartstock.test.adDraftDatabaseUrl",matches="jdbc:postgresql://127\\.0\\.0\\.1:56560/ad_draft_test")
class ProductAdDraftDatabaseTest {
    private Connection c;
    private Connection connect() throws SQLException {return DriverManager.getConnection(System.getProperty("smartstock.test.adDraftDatabaseUrl"),"postgres","");}
    @BeforeEach void setup() throws Exception {
        c=connect();assertEquals("ad_draft_test",c.getCatalog());
        try(var s=c.createStatement()) {
            s.execute("DROP SCHEMA public CASCADE;CREATE SCHEMA public;CREATE TABLE products(product_id bigint PRIMARY KEY,name text DEFAULT 'Product',is_active boolean DEFAULT TRUE,sku text);INSERT INTO products(product_id,sku) VALUES(1,'ONE'),(2,'TWO')");
        }
        for(int i=0;i<2;i++)SqlScriptRunner.runResource(c,"database/migrations/v1_after/20261115120000_product_ad_drafts.sql");
        SqlScriptRunner.runResource(c,"database/migrations/v1_after/20261115130000_product_ad_rejection_reason.sql");
        for(int i=0;i<2;i++)SqlScriptRunner.runResource(c,"database/migrations/v1_after/20261215120000_product_ad_review_claims.sql");
        c.setAutoCommit(false);
    }
    @AfterEach void close() throws Exception {if(c!=null)c.close();}
    private static ProductAdDraftStore.Reviewer reviewer() {
        return new ProductAdDraftStore.Reviewer(java.util.UUID.randomUUID(),java.util.UUID.randomUUID());
    }
    private static java.util.List<Long> products(ProductAdDraftStore.Batch batch) {
        return batch.drafts().stream().map(LanApiClient.AdReviewItem::productId).distinct().toList();
    }
    private void seed(int count) throws SQLException {
        try(var s=c.createStatement()) {
            s.execute("INSERT INTO products(product_id,sku) SELECT i,i::text FROM generate_series(3,"+count+") i");
            s.execute("""
                    INSERT INTO product_ad_drafts(product_id,image_kind,preview_png,uploaded_by_user_id)
                    SELECT product_id,k,'x'::bytea,1 FROM products CROSS JOIN unnest(ARRAY['ad_square','ad_story']) k
                    """);
        }
        c.commit();
    }
    @Test void simultaneousQueuesSplitProductsAndTopUpOnlyAtTenRemaining() throws Exception {
        seed(150);
        var a=reviewer();var b=reviewer();
        var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        var results=new java.util.ArrayList<Future<ProductAdDraftStore.Batch>>();
        try {
            for(var owner:java.util.List.of(a,b))results.add(pool.submit(()->{
                try(var other=connect()){
                    other.setAutoCommit(false);start.await();
                    var batch=ProductAdDraftStore.batch(other,owner);
                    other.commit();return batch;
                }
            }));
            start.countDown();
            var first=results.get(0).get(10,TimeUnit.SECONDS);
            var second=results.get(1).get(10,TimeUnit.SECONDS);
            assertEquals(100,first.drafts().size());assertEquals(100,second.drafts().size());
            var ids=products(first);var others=products(second);
            assertEquals(50,ids.size());assertEquals(50,others.size());
            assertTrue(java.util.Collections.disjoint(ids,others));
            assertEquals(java.util.List.of(1L,51L),java.util.stream.Stream.of(ids.get(0),others.get(0)).sorted().toList());
            for(long id:ids.subList(0,39))for(String kind:java.util.List.of("ad_square","ad_story"))
                ProductAdDraftStore.decide(c,id,kind,1,1,"approved");
            ProductAdDraftStore.decide(c,ids.get(39),"ad_story",1,1,"approved");
            assertEquals(11,products(ProductAdDraftStore.batch(c,a)).size());
            ProductAdDraftStore.decide(c,ids.get(39),"ad_square",1,1,"rejected","Replace text");
            var topped=products(ProductAdDraftStore.batch(c,a));
            assertEquals(ids.subList(40,50),topped.subList(0,10));
            assertEquals(60,topped.size());assertEquals(101L,topped.get(10));assertEquals(150L,topped.get(59));
            assertTrue(ProductAdDraftStore.batch(c,reviewer()).waiting());
            ProductAdDraftStore.releaseBatch(c,b);
            assertEquals(others,products(ProductAdDraftStore.batch(c,reviewer())));
        }finally{pool.shutdownNow();}
    }
    @Test void expiredBatchCanBeReassignedAndLateActionsCannotAffectNewOwner() throws Exception {
        seed(3);
        var a=reviewer();var b=new ProductAdDraftStore.Reviewer(a.session(),java.util.UUID.randomUUID());
        assertEquals(3,products(ProductAdDraftStore.batch(c,a)).size());
        assertTrue(ProductAdDraftStore.batch(c,b).waiting());
        assertFalse(ProductAdDraftStore.claim(c,1,"ad_square",1,b));
        assertThrows(IllegalStateException.class,()->ProductAdDraftStore.checkProductOwner(c,1,b));
        try(var s=c.createStatement()){s.execute("UPDATE product_ad_drafts SET review_until=now()-interval '1 second'");}
        assertThrows(IllegalStateException.class,()->ProductAdDraftStore.requireClaim(c,1,"ad_square",a));
        assertEquals(3,products(ProductAdDraftStore.batch(c,b)).size());
        ProductAdDraftStore.releaseBatch(c,a);
        ProductAdDraftStore.requireClaim(c,1,"ad_square",b);
        assertThrows(IllegalStateException.class,()->ProductAdDraftStore.requireClaim(c,1,"ad_square",a));
    }

    @Test void draftsSurviveReconnectAndDecisionsRejectStaleRegisters() throws Exception {
        assertEquals(1,ProductAdDraftStore.save(c,1,"ad_square",0,7,new byte[]{1}));c.commit();
        try(var other=connect()) {
            var draft=ProductAdDraftStore.load(other,1,"ad_square");assertEquals("pending",draft.decision());assertEquals(1,draft.revision());
            assertNull(ProductAdDraftStore.load(other,2,"ad_square"));
            assertNull(ProductAdDraftStore.load(other,1,"ad_story"));
        }
        ProductAdDraftStore.lockProduct(c,1);ProductAdDraftStore.decide(c,1,"ad_square",1,8,"rejected","Fix product text");c.commit();
        assertThrows(IllegalStateException.class,()->ProductAdDraftStore.save(c,1,"ad_square",1,9,new byte[]{2}));c.rollback();
        assertThrows(IllegalStateException.class,()->ProductAdDraftStore.decide(c,1,"ad_square",1,9,"approved"));c.rollback();
        assertEquals("Fix product text",ProductAdDraftStore.load(c,1,"ad_square").rejectionReason());
        assertEquals(3,ProductAdDraftStore.save(c,1,"ad_square",2,9,new byte[]{2}));c.commit();
        assertEquals("pending",ProductAdDraftStore.load(c,1,"ad_square").decision());
        assertNull(ProductAdDraftStore.load(c,1,"ad_square").rejectionReason());
        try(var p=c.prepareStatement("SELECT uploaded_by_user_id,reviewed_by_user_id FROM product_ad_drafts");var r=p.executeQuery()){r.next();assertEquals(9,r.getInt(1));assertNull(r.getObject(2));}
    }
    @Test void concurrentReplacementsCannotSilentlyOverwriteEachOther() throws Exception {
        ProductAdDraftStore.save(c,1,"ad_story",0,1,new byte[]{1});c.commit();
        var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try {
            java.util.List<Future<Boolean>> results=new java.util.ArrayList<>();
            for(int user:new int[]{2,3})results.add(pool.submit(()->{try(var other=connect()) {
                other.setAutoCommit(false);start.await();
                try{ProductAdDraftStore.save(other,1,"ad_story",1,user,new byte[]{2});other.commit();return true;}
                catch(IllegalStateException e){other.rollback();return false;}
            }}));
            start.countDown();int winners=0;for(var result:results)if(result.get(10,TimeUnit.SECONDS))winners++;
            assertEquals(1,winners);assertEquals(2,ProductAdDraftStore.load(c,1,"ad_story").revision());
        }finally{pool.shutdownNow();}
    }
    @Test void reviewQueueSeparatesDecisionsSkipsInactiveProductsAndKeepsFormatOrder() throws Exception {
        for(String kind:java.util.List.of("ad_story","ad_landscape","ad_square","ad_portrait"))ProductAdDraftStore.save(c,1,kind,0,1,new byte[]{1});
        ProductAdDraftStore.save(c,2,"ad_square",0,1,new byte[]{1});
        ProductAdDraftStore.decide(c,1,"ad_portrait",1,2,"rejected","Fix product text");
        try(var s=c.createStatement()){s.execute("UPDATE products SET is_active=FALSE WHERE product_id=2");}
        assertEquals(java.util.List.of("ad_square","ad_story","ad_landscape"),ProductAdDraftStore.queue(c,"pending").stream().map(LanApiClient.AdReviewItem::kind).toList());
        assertEquals(1,ProductAdDraftStore.queue(c,"rejected").size());
        assertTrue(ProductAdDraftStore.queue(c,"approved").isEmpty());
        assertThrows(IllegalArgumentException.class,()->ProductAdDraftStore.queue(c,"anything"));
    }
}

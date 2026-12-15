package services;

import java.io.*;
import java.sql.*;
import java.util.UUID;
import javax.imageio.ImageIO;

/** Store-local durable review evidence. Callers enforce permissions and own transactions. */
final class ProductAdDraftStore {
    static final int MAX_BYTES=12*1024*1024;
    record Draft(byte[] png,String decision,long revision,String rejectionReason) {
        Draft(byte[] png,String decision,long revision){this(png,decision,revision,null);}
    }

    static java.util.List<LanApiClient.AdReviewItem> queue(Connection c,String decision) throws SQLException {
        return queue(c,decision,null);
    }

    private static java.util.List<LanApiClient.AdReviewItem> queue(Connection c,String decision,Reviewer owner) throws SQLException {
        if(!java.util.Set.of("pending","approved","rejected").contains(decision))throw new IllegalArgumentException("Choose a review status.");
        var rows=new java.util.ArrayList<LanApiClient.AdReviewItem>();
        try(var p=c.prepareStatement("""
                SELECT d.product_id,p.name,d.image_kind,d.decision,d.revision
                FROM product_ad_drafts d JOIN products p ON p.product_id=d.product_id
                WHERE d.decision=? AND p.is_active=TRUE AND p.sku<>'SMARTSTOCK-MISC'
                  AND (CAST(? AS uuid) IS NULL OR (d.review_session=? AND d.review_claim=? AND d.review_until>now()))
                ORDER BY d.product_id,CASE d.image_kind WHEN 'ad_square' THEN 0
                  WHEN 'ad_portrait' THEN 1 WHEN 'ad_story' THEN 2 ELSE 3 END
                """)) {
            p.setString(1,decision);
            p.setObject(2,owner==null?null:owner.claim());
            p.setObject(3,owner==null?null:owner.session());
            p.setObject(4,owner==null?null:owner.claim());
            try(var r=p.executeQuery()) {
                while(r.next())rows.add(new LanApiClient.AdReviewItem(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5)));
            }
        }
        return java.util.List.copyOf(rows);
    }

    static byte[] canonical(String kind,byte[] bytes) throws IOException {
        if(bytes==null || bytes.length==0 || bytes.length>MAX_BYTES)
            throw new IllegalArgumentException("Choose an image under 12 MB.");
        // Inspect dimensions before allocating a decoded raster.
        try(var input=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw new IllegalArgumentException("Choose a readable image.");
            var reader=readers.next();
            try {
                reader.setInput(input);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<=0 || height<=0 || width>8000 || height>8000 || (long)width*height>20_000_000)
                    throw new IllegalArgumentException("The image is too large (maximum 20 megapixels and 8000 pixels per side).");
                var image=reader.read(0);AdDraftRenderer.validate(kind,image);
                var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);
                if(output.size()>MAX_BYTES)throw new IllegalArgumentException("The PNG draft exceeds 12 MB.");
                return output.toByteArray();
            } finally {reader.dispose();}
        }
    }

    static void lockProduct(Connection c,long id) throws SQLException {
        try(var p=c.prepareStatement("SELECT product_id FROM products WHERE product_id=? AND is_active=TRUE AND sku<>'SMARTSTOCK-MISC' FOR UPDATE")) {
            p.setLong(1,id);try(var r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("The product is unavailable.");}
        }
    }
    static Draft load(Connection c,long id,String kind) throws SQLException {
        AdDraftRenderer.size(kind);
        try(var p=c.prepareStatement("SELECT preview_png,decision,revision,rejection_reason FROM product_ad_drafts WHERE product_id=? AND image_kind=?")) {
            p.setLong(1,id);p.setString(2,kind);
            try(var r=p.executeQuery()){return r.next()?new Draft(r.getBytes(1),r.getString(2),r.getLong(3),r.getString(4)):null;}
        }
    }
    // The caller holds the product row lock through the draft or gallery commit.
    record Reviewer(UUID session, UUID claim) {}

    record Batch(java.util.List<LanApiClient.AdReviewItem> drafts,boolean waiting) {}

    static void releaseBatch(Connection c,Reviewer owner) throws SQLException {
        try(var p=c.prepareStatement("""
                UPDATE product_ad_drafts SET review_session=NULL,review_claim=NULL,review_until=NULL
                WHERE review_session=? AND review_claim=?
                """)) {
            p.setObject(1,owner.session());p.setObject(2,owner.claim());p.executeUpdate();
        }
    }

    static Batch batch(Connection c,Reviewer owner) throws SQLException {
        if(c.getAutoCommit())throw new SQLException("Review batches require a transaction.");
        // Serialize short allocation requests only. No lock is held while a reviewer works.
        try(var lock=c.createStatement()) {lock.execute("SELECT pg_advisory_xact_lock(812735, 50)");}
        try(var renew=c.prepareStatement("""
                UPDATE product_ad_drafts SET review_until=clock_timestamp()+interval '5 minutes'
                WHERE review_session=? AND review_claim=? AND review_until>clock_timestamp() AND decision='pending'
                """)) {
            renew.setObject(1,owner.session());renew.setObject(2,owner.claim());renew.executeUpdate();
        }
        var current=queue(c,"pending",owner);
        if(current.stream().mapToLong(LanApiClient.AdReviewItem::productId).distinct().count()>10)
            return new Batch(current,false);

        // Lock products in the same order as individual edits, then recheck ownership
        // in a fresh statement after acquiring the locks.
        var ids=new java.util.ArrayList<Long>();
        try(var p=c.prepareStatement("""
                SELECT p.product_id FROM products p
                JOIN (SELECT product_id FROM product_ad_drafts WHERE decision='pending'
                      GROUP BY product_id HAVING max(review_until) IS NULL OR max(review_until)<=clock_timestamp()) d
                  ON d.product_id=p.product_id
                WHERE p.is_active AND p.sku<>'SMARTSTOCK-MISC'
                ORDER BY p.product_id LIMIT 50 FOR UPDATE OF p SKIP LOCKED
                """);var rows=p.executeQuery()) {
            while(rows.next())ids.add(rows.getLong(1));
        }
        if(!ids.isEmpty()) {
            try(var p=c.prepareStatement("""
                    UPDATE product_ad_drafts d SET review_session=?,review_claim=?,
                        review_until=clock_timestamp()+interval '5 minutes'
                    WHERE d.product_id=ANY(?) AND d.decision='pending'
                      AND NOT EXISTS (SELECT 1 FROM product_ad_drafts busy WHERE busy.product_id=d.product_id
                                      AND busy.decision='pending' AND busy.review_until>clock_timestamp())
                    """)) {
                p.setObject(1,owner.session());p.setObject(2,owner.claim());
                p.setArray(3,c.createArrayOf("bigint",ids.toArray()));p.executeUpdate();
            }
        }
        var assigned=queue(c,"pending",owner);
        if(!assigned.isEmpty())return new Batch(assigned,false);
        try(var p=c.createStatement();var rows=p.executeQuery("""
                SELECT 1 FROM product_ad_drafts d JOIN products p ON p.product_id=d.product_id
                WHERE d.decision='pending' AND p.is_active AND p.sku<>'SMARTSTOCK-MISC' LIMIT 1
                """)) {
            return new Batch(assigned,rows.next());
        }
    }

    static void checkProductOwner(Connection c,long id,Reviewer owner) throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT 1 FROM product_ad_drafts WHERE product_id=? AND decision='pending'
                  AND review_until>clock_timestamp() AND (review_session<>? OR review_claim<>?)
                """)) {
            p.setLong(1,id);p.setObject(2,owner.session());p.setObject(3,owner.claim());
            try(var r=p.executeQuery()) {
                if(r.next())throw new IllegalStateException("Another reviewer has this product.");
            }
        }
    }

    static boolean claim(Connection c,long id,String kind,long revision,Reviewer owner) throws SQLException {
        try(var p=c.prepareStatement("""
                UPDATE product_ad_drafts SET review_session=?, review_claim=?,
                    review_until=clock_timestamp()+interval '5 minutes'
                WHERE product_id=? AND image_kind=? AND revision=? AND decision='pending'
                  AND (review_until IS NULL OR review_until<=clock_timestamp()
                       OR (review_session=? AND review_claim=?))
                """)) {
            p.setObject(1,owner.session());p.setObject(2,owner.claim());
            p.setLong(3,id);p.setString(4,kind);p.setLong(5,revision);
            p.setObject(6,owner.session());p.setObject(7,owner.claim());
            return p.executeUpdate()==1;
        }
    }

    static void release(Connection c,long id,String kind,Reviewer owner) throws SQLException {
        try(var p=c.prepareStatement("""
                UPDATE product_ad_drafts SET review_session=NULL,review_claim=NULL,review_until=NULL
                WHERE product_id=? AND image_kind=? AND review_session=? AND review_claim=?
                """)) {
            p.setLong(1,id);p.setString(2,kind);p.setObject(3,owner.session());p.setObject(4,owner.claim());
            p.executeUpdate();
        }
    }

    static void requireClaim(Connection c,long id,String kind,Reviewer owner) throws SQLException {
        try(var p=c.prepareStatement("""
                SELECT 1 FROM product_ad_drafts WHERE product_id=? AND image_kind=?
                  AND review_session=? AND review_claim=? AND review_until>clock_timestamp() AND decision='pending'
                """)) {
            p.setLong(1,id);p.setString(2,kind);p.setObject(3,owner.session());p.setObject(4,owner.claim());
            try(var r=p.executeQuery()) {
                if(!r.next())throw new IllegalStateException("Your reservation expired or changed. Refresh to review again.");
            }
        }
    }

    static void check(Draft draft,long expected,boolean pending) {
        if((draft==null?0:draft.revision())!=expected || (pending&&(draft==null||!"pending".equals(draft.decision()))))
            throw new IllegalStateException("This draft changed on another register. Refresh and review it again.");
    }
    static long save(Connection c,long id,String kind,long expected,int user,byte[] png) throws SQLException {
        lockProduct(c,id);Draft current=load(c,id,kind);check(current,expected,false);
        try(var p=c.prepareStatement("""
                INSERT INTO product_ad_drafts(product_id,image_kind,preview_png,uploaded_by_user_id)
                VALUES(?,?,?,?) ON CONFLICT(product_id,image_kind) DO UPDATE SET
                preview_png=EXCLUDED.preview_png,uploaded_by_user_id=EXCLUDED.uploaded_by_user_id,
                review_session=NULL,review_claim=NULL,review_until=NULL,
                decision='pending',rejection_reason=NULL,reviewed_by_user_id=NULL,revision=product_ad_drafts.revision+1,updated_at=now()
                RETURNING revision
                """)) {
            p.setLong(1,id);p.setString(2,kind);p.setBytes(3,png);p.setInt(4,user);
            try(var r=p.executeQuery()){r.next();return r.getLong(1);}
        }
    }
    static void decide(Connection c,long id,String kind,long revision,int user,String decision) throws SQLException {
        decide(c,id,kind,revision,user,decision,null);
    }
    static String rejectionReason(String reason) {
        String value=reason==null?"":reason.trim();
        if(value.isEmpty()||value.length()>2000)throw new IllegalArgumentException("Enter a rejection reason (1–2000 characters) so the ad can be corrected.");
        return value;
    }
    static void decide(Connection c,long id,String kind,long revision,int user,String decision,String reason) throws SQLException {
        if(!"approved".equals(decision)&&!"rejected".equals(decision))throw new IllegalArgumentException("Invalid decision.");
        String savedReason="rejected".equals(decision)?rejectionReason(reason):null;
        check(load(c,id,kind),revision,true);
        try(var p=c.prepareStatement("UPDATE product_ad_drafts SET review_session=NULL,review_claim=NULL,review_until=NULL,decision=?,reviewed_by_user_id=?,revision=revision+1,updated_at=now(),rejection_reason=? WHERE product_id=? AND image_kind=? AND revision=? AND decision='pending'")) {
            p.setString(1,decision);p.setInt(2,user);p.setString(3,savedReason);p.setLong(4,id);p.setString(5,kind);p.setLong(6,revision);
            if(p.executeUpdate()!=1)throw new IllegalStateException("This draft changed. Refresh and review it again.");
        }
    }
}

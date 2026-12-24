package services;

import data.DatabaseConfig;
import data.DatabaseMode;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/**
 * Temporary bridge for installed servers predating ProductMediaSync.
 * Run with the bridge first on the installed app classpath. New applications
 * supply their own approval hooks, so the bridge becomes idle on upgrade.
 */
public final class MediaApprovalBridge {
    private MediaApprovalBridge() {}

    public static void main(String[] args) throws Exception {
        int location=Integer.parseInt(args[0]);
        Instant start=Instant.parse(args[1]);
        Path status=Path.of("media-status-"+location+".txt");
        try {
            if (Collections.list(MediaApprovalBridge.class.getClassLoader()
                    .getResources("services/ProductMediaSync.class")).size()>1) {
                Files.writeString(status,Instant.now()+" native support installed");
                return;
            }
            DatabaseConfig cfg=DatabaseConfig.load();
            if (cfg.mode()!=DatabaseMode.SERVER || !Integer.valueOf(location).equals(cfg.locationId())
                    || !DatabaseConfig.isLoopbackJdbcUrl(cfg.jdbcUrl()) || (location!=1 && location!=2))
                throw new IllegalStateException("Wrong server profile");
            try (Connection c=DriverManager.getConnection(cfg.jdbcUrl(),cfg.dbUser(),cfg.dbPassword());
                 Statement s=c.createStatement()) {
                s.execute("SET lock_timeout='3s'");
                s.execute("SET statement_timeout='30s'");
                try (var r=s.executeQuery("SELECT pg_try_advisory_lock(728493,271)")) {
                    if (!r.next() || !r.getBoolean(1)) return;
                }
                int handled;
                if (location==1) {
                    handled=announcePending(c,start);
                } else {
                    handled=CrossStoreProductSyncService.applyMediaInbox(c,location);
                }
                String report=Instant.now()+" store="+location+" handled="+handled;
                Files.writeString(status,report);
                System.out.println(report);
            }
        } catch (Exception e) {
            Files.writeString(status,Instant.now()+" failure="+e.getClass().getSimpleName());
            throw e;
        }
    }

    // The original approval timestamp is also the deduplication key. Only
    // currently attached, approved assets created after the repair qualify.
    private static int announcePending(Connection c,Instant start) throws SQLException {
        try (var p=c.prepareStatement("""
                WITH approved AS (
                  SELECT product_id,'main' AS kind,reference,0 AS width,0 AS height,updated_at AS approved_at
                  FROM catalog_studio_reviews WHERE decision='imported' AND product_id>0
                  UNION ALL
                  SELECT product_id,image_kind,image_reference,pixel_width,pixel_height,approved_at
                  FROM product_image_coverage
                )
                INSERT INTO sync_outbox(event_type,location_id,origin_location_id,payload)
                SELECT 'PRODUCT_UPDATED',1,1,jsonb_build_object(
                    'media_product_id',p.product_id,'catalog_uid',p.catalog_uid,'location_id',1,
                    'catalog_updated_at',p.updated_at,'approved_at',a.approved_at,
                    'kind',a.kind,'reference',a.reference,'width',a.width,'height',a.height)
                FROM approved a JOIN products p USING(product_id)
                JOIN image_assets i ON 'smartstock-asset:'||i.asset_id=a.reference
                WHERE p.is_active AND p.sku<>'SMARTSTOCK-MISC' AND a.approved_at>=?
                  AND i.category='PRODUCT' AND i.access_level='PUBLIC' AND i.cloud_status='PRESENT'
                  AND i.lifecycle_status NOT IN ('DELETED','DELETE_PENDING')
                  AND a.reference LIKE 'smartstock-asset:%'
                  AND (a.reference=p.image_url OR (a.kind<>'main' AND jsonb_exists(p.additional_image_urls,a.reference)))
                  AND NOT EXISTS(SELECT 1 FROM sync_outbox o WHERE o.event_type='PRODUCT_UPDATED'
                    AND o.payload->>'media_product_id'=p.product_id::text AND o.payload->>'kind'=a.kind
                    AND o.payload->>'reference'=a.reference AND (o.payload->>'approved_at')::timestamptz=a.approved_at)
                """)) {
            p.setTimestamp(1,Timestamp.from(start));
            return p.executeUpdate();
        }
    }
}

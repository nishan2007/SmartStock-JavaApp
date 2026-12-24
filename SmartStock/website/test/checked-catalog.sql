-- Optional read-only input for the staff preview on older store servers.
-- Run only as an authorized operator on the Skeldon server. Never grant
-- database access to a register. Output is limited to public ID / SKU pairs
-- for active Rose Hall products without an inventory entry in this generation.
WITH generation AS (
  SELECT st.source_location_id, st.refreshed_at
  FROM sync_cross_store_inventory_status st
  JOIN sync_cross_store_refresh r USING (source_location_id)
  WHERE st.source_location_id=2 AND st.status='CURRENT'
    AND lower(replace(st.store_name,' ',''))='rosehall'
    AND r.generation_id IS NOT NULL AND st.refreshed_at=r.source_completed_at
    AND r.successful_refresh_at BETWEEN now()-interval '15 minutes' AND now()+interval '1 minute'
    AND 2=(
      SELECT count(*) FROM sync_cross_store_table_state t
      WHERE t.source_location_id=st.source_location_id AND t.table_name IN ('inventory','products')
        AND t.row_count=(SELECT count(*) FROM sync_cross_store_source_rows x
                         WHERE x.source_location_id=t.source_location_id AND x.table_name=t.table_name)
    )
), branch AS (
  SELECT r.row_data AS product, count(*) OVER (PARTITION BY r.row_data->>'catalog_uid') AS copies
  FROM generation g JOIN sync_cross_store_source_rows r USING (source_location_id)
  WHERE r.table_name='products'
), matches AS (
  SELECT p.product_id,p.sku
  FROM storefront.products w JOIN products p ON p.product_id=w.product_id
  JOIN branch b ON b.product->>'catalog_uid'=p.catalog_uid::text AND b.copies=1
  WHERE w.location_id=1 AND w.published AND p.is_active AND p.product_type='INVENTORY'
    AND b.product->>'is_active'='true' AND b.product->>'product_type'='INVENTORY'
    AND btrim(p.sku)<>'' AND b.product->>'sku'=p.sku AND b.product->>'name'=p.name
    AND coalesce(b.product->>'color','')=coalesce(p.color,'')
    AND (coalesce(b.product->>'size','')='' OR coalesce(p.size,'')='' OR b.product->>'size'=p.size)
    AND b.product->>'product_id' IS NOT NULL
    AND NOT EXISTS (
      SELECT 1 FROM sync_cross_store_source_rows i
      WHERE i.source_location_id=2 AND i.table_name='inventory'
        AND i.row_data->>'location_id'='2'
        AND i.row_data->>'product_id'=b.product->>'product_id'
    )
)
SELECT jsonb_build_object(
  'storeId',source_location_id,'listingStoreId',1,'capturedAt',refreshed_at,
  'activeWithoutBalance',coalesce((SELECT jsonb_agg(jsonb_build_array(product_id,sku) ORDER BY product_id)
                                  FROM matches),'[]'::jsonb)
) AS review
FROM generation;

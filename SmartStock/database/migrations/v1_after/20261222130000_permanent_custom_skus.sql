-- Existing identifiers travel with the record, including on reference imports.
DROP TRIGGER IF EXISTS custom_order_items_refresh_variant_skus ON public.custom_order_items;
DROP TRIGGER IF EXISTS custom_order_items_set_sku ON public.custom_order_items;
DROP TRIGGER IF EXISTS custom_order_item_variants_set_sku ON public.custom_order_item_variants;
DROP FUNCTION IF EXISTS public.refresh_custom_order_variant_skus_for_item();

CREATE OR REPLACE FUNCTION public.assign_permanent_custom_sku() RETURNS trigger
    LANGUAGE plpgsql SET search_path TO 'public', 'pg_temp'
AS $$
DECLARE
    prefix text;
    parent_name text;
    next_number bigint;
BEGIN
    IF TG_OP = 'UPDATE' AND NULLIF(btrim(OLD.sku), '') IS NOT NULL THEN
        NEW.sku := OLD.sku;
        RETURN NEW;
    END IF;
    IF NULLIF(btrim(NEW.sku), '') IS NOT NULL THEN
        RETURN NEW;
    END IF;

    IF TG_TABLE_NAME = 'custom_order_items' THEN
        prefix := custom_order_sku_prefix(NEW.item_name);
    ELSE
        SELECT item_name INTO parent_name FROM custom_order_items WHERE custom_item_id = NEW.custom_item_id;
        prefix := custom_order_variant_sku_prefix(parent_name, NEW.variant_name);
    END IF;

    -- Reserve recovered labels too, even when the last item with this prefix was renamed.
    PERFORM pg_advisory_xact_lock(hashtext('custom_sku'), hashtext(prefix));
    SELECT COALESCE(max(substring(code FROM length(prefix)+2)::bigint),0)+1 INTO next_number
    FROM (
        SELECT sku AS code FROM custom_order_items
        UNION ALL SELECT sku FROM custom_order_item_variants
        -- Variant editors store extra barcodes without punctuation.
        UNION ALL SELECT prefix || '-' || right(normalized,4)
        FROM (
            SELECT upper(regexp_replace(barcode, '[[:space:]-]+', '', 'g')) AS normalized
            FROM (
                SELECT barcode FROM custom_order_item_barcodes
                UNION ALL SELECT barcode FROM custom_order_item_variant_barcodes
                UNION ALL SELECT barcode FROM custom_order_items
                UNION ALL SELECT barcode FROM custom_order_item_variants
            ) labels
        ) codes WHERE normalized ~ ('^' || prefix || '[0-9]{4}$')
    ) reserved
    WHERE code ~* ('^' || prefix || '-[0-9]{4,9}$');
    NEW.sku := prefix || '-' || lpad(next_number::text, greatest(4,length(next_number::text)), '0');
    RETURN NEW;
END;
$$;

CREATE TRIGGER custom_order_items_set_sku BEFORE INSERT OR UPDATE OF sku, item_name
    ON public.custom_order_items FOR EACH ROW EXECUTE FUNCTION public.assign_permanent_custom_sku();
CREATE TRIGGER custom_order_item_variants_set_sku BEFORE INSERT OR UPDATE OF sku, variant_name, custom_item_id
    ON public.custom_order_item_variants FOR EACH ROW EXECUTE FUNCTION public.assign_permanent_custom_sku();

-- Only generated SKUs backed by a single historical owner are eligible.
-- Keep current codes and all transaction snapshots unchanged.
WITH history AS (
    SELECT custom_item_id, custom_variant_id, sku_snapshot AS sku FROM public.sale_items
    -- Quotation editors save the parent SKU even when a size is selected. Invoices copy it.
    UNION ALL SELECT custom_item_id, NULL::bigint, sku FROM public.quotation_lines
    UNION ALL SELECT custom_item_id, NULL::bigint, sku FROM public.invoice_lines
), unique_codes AS (
    SELECT upper(trim(sku)) AS code, min(custom_item_id) AS item_id, min(custom_variant_id) AS variant_id
    FROM history
    WHERE upper(trim(sku)) ~ '^[A-Z0-9]{1,4}-[0-9]{4}$'
    GROUP BY upper(trim(sku))
    HAVING count(DISTINCT (custom_item_id, custom_variant_id)) = 1
), occupied AS (
    SELECT sku AS code FROM public.products
    UNION ALL SELECT barcode FROM public.products
    UNION ALL SELECT barcode FROM public.product_barcodes
    UNION ALL SELECT barcode FROM public.product_groups
    UNION ALL SELECT jsonb_array_elements_text(additional_barcodes) FROM public.product_groups
    UNION ALL SELECT sku FROM public.custom_order_items
    UNION ALL SELECT barcode FROM public.custom_order_items
    UNION ALL SELECT barcode FROM public.custom_order_item_barcodes
    UNION ALL SELECT sku FROM public.custom_order_item_variants
    UNION ALL SELECT barcode FROM public.custom_order_item_variants
    UNION ALL SELECT barcode FROM public.custom_order_item_variant_barcodes
), recoverable AS (
    SELECT h.* FROM unique_codes h JOIN public.custom_order_items i ON i.custom_item_id=h.item_id
    WHERE NOT EXISTS (
        SELECT 1 FROM occupied o
        WHERE upper(regexp_replace(o.code, '[[:space:]-]+', '', 'g')) = replace(h.code, '-', '')
    )
), items AS (
    INSERT INTO public.custom_order_item_barcodes(custom_item_id,barcode)
    SELECT item_id,code FROM recoverable WHERE variant_id IS NULL
    ON CONFLICT (barcode) DO NOTHING
)
INSERT INTO public.custom_order_item_variant_barcodes(custom_variant_id,barcode)
SELECT r.variant_id,r.code FROM recoverable r JOIN public.custom_order_item_variants v
  ON v.custom_variant_id=r.variant_id AND v.custom_item_id=r.item_id
ON CONFLICT (barcode) DO NOTHING;

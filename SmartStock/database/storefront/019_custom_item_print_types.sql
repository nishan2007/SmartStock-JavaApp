-- Production methods belong to the parent, independently of website groups and designer settings.
CREATE TABLE IF NOT EXISTS storefront.custom_item_print_types (
    custom_item_id bigint NOT NULL REFERENCES public.custom_order_items(custom_item_id) ON DELETE CASCADE,
    print_type text NOT NULL,
    PRIMARY KEY (custom_item_id, print_type)
);
REVOKE ALL ON storefront.custom_item_print_types FROM PUBLIC;

WITH source AS (
    SELECT i.*, lower(btrim(c.name)) AS group_name, lower(btrim(t.name)) AS type_name
    FROM public.custom_order_items i
    LEFT JOIN public.item_types t ON t.item_type_id=i.item_type_id
    LEFT JOIN storefront.custom_item_category_assignments a ON a.custom_item_id=i.custom_item_id
    LEFT JOIN storefront.custom_item_categories c ON c.category_id=a.category_id
    WHERE NOT i.is_archived AND NOT EXISTS (SELECT 1 FROM storefront.schema_version WHERE version=19)
)
INSERT INTO storefront.custom_item_print_types(custom_item_id,print_type)
SELECT custom_item_id, unnest(CASE
    WHEN type_name='sash' OR lower(btrim(item_name))='sash'
        THEN ARRAY['HTV','EMBROIDERY','TRANSFER_PAPER']
    WHEN is_shirt OR type_name IN ('shirt','shirts','t-shirt','t-shirts','collar shirt','polo shirt')
        THEN ARRAY['HTV','EMBROIDERY','TRANSFER_PAPER','SCREEN_PRINTING']
    WHEN is_sublimation THEN ARRAY['SUBLIMATION']
    WHEN is_laser THEN ARRAY['LASER']
    WHEN is_large_format_printing THEN ARRAY['LARGE_FORMAT']
    WHEN is_business_cards OR group_name='business stationery' THEN ARRAY['DOCUMENT']
    WHEN group_name='stickers & labels' THEN ARRAY['PRINT_CUT']
    WHEN group_name='vinyl cutting' THEN ARRAY['ADHESIVE_VINYL']
    WHEN group_name='heat transfer vinyl (htv)' THEN ARRAY['HTV']
    WHEN group_name='adhesive vinyl' THEN ARRAY['ADHESIVE_VINYL']
    WHEN group_name='embroidery' THEN ARRAY['EMBROIDERY']
    WHEN group_name='transfer paper' THEN ARRAY['TRANSFER_PAPER']
    WHEN group_name='screen printing' THEN ARRAY['SCREEN_PRINTING']
    WHEN group_name='dtf printing' THEN ARRAY['DTF']
    WHEN group_name='sublimation' THEN ARRAY['SUBLIMATION']
    WHEN group_name='uv printing' THEN ARRAY['UV']
    WHEN group_name='laser engraving' THEN ARRAY['LASER']
    WHEN group_name='large format printing' THEN ARRAY['LARGE_FORMAT']
    WHEN group_name='document printing' THEN ARRAY['DOCUMENT']
    WHEN group_name='photo printing & framing' THEN ARRAY['PHOTO']
    WHEN group_name='print & cut' THEN ARRAY['PRINT_CUT']
    WHEN group_name='3d printing' THEN ARRAY['THREE_D']
    WHEN group_name='binding & finishing' THEN ARRAY['FINISHING']
    ELSE ARRAY[]::text[]
END)
FROM source ON CONFLICT DO NOTHING;
INSERT INTO storefront.schema_version(version) VALUES(19) ON CONFLICT DO NOTHING;

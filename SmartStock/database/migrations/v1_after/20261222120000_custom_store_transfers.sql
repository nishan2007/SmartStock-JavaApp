ALTER TABLE public.store_transfer_items
    ALTER COLUMN product_id DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS custom_item_id bigint REFERENCES public.custom_order_items(custom_item_id),
    ADD COLUMN IF NOT EXISTS custom_variant_id bigint REFERENCES public.custom_order_item_variants(custom_variant_id);

ALTER TABLE public.store_transfer_items DROP CONSTRAINT IF EXISTS store_transfer_item_kind;
ALTER TABLE public.store_transfer_items ADD CONSTRAINT store_transfer_item_kind CHECK (
    (product_id IS NOT NULL AND custom_item_id IS NULL AND custom_variant_id IS NULL)
    OR (product_id IS NULL AND custom_item_id IS NOT NULL)
);

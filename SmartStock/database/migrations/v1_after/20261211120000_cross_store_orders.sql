ALTER TABLE public.custom_orders ADD COLUMN IF NOT EXISTS assigned_store_id integer REFERENCES public.locations(location_id);
ALTER TABLE public.custom_order_line_deliveries ADD COLUMN IF NOT EXISTS delivery_store_id integer REFERENCES public.locations(location_id);

CREATE INDEX IF NOT EXISTS custom_orders_assigned_store_idx
    ON public.custom_orders (assigned_store_id, location_id, custom_order_id)
    WHERE assigned_store_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS custom_order_line_deliveries_store_idx
    ON public.custom_order_line_deliveries (delivery_store_id) WHERE delivery_store_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS public.cross_store_order_views (
    origin_store_id integer NOT NULL REFERENCES public.locations(location_id),
    assigned_store_id integer NOT NULL REFERENCES public.locations(location_id),
    order_id bigint NOT NULL CHECK (order_id > 0),
    order_number text NOT NULL,
    row_data jsonb NOT NULL,
    snapshot jsonb,
    snapshot_at timestamptz,
    synced_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (origin_store_id, assigned_store_id, order_id),
    CHECK (origin_store_id <> assigned_store_id)
);
CREATE INDEX IF NOT EXISTS cross_store_order_views_lookup_idx
    ON public.cross_store_order_views (assigned_store_id, upper(order_number));

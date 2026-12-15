ALTER TABLE public.custom_order_lines
    ADD COLUMN IF NOT EXISTS stock_source_store_id integer REFERENCES public.locations(location_id);
CREATE INDEX IF NOT EXISTS custom_order_lines_stock_store_idx
    ON public.custom_order_lines(stock_source_store_id) WHERE stock_source_store_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS public.cross_store_order_stock_jobs (
    operation_id uuid PRIMARY KEY,
    order_id bigint NOT NULL REFERENCES public.custom_orders(custom_order_id),
    origin_store_id integer NOT NULL REFERENCES public.locations(location_id),
    target_store_id integer NOT NULL REFERENCES public.locations(location_id),
    action text NOT NULL CHECK (action IN ('ASSIGN','RESTOCK')),
    payload jsonb NOT NULL,
    state text NOT NULL DEFAULT 'QUEUED' CHECK (state IN ('QUEUED','COMPLETE','REJECTED')),
    error text,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS cross_store_order_stock_assignment_idx
    ON public.cross_store_order_stock_jobs(order_id) WHERE action='ASSIGN' AND state='QUEUED';
CREATE INDEX IF NOT EXISTS cross_store_order_stock_pending_idx
    ON public.cross_store_order_stock_jobs(origin_store_id,created_at) WHERE state='QUEUED';

CREATE TABLE IF NOT EXISTS public.cross_store_order_stock_receipts (
    operation_id uuid PRIMARY KEY,
    origin_store_id integer NOT NULL REFERENCES public.locations(location_id),
    body_hash text NOT NULL,
    error text,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.cross_store_order_stock_allocations (
    origin_store_id integer NOT NULL REFERENCES public.locations(location_id),
    order_id bigint NOT NULL,
    line_id bigint NOT NULL,
    part_index integer NOT NULL,
    kind text NOT NULL,
    item_id bigint NOT NULL,
    variant_id bigint,
    quantity integer NOT NULL CHECK (quantity > 0),
    PRIMARY KEY(origin_store_id,order_id,line_id,part_index)
);

CREATE OR REPLACE FUNCTION public.require_cross_store_order_ready()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE guarded_order bigint;
BEGIN
    guarded_order:=CASE WHEN TG_OP='INSERT' THEN NEW.custom_order_id ELSE OLD.custom_order_id END;
    IF EXISTS (SELECT 1 FROM public.cross_store_order_stock_jobs
               WHERE order_id=guarded_order AND action='ASSIGN' AND state='QUEUED') THEN
        RAISE EXCEPTION 'Stock assignment is pending at the other store. Reload the order before making another change.'
            USING ERRCODE='22023';
    END IF;
    IF TG_TABLE_NAME='custom_order_lines' AND EXISTS (
            SELECT 1 FROM public.cross_store_order_till_results
            WHERE order_id=guarded_order AND acknowledged_at IS NULL) THEN
        RAISE EXCEPTION 'A register transaction is pending at the other store.' USING ERRCODE='22023';
    END IF;
    IF TG_OP='DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS cross_store_order_ready ON public.custom_orders;
CREATE TRIGGER cross_store_order_ready BEFORE UPDATE ON public.custom_orders
    FOR EACH ROW EXECUTE FUNCTION public.require_cross_store_order_ready();
DROP TRIGGER IF EXISTS cross_store_order_ready ON public.custom_order_lines;
CREATE TRIGGER cross_store_order_ready BEFORE INSERT OR UPDATE OR DELETE ON public.custom_order_lines
    FOR EACH ROW EXECUTE FUNCTION public.require_cross_store_order_ready();

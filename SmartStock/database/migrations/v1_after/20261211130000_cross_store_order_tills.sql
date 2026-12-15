ALTER TABLE public.custom_order_payments
    ADD COLUMN IF NOT EXISTS payment_store_id integer REFERENCES public.locations(location_id);

CREATE TABLE IF NOT EXISTS public.cross_store_order_till_requests (
    operation_id uuid PRIMARY KEY,
    local_store_id integer NOT NULL REFERENCES public.locations(location_id),
    origin_store_id integer NOT NULL REFERENCES public.locations(location_id),
    order_id bigint NOT NULL,
    drawer_session_id bigint REFERENCES public.cash_drawer_sessions(cash_drawer_session_id),
    actor_name text NOT NULL,
    request jsonb NOT NULL,
    state text NOT NULL DEFAULT 'QUEUED' CHECK (state IN ('QUEUED','POSTED','COMPLETE','REJECTED')),
    result jsonb,
    posted_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS cross_store_order_till_one_pending_idx
    ON public.cross_store_order_till_requests(origin_store_id,order_id)
    WHERE state IN ('QUEUED','POSTED');
CREATE INDEX IF NOT EXISTS cross_store_order_till_drawer_idx
    ON public.cross_store_order_till_requests(drawer_session_id);

CREATE TABLE IF NOT EXISTS public.cross_store_order_till_results (
    operation_id uuid PRIMARY KEY,
    order_id bigint NOT NULL REFERENCES public.custom_orders(custom_order_id),
    acting_store_id integer NOT NULL REFERENCES public.locations(location_id),
    request_sha256 text NOT NULL,
    result jsonb NOT NULL,
    acknowledged_at timestamptz
);
CREATE INDEX IF NOT EXISTS cross_store_order_till_result_pending_idx
    ON public.cross_store_order_till_results(order_id) WHERE acknowledged_at IS NULL;

CREATE OR REPLACE FUNCTION public.require_cross_store_order_till_ack()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.cross_store_order_till_results
               WHERE order_id=OLD.custom_order_id AND acknowledged_at IS NULL) THEN
        RAISE EXCEPTION 'The other store is still confirming an order transaction. Reload the order before making another change.'
            USING ERRCODE='22023';
    END IF;
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS cross_store_order_till_ack ON public.custom_orders;
CREATE TRIGGER cross_store_order_till_ack BEFORE UPDATE ON public.custom_orders
    FOR EACH ROW EXECUTE FUNCTION public.require_cross_store_order_till_ack();

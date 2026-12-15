-- Local transaction receipts for authenticated store-to-store key changes.
CREATE TABLE IF NOT EXISTS public.store_key_peer_requests (
    origin_location_id integer NOT NULL,
    request_id uuid NOT NULL,
    request_hash text NOT NULL,
    result jsonb,
    PRIMARY KEY (origin_location_id, request_id)
);
ALTER TABLE public.store_key_peer_requests ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.store_key_peer_requests FROM PUBLIC;

CREATE TABLE IF NOT EXISTS public.deckers_tv_screens (
    screen_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    location_id integer NOT NULL REFERENCES public.locations(location_id),
    device_id uuid NOT NULL REFERENCES public.devices(device_id) ON DELETE CASCADE,
    output_key varchar(160) NOT NULL,
    label varchar(64) NOT NULL DEFAULT '',
    product_ids integer[] NOT NULL DEFAULT '{}' CHECK (cardinality(product_ids) <= 200),
    seconds integer NOT NULL DEFAULT 10 CHECK (seconds BETWEEN 3 AND 120),
    enabled boolean NOT NULL DEFAULT false,
    revision bigint NOT NULL DEFAULT 0,
    last_seen timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (location_id, device_id, output_key)
);

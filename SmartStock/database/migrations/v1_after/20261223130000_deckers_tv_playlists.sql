CREATE TABLE IF NOT EXISTS public.deckers_tv_playlists (
    location_id integer NOT NULL REFERENCES public.locations(location_id),
    playlist_id uuid NOT NULL DEFAULT gen_random_uuid(),
    name varchar(64) NOT NULL CHECK (btrim(name) <> ''),
    product_ids integer[] NOT NULL CHECK (cardinality(product_ids) BETWEEN 1 AND 200),
    revision bigint NOT NULL DEFAULT 1,
    PRIMARY KEY (location_id, playlist_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS deckers_tv_playlist_names
    ON public.deckers_tv_playlists(location_id, lower(name));

ALTER TABLE public.deckers_tv_screens ADD COLUMN IF NOT EXISTS playlist_id uuid;
ALTER TABLE public.deckers_tv_screens ADD COLUMN IF NOT EXISTS catalog_ads boolean NOT NULL DEFAULT false;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.deckers_tv_screens'::regclass
                   AND conname='deckers_tv_playlist_fk') THEN
        ALTER TABLE public.deckers_tv_screens ADD CONSTRAINT deckers_tv_playlist_fk
            FOREIGN KEY (location_id, playlist_id) REFERENCES public.deckers_tv_playlists(location_id, playlist_id);
    END IF;
END $$;

ALTER TABLE public.deckers_tv_screens ADD COLUMN IF NOT EXISTS presentation jsonb
    NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(presentation) = 'object');

ALTER TABLE public.devices ADD COLUMN IF NOT EXISTS auto_launch_enabled boolean NOT NULL DEFAULT false;

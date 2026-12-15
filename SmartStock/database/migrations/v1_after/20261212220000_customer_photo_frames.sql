ALTER TABLE public.customer_files
 ADD COLUMN IF NOT EXISTS photo_frames jsonb,
 ADD COLUMN IF NOT EXISTS profile_preview bytea,
 ADD COLUMN IF NOT EXISTS card_photo_ref text;

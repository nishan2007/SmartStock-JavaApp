ALTER TABLE public.product_ad_drafts
 ADD COLUMN IF NOT EXISTS review_session uuid,
 ADD COLUMN IF NOT EXISTS review_claim uuid,
 ADD COLUMN IF NOT EXISTS review_until timestamptz;

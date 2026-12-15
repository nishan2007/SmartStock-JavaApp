ALTER TABLE IF EXISTS public.company_customization
    ADD COLUMN IF NOT EXISTS display_on_minute integer NOT NULL DEFAULT 420
        CONSTRAINT company_customization_display_on_minute_chk CHECK (display_on_minute BETWEEN 0 AND 1439),
    ADD COLUMN IF NOT EXISTS display_off_minute integer NOT NULL DEFAULT 1050
        CONSTRAINT company_customization_display_off_minute_chk
        CHECK (display_off_minute BETWEEN 0 AND 1439 AND display_off_minute <> display_on_minute);

ALTER TABLE public.quotations
    ADD COLUMN IF NOT EXISTS usd_exchange_rate numeric(12,6)
    CONSTRAINT quotations_usd_exchange_rate_positive CHECK (usd_exchange_rate > 0 AND usd_exchange_rate < 'NaN'::numeric);

ALTER TABLE public.invoices
    ADD COLUMN IF NOT EXISTS usd_exchange_rate numeric(12,6)
    CONSTRAINT invoices_usd_exchange_rate_positive CHECK (usd_exchange_rate > 0 AND usd_exchange_rate < 'NaN'::numeric);

ALTER TABLE public.expenses
    ADD COLUMN IF NOT EXISTS representative_name text,
    ADD COLUMN IF NOT EXISTS signature_png bytea;

ALTER TABLE public.custom_orders DROP CONSTRAINT IF EXISTS custom_orders_payment_method_chk;
ALTER TABLE public.custom_orders ADD CONSTRAINT custom_orders_payment_method_chk
    CHECK (payment_method IN ('CASH','CARD','CHEQUE','MMG','ACCOUNT','STORE_EXPENSE'));

ALTER TABLE public.custom_orders
    DROP CONSTRAINT IF EXISTS custom_orders_amount_paid_chk;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid='public.custom_orders'::regclass AND conname='custom_orders_payment_balance_chk'
    ) THEN
        ALTER TABLE public.custom_orders ADD CONSTRAINT custom_orders_payment_balance_chk
            CHECK (amount_paid >= 0 AND balance_due >= -amount_paid);
    END IF;
END
$$;

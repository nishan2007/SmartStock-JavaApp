CREATE TABLE IF NOT EXISTS public.customer_credit_holds (
    customer_uuid uuid PRIMARY KEY,
    credit_on_hold boolean NOT NULL,
    updated_at timestamptz NOT NULL
);

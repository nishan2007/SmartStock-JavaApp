-- Store-local originals are covered by the same PostgreSQL backup as their accounts.
CREATE TABLE IF NOT EXISTS public.customer_files (
 file_id uuid PRIMARY KEY,
 customer_id integer NOT NULL REFERENCES public.customer_accounts(customer_id),
 uploaded_by integer NOT NULL,
 filename text NOT NULL,
 size_bytes bigint NOT NULL CHECK (size_bytes BETWEEN 1 AND 524288000),
 received bigint NOT NULL DEFAULT 0,
 updated_at timestamptz NOT NULL DEFAULT now(),
 completed_at timestamptz,
 sha256 text,
 preview bytea,
 photo_ref text
);
CREATE INDEX IF NOT EXISTS customer_files_account ON public.customer_files(customer_id,completed_at DESC);
CREATE INDEX IF NOT EXISTS customer_files_pending ON public.customer_files(updated_at) WHERE completed_at IS NULL;
CREATE TABLE IF NOT EXISTS public.customer_file_chunks (
 file_id uuid REFERENCES public.customer_files(file_id) ON DELETE CASCADE,
 byte_offset bigint NOT NULL,
 payload bytea NOT NULL CHECK (octet_length(payload) BETWEEN 1 AND 524288),
 PRIMARY KEY(file_id,byte_offset)
);
DROP TRIGGER IF EXISTS customer_files_redirect ON public.customer_files;
CREATE TRIGGER customer_files_redirect BEFORE INSERT OR UPDATE OF customer_id ON public.customer_files
 FOR EACH ROW EXECUTE FUNCTION public.redirect_merged_customer_reference('customer_id','ID');

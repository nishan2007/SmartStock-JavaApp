CREATE TABLE IF NOT EXISTS public.lan_support_devices (
    device_id uuid PRIMARY KEY REFERENCES public.devices(device_id) ON DELETE CASCADE,
    machine_id text NOT NULL UNIQUE,
    address text,
    seen_at timestamptz,
    host_key text,
    operator_key text,
    maintenance_device_id uuid REFERENCES public.lan_support_devices(device_id) ON DELETE SET NULL,
    CHECK (machine_id ~ '^[0-9a-f]{64}$'),
    CHECK (maintenance_device_id IS DISTINCT FROM device_id)
);
CREATE INDEX IF NOT EXISTS lan_support_maintenance_idx
    ON public.lan_support_devices (maintenance_device_id) WHERE maintenance_device_id IS NOT NULL;

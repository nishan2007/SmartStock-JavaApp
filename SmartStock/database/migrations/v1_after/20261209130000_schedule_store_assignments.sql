ALTER TABLE public.employee_schedule_assignments
    ADD COLUMN IF NOT EXISTS origin_location_id integer
        REFERENCES public.locations(location_id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS employee_schedule_origin_date_idx
    ON public.employee_schedule_assignments (origin_location_id, work_date)
    WHERE origin_location_id IS NOT NULL;

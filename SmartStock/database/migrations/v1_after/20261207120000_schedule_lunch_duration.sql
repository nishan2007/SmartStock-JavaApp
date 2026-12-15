ALTER TABLE public.employee_schedule_assignments
    ADD COLUMN IF NOT EXISTS lunch_duration_minutes integer DEFAULT 45 NOT NULL
        CONSTRAINT employee_schedule_lunch_duration_check CHECK (lunch_duration_minutes IN (30, 45));

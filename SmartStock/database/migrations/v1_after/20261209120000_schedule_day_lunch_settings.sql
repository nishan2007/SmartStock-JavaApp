ALTER TABLE public.employee_schedule_assignments
    ADD COLUMN IF NOT EXISTS day_first_lunch time without time zone
        CONSTRAINT employee_schedule_first_lunch_check CHECK (day_first_lunch BETWEEN TIME '11:30' AND TIME '14:00'
            AND EXTRACT(MINUTE FROM day_first_lunch)::integer % 15 = 0 AND EXTRACT(SECOND FROM day_first_lunch) = 0),
    ADD COLUMN IF NOT EXISTS day_minimum_working integer
        CONSTRAINT employee_schedule_minimum_working_check CHECK (day_minimum_working > 0);

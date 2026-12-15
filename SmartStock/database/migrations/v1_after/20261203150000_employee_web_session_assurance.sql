ALTER TABLE public.employee_web_sessions
    ADD COLUMN IF NOT EXISTS auth_assurance text CHECK (auth_assurance IN ('aal1', 'aal2'));

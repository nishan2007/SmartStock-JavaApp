CREATE TABLE IF NOT EXISTS public.studio_image_gen_sessions (
    id uuid PRIMARY KEY,
    location_id integer NOT NULL,
    user_id integer NOT NULL,
    title varchar(100) NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS studio_image_gen_owner_idx
    ON public.studio_image_gen_sessions (location_id, user_id, updated_at DESC, id);

CREATE TABLE IF NOT EXISTS public.studio_image_gen_jobs (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES public.studio_image_gen_sessions(id) ON DELETE CASCADE,
    prompt text NOT NULL,
    shape varchar(12) NOT NULL CHECK (shape IN ('SQUARE', 'PORTRAIT', 'LANDSCAPE')),
    reference_count integer NOT NULL CHECK (reference_count BETWEEN 0 AND 3),
    status varchar(12) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETE', 'FAILED', 'CANCELED')),
    message text NOT NULL DEFAULT '',
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS studio_image_gen_session_jobs_idx
    ON public.studio_image_gen_jobs (session_id, created_at, id);
CREATE INDEX IF NOT EXISTS studio_image_gen_active_jobs_idx
    ON public.studio_image_gen_jobs (status) WHERE status IN ('QUEUED', 'RUNNING');

INSERT INTO public.permissions (permission_key, permission_name, description, permission_group, permission_subgroup)
VALUES ('GENERATE_STUDIO_IMAGES', 'Generate images', 'Generate and edit images and access private Image Gen history.', 'SmartStudio', 'Image Gen')
ON CONFLICT (permission_key) DO NOTHING;

INSERT INTO public.role_permissions (role_id, permission_id, updated_at)
SELECT r.role_id, p.permission_id, CURRENT_TIMESTAMP FROM public.roles r CROSS JOIN public.permissions p
WHERE upper(r.role_name) = 'ADMIN' AND p.permission_key = 'GENERATE_STUDIO_IMAGES'
ON CONFLICT (role_id, permission_id) DO NOTHING;

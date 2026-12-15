INSERT INTO public.permissions (permission_key, permission_name, description, permission_group, permission_subgroup)
VALUES ('GENERATE_STUDIO_IMAGES', 'Generate images', 'Generate and edit images and access private Image Gen history.', 'SmartStudio', 'Image Gen')
ON CONFLICT (permission_key) DO NOTHING;

INSERT INTO public.role_permissions (role_id, permission_id, updated_at)
SELECT r.role_id, p.permission_id, CURRENT_TIMESTAMP FROM public.roles r CROSS JOIN public.permissions p
WHERE upper(r.role_name) = 'ADMIN' AND p.permission_key = 'GENERATE_STUDIO_IMAGES'
ON CONFLICT (role_id, permission_id) DO NOTHING;

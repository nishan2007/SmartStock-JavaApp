INSERT INTO public.permissions(permission_key,permission_name,description,permission_group,permission_subgroup)
VALUES
 ('RESET_TEMPLATE_QUEUE_CODE','Reset template submission access codes','Reset organization submission codes and invalidate website sessions.','SmartStudio','Submissions'),
 ('PROCESS_TEMPLATE_SUBMISSIONS','Process template submissions','Review and print organization template submissions.','SmartStudio','Submissions'),
 ('REPRINT_STUDIO_RECORDS','View and reprint saved records','Open saved badge records and portraits from shared SmartStudio templates the employee can access.','SmartStudio','Saved Records')
ON CONFLICT(permission_key) DO UPDATE
SET permission_group=EXCLUDED.permission_group, permission_subgroup=EXCLUDED.permission_subgroup
WHERE (permissions.permission_group, permissions.permission_subgroup)
  IS DISTINCT FROM (EXCLUDED.permission_group, EXCLUDED.permission_subgroup);

INSERT INTO public.role_permissions(role_id,permission_id,updated_at)
SELECT r.role_id,p.permission_id,CURRENT_TIMESTAMP
FROM public.roles r CROSS JOIN public.permissions p
WHERE upper(r.role_name)='ADMIN' AND p.permission_key='REPRINT_STUDIO_RECORDS'
ON CONFLICT(role_id,permission_id) DO NOTHING;

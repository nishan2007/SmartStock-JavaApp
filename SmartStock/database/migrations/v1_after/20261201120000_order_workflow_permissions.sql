-- Order workflow permissions are assigned independently by role.
WITH new_permissions AS (
    INSERT INTO public.permissions(permission_key, permission_name, description, permission_group, permission_subgroup)
    VALUES
        ('VIEW_SALES_TASKS', 'View Sales Tasks', 'Open Sales Tasks and review work, bills and payment history.', 'Sales Tasks', 'Access'),
        ('MANAGE_SALES_TASKS', 'Manage Sales Tasks', 'Create, assign, edit, price, reopen and cancel tasks.', 'Sales Tasks', 'Work'),
        ('SALES_TASK_PAYMENT', 'Take Sales Task Payments', 'Record advances and take outstanding payments on Sales Tasks.', 'Sales Tasks', 'Payments'),
        ('SALES_TASK_REFUND', 'Refund Sales Task Payments', 'Refund payments held on a Sales Task.', 'Sales Tasks', 'Payments'),
        ('SALES_TASK_COLLECT', 'Hand Over Sales Tasks', 'Complete pickup and issue the final sale receipt. A balance due also requires payment permission.', 'Sales Tasks', 'Collection'),
        ('OVERSEAS_ORDERS_VIEW', 'View Overseas Orders', 'Open Overseas Orders and review quotes, receipts and shipment progress.', 'Overseas Orders', 'Access'),
        ('OVERSEAS_ORDERS_QUOTE', 'Prepare Overseas Quotes', 'Create and edit quotes, including private costs and screenshots.', 'Overseas Orders', 'Quotes'),
        ('OVERSEAS_ORDERS_ISSUE', 'Issue Overseas Quotes', 'Issue a saved quote so the store can accept payments.', 'Overseas Orders', 'Quotes'),
        ('OVERSEAS_ORDERS_PAYMENT', 'Take Overseas Payments', 'Record payments at an authorized store register.', 'Overseas Orders', 'Payments'),
        ('OVERSEAS_ORDERS_REFUND', 'Refund Overseas Payments', 'Refund overseas order payments at a register. Existing refund limits apply.', 'Overseas Orders', 'Payments'),
        ('OVERSEAS_ORDERS_SHIP', 'Update Overseas Shipments', 'Record purchased, shipped and arrived quantities.', 'Overseas Orders', 'Fulfillment'),
        ('OVERSEAS_ORDERS_COLLECT', 'Hand Over Overseas Orders', 'Record partial and final handovers. Taking money also requires payment permission.', 'Overseas Orders', 'Fulfillment'),
        ('OVERSEAS_ORDERS_ADJUST', 'Adjust or Cancel Overseas Orders', 'Correct quantities and issued orders or cancel an order. Payments and refunds have separate permissions.', 'Overseas Orders', 'Corrections')
    ON CONFLICT(permission_key) DO NOTHING
    RETURNING permission_id, permission_key
), legacy AS (
    SELECT rp.role_id, p.permission_key
    FROM public.role_permissions rp JOIN public.permissions p USING (permission_id)
), carry_existing AS (
    SELECT r.role_id, p.permission_id
    FROM public.roles r CROSS JOIN new_permissions p
    WHERE UPPER(r.role_name) = 'ADMIN'
      OR (p.permission_key IN ('VIEW_SALES_TASKS', 'SALES_TASK_PAYMENT', 'SALES_TASK_REFUND', 'SALES_TASK_COLLECT')
          AND EXISTS (SELECT 1 FROM legacy l WHERE l.role_id = r.role_id AND l.permission_key = 'MANAGE_SALES_TASKS')
          AND (p.permission_key = 'VIEW_SALES_TASKS'
            OR EXISTS (SELECT 1 FROM legacy l WHERE l.role_id = r.role_id
                       AND l.permission_key = CASE WHEN p.permission_key = 'SALES_TASK_REFUND'
                                                  THEN 'PROCESS_RETURNS' ELSE 'MAKE_SALE' END)))
      OR (p.permission_key = 'OVERSEAS_ORDERS_ISSUE'
          AND EXISTS (SELECT 1 FROM legacy l WHERE l.role_id = r.role_id AND l.permission_key = 'OVERSEAS_ORDERS_QUOTE'))
      OR (p.permission_key = 'OVERSEAS_ORDERS_REFUND'
          AND EXISTS (SELECT 1 FROM legacy l WHERE l.role_id = r.role_id AND l.permission_key = 'OVERSEAS_ORDERS_ADJUST'))
    UNION
    SELECT l.role_id, p.permission_id
    FROM legacy l CROSS JOIN public.permissions p
    WHERE p.permission_key = 'OVERSEAS_ORDERS_VIEW'
      AND l.permission_key IN ('OVERSEAS_ORDERS_QUOTE', 'OVERSEAS_ORDERS_PAYMENT',
          'OVERSEAS_ORDERS_SHIP', 'OVERSEAS_ORDERS_COLLECT', 'OVERSEAS_ORDERS_ADJUST')
      AND EXISTS (SELECT 1 FROM new_permissions WHERE permission_key = 'OVERSEAS_ORDERS_ISSUE')
)
INSERT INTO public.role_permissions(role_id, permission_id, updated_at)
SELECT role_id, permission_id, CURRENT_TIMESTAMP FROM carry_existing
ON CONFLICT(role_id, permission_id) DO NOTHING;

UPDATE public.permissions p
SET permission_name = label.name, description = label.description, permission_group = label.category,
    permission_subgroup = label.subgroup
FROM (VALUES
    ('MANAGE_SALES_TASKS', 'Manage Sales Tasks', 'Create, assign, edit, price, reopen and cancel tasks.', 'Sales Tasks', 'Work'),
    ('OVERSEAS_ORDERS_VIEW', 'View Overseas Orders', 'Open Overseas Orders and review quotes, receipts and shipment progress.', 'Overseas Orders', 'Access'),
    ('OVERSEAS_ORDERS_QUOTE', 'Prepare Overseas Quotes', 'Create and edit quotes, including private costs and screenshots.', 'Overseas Orders', 'Quotes'),
    ('OVERSEAS_ORDERS_PAYMENT', 'Take Overseas Payments', 'Record payments at an authorized store register.', 'Overseas Orders', 'Payments'),
    ('OVERSEAS_ORDERS_SHIP', 'Update Overseas Shipments', 'Record purchased, shipped and arrived quantities.', 'Overseas Orders', 'Fulfillment'),
    ('OVERSEAS_ORDERS_COLLECT', 'Hand Over Overseas Orders', 'Record partial and final handovers. Taking money also requires payment permission.', 'Overseas Orders', 'Fulfillment'),
    ('OVERSEAS_ORDERS_ADJUST', 'Adjust or Cancel Overseas Orders', 'Correct quantities and issued orders or cancel an order. Payments and refunds have separate permissions.', 'Overseas Orders', 'Corrections')
) AS label(key, name, description, category, subgroup)
WHERE p.permission_key = label.key
  AND (p.permission_name, p.description, p.permission_group, p.permission_subgroup)
      IS DISTINCT FROM (label.name, label.description, label.category, label.subgroup);

INSERT INTO public.role_permissions(role_id, permission_id, updated_at)
SELECT r.role_id, p.permission_id, CURRENT_TIMESTAMP
FROM public.roles r CROSS JOIN public.permissions p
WHERE UPPER(r.role_name) = 'ADMIN'
  AND (p.permission_group IN ('Sales Tasks', 'Overseas Orders'))
ON CONFLICT(role_id, permission_id) DO NOTHING;

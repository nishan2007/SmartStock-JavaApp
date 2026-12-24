-- Keep existing names, IDs and assignments. Stable IDs also protect renamed defaults on replay.
INSERT INTO storefront.custom_item_categories(category_id, name) VALUES
    ('bfbee5b3-4fbe-49da-befe-f9965098aad7', 'Photo Printing & Framing'),
    ('7cb63b81-5c96-4e7f-8c39-bcf0b880fbd7', 'Screen Printing'),
    ('677ada64-ab99-4b29-b4ec-3b4f06983f81', 'Embroidery'),
    ('623ad458-739e-4ec6-85b0-d9faf50f689b', 'DTF Printing'),
    ('4a7cdbd5-238b-4022-bfe8-1337f2c9dcbd', 'UV Printing'),
    ('b3b6bff2-caea-4d34-ae10-3172947185bb', 'Vinyl Cutting'),
    ('6c9c3db2-9005-4780-8bdd-283f808585a0', 'Stickers & Labels'),
    ('e115a957-99a2-4e84-a011-279166b236ee', '3D Printing'),
    ('45a8de83-861b-400a-b0a5-e0b502b0de0e', 'Document Printing'),
    ('cc6c1761-2988-40a4-a861-ca74c3664be3', 'Binding & Finishing'),
    ('e079d067-e2fd-4b06-8613-cc1d489fc713', 'Business Stationery')
ON CONFLICT DO NOTHING;
INSERT INTO storefront.schema_version(version) VALUES(18) ON CONFLICT DO NOTHING;

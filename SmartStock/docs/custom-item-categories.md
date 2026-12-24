# Custom item categories and print types

In **Custom Order Items → Custom Inventory**, use **Item Type** for the product and **Print types** for all the production methods it supports. Open the parent item's Print types cell, check the methods, select **OK**, then **Save Changes**. Item Details offers the same checklist. Clearing every box leaves an item unassigned. Variants inherit the parent selection.

Use **All Print Types** to filter by any one method or find unassigned items. The search box also matches method names. The checklist records capabilities. Order add-ons, prices, heating presets and shirt artwork are managed separately.

## Website groups

**Company Preferences → Custom Item Categories** manages website groups. Choose one **Website group** in Item Details or Custom Inventory. Active items in custom groups appear on the website after catalog sync. Renaming a group preserves its assignments. Built-in groups retain their specialized workflows, including shirt designer controls for Shirts. Selecting or removing a print type leaves the website group and designer configuration unchanged.

## Server upgrade

Upgrade the store server and clients together. The common storefront installer runs migration 019 once after 018. It creates an indexed parent-to-method table in the private storefront schema and seeds non-archived items from their existing website group and item type. Local category IDs can differ across stores. Unrecognized items remain unassigned. Review the following defaults against the equipment and materials used by each store.

| Product or existing group | Initial print types |
| --- | --- |
| Shirts | Heat transfer vinyl, embroidery, transfer paper, screen printing |
| Sashes | Heat transfer vinyl, embroidery, transfer paper |
| Vinyl Cutting | Adhesive vinyl |
| Business Cards, Business Stationery, Document Printing | Document printing |
| Stickers & Labels | Print & cut |
| Photo Printing & Framing | Photo printing & framing |
| Sublimation, Laser, Large Format Printing | Corresponding method |

Later changes to item types or website groups do not reset print types. New items start with an empty checklist. The authenticated LAN catalog carries the parent selections. The server validates methods and requires existing custom catalog edit permissions. A method-only save never writes inventory or designer fields. Older clients preserve print types when saving ordinary item details. On older servers the new controls are unavailable until the server is upgraded. Company backups include the print type table.

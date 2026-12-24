# Set up sublimation templates and proofs

## Printing on one Letter sheet

Choose **Letter** in **Print Setup**, select one design and set **Copies** to 1. Leave rotation enabled for a 9 × 8.25 inch design. If the transfer exceeds the paper, select **One Letter sheet…**. After printer setup, Studio checks the printable area reported by the driver.

- **Fit including bleed** keeps the entire transfer inside the printable area with 1 mm of clearance on each side. With 8 inches of printable width and 3 mm bleed per edge, a 9 × 8.25 inch design prints at about 93.34%. Check the reduced finished dimensions before pressing.
- **Actual size** preserves the finished dimensions and bleed. If the transfer exceeds the printable area, choose **Actual size – change printer settings…** and enable borderless Letter if the printer supports it. Studio checks the margins again.
- **Actual size with edge cropping** centers the design at 100%. Review the amount removed from each edge before confirming. The amount includes any bleed removed.

The one-sheet sizing options center the transfer and omit cut marks. They leave the saved design unchanged. Studio requests device margins before opening the print dialog and checks again after printer selection.

## Printing a transfer wider than Letter

For a 9.75 × 9.8 inch design with 3 mm bleed, the transfer measures 253.65 × 254.92 mm. Neither orientation fits Letter. Choose **Print**, select the designs and check **Mirror transfer** if needed. Use only one mirroring setting across Studio and the printer driver.

- For a single sheet, choose **Use 11 × 17 paper** and select the same stock in the printer dialog. You can also select this paper in **Print Setup** before printing.
- For a Letter printer, choose **Divide across sheets…**, Letter and Portrait. The default quarter-inch overlap helps align the sections. Review the final sheet count after printer setup. Trim the duplicate overlap on one section and align the artwork before pressing. Use a single larger sheet when a seam would be unacceptable.

Both options preserve the finished size. If printing a tiled PDF, select **Actual size** or **100%** in the PDF viewer.

## Opening a template

In Smart Studio, open **Sublimation** and search by product, size, color, or variant. Variants of the same item with matching product sizes and finished print dimensions share one catalog entry. Select **Open template** to return to the page you were on when you saved. Templates saved before this feature open to their final page. Select **New design** to add one blank page to the selected item's template or start its first page. When you start a new design, all pages use the selected catalog size. Existing artwork keeps its dimensions and its position relative to the red finished-size border. Bleed defaults to 3 mm per edge and can be adjusted in the selector. **Heat settings** opens the saved product presets.

When the selected product shows **No shared template yet**, choose **Open template** or **New design**. Check the product and variant in the dialog. Enter the finished width and height in inches, centimetres or millimetres, excluding bleed. **Save size and continue** immediately saves changed measurements in SmartStock for the displayed item or variant. Closing the editor later leaves that size in SmartStock. Choose **Save** in the editor to share the template and its artwork.

Changing measurements requires catalog permission and an updated SmartStock server. Other users can accept an existing catalog size. A verified mockup surface uses its own measured dimensions. Products sized by order measurements must be switched to a fixed size in SmartStock first.

After changing a size in SmartStock, refresh the selector and choose **New design** to apply that size across the item template and add the next page. Printing or exporting the transfer PDF saves the item template first and starts with the current page selected. Item templates are stored on the shared SmartDrive when configured. Without SmartDrive, Save writes to the shared Sublimation library of the signed-in store. **Open template** and **New design** use only the shared template for the selected product. Older local files and separately named copies are never substituted. Use **Open template file** for local files and **Shared library** for named copies.

Local, SmartDrive and shared Sublimation templates support up to **10 GiB**
for both the saved `.sspub` file and its expanded contents, including artwork.
Design metadata has a separate 48 MiB limit. Update SmartStudio and the
SmartStock server before sharing large files. Allow space on the workstation
for a temporary archive and cached artwork. The server also needs room for
the revision, its Base64 backup and a temporary backup verification copy.

## Add a product mockup

1. In SmartStock, open **Template Size Review** and record the actual printable area for the active item or variant. Check the coating on the physical blank. Use the [inventory readiness audit](../../SmartStock/docs/sublimation-designer-readiness.md) as a starting checklist.
2. In the selector, open **Product mockup setup**. When the entry covers multiple variants, choose the blank under **Mockup variant**. Choose **Add surface** and enter a stable ID such as `face`, `front`, `back`, or `wrap`. Give each printable side its own surface and size. Set the bleed and transfer mirror default for that blank and press.
3. Trace the printable outline and safe area in coordinates from 0 to 1. The top-left of the measured area is `0,0`. A rectangular outline is `0,0 1,0 1,1 0,1`. Enter seams or hardware clearances as one exclusion polygon per line, outside the safe area.
4. Add a real blank photo for each proof angle. Use **Use catalog photo** when an existing photo shows the unprinted variant clearly. Clear and click in each set of calibration points to trace the printable mask and map the top and bottom edges from left to right. Use matching point counts on the top and bottom. For a wrap, add a front view and a seam view with three or more pairs of points. The visible interval describes the artwork from left to right. For example, `0.8` to `1.2` shows the last 20% and first 20% around a wrap seam.
5. Save the draft and choose **Test surface**. Add a test design with readable text, known dimensions and a marker across the seam where applicable. Compare **Product proof** with the pressed sample. Check actual size, seam placement, edge coverage and readability. Verify any heat presets with the blank and the actual press before using them. Edit the surface again and check **Measured blank, proof and pressed sample checked** only after the comparison passes.
6. Select the verified surface under **Product mockup setup** and use **New design**. **Product proof** shows the design next to the finished-product preview and can export a PNG. For the transfer, use **Print** or **Export PDF** at 100%. If Studio mirrors the transfer, turn off printer-driver mirroring.

## Create and test a 3D model

1. In **Product mockup setup**, select the exact variant and choose **Edit 3D model**. Enter the measured body width, height, and depth in millimetres. For a panel, trace the outline in normalized left-to-right, top-to-bottom coordinates. For a round blank, enter the measured height and radius at each profile change, in order from bottom to top. Use measured dimensions for handles, bases, or rings in the parts list.
2. Map each print surface by its ID. For a flat face, enter the offset from the center and the distance from the bottom, both in millimetres. For a wrap, enter the start and sweep in degrees and the bottom offset in millimetres. Zero degrees is at the back seam. For a taper, add rows that map points around the real blank to the corresponding points on the flattened template. Each row uses the same number of points, progressing left to right around the wrap.
3. Save the draft. **Preview blank in 3D** shows the model with rotation, zoom, named views, and calibrated photos. **Test surface** opens a calibration design. Select **Product proof** to see the current page on the model. If the design needs a surface, choose the product and surface, then select **Preview open design**. Use **Photo proof** for side-by-side inspection or PNG export.
4. Confirm the outline, placement, seam, readability and coverage against the paper fit and pressed sample. Then edit the model and check the verification box. An edited photo or printable surface puts the model back in draft so staff can review the placement again.
5. In SmartStock, open **Custom Order Items → Custom Inventory → Sublimation mockups** for the blank and model status. In a saved custom order, select the exact line in **Files and Design Approval → 3D product preview** to choose linked art or the blank. Use **Link Studio design** to attach a saved `.sspub` to the selected order line. The design must match that line's item, variant and print surface.

The catalog administrator sets up each variant and surface independently. Two shapes can have identical width and height but need different outlines. Color variants can use the same measured geometry and still need their own blank photos.

Verified geometry and proof photos travel with the saved `.sspub`. In an older design, open the SmartStock template picker and choose **Link to open design** after selecting a verified surface with matching finished dimensions. The server stores catalog setups in the active store profile under `studio-sublimation`. SmartStock company backup packages include the saved setups and calibrated photos. When restoring manually, include the store profile's `studio-sublimation` folder.

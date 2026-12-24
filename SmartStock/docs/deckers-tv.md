# Deckers TV

Deckers TV runs in SmartStock on the computer connected to the TV. The TV only needs an HDMI input. All participating SmartStock computers need a compatible build, and the store server needs the included local schema upgrade. The store's PostgreSQL database holds the playlists and per-screen settings. Registers use the authenticated LAN API.

## Start a TV on the till computer

1. Connect the TV to a separate HDMI output. In Windows, press **Windows + P**, choose **Extend** and keep the cashier display as the main display. Check that the TV shows a separate desktop. Keep private windows, notifications and sensitive wallpaper off that desktop.
2. Open SmartStock normally on the paired till. New screens start stopped. The main screen stays a till by default.
3. Open **Inventory → Deckers TV** on any paired SmartStock computer at the same store. Select **Refresh** if a newly connected TV is missing. On the computer connected to the TVs, use **Identify screens** to show each free extended display's output name for five seconds.
4. Choose the computer and output under **Screen**. Give it a clear name such as **Checkout TV**.
5. Choose **This screen only**. Under **Products**, search by name, brand or SKU and tick the items to advertise. Select **Order** to review the list, drag rows, use the arrow buttons or press **Alt + Up/Down**. **Remove** drops one item. **Clear all** clears the draft.
6. In **Appearance**, choose a design and transition or keep the automatic variety. Try **Draft preview** and set **Seconds per ad** from 3 to 120. Ten seconds is a useful starting point.
7. Choose **Save and play**. Playback starts automatically when SmartStock opens, including before employee sign-in. Use **Update screen** for subsequent changes while playing. **Save stopped** keeps the selection and disables automatic playback.

Viewing requires **View Inventory**. Saving requires one of **Edit Item**, **Company Preferences** or **Company Customization** as well. An offline screen picks up changes when it reconnects. If another operator saved first, refresh and review the latest settings before reapplying edits.

## Save and share playlists

- **Save as…** creates a named playlist from your selection. This leaves existing playback alone. Use the **…** menu to start an empty playlist, rename a saved list or delete an unused one. A stopped screen can still be linked to a playlist.
- **Assign screens…** starts the selected saved playlist or automatic catalogue on the checked TVs. Each screen keeps its name, appearance and timing by default. Tick the copy option to give the selected TVs the draft's appearance and timing. Unchecked screens keep their assignments. If a target changed elsewhere, the server rejects the whole batch.
- **Update shared…** saves the products and order for every linked screen. It also lets you rename the playlist. Screen appearance, name and duration are saved separately. Use **Save as…** to make an independent copy.
- To change only one TV, choose **This screen only** and save. The existing products remain in the draft. Select a named playlist and save again to relink it.
- Manual lists hold up to 200 products. **Skipped** means the item cannot play now. Sold-out items remain in the saved order and return when restocked. SmartStock uses the current catalogue price, excluding checkout-specific discounts. A missing product photo leaves a text-based ad.

## Design a screen

**Studio mix** rotates through six designs. Select **Orbit**, **Citrus**, **Gallery**, **Tide**, **Pop** or **Midnight** to keep a single look. The design adjusts for wide, square and vertical displays. The price is optional. Add a short caption of up to 60 characters, such as “Ask us in store”. **Reset** returns the visible appearance settings to their defaults.

**Variety** cycles through dissolve, ribbon sweep, glide, iris, lift, blinds, curtain and bloom. You can also choose a single transition or **None**. **Quick**, **Smooth** and **Gentle** change how fast the animation runs. The display interval starts after the frame loads and the transition finishes. With one product, Studio mix can keep changing the design. Choosing **None** keeps a single ad still.

**Shuffle products** plays every eligible item once per pass and avoids repeating the same product across the boundary when there is more than one. Turning shuffle off restores the saved order.

## Cycle through existing approved artwork

Choose **Whole catalogue · Approved ads**. Check **Approved ads** to see the available artwork for the preview format. Select the refresh icon beside the count to recheck eligibility. Choose **Assign screens…** or save on the selected screen. The whole-catalogue rotation has no 200-product limit.

Each TV requests landscape (16:9), square (1:1), portrait (4:5) or story (9:16) artwork according to the screen proportions. Only active, positively priced inventory in stock at this location with matching, approved artwork still attached to the product can play. Drafts and removed, missing or unavailable ads are skipped. Newly approved artwork and restocked products join automatically.

Approved ads fit without cropping. Letterboxing is expected if the image and TV proportions differ. The original artwork stays intact, including prices or captions already printed in the image. Review artwork when prices change. Transition, speed, shuffle and timing still apply.

## Preview and update while ads run

- **Draft preview** is private. Select a product, try the previous, play, pause and next buttons, and use the size menu to simulate another format. **Screen** uses the latest reported proportions, falling back to widescreen if unavailable. Changing the preview format leaves the customer's screen unchanged.
- **Live screens** shows the current ad reported by each player, including its actual design and aspect ratio. Select a screen name to edit that screen. Select an ad to enlarge it and select it again to return. The expand button above the tabs gives the preview more space. Press **Esc** to restore the editor.
- Save edits to update the TV. A product still in the rotation stays on screen where possible. A withdrawn product or outdated price is cleared when the player receives the change. One slow download does not hold up other TVs.
- Each player checks roughly every four seconds while enabled and every seven seconds when stopped. Local saves request an immediate refresh. Network delays can extend these times. The live view checks about once a second and rebuilds verified ads using the viewing computer's image cache. It does not capture desktop pixels, scanner input or till windows. A live card cannot confirm physical TV power, HDMI input, or overlaid windows.
- **Online** means the player checked in within the past minute. Reports expire after 12 seconds without an update. **Awaiting report** means the current ad is unconfirmed. **Waiting for ads** means no eligible ads are ready. An enabled screen with no stock or usable artwork shows a Deckers welcome screen. During a temporary network outage, a player can use its last rotation for up to 90 seconds before switching to the welcome screen.

## Multiple computers and displays

A paired mini PC can run SmartStock normally. Extend each TV in Windows. Assign display 2, display 3 or both independently. Use the same named playlist on both or select different lists. Leave unused extended screens stopped. Mirrored outputs cannot show different content. A visible SmartStock frame on an extended monitor reserves it for work.

The primary monitor never inherits an unplugged TV's assignment. Recheck output names after changing cables, moving the primary display or replacing hardware. A desktop may be visible before SmartStock starts, while waiting for the server on first connection, after playback stops or when SmartStock closes.

### Explicitly use the main screen

1. Select the computer's **Main screen** from within Deckers TV. **This PC** marks the current computer. A single-monitor PC works too. Main screens are excluded from bulk assignment.
2. Finish any sale first. Choose **Play on main screen…**, check the computer name and confirm **Play ads**. This covers the till and saves automatic playback. On a public display, sign out of the cashier session so pausing playback cannot expose an open till.
3. Press **Esc** or double-click the ad on that computer to pause locally. This pause lasts until SmartStock restarts or a new main-screen assignment is saved. Other TVs keep playing.
4. Choose **Use as till** on that computer or another authorised computer to disable automatic playback on the main screen.

No special shortcut is needed. Existing dedicated installations can keep using `--deckers-tv` for the separate **Dedicated TV** assignment or `--deckers-tv-extended` for extended displays with a small status window on the primary monitor.

## Installed-system acceptance check

Use a test register and test products. Verify an extended TV resumes before employee login after restarting SmartStock. Scan items during transitions, switch POS windows, minimise and restore, then sign out and back in. Verify each scan arrives once and focus stays on the till. Close SmartStock and verify the ad windows stay closed.

Cancel a main-screen confirmation. Enable the main screen explicitly, restart, test Esc and double-click, then choose **Use as till** and restart again. Check that extended TVs continue independently.

From a second computer, test display 2 alone, display 3 alone and both together. Compare each TV to its live card. Share a playlist, give each TV a different style and timing, then edit the shared order. Test removing the current product, selling out, restocking, changing a price, and changing approved artwork. Verify a view-only employee cannot save changes.

Test disconnecting each HDMI cable, reconnecting and recovering from a server interruption. Confirm paused or disabled screens stay as intended, and no unplugged display redirects content to the cashier monitor.

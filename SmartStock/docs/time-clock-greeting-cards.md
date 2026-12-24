# Time Clock greeting cards

## Set up a card

1. Open **Time Clock → Greeting Cards** at the intended store. The editor requires Time Clock Management.
2. Select an existing event or choose **New event** and pick a holiday template or **Blank event**. Enter a name and a date in YYYY-MM-DD format. Select **Every year** to repeat on the same month and day. For holidays that move, use a one-time date.
3. Select **Clock in**, **Clock out** or both. Write a short heading and message for each. Leave the employee’s name out of the heading. SmartStock adds the first word of their display name, skipping usernames and email addresses.
4. Choose a background, typeface, accent, animation and display time. **Still** turns off motion. To use your own artwork, choose **Import image** and select a JPEG or PNG. Landscape artwork with a clear centre works best. The editor crops it to 3:2 and darkens the centre for readability. The Deckers logo appears automatically.
5. Check both versions in **Live preview**. Maya is a sample name. Turn on **Enabled** and choose **Save event**. To pause a card, clear **Enabled** and save.

Each event has one design shared by its two messages. A store can have one enabled greeting per date and punch type. If two managers edit at once, reopen the editor to load the latest schedule before trying again.

## Employee birthdays

Choose **Time Clock → Greeting Cards → Employee birthdays** to change the birthday message and design for everyone at this store. The card starts enabled, including for stores with an existing holiday schedule. To pause it, clear **Enabled** and choose **Save event**.

SmartStock checks the signed-in employee’s date of birth from Employee Management on the store server after a successful clock-in. No separate calendar entries are needed. Only the month and day are compared against the store’s local date. The greeting response contains the card without a birth date or age.

The birthday card takes priority over a holiday welcome at each clock-in that day. Holiday clock-out messages still apply. Employees without a recorded birth date receive the usual store greetings. February 29 birthdays match on February 29 in leap years.

## New Year cards

The December 31 and January 1 cards use the **Waterfront** background and **Fireworks** animation. The date changes at midnight in the store’s time zone. You can also select either design element for other events.

Existing saved schedules stay as they are. To add a missing card, choose **New event → New Year’s Eve**, review both messages and choose **Save event**. Repeat for **New Year’s Day**. If you already have an event on either date, you can change its background and animation directly.

## What employees see

After a successful clock-in or clock-out, the card appears in the centre of Time Clock. Tap anywhere or press Esc to close it early. Display time can range from 5 to 30 seconds. The default is 10 seconds. Logins, breaks, lunch and time corrections do not display cards. A card loading failure has no effect on the recorded punch.

## Store setup

The initial feature requires updated SmartStock registers and store server. Subsequent edits are available to registers at that location on the next qualifying punch, without a restart. The server uses the store time zone. Christmas Eve, Boxing Day, New Year’s Eve and New Year’s Day are included as yearly defaults.

The store server keeps a separate schedule and its imported artwork in the active profile under `shift-greetings/store-<locationId>.json`. Preserve that folder when moving profiles. The editor does not publish artwork or copy the schedule to other stores. Each schedule supports up to 100 events and approximately 1.8 MB of encoded data including custom backgrounds.

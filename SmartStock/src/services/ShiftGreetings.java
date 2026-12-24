package services;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.*;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/** Store calendar shared by the time clock, the editor and the LAN server. */
public final class ShiftGreetings {
    public static final String PATH = "/v1/time-clock/greetings";
    private ShiftGreetings() {}

    public enum Punch { CLOCK_IN, CLOCK_OUT }
    public enum Background { Balloons, Christmas, Waterfront, Midnight, Evergreen, Plum, Custom }
    public enum Motion { Snow, Sparkle, Confetti, Fireworks, Still }
    public enum Type { Classic, Modern }
    public enum Accent { Gold, Mint, Rose, Ice }

    public record Design(Background background, String image, Motion motion, Type type, Accent accent, int seconds) {}
    public record Message(String heading, String body) {}
    public record Card(Message message, Design design) {}
    public record Birthday(boolean enabled, Message message, Design design) {}
    public record Event(String name, LocalDate date, boolean annual, boolean enabled,
                        Message arrival, Message departure, Design design) {
        public Message message(Punch punch) { return punch == Punch.CLOCK_IN ? arrival : departure; }
        public boolean matches(LocalDate day) {
            return enabled && (annual ? MonthDay.from(date).equals(MonthDay.from(day)) : date.equals(day));
        }
    }

    public record Schedule(long revision, List<Event> events, Birthday birthday) {
        public Schedule(long revision, List<Event> events) {
            this(revision, events, null);
        }

        public Schedule {
            // Schedules saved before birthday cards were introduced have no birthday field.
            if (birthday == null) birthday = new Birthday(true,
                    new Message("Happy Birthday", "We’re so glad you’re part of the Deckers team. Wishing you a day filled with laughter, love and your favourite cake!"),
                    new Design(Background.Balloons, null, Motion.Confetti, Type.Classic, Accent.Gold, 10));
        }

        public Optional<Card> current(LocalDate day, Punch punch) {
            return events.stream().filter(e -> e.matches(day) && e.message(punch) != null)
                    .map(e -> new Card(e.message(punch), e.design())).findFirst();
        }

        public void validate() {
            checkMessage(birthday.message);
            checkDesign(birthday.design);
            if (events == null || events.size() > 100) throw new IllegalArgumentException("Use up to 100 events.");
            for (int i = 0; i < events.size(); i++) {
                Event e = events.get(i);
                if (e == null || e.date == null || e.design == null || (e.arrival == null && e.departure == null))
                    throw new IllegalArgumentException("Choose a date, design and at least one message.");
                checkText(e.name, 60, "Event name");
                for (Punch punch : Punch.values()) {
                    Message m = e.message(punch);
                    if (m == null) continue;
                    checkMessage(m);
                    for (Event other : events.subList(0, i)) {
                        if (e.enabled && other.enabled && other.message(punch) != null
                                && (e.matches(other.date) || other.matches(e.date)))
                            throw new IllegalArgumentException(e.name + " overlaps " + other.name
                                    + ". Choose another date or disable one of the messages.");
                    }
                }
                checkDesign(e.design);
            }
        }
    }

    private static void checkMessage(Message m) {
        if (m == null) throw new IllegalArgumentException("Enter a greeting.");
        checkText(m.heading, 40, "Heading");
        checkText(m.body, 150, "Message");
    }

    private static void checkDesign(Design d) {
        if (d == null || d.type == null || d.background == null || d.motion == null || d.accent == null
                || d.seconds < 5 || d.seconds > 30)
            throw new IllegalArgumentException("Choose a design and a duration of 5 to 30 seconds.");
        if (d.background == Background.Custom) checkImage(d.image);
        else if (d.image != null) throw new IllegalArgumentException("Unexpected custom background.");
    }

    private static void checkText(String value, int limit, String field) {
        if (value == null || value.isBlank() || value.length() > limit || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(field + " must be 1 to " + limit + " characters on one line.");
    }

    private static void checkImage(String image) {
        if (image == null || image.length() > 450_000)
            throw new IllegalArgumentException("Choose a smaller background image.");
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(image)))) {
            var readers = ImageIO.getImageReaders(in);
            if (readers.hasNext()) {
                var reader = readers.next();
                try {
                    reader.setInput(in);
                    if ("JPEG".equalsIgnoreCase(reader.getFormatName()) && reader.getWidth(0) == 960
                            && reader.getHeight(0) == 640 && reader.read(0) != null) return;
                } finally { reader.dispose(); }
            }
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("Unable to read the background image.", ex);
        }
        throw new IllegalArgumentException("Choose a valid card background.");
    }

    public static LocalDate storeDate(Instant now, String timezone) {
        try {
            return now.atZone(ZoneId.of(timezone == null ? "America/Guyana" : timezone.strip())).toLocalDate();
        } catch (DateTimeException ex) {
            return now.atZone(ZoneId.of("America/Guyana")).toLocalDate();
        }
    }

    public static Schedule defaults() {
        Design winter = new Design(Background.Christmas, null, Motion.Snow, Type.Classic, Accent.Gold, 10);
        Design newYear = new Design(Background.Waterfront, null, Motion.Fireworks, Type.Classic, Accent.Gold, 10);
        return new Schedule(0, List.of(
                new Event("Christmas Eve", LocalDate.of(2026, 12, 24), true, true,
                        new Message("Happy Christmas Eve", "Welcome in! Thanks for bringing a little extra cheer to Deckers today."),
                        new Message("Merry Christmas", "Thank you for all your hard work. Wishing you and your loved ones a joyful Christmas."), winter),
                new Event("Boxing Day", LocalDate.of(2026, 12, 26), true, true,
                        new Message("Happy Boxing Day", "It’s good to see you. Thanks for spending part of your holiday with us."),
                        new Message("Thank you", "Enjoy the rest of Boxing Day. We hope you get some time to put your feet up."), winter),
                new Event("New Year’s Eve", LocalDate.of(2026, 12, 31), true, true,
                        new Message("Happy New Year’s Eve", "Thank you for the care you’ve shown our customers and your teammates this year."),
                        new Message("Happy New Year", "Thank you for a year of hard work and good company. Wishing you and your loved ones a joyful year ahead!"), newYear),
                new Event("New Year’s Day", LocalDate.of(2027, 1, 1), true, true,
                        new Message("Happy New Year", "We’re glad to start the year with you. May it bring you good health, happy surprises and time for what you love."),
                        new Message("Thank you", "You made our first day of the year brighter. Here’s to a year full of moments worth celebrating!"), newYear)));
    }
}

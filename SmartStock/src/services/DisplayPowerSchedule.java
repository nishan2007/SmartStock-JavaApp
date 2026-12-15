package services;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;

public record DisplayPowerSchedule(int onMinute, int offMinute) {
    public static final DisplayPowerSchedule DEFAULT = new DisplayPowerSchedule(7 * 60, 17 * 60 + 30);
    private static final int MINUTES_PER_DAY = 24 * 60;
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);

    public DisplayPowerSchedule {
        if (onMinute < 0 || onMinute >= MINUTES_PER_DAY || offMinute < 0 || offMinute >= MINUTES_PER_DAY) {
            throw new IllegalArgumentException("Enter both display times in 24-hour HH:mm format.");
        }
        if (onMinute == offMinute) throw new IllegalArgumentException("Choose different display on and off times.");
    }

    public static DisplayPowerSchedule parse(String on, String off) {
        try {
            return new DisplayPowerSchedule(minuteOfDay(LocalTime.parse(on.trim(), FORMAT)),
                    minuteOfDay(LocalTime.parse(off.trim(), FORMAT)));
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Enter both display times in 24-hour HH:mm format.", ex);
        }
    }

    public String onTime() {
        return LocalTime.ofSecondOfDay(60L * onMinute).format(FORMAT);
    }

    public String offTime() {
        return LocalTime.ofSecondOfDay(60L * offMinute).format(FORMAT);
    }

    public boolean isOffAt(LocalTime time) {
        int minute = minuteOfDay(time);
        if (offMinute < onMinute) return offMinute <= minute && minute < onMinute;
        return offMinute <= minute || minute < onMinute;
    }

    private static int minuteOfDay(LocalTime time) {
        return time.toSecondOfDay() / 60;
    }
}

package services;

import java.math.BigDecimal;

/** Heat press settings saved on a sublimation custom item. */
public record HeatingSettings(Integer timeSeconds, Pressure pressure, BigDecimal pressureKg,
                              BigDecimal temperature, TemperatureUnit temperatureUnit, Machine machine, Wrap wrap) {
    public static final int MAX_PRESETS = 4;

    public HeatingSettings(Integer timeSeconds, Pressure pressure, BigDecimal pressureKg,
                           BigDecimal temperature, TemperatureUnit temperatureUnit) {
        this(timeSeconds, pressure, pressureKg, temperature, temperatureUnit, null, null);
    }

    public enum Machine {
        HEAT_PRESS_3D("3D heat press"), AUTOMATIC_HEAT_PRESS("Automatic heat press"),
        MANUAL_HEAT_PRESS("Manual heat press"), OVEN("Oven");

        private final String label;

        Machine(String label) {
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }

    public enum Wrap {
        SHRINK_WRAP("Shrink wrap"), MUG_CLAMP("Mug clamp"), VACUUM("Vacuum");

        private final String label;

        Wrap(String label) {
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }

    public enum Pressure {
        KG("kg"), LOW("Low"), MEDIUM("Medium"), HIGH("High");

        private final String label;

        Pressure(String label) {
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }

    public enum TemperatureUnit {
        F, C;

        @Override public String toString() {
            return "°" + name();
        }
    }

    public boolean isEmpty() {
        return timeSeconds == null && pressure == null && pressureKg == null
                && temperature == null && temperatureUnit == null && machine == null && wrap == null;
    }

    public void validate() {
        if (isEmpty()) return;
        if (timeSeconds == null || timeSeconds <= 0) {
            throw new IllegalArgumentException("Enter a positive heating time in whole seconds.");
        }
        if (pressure == null) {
            throw new IllegalArgumentException("Choose a pressure setting.");
        }
        if (pressure == Pressure.KG && (pressureKg == null || pressureKg.signum() <= 0)) {
            throw new IllegalArgumentException("Enter a positive pressure in kg.");
        }
        if (pressure != Pressure.KG && pressureKg != null) {
            throw new IllegalArgumentException("A pressure amount is only used with kg.");
        }
        if (temperature == null || temperature.signum() <= 0 || temperatureUnit == null) {
            throw new IllegalArgumentException("Enter a positive temperature and choose °F or °C.");
        }
    }
}

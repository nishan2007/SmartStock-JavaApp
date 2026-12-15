package utils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;

/** Converts store amounts using the GYD-per-USD rate saved with the document. */
public final class SalesDocumentCurrency {
    private SalesDocumentCurrency() { }

    public static BigDecimal validateRate(BigDecimal rate) {
        if (rate == null) return null;
        if (rate.compareTo(new BigDecimal("0.000001")) < 0
                || rate.compareTo(new BigDecimal("999999.999999")) > 0
                || rate.stripTrailingZeros().scale() > 6) {
            throw new IllegalArgumentException("Enter a positive GYD-per-USD rate with up to six decimal places.");
        }
        return rate.stripTrailingZeros();
    }

    public static BigDecimal toUsd(BigDecimal amount, BigDecimal rate) {
        return (amount == null ? BigDecimal.ZERO : amount).divide(rate, 2, RoundingMode.HALF_UP);
    }

    public static String format(BigDecimal amount, BigDecimal usdExchangeRate) {
        if (usdExchangeRate == null) return CurrencyFormatter.format(amount);
        return formatUsd(toUsd(amount, usdExchangeRate));
    }

    public static String formatUsd(BigDecimal amount) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.US);
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return "USD " + format.format(amount);
    }
}

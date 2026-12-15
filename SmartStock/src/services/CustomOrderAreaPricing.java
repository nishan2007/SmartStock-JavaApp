package services;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** Shared roll-width and unit conversion rules for custom order area pricing. */
public final class CustomOrderAreaPricing {
    private CustomOrderAreaPricing() {}

    public static BigDecimal billableArea(BigDecimal width, BigDecimal length, BigDecimal maximumWidth,
                                          String dimensionUnit, String areaUnit) {
        BigDecimal chargedWidth=maximumWidth!=null && maximumWidth.signum()>0 ? maximumWidth : width;
        String area=unit(areaUnit);
        if(area.isBlank())return chargedWidth.multiply(length);
        BigDecimal metres=switch(unit(dimensionUnit)) {
            case "IN","INCH","INCHES" -> new BigDecimal("0.0254");
            case "FT","FOOT","FEET" -> new BigDecimal("0.3048");
            case "CM" -> new BigDecimal("0.01");
            case "MM" -> new BigDecimal("0.001");
            default -> BigDecimal.ONE;
        };
        BigDecimal squareUnit=switch(area) {
            case "SQ_IN","SQUARE_INCH","SQUARE_INCHES" -> new BigDecimal("0.00064516");
            case "SQ_FT","SQUARE_FOOT","SQUARE_FEET" -> new BigDecimal("0.09290304");
            case "SQ_CM","SQUARE_CENTIMETRE","SQUARE_CENTIMETERS" -> new BigDecimal("0.0001");
            case "SQ_MM" -> new BigDecimal("0.000001");
            default -> BigDecimal.ONE;
        };
        return chargedWidth.multiply(length).multiply(metres.pow(2)).divide(squareUnit,6,RoundingMode.HALF_UP);
    }

    private static String unit(String value){return value==null?"":value.trim().toUpperCase(Locale.ROOT);}
}

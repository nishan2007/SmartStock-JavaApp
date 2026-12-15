package gy.deckers.studio;

import java.math.BigDecimal;
import java.util.*;

final class BusinessCardSeries {
    record Format(boolean pad, int digits, String prefix, String suffix) {
        boolean hasAffixes() {
            return !prefix.isEmpty() || !suffix.isEmpty();
        }

        private List<String> numbers(String start, String step, int count) {
            var numbers = pad ? paddedValues(start, step, count, digits)
                    : BusinessCardSeries.values(start, step, count, 0);
            if (hasAffixes()) {
                int affixLength = prefix.length() + suffix.length();
                int longest = numbers.stream().mapToInt(String::length).max().orElseThrow();
                if ((long) affixLength + longest > 100_000)
                    throw new IllegalArgumentException("The prefix, number and suffix exceed the merge field length.");
                if ((long) affixLength * count > publishing.PublicationFiles.MAX_BYTES)
                    throw new IllegalArgumentException("The formatted series exceeds the project size limit.");
            }
            return numbers;
        }

        List<String> values(String start, String step, int count) {
            var numbers = numbers(start, step, count);
            if (hasAffixes()) numbers.replaceAll(this::withAffixes);
            return numbers;
        }

        String preview(String start, String step, int count) {
            var numbers = numbers(start, step, count);
            String first = withAffixes(numbers.get(0));
            return count == 1 ? first : first + "  …  " + withAffixes(numbers.get(count - 1));
        }

        private String withAffixes(String number) {
            return prefix + number + suffix;
        }
    }

    static String startingNumber(String value) {
        try {
            values(value, "1", 1, 0);
            return value;
        } catch (IllegalArgumentException ex) {
            return "1";
        }
    }

    static int savedWidth(String start) {
        String number=start.trim().replaceFirst("^[+-]", "");
        int point=number.indexOf('.');
        String whole=point<0?number:number.substring(0,point);
        return whole.matches("0[0-9]+")?Math.min(40,whole.length()):0;
    }
    static List<String> paddedValues(String start,String step,int count,int digits) {
        if(digits!=0)return values(start,step,count,digits);
        List<String> plain=values(start,step,count,0);
        int width=savedWidth(start);
        for(String value:plain){
            String whole=value.replaceFirst("^-", "").split("\\.",2)[0];
            width=Math.max(width,whole.length());
        }
        return values(start,step,count,Math.min(40,width));
    }
    static List<String> values(String start, String step, int count, int digits) {
        if (count < 1 || count > 10000 || digits < 0 || digits > 40)
            throw new IllegalArgumentException("Use 1–10000 rows and 0–40 minimum digits.");
        if (start.length() > 80 || step.length() > 80) throw new IllegalArgumentException("Number is too long.");
        BigDecimal first = new BigDecimal(start.trim()), increment = new BigDecimal(step.trim());
        if (Math.abs((long)first.scale()) > 40 || Math.abs((long)increment.scale()) > 40
                || first.precision() > 40 || increment.precision() > 40)
            throw new IllegalArgumentException("Use numbers with up to 40 digits and decimal places.");
        List<String> result = new ArrayList<>();
        for (int i=0;i<count;i++) {
            String value=first.add(increment.multiply(BigDecimal.valueOf(i))).stripTrailingZeros().toPlainString();
            boolean negative=value.startsWith("-");String absolute=negative?value.substring(1):value;
            int point=absolute.indexOf('.'), length=point<0?absolute.length():point;
            result.add((negative?"-":"")+"0".repeat(Math.max(0,digits-length))+absolute);
        }
        return result;
    }
}

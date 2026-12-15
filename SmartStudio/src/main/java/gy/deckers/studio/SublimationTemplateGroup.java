package gy.deckers.studio;

import services.LanApiClient.SublimationTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

record SublimationTemplateGroup(List<SublimationTemplate> variants) {
    private record Key(long itemId, String productSize, SublimationSheet.FinishedSize size, String plaqueShape, Long unmeasuredVariant) {}

    static List<SublimationTemplateGroup> group(List<SublimationTemplate> templates) {
        var groups = new LinkedHashMap<Key, List<SublimationTemplate>>();
        for (var template : templates) {
            var size = SublimationSheet.finishedSize(template);
            var productSize = Objects.toString(template.productSize(), "").strip().toLowerCase(Locale.ROOT);
            var key = new Key(template.itemId(), productSize, size, PlaqueGuide.identify(template),
                    size == null ? template.variantId() : null);
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(template);
        }
        return groups.values().stream().map(List::copyOf).map(SublimationTemplateGroup::new).toList();
    }

    SublimationTemplate representative() { return variants.get(0); }

    boolean contains(SublimationTemplate template) {
        return template != null && variants.stream().anyMatch(v -> v.itemId() == template.itemId()
                && Objects.equals(v.variantId(), template.variantId()));
    }

    @Override public String toString() {
        String label = variantLabel(representative());
        return variants.size() == 1 ? label : label + " + " + (variants.size() - 1) + " more";
    }

    String variantNames() {
        return variants.stream().map(SublimationTemplateGroup::variantLabel).collect(Collectors.joining(", "));
    }

    private static String variantLabel(SublimationTemplate template) {
        if (template.variantId() == null) return template.product();
        String name = Objects.toString(template.variant(), "");
        String color = template.color();
        return color == null || color.isBlank() || name.toLowerCase(Locale.ROOT).contains(color.toLowerCase(Locale.ROOT))
                ? name : name + " / " + color;
    }
}

package services;

import java.util.List;

/** Display preferences belong to an output. Linked screens share products, not presentation. */
public record DeckersTvStyle(Design design, Transition transition, Pace pace,
                             boolean shuffle, boolean hidePrice, String caption) {
    public static final int CAPTION_LIMIT = 60;

    public enum Design {
        MIX("Studio mix"), ORBIT("Orbit"), CITRUS("Citrus"), GALLERY("Gallery"),
        TIDE("Tide"), POP("Pop"), MIDNIGHT("Midnight");

        private final String label;
        Design(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public enum Transition {
        MIX("Variety"), DISSOLVE("Dissolve"), GLIDE("Glide"), IRIS("Iris"),
        SWEEP("Ribbon sweep"), LIFT("Lift"), BLINDS("Blinds"), CURTAIN("Curtain"),
        BLOOM("Bloom"), OFF("None");

        private final String label;
        Transition(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public enum Pace {
        QUICK("Quick", 440), SMOOTH("Smooth", 740), GENTLE("Gentle", 1100);

        private final String label;
        private final int millis;
        Pace(String label, int millis) { this.label = label; this.millis = millis; }
        public int millis() { return millis; }
        @Override public String toString() { return label; }
    }

    private static final List<Design> LOOKS = List.of(Design.ORBIT, Design.CITRUS,
            Design.GALLERY, Design.TIDE, Design.POP, Design.MIDNIGHT);
    private static final List<Transition> EFFECTS = List.of(Transition.DISSOLVE, Transition.SWEEP,
            Transition.GLIDE, Transition.IRIS, Transition.LIFT, Transition.BLINDS,
            Transition.CURTAIN, Transition.BLOOM);

    public static final DeckersTvStyle DEFAULT = new DeckersTvStyle(Design.MIX, Transition.MIX,
            Pace.SMOOTH, false, false, "");

    public DeckersTvStyle {
        if (design == null) design = Design.MIX;
        if (transition == null) transition = Transition.MIX;
        if (pace == null) pace = Pace.SMOOTH;
        caption = caption == null ? "" : caption.strip();
        if (caption.codePointCount(0, caption.length()) > CAPTION_LIMIT || caption.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Use a single caption of up to 60 characters.");
    }

    // A different first look on each pass keeps even short playlists varied.
    // The manager can reproduce any composition from the player's cue number.
    public Design lookAt(int cue) {
        return design == Design.MIX ? across(LOOKS, cue) : design;
    }

    public Transition effectAt(int cue) {
        return transition == Transition.MIX ? across(EFFECTS, cue) : transition;
    }

    private static <T> T across(List<T> options, int cue) {
        int n = options.size();
        int pass = Math.floorDiv(cue, n);
        return options.get(Math.floorMod(Math.floorMod(cue, n) + pass, n));
    }

    public DeckersTvStyle withDesign(Design next) {
        return new DeckersTvStyle(next, transition, pace, shuffle, hidePrice, caption);
    }
}

package ui.screens;

import services.LanApiClient.TvAd;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/** Visit each eligible item once per pass, including in shuffle mode. Peek also drives preloading. */
final class DeckersTvSequence {
    private final Random random;
    private List<TvAd> source = List.of(), order = List.of(), following;
    private boolean shuffle;
    private int index;

    DeckersTvSequence() { this(ThreadLocalRandom.current()); }
    DeckersTvSequence(Random random) { this.random = random; }

    void reset(List<TvAd> items, boolean shuffle, TvAd anchor) {
        source = List.copyOf(items);
        following = null;
        this.shuffle = shuffle;
        if (shuffle) {
            var mixed = new ArrayList<>(source);
            Collections.shuffle(mixed, random);
            if (anchor != null && !mixed.isEmpty())
                Collections.swap(mixed, 0, DeckersTvPlayer.updatedIndex(anchor, mixed));
            order = mixed;
            index = 0;
        } else {
            order = source;
            index = DeckersTvPlayer.updatedIndex(anchor, order);
        }
    }

    TvAd current() { return order.isEmpty() ? null : order.get(index); }
    int position() { return order.isEmpty() ? 0 : index + 1; }
    int size() { return order.size(); }

    TvAd peek() {
        if (order.isEmpty()) return null;
        if (index + 1 < order.size()) return order.get(index + 1);
        if (following == null) {
            if (!shuffle || order.size() == 1) following = order;
            else {
                var next = new ArrayList<>(source);
                Collections.shuffle(next, random);
                if (next.get(0).productId() == current().productId())
                    Collections.swap(next, 0, 1 + random.nextInt(next.size() - 1));
                following = next;
            }
        }
        return following.get(0);
    }

    TvAd next() {
        if (peek() == null) return null;
        if (++index == order.size()) {
            order = following;
            following = null;
            index = 0;
        }
        return current();
    }

    TvAd previous() {
        if (order.isEmpty()) return null;
        index = Math.floorMod(index - 1, order.size());
        return current();
    }
}

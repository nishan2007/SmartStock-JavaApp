package gy.deckers.studio;

import publishing.Publication;
import java.util.List;

/** Snapshots are read-only. In-place edits target the current page. Operations
 * that transform the entire design replace the live publication. */
final class PublicationEdits {
    private Publication live;
    private List<Publication.Page> pages;
    private String settings;

    // A validated page edit may have been prepared on a detached copy (e.g.
    // image import). Its other pages still correspond to the current snapshot.
    void adoptPageEdit(Publication original, Publication replacement) {
        if (live == original && replacement.pages.size() == pages.size()) {
            live = replacement;
            pages = List.copyOf(replacement.pages);
        }
    }

    void bind(Publication source) {
        live = source;
        pages = List.copyOf(source.pages);
        settings = Publication.JSON.toJson(source.copyWithoutPages());
    }

    Publication snapshot(Publication source, int active, Publication previous) {
        if (source != live) {
            bind(source);
            return source.copy();
        }
        var next = source.copyWithoutPages();
        String header = Publication.JSON.toJson(next);
        boolean changed = !header.equals(settings) || pages.size() != source.pages.size()
                || !source.assets.equals(previous.assets) || !source.assetFiles.equals(previous.assetFiles);
        for (int i = 0; i < source.pages.size(); i++) {
            var page = source.pages.get(i);
            if (i >= pages.size() || pages.get(i) != page ||
                    (i == active && !Publication.JSON.toJson(page).equals(
                            Publication.JSON.toJson(previous.pages.get(i))))) {
                next.pages.add(page.copy());
                changed = true;
            } else {
                next.pages.add(previous.pages.get(i));
            }
        }
        if (!changed) return previous;
        settings = header;
        pages = List.copyOf(source.pages);
        return next;
    }
}

package gy.deckers.studio;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import javax.swing.*;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import publishing.Publication;
import publishing.PublicationPreflight;
import publishing.PublicationRenderer;
import ui.design.DeckersSwing;

/** Local review of the same job input used for production. */
final class PrintCheck {
    record Report(List<String> details, List<String> warnings) {
        Report { details = List.copyOf(details); warnings = List.copyOf(warnings); }

        Report withDetails(String... extra) {
            var lines = new ArrayList<>(details);
            lines.addAll(List.of(extra));
            return new Report(lines, warnings);
        }
    }

    private PrintCheck() {}

    static String size(double width, double height) {
        return String.format(Locale.ROOT, "%.2f × %.2f mm", width, height);
    }

    static Report publication(Publication job) throws InterruptedException {
        var renderer = new PublicationRenderer(job);
        int sides = renderer.sheets();
        return publication(job, 0, job.pages.size() - 1, null, true)
                .withDetails("Sheet " + size(job.print.width, job.print.height),
                        sides + (job.print.duplex ? " output sides · duplex" : " output sheets"));
    }

    static Report publication(Publication job, int first, int last, Map<String, String> record,
                              boolean checkMerge) throws InterruptedException {
        if (checkMerge) requireMergeData(job);
        else job.validate();
        List<String> warnings = new ArrayList<>();
        List<Map<String, String>> rows = record != null ? List.of(record)
                : job.mergeRows.isEmpty() ? List.of(Map.of()) : job.mergeRows;
        boolean numberedRows = record == null && !job.mergeRows.isEmpty();
        var details = new ArrayList<String>();
        double inset = job.sublimationBleed == null ? 0 : 2 * job.sublimationBleed;
        details.add("Finished size " + size(job.width - inset, job.height - inset));
        if (job.sublimationBleed != null) {
            details.add("Transfer sheet " + size(job.width, job.height)
                    + (job.mirrorTransfer ? " · mirrored" : " · right-reading"));
            if (job.sublimationSurface != null && !job.sublimationSurface.surface().verified())
                warnings.add("This surface is awaiting sign-off. Continue only for a test transfer.");
        }

        // Use the production text layout and original image dimensions. A small
        // drawing surface avoids allocating a full sheet for each merge record.
        Publication layout = job.copy();
        for (int prior=0;prior<first;prior++)
            layout.pages.get(prior).objects.removeIf(layer->layer.story.isBlank());
        var graphics = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB).createGraphics();
        int pages = 0;
        try {
            for (int page = first; page <= last; page++) {
                var design = job.pages.get(page);
                if (design.reference) continue;
                pages++;
                String location = "Page " + (page + 1);
                if (job.sublimationBleed != null && SublimationSheet.outsideSafeArea(job, page))
                    warnings.add(location + ": Text or codes cross the safe area. Check the outline, seam and exclusions.");
                var renderer = new PublicationRenderer(layout);
                Set<List<Map.Entry<String, String>>> checked = new LinkedHashSet<>();
                Set<String> reported = new LinkedHashSet<>();
                for (int row = 0; row < rows.size(); row++) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (!checked.add(List.copyOf(rows.get(row).entrySet()))) continue;
                    renderer.page(graphics, page, rows.get(row));
                    for (String raw : renderer.warnings()) {
                        if (!reported.add(raw)) continue;
                        String finding = finding(raw);
                        if (finding != null) {
                            String where = location + (numberedRows ? ", first seen on merge row " + (row + 1) : "");
                            warnings.add(where + ": " + finding);
                        }
                    }
                }
                // Earlier pages affect this renderer only through linked text.
                // Keep the story frames and avoid repeating unrelated findings.
                layout.pages.get(page).objects.removeIf(layer->layer.story.isBlank());
            }
        } finally {
            graphics.dispose();
        }
        if (pages == 0) throw new IllegalArgumentException("Choose at least one printable page.");
        details.add(pages + (pages == 1 ? " design page" : " design pages"));
        return new Report(details, List.copyOf(new LinkedHashSet<>(warnings)));
    }

    private static void requireMergeData(Publication job) {
        try {
            PublicationPreflight.requireMergeData(job);
        } catch (IllegalArgumentException ex) {
            if (ex.getMessage()!=null && ex.getMessage().startsWith("Invalid barcode:"))
                throw new IllegalArgumentException("An output code is invalid. Check the code format and its data.");
            throw ex;
        }
    }

    private static String finding(String warning) {
        if (warning.startsWith("Text overflow") || warning.startsWith("Linked story overflow"))
            return "Text exceeds its frame. Enlarge the frame, adjust the type, or shorten the text.";
        if (warning.startsWith("Table cell overflow"))
            return "A table cell overflows. Widen the column or adjust its type.";
        if (warning.startsWith("Object may clip"))
            return "Artwork may clip. Check placement against the trim and bleed.";
        if (warning.startsWith("Font substituted"))
            return warning + ". Install the font or select an available font.";
        if (warning.startsWith("Image below"))
            return "An image is below 150 PPI at its placed crop and size. Use more source pixels or decrease the placed size.";
        if (warning.startsWith("Missing image") || warning.startsWith("Unreadable image"))
            return "Artwork is missing or unreadable. Replace the affected picture.";
        if (warning.startsWith("Invalid QR") || warning.startsWith("Invalid BARCODE"))
            throw new IllegalArgumentException("An output code is invalid. Check the code format and its data.");
        return null;
    }

    static String photoResolution(String location, PhotoFraming photo, double widthMm, double heightMm) {
        double scale=Math.max(widthMm/photo.width(),heightMm/photo.height())*photo.zoom();
        if(Math.abs(photo.offsetX()*widthMm)>=(widthMm+photo.width()*scale)/2
                || Math.abs(photo.offsetY()*heightMm)>=(heightMm+photo.height()*scale)/2)
            return location+": The photo is outside its frame. Recenter the image.";
        double ppi = 25.4 / scale;
        if (ppi >= 300) return null;
        return String.format(Locale.ROOT, "%s: %.0f PPI at the current framing. Use a larger source or zoom out to reach 300 PPI.",
                location, ppi);
    }

    static Report passport(PassportPhotos.Template template, PhotoFraming photo, double bleed) {
        Objects.requireNonNull(photo, "Choose a photo first.");
        String warning = photoResolution("Photo", photo, template.width * 25.4 / 72, template.height * 25.4 / 72);
        return new Report(List.of(template.label, "One 4 × 6 inch sheet",
                        bleed > 0 ? "2 mm bleed and trim marks" : "Finished photo edges"),
                warning == null ? List.of() : List.of(warning));
    }

    static Report badge(BadgeTemplate job, BufferedImage fallback, boolean firstBack, boolean both) throws java.io.IOException {
        var warnings=new ArrayList<String>();
        for (boolean back : both ? new boolean[]{false,true} : new boolean[]{firstBack}) {
            var side=back?job.backElements:job.elements;
            for (int i=0;i<side.size();i++) {
                var layer=side.get(i);
                if (layer.hidden) continue;
                String location=(back?"Back":"Front")+", layer "+(i+1);
                if (layer.x<0||layer.y<0||layer.x+layer.width>job.widthMm+.001||layer.y+layer.height>job.heightMm+.001)
                    warnings.add(location+": Artwork extends past the finished edge. Check placement.");
                if ("PHOTO".equals(layer.type)) {
                    var photo=layer.personalPhoto==null?fallback:layer.personalPhoto;
                    if (photo==null) warnings.add(location+": This photo frame is empty. Add a photo if needed.");
                    else {
                        var frame=layer.photoFraming!=null&&layer.photoFraming.source()==photo
                                ?layer.photoFraming:PhotoFraming.initial(photo);
                        String warning=photoResolution(location,frame,layer.width,layer.height);
                        if (warning!=null) warnings.add(warning);
                    }
                } else if ("IMAGE".equals(layer.type)) {
                    var crop=layer.crop().region(layer.artwork());
                    double ppi=25.4*Math.min(crop.getWidth()/layer.width,crop.getHeight()/layer.height);
                    if (ppi<300) warnings.add(String.format(Locale.ROOT,
                            "%s: %.0f PPI at the placed crop. Use a higher-resolution image or reduce the placed size.",location,ppi));
                } else if ("TEXT".equals(layer.type)&&!publishing.PublicationFonts.available(layer.font)) {
                    warnings.add(location+": Font substituted: "+layer.font+". Install or replace the font.");
                }
            }
        }
        return new Report(List.of("Finished size "+size(job.widthMm,job.heightMm),
                both?"2 sides · Front and Back":firstBack?"1 side · Back":"1 side · Front"),warnings);
    }

    static Report image(BufferedImage image) {
        Objects.requireNonNull(image, "Choose an image first.");
        return new Report(List.of(image.getWidth() + " × " + image.getHeight() + " pixels",
                "One image · fits the selected printer’s printable area"), List.of());
    }

    static Report imageMedia(BufferedImage image, java.awt.print.PageFormat actual) {
        double scale=Math.min(actual.getImageableWidth()/image.getWidth(),actual.getImageableHeight()/image.getHeight());
        double ppi=72/scale;
        return new Report(List.of("Image at "+size(image.getWidth()*scale*25.4/72,image.getHeight()*scale*25.4/72),
                String.format(Locale.ROOT,"%.0f PPI on selected media",ppi)),ppi<150
                ?List.of("The image is below 150 PPI at this print size. Use smaller media or a higher-resolution image."):List.of());
    }

    static Report pdf(PDDocument document, int[] pages, boolean rasterExport) throws InterruptedException {
        var sizes = new java.util.LinkedHashMap<String, List<Integer>>();
        for (int index : pages) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var page = document.getPage(index);
            var crop=page.getCropBox();
            if (rasterExport) {
                double pixels=4.0*crop.getWidth()*crop.getHeight();
                if (!Double.isFinite(pixels)||pixels<=0||pixels>16_000_000)
                    throw new IllegalArgumentException("Page "+(index+1)+" is too large for PNG export. Crop it or export fewer pages.");
            }
            String description = pdfSize(page.getMediaBox(), page.getRotation());
            var media=page.getMediaBox();
            if (!java.util.Arrays.equals(media.getCOSArray().toFloatArray(),crop.getCOSArray().toFloatArray())) {
                description += " · crop " + pdfSize(crop, page.getRotation());
                float x=crop.getLowerLeftX()-media.getLowerLeftX(),y=crop.getLowerLeftY()-media.getLowerLeftY();
                if(x!=0||y!=0)description += " · offset " + String.format(Locale.ROOT,"%.2f mm horizontally, %.2f mm vertically",x*25.4/72,y*25.4/72);
            }
            sizes.computeIfAbsent(description, key -> new ArrayList<>()).add(index + 1);
        }
        var details = new ArrayList<String>();
        details.add(pages.length + (rasterExport ? " PNG pages · 144 DPI" : " PDF pages · actual size"));
        sizes.forEach((description, indices) -> details.add("Pages " + pageRanges(indices) + " · " + description));
        return new Report(details, sizes.size() > 1 && !rasterExport
                ? List.of("Mixed page sizes, orientations or crop boxes. Check the media required by each group.") : List.of());
    }

    static Report pdfMedia(PDDocument document, java.awt.print.PageFormat actual,
                           javax.print.attribute.PrintRequestAttributeSet settings) {
        var clipped=new ArrayList<Integer>();
        var ranges=(javax.print.attribute.standard.PageRanges)settings.get(javax.print.attribute.standard.PageRanges.class);
        for (int i=0;i<document.getNumberOfPages();i++) {
            if (ranges!=null&&!ranges.contains(i+1))continue;
            var page=document.getPage(i);
            var crop=page.getCropBox();
            boolean turned=Math.floorMod(page.getRotation(),180)==90;
            double width=turned?crop.getHeight():crop.getWidth();
            double height=turned?crop.getWidth():crop.getHeight();
            double availableWidth=actual.getImageableWidth()+.5,availableHeight=actual.getImageableHeight()+.5;
            if ((width>availableWidth||height>availableHeight)
                    &&(width>availableHeight||height>availableWidth))clipped.add(i+1);
        }
        return new Report(List.of("Selected stock "+size(actual.getWidth()*25.4/72,actual.getHeight()*25.4/72),
                        "Printable area "+size(actual.getImageableWidth()*25.4/72,actual.getImageableHeight()*25.4/72)),
                clipped.isEmpty()?List.of():List.of("Pages "+pageRanges(clipped)
                        +" exceed the selected printable area at actual size. Choose media with more printable space if content reaches the edges."));
    }

    private static String pdfSize(PDRectangle box, int rotation) {
        boolean turned = Math.floorMod(rotation, 180) == 90;
        float width = turned ? box.getHeight() : box.getWidth();
        float height = turned ? box.getWidth() : box.getHeight();
        return size(width * 25.4 / 72, height * 25.4 / 72)
                + (width > height ? " landscape" : width < height ? " portrait" : " square");
    }

    private static String pageRanges(List<Integer> pages) {
        var ranges = new java.util.StringJoiner(", ");
        int start = pages.get(0), end = start;
        for (int page : pages.subList(1, pages.size())) {
            if (page == end + 1) end = page;
            else {
                ranges.add(start == end ? String.valueOf(start) : start + "–" + end);
                start = end = page;
            }
        }
        ranges.add(start == end ? String.valueOf(start) : start + "–" + end);
        return ranges.toString();
    }

    static String summary(Report report) {
        var message = new StringBuilder(String.join("\n", report.details()));
        if (report.warnings().isEmpty()) message.append("\n\nNo issues found by Print Check.");
        else {
            message.append("\n\nReview before continuing\n");
            for (String warning : report.warnings()) message.append("\n• ").append(warning);
        }
        return message.toString();
    }

    static boolean review(Component owner, String action, Callable<Report> check) {
        var window = owner instanceof java.awt.Window top ? top : SwingUtilities.getWindowAncestor(owner);
        var dialog = new JDialog(window, "Print Check",
                java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var content = DeckersSwing.panel();
        content.setLayout(new BorderLayout(8, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        var text = new JTextArea("Checking output…", 12, 52);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.getAccessibleContext().setAccessibleName("Print Check results");
        content.add(new JScrollPane(text), BorderLayout.CENTER);
        var actions = DeckersSwing.panel();
        var close = StudioRibbon.button(action == null ? "Close" : "Back", dialog::dispose);
        actions.add(close);
        boolean[] approved = {false};
        var proceed = StudioRibbon.button(action == null ? "Continue" : action, () -> {
            approved[0] = true;
            dialog.dispose();
        });
        proceed.setEnabled(false);
        if (action != null) actions.add(proceed);
        content.add(actions, BorderLayout.SOUTH);
        StudioVisuals.styleTree(content);
        dialog.setContentPane(content);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke("ESCAPE"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        var worker = new SwingWorker<Report, Void>() {
            @Override protected Report doInBackground() throws Exception { return check.call(); }
            @Override protected void done() {
                if (!dialog.isDisplayable()) return;
                try {
                    text.setText(summary(get()));
                    text.setCaretPosition(0);
                    proceed.setEnabled(true);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ex) {
                    text.setText("Output blocked\n\n" + Objects.toString(ex.getCause().getMessage(), "Could not check this output."));
                } catch (CancellationException ignored) {
                    dialog.dispose();
                }
            }
        };
        dialog.pack();
        dialog.setMinimumSize(new Dimension(320, 220));
        dialog.setLocationRelativeTo(owner);
        worker.execute();
        dialog.setVisible(true);
        worker.cancel(true);
        return approved[0];
    }
}

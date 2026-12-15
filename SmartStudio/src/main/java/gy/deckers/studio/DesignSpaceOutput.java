package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationRenderer;
import publishing.PublicationPreflight;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.nio.file.Path;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.print.attribute.standard.Sides;

/** One physical output sequence for preview, PDF and printer submission. */
final class DesignSpaceOutput {
    enum Mode {
        ACTUAL("Actual size"), PACKED("Multiple per sheet"), LARGE("Large format");

        private final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private final Publication job;
    private final Mode mode;
    private final PublicationRenderer renderer;
    private final int[] pages;
    private final int[] recordEnds;
    private final int count;

    DesignSpaceOutput(Publication job, int imageLimit) {
        this.job = job;
        mode = Mode.valueOf(job.designSpaceOutput);
        renderer = new PublicationRenderer(job, imageLimit);
        if (packed()) {
            pages = recordEnds = new int[0];
            count = renderer.sheets();
            return;
        }

        pages = IntStream.range(0, job.pages.size()).filter(i -> !job.pages.get(i).reference).toArray();
        if (pages.length == 0) throw new IllegalArgumentException("Choose at least one printable page.");
        recordEnds = new int[job.mergeRows.size()];
        int copies = Math.max(1, job.print.quantity);
        if (recordEnds.length > 0) {
            copies = 0;
            for (int i = 0; i < recordEnds.length; i++) {
                int quantity = PublicationRenderer.recordQuantity(job.mergeRows.get(i));
                copies += quantity;
                if (copies > 100000) throw new IllegalArgumentException("Merge exceeds 100000 copies.");
                recordEnds[i] = copies;
            }
        }
        count = Math.multiplyExact(copies, pages.length);
    }

    boolean packed() { return mode == Mode.PACKED; }
    double width() { return packed() ? job.print.width : job.width; }
    double height() { return packed() ? job.print.height : job.height; }
    int count() { return count; }

    Map<String,String> record(int outputIndex) {
        if (recordEnds.length == 0) return Map.of();
        int record = Arrays.binarySearch(recordEnds, outputIndex / pages.length + 1);
        return job.mergeRows.get(record >= 0 ? record : -record - 1);
    }

    void paint(Graphics2D graphics, int index) {
        if (packed()) renderer.sheet(graphics, index);
        else renderer.page(graphics, pages[index % pages.length], record(index));
    }

    BufferedImage preview(int index) {
        double scale = Math.min(96 / 25.4, 1400 / Math.max(width(), height()));
        int width = Math.max(1, (int) Math.ceil(width() * scale));
        int height = Math.max(1, (int) Math.ceil(height() * scale));
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.scale(scale, scale);
            paint(graphics, index);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    PrintCheck.Report check() throws IOException, InterruptedException {
        if (packed()) return PrintCheck.publication(job);
        PrintCheck.Report report = PrintCheck.publication(job,0,job.pages.size()-1,null,true)
                .withDetails(count + " output pages");
        if (mode != Mode.LARGE) return report;
        var belowTarget = BannerImageResolution.belowTarget(job);
        if (belowTarget.isEmpty()) return report;
        var warnings = new java.util.ArrayList<>(report.warnings());
        warnings.add(belowTarget.size() + " images are below the large-format resolution target. Review image quality at the finished size.");
        return new PrintCheck.Report(report.details(), List.copyOf(warnings));
    }

    void export(Path file, int first, int last) throws IOException {
        if (first < 0 || last < first || last >= count || last - first >= 1000)
            throw new IOException("Choose a range of at most 1000 output pages.");
        PublicationPreflight.requireMergeData(job);
        PublicationPdf.writeSheets(file,width(),height(),Sides.ONE_SIDED,first,last,
                this::paint,mode == Mode.LARGE || Math.max(width(),height()) > 5080);
    }

    void requireMedia(PageFormat format) throws PrinterException {
        if (!matchesMedia(format,width(),height()) && !matchesMedia(format,height(),width()))
            throw new PrinterException("Choose printer media matching the design size.");
    }

    private static boolean matchesMedia(PageFormat format, double width, double height) {
        return Math.abs(width*PublicationPrinting.POINTS_PER_MM-format.getWidth())<=2
                && Math.abs(height*PublicationPrinting.POINTS_PER_MM-format.getHeight())<=2;
    }

    Printable printable() {
        return (graphics, format, index) -> {
            if (index < 0 || index >= count) return Printable.NO_SUCH_PAGE;
            if(packed()) PublicationPrinting.requireFits(job,format);
            else requireMedia(format);
            boolean straight = matchesMedia(format,width(),height());
            Graphics2D draw = (Graphics2D) graphics.create();
            draw.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            try {
                if (!straight) {
                    draw.translate(height()*PublicationPrinting.POINTS_PER_MM, 0);
                    draw.rotate(Math.PI / 2);
                }
                draw.scale(PublicationPrinting.POINTS_PER_MM, PublicationPrinting.POINTS_PER_MM);
                draw.clip(new Rectangle2D.Double(0,0,width(),height()));
                paint(draw,index);
            } finally {
                draw.dispose();
            }
            return Printable.PAGE_EXISTS;
        };
    }
}

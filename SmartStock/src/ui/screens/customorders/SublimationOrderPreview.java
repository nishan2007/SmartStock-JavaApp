package ui.screens.customorders;

import com.google.gson.JsonObject;
import publishing.Publication;
import publishing.PublicationClient;
import publishing.SublimationSurface;
import publishing.SublimationViewer;
import services.LanApiClient;
import ui.helpers.UiTaskRunner;

import javax.swing.*;
import java.awt.Window;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class SublimationOrderPreview {
    private record Design(UUID id, String title) {
        @Override public String toString() { return title; }
    }

    private record Models(Long itemId, Long variantId, LanApiClient.SublimationSetup setup, List<Design> designs) {}

    private SublimationOrderPreview() {}

    static void link(Window owner, long order, long line) {
        var chooser = new JFileChooser();
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Smart Studio publication", "sspub"));
        if (chooser.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION) return;
        var file = chooser.getSelectedFile().toPath();
        UiTaskRunner.submit(owner, "sublimation.link-order-design", () -> {
            if (java.nio.file.Files.size(file) > publishing.PublicationFiles.MAX_BYTES)
                throw new java.io.IOException("The publication exceeds the size limit.");
            var publication = publishing.PublicationFiles.read(java.nio.file.Files.readAllBytes(file));
            var models = load(order, line);
            if (!SublimationViewer.hasModel(publication)) bindCurrentModel(publication, models);
            requireMatchingBlank(publication, models);
            publication.orderId = order;
            publication.lineId = line;
            publication.template = false;
            return PublicationClient.save(publication, UUID.randomUUID(), 0);
        }, saved -> message(owner, "Design linked to the selected order line."),
                failure -> message(owner, failure.getMessage()));
    }

    static void show(Window owner, long order, long line, String label) {
        UiTaskRunner.submit(owner, "sublimation.order", () -> load(order, line), models -> {
            if (models.designs().isEmpty()) {
                if (!hasBlank(models)) {
                    message(owner, "This item has no saved model. Set it up and link the artwork in Smart Studio.");
                } else if (JOptionPane.showConfirmDialog(owner,
                        "Link artwork to this order line in the Publishing Workspace to see the finished preview. Open the blank now?",
                        "3D product preview", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                    open(owner, models, null, order, line, label);
                }
                return;
            }
            var choices = new java.util.ArrayList<>(models.designs());
            if (hasBlank(models)) choices.add(new Design(null, "Blank product"));
            var design = choices.size() == 1 ? choices.get(0) : (Design) JOptionPane.showInputDialog(owner,
                    "Choose linked artwork", "3D product preview", JOptionPane.PLAIN_MESSAGE, null,
                    choices.toArray(), choices.get(0));
            if (design != null) open(owner, models, design.id(), order, line, label);
        }, failure -> message(owner, failure.getMessage()));
    }

    private static Models load(long order, long line) throws Exception {
        var request = new JsonObject();
        request.addProperty("orderId", order);
        request.addProperty("lineId", line);
        return Publication.JSON.fromJson(LanApiClient.publicationRequest("ORDER_MOCKUP", request).get("mockup"), Models.class);
    }

    private static boolean hasBlank(Models models) {
        return models.setup() != null && models.setup().model() != null;
    }

    private static void open(Window owner, Models models, UUID design, long order, long line, String label) {
        UiTaskRunner.submit(owner, "sublimation.order-preview", () -> {
            if (design == null) {
                SublimationViewer.openBlank(label, models.setup().model(), models.setup().surfaces(), models.setup().photos());
                return true;
            }
            var publication = PublicationClient.loadOrderMockup(design, order, line).publication();
            if (!Objects.equals(publication.orderId, order) || !Objects.equals(publication.lineId, line))
                throw new IllegalStateException("This design is no longer linked to the selected order line.");
            if (!SublimationViewer.hasModel(publication))
                bindCurrentModel(publication, models);
            requireMatchingBlank(publication, models);
            int page = Math.max(0, Math.min(publication.pages.size() - 1,
                    publication.sublimationResumePage == null ? 0 : publication.sublimationResumePage));
            Map<String, String> fields = publication.mergeRows.isEmpty() ? Map.of() : publication.mergeRows.get(0);
            SublimationViewer.openDesign(publication, page, fields);
            return true;
        }, ignored -> {}, failure -> message(owner, failure.getMessage()));
    }

    private static void requireMatchingBlank(Publication publication, Models models) {
        var binding = publication.sublimationSurface;
        if (!Objects.equals(models.itemId(), binding.itemId()) || !Objects.equals(models.variantId(), binding.variantId()))
            throw new IllegalArgumentException("This design is linked to a different blank or variant.");
    }

    private static void bindCurrentModel(Publication publication, Models models) {
        if (publication.sublimationBleed == null || !hasBlank(models))
            throw new IllegalArgumentException("Open this artwork in Smart Studio and link it to a matching product surface.");
        var previous = publication.sublimationSurface;
        if (previous != null && (!Objects.equals(models.itemId(), previous.itemId())
                || !Objects.equals(models.variantId(), previous.variantId())))
            throw new IllegalArgumentException("This design is linked to a different blank or variant.");
        double bleed = publication.sublimationBleed;
        var surfaces = models.setup().surfaces().stream()
                .filter(surface -> previous == null || previous.surface().id().equals(surface.id()))
                .filter(surface -> Math.abs(surface.widthMm() - (publication.width - 2 * bleed)) < .00001
                        && Math.abs(surface.heightMm() - (publication.height - 2 * bleed)) < .00001)
                .filter(surface -> models.setup().model().forSurface(surface.id()) != null).toList();
        if (surfaces.size() != 1)
            throw new IllegalArgumentException("Link the artwork to its exact product surface in Smart Studio.");
        var surface = surfaces.get(0);
        publication.sublimationSurface = new SublimationSurface.Binding(models.itemId(), models.variantId(),
                models.setup().revision(), surface, models.setup().model().forSurface(surface.id()));
        for (var photo : surface.views()) publication.assets.putIfAbsent(photo.asset(), models.setup().photos().get(photo.asset()));
    }

    private static void message(Window owner, String message) {
        JOptionPane.showMessageDialog(owner, message, "3D product preview", JOptionPane.INFORMATION_MESSAGE);
    }
}

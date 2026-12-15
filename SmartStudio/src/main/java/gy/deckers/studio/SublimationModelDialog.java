package gy.deckers.studio;

import publishing.SublimationModel;
import publishing.SublimationSurface;
import services.LanApiClient.SublimationSetup;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.List;

final class SublimationModelDialog {
    private SublimationModelDialog() {}

    static SublimationModel edit(Component owner, SublimationSetup setup, SublimationModel current) {
        var shape = new JComboBox<>(SublimationModel.Shape.values());
        var dimensions = new JTextField(26);
        var color = new JTextField("#ffffff", 9);
        var geometry = new JTextArea(4, 32);
        var assignments = new JTextArea(3, 32);
        var wrapMap = new JTextArea(3, 32);
        var details = new JTextArea(2, 32);
        var checked = new JCheckBox("Compared the 3D placement against the measured blank and sample");
        if (current != null) {
            shape.setSelectedItem(current.shape());
            dimensions.setText(current.widthMm() + " " + current.heightMm() + " " + current.depthMm());
            color.setText(current.color());
            geometry.setText(current.shape() == SublimationModel.Shape.PANEL
                    ? String.join(" ", current.outline().stream().map(p -> p.x() + "," + p.y()).toList())
                    : String.join("\n", current.profile().stream().map(r -> r.heightMm() + " " + r.radiusMm()
                            + (r.innerRadiusMm() == null ? "" : " " + r.innerRadiusMm())).toList()));
            assignments.setText(String.join("\n", current.placements().stream().map(SublimationModelDialog::format).toList()));
            details.setText(String.join("\n", current.parts().stream().map(SublimationModelDialog::formatPart).toList()));
            wrapMap.setText(String.join("\n", current.placements().stream().flatMap(placement ->
                    placement.uvRows().stream().map(row -> placement.surfaceId() + " " + row.heightMm() + " "
                            + String.join(" ", row.points().stream().map(point -> point.x() + "," + point.y()).toList()))).toList()));
        }
        var form = DeckersSwing.panel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        add(form, "Blank shape", shape);
        add(form, "Blank width, height and depth in millimetres", dimensions);
        add(form, "Color in #RRGGBB", color);
        add(form, "Panel outline x,y (0–1) or round rings: height outer radius [inner radius]", new JScrollPane(geometry));
        add(form, "Placement per line: surface FRONT/BACK x bottom, or surface WRAP start° sweep° bottom", new JScrollPane(assignments));
        add(form, "Taper mapping rows: surface height x,y x,y … in flattened template coordinates", new JScrollPane(wrapMap));
        add(form, "Parts: BOX/ELLIPSOID/RING x y z width height depth angle color", new JScrollPane(details));
        var available = setup.surfaces().stream().map(SublimationSurface::id).toArray(String[]::new);
        add(form, available.length == 0 ? "Add a printable surface before mapping artwork." : "Available surface IDs", new JComboBox<>(available));
        form.add(checked);
        while (JOptionPane.showConfirmDialog(owner, form, "3D blank model",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                var type = (SublimationModel.Shape) shape.getSelectedItem();
                var size = numbers(dimensions.getText(), 3);
                var outline = type == SublimationModel.Shape.PANEL
                        ? Arrays.stream(geometry.getText().strip().split("\\s+")).map(pair -> {
                            var point = numbers(pair, 2);
                            return new SublimationSurface.Point(point[0], point[1]);
                        }).toList() : List.<SublimationSurface.Point>of();
                var profile = type == SublimationModel.Shape.ROUND
                        ? geometry.getText().lines().filter(line -> !line.isBlank()).map(SublimationModelDialog::ring).toList()
                        : List.<SublimationModel.Ring>of();
                var uvRows = parseMap(wrapMap.getText());
                var mappings = assignments.getText().lines().filter(line -> !line.isBlank())
                        .map(line -> placement(line, uvRows)).toList();
                if (!uvRows.isEmpty()) throw new IllegalArgumentException("A wrap mapping references an unmapped surface.");
                var model = new SublimationModel(type, size[0], size[1], size[2], color.getText().strip(),
                        outline, profile, mappings, checked.isSelected(), details.getText().lines()
                        .filter(line -> !line.isBlank()).map(SublimationModelDialog::part).toList());
                model.validate(setup.surfaces());
                return model;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(owner, ex.getMessage(), "Check the model", JOptionPane.WARNING_MESSAGE);
            }
        }
        return null;
    }

    private static java.util.Map<String, List<SublimationModel.UvRow>> parseMap(String text) {
        var result = new java.util.LinkedHashMap<String, List<SublimationModel.UvRow>>();
        for (var line : text.lines().filter(value -> !value.isBlank()).toList()) {
            var parts = line.strip().split("\\s+");
            if (parts.length < 4) throw new IllegalArgumentException("Enter a surface, height and two or more template points.");
            var points = Arrays.stream(parts, 2, parts.length).map(pair -> {
                var point = numbers(pair, 2);
                return new SublimationSurface.Point(point[0], point[1]);
            }).toList();
            result.computeIfAbsent(parts[0], key -> new java.util.ArrayList<>())
                    .add(new SublimationModel.UvRow(Double.parseDouble(parts[1]), points));
        }
        return result;
    }

    private static SublimationModel.Placement placement(String line, java.util.Map<String, List<SublimationModel.UvRow>> uvRows) {
        var fields = line.strip().split("\\s+");
        if (fields.length < 4) throw new IllegalArgumentException("Enter a surface ID, face and placement measurements.");
        var face = SublimationModel.Face.valueOf(fields[1].toUpperCase(java.util.Locale.ROOT));
        var values = numbers(String.join(" ", Arrays.copyOfRange(fields, 2, fields.length)),
                face == SublimationModel.Face.WRAP ? 3 : 2);
        var rows = uvRows.remove(fields[0]);
        if (rows != null && face != SublimationModel.Face.WRAP)
            throw new IllegalArgumentException("Taper mapping is available for wraps.");
        return face == SublimationModel.Face.WRAP
                ? new SublimationModel.Placement(fields[0], face, 0, values[2], values[0], values[1], rows)
                : new SublimationModel.Placement(fields[0], face, values[0], values[1], 0, 0);
    }

    private static String format(SublimationModel.Placement placement) {
        return placement.surfaceId() + " " + placement.face() + " "
                + (placement.face() == SublimationModel.Face.WRAP
                ? placement.startDegrees() + " " + placement.sweepDegrees() : placement.xMm())
                + " " + placement.bottomMm();
    }

    private static SublimationModel.Ring ring(String line) {
        int count = line.strip().split("[,\\s]+").length;
        if (count == 2 || count == 3) {
            var values = numbers(line, count);
            return new SublimationModel.Ring(values[0], values[1], count == 3 ? values[2] : null);
        }
        throw new IllegalArgumentException("Enter a height and outer radius, with an optional inner radius.");
    }

    private static SublimationModel.Part part(String line) {
        var fields = line.strip().split("\\s+");
        if (fields.length != 9) throw new IllegalArgumentException("Enter a part shape, seven measurements and a color.");
        var shape = SublimationModel.PartShape.valueOf(fields[0].toUpperCase(java.util.Locale.ROOT));
        var value = numbers(String.join(" ", Arrays.copyOfRange(fields, 1, 8)), 7);
        return new SublimationModel.Part(shape, value[0], value[1], value[2], value[3], value[4], value[5], value[6], fields[8]);
    }

    private static String formatPart(SublimationModel.Part part) {
        return part.shape() + " " + part.xMm() + " " + part.yMm() + " " + part.zMm() + " "
                + part.widthMm() + " " + part.heightMm() + " " + part.depthMm() + " "
                + part.angleDegrees() + " " + part.color();
    }

    private static double[] numbers(String text, int count) {
        var fields = text.strip().split("[,\\s]+");
        if (fields.length != count) throw new IllegalArgumentException("Expected " + count + " measurements.");
        return Arrays.stream(fields).mapToDouble(Double::parseDouble).toArray();
    }

    private static void add(JPanel panel, String text, JComponent field) {
        var label = new JLabel(text);
        label.setLabelFor(field);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        field.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(label);
        panel.add(field);
    }
}

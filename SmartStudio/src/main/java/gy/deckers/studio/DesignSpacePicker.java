package gy.deckers.studio;

import gy.deckers.studio.BadgeTemplatePicker.Choice;
import gy.deckers.studio.BadgeTemplatePicker.Kind;
import gy.deckers.studio.SharedPublicationLibrary.Job;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.function.BooleanSupplier;

final class DesignSpacePicker {
    private final SheetPreview preview = new SheetPreview();
    private final JLabel detail = new JLabel(" ");
    private SwingWorker<BufferedImage, Void> loading;
    private Choice result;

    static List<Choice> choices(List<Job> jobs) {
        return jobs.stream().map(job -> new Choice(job.toString(), Kind.FILE, null, job)).toList();
    }

    static Choice choose(Component owner, SharedPublicationLibrary library, BooleanSupplier active) {
        return new DesignSpacePicker().show(owner, library, active);
    }

    private Choice show(Component owner, SharedPublicationLibrary library, BooleanSupplier active) {
        Window window = SwingUtilities.getWindowAncestor(owner);
        var dialog = new JDialog(window, "Design Space — Shared library", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        JPanel right = new JPanel(new BorderLayout(4, 4));
        JLabel status = new JLabel(library == null ? "Sign in to see shared designs." : "Finding shared designs…");
        right.add(status, BorderLayout.NORTH);
        right.add(preview);
        right.add(detail, BorderLayout.SOUTH);
        var picker = new BadgeTemplatePicker(List.of(), right, choice -> preview(choice, library, active));
        picker.setBorder(BorderFactory.createEmptyBorder(12, 12, 0, 12));
        dialog.add(picker);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(StudioWorkspaceShell.button("Continue current design", () -> finish(dialog, Kind.CURRENT)));
        actions.add(StudioWorkspaceShell.button("Open design file…", () -> finish(dialog, Kind.IMPORT)));
        actions.add(StudioWorkspaceShell.button("New template", () -> finish(dialog, Kind.BLANK)));
        actions.add(StudioWorkspaceShell.button("Cancel", dialog::dispose));
        JButton open = StudioWorkspaceShell.button("Open selected", () -> {
            result = picker.selection();
            if (result != null) dialog.dispose();
        });
        open.setEnabled(false);
        picker.addPropertyChangeListener("selectionAvailable", e -> open.setEnabled(picker.selection() != null));
        actions.add(open);
        dialog.add(actions, BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(open);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke("ESCAPE"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setMinimumSize(new Dimension(Math.max(700, actions.getPreferredSize().width), 440));
        dialog.setSize(900, 580);
        dialog.setLocationRelativeTo(window);
        if (library != null) new SwingWorker<List<Job>, Void>() {
            protected List<Job> doInBackground() throws Exception { return library.jobs(); }
            protected void done() {
                if (!dialog.isDisplayable() || !active.getAsBoolean()) return;
                try {
                    var jobs = get();
                    status.setText(jobs.isEmpty() ? "No shared designs yet. Choose New template." : "Shared designs");
                    picker.replaceChoices(choices(jobs));
                } catch (Exception ex) {
                    var cause = ex.getCause() == null ? ex : ex.getCause();
                    status.setText("Cannot load shared designs.");
                    JOptionPane.showMessageDialog(dialog, cause.getMessage(), "Shared designs", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
        SwingUtilities.invokeLater(picker::focusSearch);
        dialog.setVisible(true);
        if (loading != null) loading.cancel(true);
        return result;
    }

    private void finish(JDialog dialog, Kind kind) {
        result = new Choice("", kind, null);
        dialog.dispose();
    }

    private void preview(Choice choice, SharedPublicationLibrary library, BooleanSupplier active) {
        if (loading != null) loading.cancel(true);
        preview.setImage(null);
        detail.setText(" ");
        if (choice == null) return;
        detail.setText("Loading preview…");
        loading = new SwingWorker<>() {
            protected BufferedImage doInBackground() throws Exception {
                var publication = library.openJob(choice.job(), () -> !isCancelled() && active.getAsBoolean());
                return isCancelled() ? null : PublicationTemplateLibrary.preview(publication, 0);
            }
            protected void done() {
                if (isCancelled() || !active.getAsBoolean()) return;
                try {
                    preview.setImage(get());
                    detail.setText(choice.label());
                } catch (Exception ex) {
                    detail.setText("Preview unavailable. Choose Open selected to try opening the design.");
                }
            }
        };
        loading.execute();
    }
}

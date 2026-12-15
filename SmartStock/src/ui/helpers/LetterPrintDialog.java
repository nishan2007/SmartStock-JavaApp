package ui.helpers;

import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.standard.DialogOwner;
import javax.print.attribute.standard.DialogTypeSelection;
import javax.print.attribute.standard.MediaPrintableArea;
import javax.print.attribute.standard.MediaSizeName;
import javax.print.attribute.standard.OrientationRequested;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Window;
import java.awt.print.PageFormat;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;

public final class LetterPrintDialog {
    private LetterPrintDialog() { }

    public static boolean print(Component parent, PrinterJob job, PageFormat format) throws PrinterException {
        if (job.getPrintService() == null) {
            throw new PrinterException("No printer is available. Add a printer to this workstation and try again.");
        }
        var attributes = new HashPrintRequestAttributeSet();
        attributes.add(DialogTypeSelection.NATIVE);
        attributes.add(MediaSizeName.NA_LETTER);
        attributes.add(OrientationRequested.PORTRAIT);
        attributes.add(new MediaPrintableArea((float) (format.getImageableX() / 72),
                (float) (format.getImageableY() / 72), (float) (format.getImageableWidth() / 72),
                (float) (format.getImageableHeight() / 72), MediaPrintableArea.INCH));
        Window owner = parent instanceof Window window ? window : SwingUtilities.getWindowAncestor(parent);
        if (owner != null) attributes.add(new DialogOwner(owner));
        if (!job.printDialog(attributes)) return false;
        job.print(attributes);
        return true;
    }
}

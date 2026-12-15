package gy.deckers.studio;

import java.awt.*;
import java.awt.print.PrinterJob;
import java.awt.print.PrinterAbortException;
import java.awt.print.PrinterException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.Sides;
import javax.swing.*;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.printing.PDFPageable;
import org.apache.pdfbox.rendering.PDFRenderer;

/** Preview and print exactly the same immutable snapshot, including local changes. */
final class DocumentPreview {
    private JDialog preview;
    private Runnable cancelJob;
    private boolean dismissed;

    void dismiss(){
        dismissed=true;
        if(preview!=null)preview.dispose();
        if(cancelJob!=null)cancelJob.run();
    }
    void show(Component parent,byte[] bytes) {
        try(var pdf=PDDocument.load(bytes)){
            var renderer=new PDFRenderer(pdf);
            var image=new JLabel();
            var page=new JSpinner(new SpinnerNumberModel(1,1,pdf.getNumberOfPages(),1));
            Runnable render=()->{
                int index=(int)page.getValue()-1;
                try{
                    var box=pdf.getPage(index).getCropBox();
                    float scale=Math.min(1000f/box.getWidth(),1500f/box.getHeight());
                    image.setIcon(new ImageIcon(renderer.renderImage(index,scale)));
                }catch(Exception e){image.setIcon(null);image.setText("Page unavailable");}
            };
            page.addChangeListener(e->render.run());
            render.run();
            JPanel navigation=new JPanel();
            navigation.add(new JLabel("Page"));navigation.add(page);navigation.add(new JLabel("of "+pdf.getNumberOfPages()));
            JScrollPane pane=new JScrollPane(image);
            pane.getVerticalScrollBar().setUnitIncrement(32);
            pane.setPreferredSize(new Dimension(Math.min(900,Math.max(320,parent.getWidth()-100)),Math.min(860,Math.max(280,parent.getHeight()-140))));
            var options=new JOptionPane(new Object[]{navigation,pane},JOptionPane.PLAIN_MESSAGE,JOptionPane.DEFAULT_OPTION,
                    null,new Object[]{"Print…","Close"},"Close");
            preview=options.createDialog(parent,"Print preview");
            try{preview.setVisible(true);}
            finally{preview.dispose();preview=null;image.setIcon(null);}
            if(dismissed||!"Print…".equals(options.getValue()))return;
            if(!PrintCheck.review(parent,"Continue to print setup…",()->PrintCheck.pdf(pdf,IntStream.range(0,pdf.getNumberOfPages()).toArray(),false))||dismissed)return;
            var job=PrinterJob.getPrinterJob();
            job.setPageable(new PDFPageable(pdf));
            var settings=new HashPrintRequestAttributeSet();
            if(!job.printDialog(settings)||dismissed)return;
            validateSides(job,settings);
            var media=PrintCheck.pdfMedia(pdf,job.getPageFormat(settings),settings);
            if(!media.warnings().isEmpty()&&!PrintCheck.review(parent,"Continue to printer…",()->media))return;
            if(!dismissed)sendToPrinter(parent,job,settings,bytes);
        }catch(Exception ex){if(!dismissed)JOptionPane.showMessageDialog(parent,ex.getMessage(),"Print preview",JOptionPane.ERROR_MESSAGE);}
    }

    static void validateSides(PrinterJob job,PrintRequestAttributeSet settings)throws PrinterException{
        var sides=settings.get(Sides.class);
        if(sides!=null&&!Sides.ONE_SIDED.equals(sides)&&(job.getPrintService()==null||
                !job.getPrintService().isAttributeValueSupported(sides,null,settings)))
            throw new PrinterException("Choose one-sided printing or a printer that supports this duplex setting.");
    }

    static void printSnapshot(PrinterJob job,PrintRequestAttributeSet settings,byte[] bytes,
                              AtomicBoolean cancelled)throws Exception{
        try(var snapshot=PDDocument.load(bytes)){
            job.setPageable(new PDFPageable(snapshot));
            if(!cancelled.get())job.print(settings);
        }
    }

    private void sendToPrinter(Component parent,PrinterJob job,PrintRequestAttributeSet settings,byte[] bytes){
        var progress=new JDialog(SwingUtilities.getWindowAncestor(parent),"Printing",Dialog.ModalityType.APPLICATION_MODAL);
        progress.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        var cancel=new JButton("Cancel printing");
        var message=new JLabel("Sending document to "+job.getPrintService().getName()+"…");
        var cancelled=new AtomicBoolean();
        cancelJob=cancel::doClick;
        cancel.addActionListener(event->{
            cancelled.set(true);
            cancel.setEnabled(false);
            message.setText("Cancelling… Pages already sent may still print.");
            job.cancel();
        });
        progress.addWindowListener(new java.awt.event.WindowAdapter(){
            @Override public void windowClosing(java.awt.event.WindowEvent event){cancel.doClick();}
        });
        var content=new JPanel(new BorderLayout(12,12));
        content.setBorder(BorderFactory.createEmptyBorder(16,20,16,20));
        content.add(message,BorderLayout.CENTER);
        content.add(cancel,BorderLayout.SOUTH);
        progress.setContentPane(content);
        progress.pack();
        progress.setSize(Math.max(390,progress.getWidth()),progress.getHeight());
        progress.setLocationRelativeTo(parent);
        new SwingWorker<Void,Void>(){
            protected Void doInBackground()throws Exception{
                printSnapshot(job,settings,bytes,cancelled);
                return null;
            }
            protected void done(){
                cancelJob=null;
                progress.dispose();
                try{get();}
                catch(Exception ex){
                    Throwable cause=ex.getCause()==null?ex:ex.getCause();
                    if(!(cause instanceof PrinterAbortException&&cancelled.get()))
                        JOptionPane.showMessageDialog(parent,cause.getMessage(),"Print failed",JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
        progress.setVisible(true);
    }
}

package gy.deckers.studio;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Shared photo source choice for template editors. */
final class StudioPhotoPicker {
    static int source(Component owner) {
        return JOptionPane.showOptionDialog(owner,"Choose a photo source","Choose photo",
            JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,
            new String[]{"Use from local PC","Use from Photo Queue","Document Queue","Cancel"},"Use from local PC");
    }
    static StudioPhotoQueuePanel.Photo queued(Component owner) {
        var photos=queued(owner,false);
        return photos.isEmpty()?null:photos.get(0);
    }
    static List<StudioPhotoQueuePanel.Photo> queued(Component owner,boolean multiple) {
        JDialog dialog=new JDialog(SwingUtilities.getWindowAncestor(owner),"Choose from Photo Queue",Dialog.ModalityType.APPLICATION_MODAL);
        var selected=new AtomicReference<List<StudioPhotoQueuePanel.Photo>>(List.of());
        StudioPhotoQueuePanel queue=StudioPhotoQueuePanel.picker(photos->{selected.set(photos);dialog.dispose();},multiple);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.add(queue);
        JPanel footer=new JPanel(new FlowLayout(FlowLayout.RIGHT));
        footer.add(StudioWorkspaceShell.button("Cancel",dialog::dispose));dialog.add(footer,BorderLayout.SOUTH);
        Dimension screen=Toolkit.getDefaultToolkit().getScreenSize();
        dialog.setSize(Math.min(1050,screen.width-80),Math.min(700,screen.height-80));
        dialog.setLocationRelativeTo(owner);
        try{dialog.setVisible(true);return selected.get();}finally{queue.reset();dialog.dispose();}
    }
    static StudioImageFile.Loaded document(Component owner){
        var selected=StudioDocumentQueuePanel.pick(owner,DocumentQueueFiles.Item::image,false);
        if(selected.isEmpty())return null;
        JDialog wait=new JDialog(SwingUtilities.getWindowAncestor(owner),"Preparing image",Dialog.ModalityType.APPLICATION_MODAL);
        wait.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        wait.add(new JLabel("  Reading uploaded image…  ",SwingConstants.CENTER));wait.setSize(320,120);wait.setLocationRelativeTo(owner);
        var worker=new SwingWorker<StudioImageFile.Loaded,Void>(){
            protected StudioImageFile.Loaded doInBackground()throws Exception{return DocumentMedia.artwork(selected,false).get(0);}
            protected void done(){wait.dispose();}
        };
        worker.execute();wait.setVisible(true);
        try{return worker.get();}catch(Exception e){JOptionPane.showMessageDialog(owner,"Unable to read this image. Use Open with app in Document Queue.");return null;}
        finally{DocumentQueueFiles.release(selected.get(0));}
    }
    static BufferedImage photo(Component owner,java.util.concurrent.Callable<BufferedImage> local)throws Exception {
        int source=source(owner);
        if(source==0)return local.call();
        if(source==2){var file=document(owner);return file==null?null:file.image();}
        if(source==1){var photo=queued(owner);return photo==null?null:photo.image();}
        return null;
    }
}

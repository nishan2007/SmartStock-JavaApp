package gy.deckers.studio;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** Shows the entire imposed sheet, independent of printer dimensions or window size. */
final class SheetPreview extends JPanel {
    private BufferedImage image;
    private TransferPlacement placement;
    SheetPreview(){setBackground(new Color(225,228,233));setMinimumSize(new Dimension(120,120));}
    void setImage(BufferedImage value){image=value;repaint();}
    void enableDragging(TransferPlacement transfer) {
        placement = transfer;
        var mouse = new MouseAdapter() {
            private Point2D grab;
            private Point2D point(MouseEvent e) {
                Rectangle r = fit(getWidth(), getHeight(), image.getWidth(), image.getHeight());
                return new Point2D.Double((e.getX()-r.x)*transfer.paperWidth/r.width,
                        (e.getY()-r.y)*transfer.paperHeight/r.height);
            }
            private boolean overTransfer(MouseEvent e) {
                if (image == null) return false;
                var p = point(e);
                return transfer.original.contains(p.getX()-transfer.dx(), p.getY()-transfer.dy());
            }
            @Override public void mouseMoved(MouseEvent e) {
                setCursor(overTransfer(e) ? Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR) : null);
            }
            @Override public void mousePressed(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e) || !overTransfer(e)) return;
                var p = point(e);
                var origin = transfer.position();
                grab = new Point2D.Double(p.getX()-origin.getX(), p.getY()-origin.getY());
            }
            @Override public void mouseDragged(MouseEvent e) {
                if (grab == null || image == null) return;
                var p = point(e);
                transfer.move(p.getX()-grab.getX(), p.getY()-grab.getY());
                repaint();
            }
            @Override public void mouseReleased(MouseEvent e) { grab = null; mouseMoved(e); }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }
    static Rectangle fit(int width,int height,int imageWidth,int imageHeight){
        double scale=Math.min(Math.max(1,width-32)/(double)imageWidth,Math.max(1,height-32)/(double)imageHeight);
        int w=Math.max(1,(int)Math.floor(imageWidth*scale)),h=Math.max(1,(int)Math.floor(imageHeight*scale));
        return new Rectangle((width-w)/2,(height-h)/2,w,h);
    }
    @Override protected void paintComponent(Graphics graphics){
        super.paintComponent(graphics);if(image==null)return;
        Rectangle page=fit(getWidth(),getHeight(),image.getWidth(),image.getHeight());Graphics2D g=(Graphics2D)graphics.create();
        try{g.setColor(new Color(150,155,165));g.fillRect(page.x+4,page.y+4,page.width,page.height);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            int x = page.x, y = page.y;
            if (placement != null) {
                g.setColor(Color.WHITE);
                g.fill(page);
                g.clip(page);
                x += (int)Math.round(placement.dx()*page.width/placement.paperWidth);
                y += (int)Math.round(placement.dy()*page.height/placement.paperHeight);
            }
            g.drawImage(image,x,y,page.width,page.height,null);
            g.setClip(graphics.getClip());
            g.setColor(Color.DARK_GRAY);g.drawRect(page.x,page.y,page.width,page.height);
        }finally{g.dispose();}
    }
}

package gy.deckers.studio;

import com.google.gson.JsonObject;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;
import javax.swing.*;

/** Swing viewport over Writer's twip coordinate system. Native input stays off the EDT. */
final class WordCanvas extends JComponent implements Scrollable {
    interface Host {
        void input(String op, int[] args, boolean editing);
        void render(Rectangle bounds,double scale);
        void shortcut(int key,boolean shift);
    }
    private static final Map<Integer,Integer> KEYS=Map.ofEntries(
            Map.entry(KeyEvent.VK_DOWN,1024), Map.entry(KeyEvent.VK_UP,1025),
            Map.entry(KeyEvent.VK_LEFT,1026), Map.entry(KeyEvent.VK_RIGHT,1027),
            Map.entry(KeyEvent.VK_HOME,1028), Map.entry(KeyEvent.VK_END,1029),
            Map.entry(KeyEvent.VK_PAGE_UP,1030), Map.entry(KeyEvent.VK_PAGE_DOWN,1031),
            Map.entry(KeyEvent.VK_ENTER,1280), Map.entry(KeyEvent.VK_TAB,1282),
            Map.entry(KeyEvent.VK_BACK_SPACE,1283), Map.entry(KeyEvent.VK_DELETE,1286),
            Map.entry(KeyEvent.VK_ESCAPE,1281));
    private final Host host;
    private int width=12808,height=16408;
    private double scale=1.0/15;
    private BufferedImage tile;
    private Rectangle region=new Rectangle(),cursor;
    private List<Rectangle> selection=List.of(),pages=List.of();
    private boolean caret=true;
    private char surrogate;

    WordCanvas(Host host) {
        this.host=host;
        setOpaque(true);
        setBackground(StudioVisuals.BACKGROUND);
        setFocusable(true);
        setFocusTraversalKeysEnabled(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
        addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (!isEnabled()) return;
                Integer code=KEYS.get(e.getKeyCode());
                if(code!=null){
                    host.input("key",new int[]{0,code|modifiers(e)},code>=1280&&code!=1281);
                    e.consume();
                }else if(e.isControlDown()&&!e.isAltDown()){
                    host.shortcut(e.getKeyCode(),e.isShiftDown());
                    e.consume();
                }
            }
            @Override public void keyTyped(KeyEvent e) {
                char ch=e.getKeyChar();
                if(!isEnabled()||Character.isISOControl(ch)||ch==KeyEvent.CHAR_UNDEFINED||
                        (e.isControlDown()&&!e.isAltDown()))return;
                if(Character.isHighSurrogate(ch)){surrogate=ch;return;}
                int code=Character.isLowSurrogate(ch)&&surrogate!=0?Character.toCodePoint(surrogate,ch):ch;
                surrogate=0;
                host.input("key",new int[]{code,0},true);
                e.consume();
            }
        });
        MouseAdapter mouse=new MouseAdapter(){
            private void send(MouseEvent e,int kind){
                if(!isEnabled())return;
                if(kind==0)requestFocusInWindow();
                host.input("mouse",new int[]{kind,twips(e.getX()-offset()),twips(e.getY()),
                        Math.max(1,e.getClickCount()),1,modifiers(e)},false);
                if(kind==2)scrollRectToVisible(new Rectangle(e.getX(),e.getY(),2,2));
            }
            @Override public void mousePressed(MouseEvent e){send(e,0);}
            @Override public void mouseDragged(MouseEvent e){send(e,2);}
            @Override public void mouseReleased(MouseEvent e){send(e,1);}
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    private int modifiers(InputEvent e){return (e.isShiftDown()?4096:0)|(e.isControlDown()?8192:0)|(e.isAltDown()?16384:0);}
    private int twips(int px){return (int)Math.round(px/scale);}
    private int px(int twips){return (int)Math.round(twips*scale);}
    private int offset(){return Math.max(0,(getWidth()-px(width))/2);}
    private Rectangle pixels(Rectangle r){return new Rectangle(offset()+px(r.x),px(r.y),Math.max(2,px(r.width)),Math.max(2,px(r.height)));}
    private static List<Rectangle> rectangles(String value) {
        List<Rectangle> result=new ArrayList<>();
        for(String row:value.split(";")){
            String[] fields=row.strip().split(", *");
            if(fields.length<4) continue;
            try{result.add(new Rectangle(Integer.parseInt(fields[0]),Integer.parseInt(fields[1]),
                    Integer.parseInt(fields[2]),Integer.parseInt(fields[3])));}catch(NumberFormatException ignored){}
        }
        return result;
    }
    void layoutPage(JsonObject info){
        width=info.get("width").getAsInt();
        height=info.get("height").getAsInt();
        pages=rectangles(info.get("pages").getAsString());
        revalidate();
    }
    void update(JsonObject events){
        if(events.has("1")){
            var positions=rectangles(events.get("1").getAsString());
            if(!positions.isEmpty()){
                cursor=positions.get(0);
                if(isFocusOwner())scrollRectToVisible(pixels(cursor));
            }
        }
        if(events.has("2"))selection=rectangles(events.get("2").getAsString());
        if(events.has("5"))caret=events.get("5").getAsBoolean();
        repaint();
    }
    void clear(){tile=null;cursor=null;selection=List.of();pages=List.of();caret=true;repaint();}
    void zoom(int percent){
        double before=scale;
        int y=getVisibleRect().y;
        scale=Math.max(0.015,Math.min(0.267,percent/1500.0));
        tile=null;revalidate();
        SwingUtilities.invokeLater(()->{
            var view=getVisibleRect();
            view.y=(int)(y*scale/before);
            scrollRectToVisible(view);
            refresh();
        });
    }
    int fit(boolean whole){
        Rectangle view=getVisibleRect();
        return (int)(1500*Math.min((double)view.width/width,whole?(double)view.height/(pages.isEmpty()?height:pages.get(0).height+568):1));
    }
    int count(){return pages.size();}
    JComponent ruler(){
        return new JComponent(){
            @Override public Dimension getPreferredSize(){return new Dimension(WordCanvas.this.getWidth(),26);}
            @Override protected void paintComponent(Graphics g){
                g.setColor(StudioVisuals.SURFACE);g.fillRect(0,0,getWidth(),getHeight());
                if(pages.isEmpty())return;
                Rectangle page=pages.get(Math.max(0,currentPage()-1));
                g.setColor(StudioVisuals.INK);g.setFont(StudioVisuals.font(Font.PLAIN,11));
                for(int tick=0;tick*180<=page.width;tick++){
                    int x=offset()+px(page.x+tick*180);
                    int length=tick%8==0?12:tick%4==0?8:4;
                    g.drawLine(x,25,x,25-length);
                    if(tick%8==0)g.drawString(Integer.toString(tick/8),x+3,13);
                }
            }
        };
    }
    int currentPage(){
        int center=twips((int)getVisibleRect().getCenterY());
        for(int i=0;i<pages.size();i++)if(pages.get(i).getMaxY()>=center)return i+1;
        return pages.size();
    }
    void go(int page){
        if(page<1||page>pages.size())return;
        Rectangle rect=getVisibleRect();
        rect.y=Math.max(0,pixels(pages.get(page-1)).y-12);
        scrollRectToVisible(rect);
    }
    void refresh(){
        Rectangle r=getVisibleRect().intersection(new Rectangle(offset(),0,px(width),px(height)));
        if(isShowing()&&!r.isEmpty()){
            r.x-=offset();
            host.render(r,scale);
        }
    }
    void rendered(BufferedImage image,Rectangle bounds,double zoom){
        if(zoom!=scale)return;
        tile=image;region=bounds;repaint();
    }
    @Override protected void paintComponent(Graphics g) {
        g.setColor(getBackground());g.fillRect(0,0,getWidth(),getHeight());
        if(tile!=null)for(Rectangle page:pages){
            Rectangle p=pixels(page);
            if(!g.hitClip(p.x,p.y,p.width,p.height))continue;
            g.setColor(StudioVisuals.BORDER);
            g.drawRect(p.x-1,p.y-1,p.width+1,p.height+1);
            Graphics clipped=g.create();
            clipped.clipRect(p.x,p.y,p.width,p.height);
            clipped.drawImage(tile,offset()+region.x,region.y,null);
            clipped.dispose();
        }
        g.setColor(new Color(StudioVisuals.PURPLE.getRGB()&0xffffff|0x44000000,true));
        for(Rectangle r:selection){Rectangle p=pixels(r);g.fillRect(p.x,p.y,p.width,p.height);}
        if(caret&&cursor!=null&&isFocusOwner()){
            Rectangle p=pixels(cursor);
            g.setColor(StudioVisuals.INK);g.fillRect(p.x,p.y,2,p.height);
        }
    }
    @Override public Dimension getPreferredSize(){return new Dimension(px(width),px(height));}
    @Override public Dimension getPreferredScrollableViewportSize(){return new Dimension(760,520);}
    @Override public boolean getScrollableTracksViewportWidth(){return getParent()!=null&&getParent().getWidth()>=px(width);}
    @Override public boolean getScrollableTracksViewportHeight(){return false;}
    @Override public int getScrollableUnitIncrement(Rectangle r,int direction,int sign){return 30;}
    @Override public int getScrollableBlockIncrement(Rectangle r,int direction,int sign){return Math.max(30,r.height-30);}
}

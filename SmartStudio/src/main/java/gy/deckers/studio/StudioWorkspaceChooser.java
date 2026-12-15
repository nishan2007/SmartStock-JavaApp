package gy.deckers.studio;
import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;

/** Icon-led workspace cards, using the same theme and bundled icons as the ribbon. */
final class StudioWorkspaceChooser extends JPanel implements Scrollable {
 static final String PICTURE_PRINT="Picture Print";
 static final String LARGE_FORMAT_PRINTING="Large Format Printing";
 static final String[] NAMES={BusinessCardsPanel.DESIGN_SPACE,StudioDocumentQueuePanel.NAME,"Photo Queue","Badge Cards","Business Cards","Invitations",GreetingCardsPanel.NAME,"Labels",LARGE_FORMAT_PRINTING,"Bill Books","Passport Pictures","Image Studio",StudioImageGenPanel.NAME,"PDF Editor",DocumentsPanel.NAME,"Vinyl Cut",SublimationPanel.NAME,PICTURE_PRINT};
 private static final String[][] DETAILS={{"Design, merge and print","at any size"},{"Review, edit and print","customer uploads"},{"Import and prepare","photos for printing"},{"Create ID and","membership cards"},{"Design and print","business cards"},{"Design and print","invitations"},{"Design and print","folded greeting cards"},{"Design and print","labels and stickers"},{"Create large format","banners and signs"},{"Design and print","invoices and bill books"},{"Create passport","and ID photos"},{"Edit images and","remove backgrounds"},{"Generate images from","prompts and photos"},{"View, edit and","organise PDF files"},{"Write, edit and print","Word documents"},{"Design vector artwork","and cut vinyl"},{"Design on templates","with print bleed"},{"Coming soon",""}};
 private final JPanel content=new JPanel(new BorderLayout(0,20)),grid=new JPanel(new GridLayout(3,3,12,12));
 StudioWorkspaceChooser(Consumer<String> open){
  setLayout(null);setBackground(StudioVisuals.BACKGROUND);content.setOpaque(false);grid.setOpaque(false);
  JPanel heading=new JPanel(new BorderLayout(0,6));heading.setOpaque(false);
  JLabel title=new JLabel("What would you like to create?");title.setFont(StudioVisuals.font(Font.BOLD,24));title.setForeground(StudioVisuals.INK);heading.add(title,BorderLayout.NORTH);
  JLabel subtitle=new JLabel("Choose a workspace to get started");subtitle.setFont(StudioVisuals.font(Font.PLAIN,15));subtitle.setForeground(new Color(0x756B7F));heading.add(subtitle);
  content.add(heading,BorderLayout.NORTH);content.add(grid);add(content);
  for(int i=0;i<NAMES.length;i++){String name=NAMES[i];Tile tile=new Tile(name,DETAILS[i],()->open.accept(name));
   if(PICTURE_PRINT.equals(name)){tile.setEnabled(false);tile.setCursor(Cursor.getDefaultCursor());}
   grid.add(tile);}
 }
 @Override public void doLayout(){int width=Math.max(240,Math.min(1060,getWidth()-48));int columns=width>=720?3:width>=480?2:1;int rows=(NAMES.length+columns-1)/columns;grid.setLayout(new GridLayout(rows,columns,12,12));int wanted=84+rows*112+(rows-1)*12;int height=Math.min(wanted,Math.max(84+rows*90+(rows-1)*12,getHeight()-40));content.setBounds(Math.max(16,(getWidth()-width)/2),Math.max(20,(getHeight()-height)/2),width,height);content.doLayout();grid.doLayout();}
 @Override public Dimension getPreferredSize(){int width=getParent() instanceof JViewport v?v.getWidth():1108;int columns=width>=768?3:width>=528?2:1;int rows=(NAMES.length+columns-1)/columns;return new Dimension(760,116+rows*112+(rows-1)*12);}
 public Dimension getPreferredScrollableViewportSize(){return new Dimension(1108,500);}
 public int getScrollableUnitIncrement(Rectangle r,int orientation,int direction){return 32;}
 public int getScrollableBlockIncrement(Rectangle r,int orientation,int direction){return Math.max(32,r.height-32);}
 public boolean getScrollableTracksViewportWidth(){return true;}
 public boolean getScrollableTracksViewportHeight(){return getParent() instanceof JViewport v&&v.getWidth()>=768&&v.getHeight()>=getPreferredSize().height;}
 static final class Tile extends JButton {
  private static final int TEXT_X=88, TEXT_RIGHT_PADDING=12;
  private final String[] detail;
  Tile(String name,String[] detail,Runnable open){super(name);putClientProperty("studio.visual.role","workspace");this.detail=detail;setIcon(StudioVisuals.workspaceIcon(name,34));setForeground(StudioVisuals.PURPLE);setOpaque(false);setContentAreaFilled(false);setBorderPainted(false);setFocusPainted(false);setRolloverEnabled(true);setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));getAccessibleContext().setAccessibleName(name);getAccessibleContext().setAccessibleDescription(String.join(" ",detail));setToolTipText(name+" — "+String.join(" ",detail));addActionListener(e->open.run());}
  @Override public void setEnabled(boolean enabled){super.setEnabled(enabled&&!PICTURE_PRINT.equals(getText()));}
  String[] titleLines(FontMetrics metrics){
   String title=getText();
   int split=title.lastIndexOf(' ');
   if(split>0&&metrics.stringWidth(title)>getWidth()-TEXT_X-TEXT_RIGHT_PADDING){
    return new String[]{title.substring(0,split),title.substring(split+1)};
   }
   return new String[]{title};
  }
  @Override protected void paintComponent(Graphics original){
   Graphics2D g=(Graphics2D)original.create();g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
   boolean active=isEnabled()&&(hasFocus()||getModel().isRollover()||getModel().isPressed());
   if(!isEnabled())g.setComposite(AlphaComposite.SrcOver.derive(.62f));
   g.setColor(new Color(0xEDE7F1));g.fillRoundRect(2,4,getWidth()-4,getHeight()-5,14,14);
   g.setColor(active?new Color(0xF5EFFC):Color.WHITE);g.fillRoundRect(1,1,getWidth()-3,getHeight()-5,12,12);
   g.setColor(active?StudioVisuals.PURPLE:StudioVisuals.BORDER);g.setStroke(new BasicStroke(active?2:1));g.drawRoundRect(1,1,getWidth()-3,getHeight()-5,12,12);
   int cy=(getHeight()-4)/2;g.setColor(new Color(0xF1E8FB));g.fillRoundRect(16,cy-29,58,58,14,14);getIcon().paintIcon(this,g,28,cy-17);
   int x=TEXT_X;
   g.setFont(StudioVisuals.font(Font.BOLD,16));g.setColor(StudioVisuals.INK);
   String[] title=titleLines(g.getFontMetrics());
   boolean wrap=title.length==2;
   if(wrap){
    g.drawString(title[0],x,cy-24);
    g.drawString(title[1],x,cy-6);
   }else{
    g.drawString(title[0],x,cy-14);
   }
   g.setFont(StudioVisuals.font(Font.PLAIN,14));g.setColor(new Color(0x756B7F));
   g.drawString(detail[0],x,cy+(wrap?14:9));g.drawString(detail[1],x,cy+(wrap?33:28));
   g.dispose();
  }
 }
}

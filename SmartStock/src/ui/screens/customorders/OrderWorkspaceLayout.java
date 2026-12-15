package ui.screens.customorders;

import ui.design.DeckersPalette;
import javax.swing.*;
import java.awt.*;

/** Shared, width-tracking columns for order entry and confirmation. */
final class OrderWorkspaceLayout extends JPanel implements Scrollable {
    private final JComponent left, right;
    private final double share;
    private final int breakpoint;
    private static final int GAP = 12;
    private static final String GROW = "order.grow";

    OrderWorkspaceLayout(JComponent left,JComponent right,double share,int breakpoint) {
        super(null);
        this.left=left;
        this.right=right;
        this.share=share;
        this.breakpoint=breakpoint;
        setBackground(DeckersPalette.background());
        add(left);
        add(right);
    }

    JScrollPane scrolling() {
        JScrollPane pane=new JScrollPane(this);
        pane.getViewport().setBackground(DeckersPalette.background());
        pane.setBorder(null);
        pane.getVerticalScrollBar().setUnitIncrement(20);
        return pane;
    }

    @Override public void doLayout() {
        int w=getWidth();
        int split=(int)((w-GAP)*share);
        boolean stack=w<breakpoint;
        int h=stack?left.getPreferredSize().height:getHeight();
        left.setBounds(0,0,stack?w:split,h);
        right.setBounds(stack?0:split+GAP,stack?h+GAP:0,stack?w:w-split-GAP,stack?right.getPreferredSize().height:h);
        if (getPreferredSize().height!=getHeight() && getParent() instanceof JViewport viewport
                && getHeight()!=Math.max(viewport.getHeight(),getPreferredSize().height)) revalidate();
    }

    @Override public Dimension getPreferredSize(){
        int l=left.getPreferredSize().height, r=right.getPreferredSize().height;
        return new Dimension(breakpoint,getWidth()>0&&getWidth()<breakpoint?l+r+GAP:Math.max(l,r));
    }
    @Override public Dimension getPreferredScrollableViewportSize(){return getPreferredSize();}
    @Override public int getScrollableUnitIncrement(Rectangle view,int axis,int direction){return 20;}
    @Override public int getScrollableBlockIncrement(Rectangle view,int axis,int direction){return Math.max(20,view.height-20);}
    @Override public boolean getScrollableTracksViewportWidth(){return true;}
    @Override public boolean getScrollableTracksViewportHeight(){
        return getParent() instanceof JViewport viewport
                && viewport.getWidth()>=breakpoint && viewport.getHeight()>=getPreferredSize().height;
    }

    static JComponent grow(JComponent child){
        child.putClientProperty(GROW,Boolean.TRUE);
        return child;
    }

    static JPanel stack(Component... components) {
        JPanel panel=new JPanel(null) {
            @Override public Dimension getPreferredSize() {
                Insets padding=getInsets();
                int h=0,w=0;
                for(Component item:getComponents()) if(item.isVisible()){
                    Dimension d=item.getPreferredSize();
                    w=Math.max(w,d.width);
                    h+=d.height+(h>0?9:0);
                }
                return new Dimension(w+padding.left+padding.right,h+padding.top+padding.bottom);
            }

            @Override public void doLayout() {
                Insets padding=getInsets();
                int y=padding.top;
                int remaining=Math.max(0,getHeight()-getPreferredSize().height);
                int flexible=0;
                for(Component item:getComponents())if(stretches(item))flexible++;
                for(Component item:getComponents()) if(item.isVisible()){
                    int height=item.getPreferredSize().height;
                    if(stretches(item)){
                        int extra=remaining/flexible--;
                        height+=extra;
                        remaining-=extra;
                    }
                    item.setBounds(padding.left,y,Math.max(0,getWidth()-padding.left-padding.right),height);
                    y+=height+9;
                }
            }
            private boolean stretches(Component item){
                return item.isVisible() && item instanceof JComponent c && Boolean.TRUE.equals(c.getClientProperty(GROW));
            }
        };
        panel.setOpaque(false);
        for(Component component:components)panel.add(component);
        return panel;
    }

    static JPanel section(String title,Component... content) {
        JLabel label=new JLabel(title);
        String icon=switch(title){
            case "Payment" -> "payment";
            case "Customer information" -> "person";
            case "Due date & notes" -> "calendar";
            case "Print add-ons" -> "print";
            default -> "file";
        };
        label.setIcon(OrdersIcons.icon(icon,DeckersPalette.dark()?DeckersPalette.text():DeckersPalette.PURPLE,17));
        label.setIconTextGap(8);
        label.setForeground(DeckersPalette.text());
        label.setFont(label.getFont().deriveFont(Font.BOLD,17f));
        JPanel panel=new JPanel(new BorderLayout(0,12));
        panel.setBackground(DeckersPalette.surface());
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(DeckersPalette.border(),1,true),
                BorderFactory.createEmptyBorder(14,15,14,15)));
        panel.add(label,BorderLayout.NORTH);
        panel.add(stack(content),BorderLayout.CENTER);
        return panel;
    }
}

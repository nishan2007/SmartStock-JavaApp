package ui.screens;

import com.google.gson.*;
import services.LanApiClient;
import services.WebStatusGroup;
import ui.design.*;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Responsive health cards, read through the authenticated store server. */
public final class WebStatusDialog extends JDialog {
    private final JPanel cards=DeckersSwing.panel(),summary=DeckersSwing.panel();
    private final JLabel feedback=DeckersSwing.metaLabel("Checking the store server…");
    private final JButton refresh=button("Refresh",DeckersPalette.PURPLE);
    private final JCheckBox auto=new JCheckBox("Refresh every 10 seconds",true);
    private final javax.swing.Timer timer=new javax.swing.Timer(10000,e->{if(auto.isSelected())load(null,null);});
    private final JButton errors=button("Errors",DeckersPalette.CORAL);
    private final java.util.List<String> diagnostics=new ArrayList<>();
    private String commandError="",loadError="";
    private boolean busy;
    private boolean initialLoadStarted;
    private final boolean previewMode;
    private final java.util.concurrent.Callable<JsonObject> statusLoader;
    @FunctionalInterface interface Control {JsonObject run(String service,String action,String key)throws Exception;}
    private final Control controller;
    public WebStatusDialog(Window owner){
        this(owner,null);
    }
    WebStatusDialog(Window owner,JsonObject preview){
        this(owner,preview,LanApiClient::webStatus);
    }
    WebStatusDialog(Window owner,JsonObject preview,java.util.concurrent.Callable<JsonObject> statusLoader){
        this(owner,preview,statusLoader,LanApiClient::webControl);
    }
    WebStatusDialog(Window owner,JsonObject preview,java.util.concurrent.Callable<JsonObject> statusLoader,Control controller){
        super(owner,"Web Status — SmartStock",ModalityType.MODELESS);
        this.controller=controller;this.statusLoader=statusLoader;
        this.previewMode=preview!=null;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);setSize(1080,790);setMinimumSize(new Dimension(680,520));setLocationRelativeTo(owner);
        JPanel root=DeckersSwing.panel();root.setLayout(new BorderLayout(16,16));root.setBorder(BorderFactory.createEmptyBorder(22,24,20,24));
        JPanel header=DeckersSwing.panel();header.setLayout(new BorderLayout());
        JPanel heading=DeckersSwing.panel();heading.setLayout(new GridLayout(2,1,0,6));
        heading.add(DeckersSwing.totalLabel("Web Status",true));heading.add(DeckersSwing.metaLabel("Connections, uptime and service controls for your store"));header.add(heading);
        JPanel actions=DeckersSwing.panel();actions.setLayout(new FlowLayout(FlowLayout.RIGHT));auto.setOpaque(false);auto.setForeground(DeckersPalette.text());actions.add(auto);actions.add(errors);actions.add(refresh);
        errors.setVisible(false);errors.addActionListener(e->showErrors());header.add(actions,BorderLayout.SOUTH);
        JPanel top=DeckersSwing.panel();top.setLayout(new BorderLayout(0,18));top.add(header,BorderLayout.NORTH);summary.setLayout(new GridLayout(1,4,12,12));top.add(summary);root.add(top,BorderLayout.NORTH);
        cards.setLayout(new BoxLayout(cards,BoxLayout.Y_AXIS));JScrollPane scroll=new JScrollPane(cards);scroll.setBorder(BorderFactory.createEmptyBorder());scroll.getVerticalScrollBar().setUnitIncrement(20);root.add(scroll);
        JPanel footer=DeckersSwing.panel();footer.setLayout(new BorderLayout(0,8));footer.add(feedback,BorderLayout.NORTH);
        footer.add(DeckersSwing.metaLabel("Controls require Device Management on the active server. Traffic totals are since server start."));root.add(footer,BorderLayout.SOUTH);setContentPane(root);
        refresh.addActionListener(e->load(null,null));
        addComponentListener(new ComponentAdapter(){public void componentResized(ComponentEvent e){
            int rows=getWidth()<850?2:1;GridLayout layout=(GridLayout)summary.getLayout();
            if(layout.getRows()!=rows){layout.setRows(rows);layout.setColumns(rows==2?2:4);summary.revalidate();}
        }});
        addWindowListener(new WindowAdapter(){public void windowClosed(WindowEvent e){timer.stop();}});
        // A visible loading state remains useful even before the first response arrives.
        cards.add(wrapped("Loading store connections and service status…"));
        if(preview!=null){refresh.setEnabled(false);auto.setEnabled(false);render(preview);}
    }
    @Override public void setVisible(boolean visible) {
        super.setVisible(visible);
        // Start explicitly after showing: do not rely on WINDOW_OPENED being
        // delivered by the desktop's window/theme lifecycle.
        if (visible && statusLoader != null && !previewMode) {
            if (!initialLoadStarted) {
                initialLoadStarted=true;
                load(null,null);
            }
            timer.start();
        } else if (timer != null) timer.stop();
    }
    private void updateErrors(){
        int count=diagnostics.size()+(commandError.isBlank()?0:1)+(loadError.isBlank()?0:1);
        errors.setText("Errors ("+count+")");errors.setVisible(count>0);
    }
    private void showErrors(){
        var messages=new ArrayList<String>();
        if(!loadError.isBlank())messages.add(loadError);
        if(!commandError.isBlank())messages.add(commandError);
        messages.addAll(diagnostics);
        var details=new JTextArea(String.join("\n\n",messages),14,44);
        details.setEditable(false);details.setLineWrap(true);details.setWrapStyleWord(true);details.setCaretPosition(0);
        JOptionPane.showMessageDialog(this,new JScrollPane(details),"Web Status errors",JOptionPane.WARNING_MESSAGE);
    }
    private void load(String service,String action){
        if(busy)return;busy=true;refresh.setEnabled(false);setButtons(cards,false);feedback.setForeground(DeckersPalette.muted());feedback.setText(action==null?"Checking the store server…":actionLabel(action)+" in progress…");
        new SwingWorker<JsonObject,Void>(){
            protected JsonObject doInBackground()throws Exception{return service==null?statusLoader.call():controller.run(service,action,UUID.randomUUID().toString());}
            protected void done(){busy=false;if(!isDisplayable())return;refresh.setEnabled(true);
                try{
                    JsonObject data=get();
                    if(action!=null)commandError="";
                    loadError="";render(data);
                    if(action!=null)feedback.setText(actionLabel(action)+" accepted · "+feedback.getText());
                }catch(Exception ex){
                    Throwable failure=ex instanceof java.util.concurrent.ExecutionException?ex.getCause():ex;
                    String reason=Objects.toString(failure.getMessage(),"Refresh to reconnect.");
                    if(action==null)loadError="Status unavailable — "+reason;
                    else commandError=actionLabel(action)+" failed for "+service+" — "+reason;
                    updateErrors();
                    feedback.setForeground(DeckersPalette.CORAL);
                    feedback.setText(action==null?"Status unavailable · Open Errors for details.":"Command failed · Open Errors for details.");
                    if(action!=null)load(null,null);
                    if(summary.getComponentCount()==0){cards.removeAll();cards.add(wrapped("Could not load store status. Click Refresh to try again."));cards.revalidate();cards.repaint();}
                    // Old health is stale; keep controls disabled until a successful refresh.
                }
            }
        }.execute();
    }
    private void render(JsonObject data){
        JsonObject usage=data.getAsJsonObject("usage");summary.removeAll();
        summary.add(metric("Server uptime",duration(number(usage,"uptimeMs")),DeckersPalette.PURPLE));
        summary.add(metric("Memory in use",size(number(usage,"heapUsed"))+" / "+size(number(usage,"heapMax")),DeckersPalette.ORANGE));
        double cpu=usage.get("cpuPercent").getAsDouble();summary.add(metric("Server CPU",cpu<0?"Unavailable":String.format(Locale.ROOT,"%.1f%%",cpu),DeckersPalette.LIME));
        summary.add(metric("Active threads",Long.toString(number(usage,"threads")),DeckersPalette.MAGENTA));
        cards.removeAll();diagnostics.clear();boolean control=data.get("canControl").getAsBoolean();
        if(!control){JLabel notice=DeckersSwing.metaLabel("Viewing status — open this screen on the active server to control services.");notice.setAlignmentX(Component.LEFT_ALIGNMENT);cards.add(notice);cards.add(Box.createVerticalStrut(14));}
        for(var group:WebStatusGroup.values()){
            boolean first=true;
            for(JsonElement element:data.getAsJsonArray("services")){
                JsonObject row=element.getAsJsonObject();
                if(WebStatusGroup.forService(text(row,"id"))!=group)continue;
                if(first){
                    JLabel section=DeckersSwing.totalLabel(group.heading,true);
                    section.setAlignmentX(Component.LEFT_ALIGNMENT);cards.add(section);cards.add(Box.createVerticalStrut(12));
                    first=false;
                }
                cards.add(serviceCard(row,control&&!previewMode));
            }
        }
        feedback.setForeground(DeckersPalette.muted());feedback.setText("Updated "+DateTimeFormatter.ofPattern("h:mm:ss a").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(number(data,"checkedAt")))+" · Server role: "+text(data,"role"));
        updateErrors();summary.revalidate();summary.repaint();cards.revalidate();cards.repaint();
    }
    private static boolean connection(JsonObject row){
        return Set.of("downloads","downloadAuth","managedStaff","networkSetup","pics").contains(text(row,"id"));
    }
    private JPanel serviceCard(JsonObject row,boolean control){
        boolean running=row.get("running").getAsBoolean(),enabled=row.has("enabled")?row.get("enabled").getAsBoolean():running;
        String error=text(row,"error");
        boolean healthy=error.isBlank()&&(!row.has("healthy")||row.get("healthy").getAsBoolean());
        boolean pending=row.has("pending")&&row.get("pending").getAsBoolean();
        boolean connection=connection(row);
        String status=pending?"Checking":!healthy?"Needs attention":running?(connection?"Connected":"Running"):connection?"Unavailable":"Stopped";
        Color accent=pending?DeckersPalette.PURPLE:!healthy?DeckersPalette.ORANGE:running?DeckersPalette.LIME:DeckersPalette.CORAL;
        JPanel card=DeckersSwing.panel();card.setLayout(new BorderLayout(14,10));DeckersSwing.styleBand(card,accent,new Insets(14,16,14,16));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel info=DeckersSwing.panel();info.setOpaque(false);info.setLayout(new BoxLayout(info,BoxLayout.Y_AXIS));
        JLabel title=DeckersSwing.totalLabel(text(row,"name")+"   ·   "+status,false);title.setFont(new Font("SansSerif",Font.BOLD,14));title.setForeground(DeckersPalette.text());info.add(title);
        info.add(Box.createVerticalStrut(5));info.add(wrapped(text(row,"description")));
        String url=text(row,"url");if(!url.isBlank())info.add(wrapped(url));
        JsonObject metrics=row.getAsJsonObject("metrics");long started=number(row,"startedAt");if(started==0)started=number(metrics,"startedAt");
        if(!connection&&running&&started>0)info.add(wrapped("Uptime "+duration(Math.max(0,System.currentTimeMillis()-started))));
        if(metrics.has("available")&&metrics.get("available").getAsBoolean())info.add(wrapped(number(metrics,"requests")+" requests  ·  "+size(number(metrics,"responseBytes"))+" sent  ·  "+number(metrics,"errors")+" server errors"));
        if(number(metrics,"lastErrorAt")>0){
            String latest="Last server error · HTTP "+number(metrics,"lastErrorCode")+" · "+
                DateTimeFormatter.ofPattern("MMM d, h:mm:ss a").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(number(metrics,"lastErrorAt")));
            info.add(wrapped(latest));diagnostics.add(text(row,"name")+" — "+latest);
        }
        if(!error.isBlank()){
            diagnostics.add(text(row,"name")+" — "+error);
            JLabel detail=wrapped(error);detail.setFont(detail.getFont().deriveFont(Font.BOLD));info.add(detail);
        }else if(connection&&!running&&!pending)diagnostics.add(text(row,"name")+" — "+text(row,"note"));
        info.add(Box.createVerticalStrut(5));info.add(wrapped(text(row,"note")));card.add(info);
        JPanel actions=DeckersSwing.panel();actions.setOpaque(false);actions.setLayout(new GridLayout(0,1,0,7));
        for(String action:java.util.List.of("START","RESTART","STOP")){
            if(action.equals("STOP")&&row.has("canStop")&&!row.get("canStop").getAsBoolean())continue;
            JButton button=button(actionLabel(action),action.equals("STOP")?DeckersPalette.CORAL:DeckersPalette.PURPLE);
            button.setEnabled(action.equals("START")?!enabled:enabled);
            button.addActionListener(e->{if(!action.equals("START")&&JOptionPane.showConfirmDialog(this,
                actionLabel(action)+" "+text(row,"name")+"?\nPeople using this service may be disconnected.","Web Status",JOptionPane.OK_CANCEL_OPTION,JOptionPane.WARNING_MESSAGE)!=JOptionPane.OK_OPTION)return;
                load(text(row,"id"),action);});actions.add(button);
        }
        if(control&&row.get("controllable").getAsBoolean())card.add(actions,BorderLayout.EAST);
        JPanel spaced=DeckersSwing.panel();spaced.setLayout(new BorderLayout());spaced.setAlignmentX(Component.LEFT_ALIGNMENT);spaced.add(card);spaced.setBorder(BorderFactory.createEmptyBorder(0,0,12,0));
        spaced.setMaximumSize(new Dimension(Integer.MAX_VALUE,spaced.getPreferredSize().height));return spaced;
    }
    private static JPanel metric(String name,String value,Color accent){JPanel panel=DeckersSwing.panel();panel.setLayout(new GridLayout(2,1,0,6));DeckersSwing.styleBand(panel,accent,new Insets(12,14,12,14));panel.add(DeckersSwing.metaLabel(name));panel.add(DeckersSwing.totalLabel(value,false));return panel;}
    private static JLabel wrapped(String text){JLabel label=new JLabel("<html><body style='width:300px'>"+escape(text)+"</html>");label.setForeground(DeckersPalette.text());label.setFont(new Font("SansSerif",Font.PLAIN,13));return label;}
    private static String escape(String text){return text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");}
    private static JButton button(String label,Color accent){JButton button=new JButton(label);DeckersSwing.styleUtilityButton(button,accent);return button;}
    private static void setButtons(Container container,boolean enabled){for(Component child:container.getComponents()){if(child instanceof JButton)child.setEnabled(enabled);if(child instanceof Container next)setButtons(next,enabled);}}
    private static String text(JsonObject data,String key){return data.has(key)&&!data.get(key).isJsonNull()?data.get(key).getAsString():"";}
    private static long number(JsonObject data,String key){return data.has(key)&&!data.get(key).isJsonNull()?data.get(key).getAsLong():0;}
    private static String size(long bytes){return bytes>=1024L*1024*1024?String.format(Locale.ROOT,"%.1f GB",bytes/(1024.0*1024*1024)):bytes<1024*1024?String.format(Locale.ROOT,"%.1f KB",bytes/1024.0):String.format(Locale.ROOT,"%.1f MB",bytes/(1024.0*1024));}
    private static String duration(long milliseconds){Duration d=Duration.ofMillis(milliseconds);return d.toDays()>0?d.toDays()+"d "+d.toHoursPart()+"h":d.toHours()>0?d.toHours()+"h "+d.toMinutesPart()+"m":d.toMinutes()+"m "+d.toSecondsPart()+"s";}
    private static String actionLabel(String action){return action.charAt(0)+action.substring(1).toLowerCase(Locale.ROOT);}
}

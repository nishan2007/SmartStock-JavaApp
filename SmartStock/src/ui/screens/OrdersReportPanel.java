package ui.screens;

import managers.NavigationManager;
import managers.PermissionManager;
import services.CustomOrderProductionStages;
import services.OrdersManagementReport.Job;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;
import static ui.design.DeckersPalette.*;
import static ui.screens.OrderInsights.*;
import static utils.CurrencyFormatter.format;

final class OrdersReportPanel {
    private final JFrame owner;
    private final OrderInsights data;
    private final ZoneId zone;
    private static final DateTimeFormatter DAY=DateTimeFormatter.ofPattern("EEE d MMM");
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm");
    private static final Color BLUE=new Color(43,117,207);
    private static final Color GREEN=new Color(18,153,121);

    OrdersReportPanel(JFrame owner,OrderInsights data,ZoneId zone) {
        this.owner=owner; this.data=data; this.zone=zone;
    }

    void populate(JTabbedPane tabs) {
        tabs.addTab("Overview",page(overview()));
        tabs.addTab("Production",page(production()));
        tabs.addTab("Financials",page(financials()));
        tabs.addTab("Activity & Audit",page(activity()));
    }

    private JPanel overview() {
        JPanel content=stack();
        JTextArea summary=new JTextArea(data.summary(),4,54);
        summary.setFont(label("",15,false).getFont());
        summary.setForeground(text());
        summary.setWrapStyleWord(true);
        summary.setLineWrap(true);
        summary.setOpaque(false);
        summary.setEditable(false);
        JPanel briefing=card("Daily management summary    /    "+DAY.format(data.today),summary);
        briefing.setBackground(sectionFill(BLUE));
        briefing.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0,4,0,0,BLUE),new EmptyBorder(12,16,12,16)));
        add(content,briefing);
        var now=data.current;
        var prev=data.previous;
        add(content,label(now.start()+" – "+now.end()+"     /     compared with "+prev.start()+" – "+prev.end(),13,false));
        JPanel cards=grid(1,5);
        cards.add(metric("Received",now.received().size(),prev.received().size()));
        cards.add(metric("Finished",now.finished().size(),prev.finished().size()));
        cards.add(metric("Order value",format(now.value()),format(prev.value())));
        cards.add(metric("On time",now.onTime(),prev.onTime()));
        cards.add(metric("Delivered",now.delivered().size(),prev.delivered().size()));
        add(content,cards);
        JPanel pair=grid(1,2);
        pair.add(card("Received vs. finished",trend()));
        JPanel alerts=grid(0,1);
        data.alerts.forEach((name,rows)->alerts.add(link(name,rows)));
        pair.add(card("Needs attention    /    now",alerts));
        add(content,pair);
        JPanel days=grid(1,7);
        int peak=data.forecast.values().stream().mapToInt(List::size).max().orElse(0);
        data.forecast.forEach((date,rows)->{
            JButton day=link(DAY.format(date),rows);
            day.setLayout(new GridLayout(2,1));
            for(Component c:day.getComponents()) if(c instanceof JLabel l) l.setHorizontalAlignment(SwingConstants.CENTER);
            day.setPreferredSize(new Dimension(94,52));
            if(peak>0 && rows.size()==peak) day.setBorder(BorderFactory.createMatteBorder(0,0,3,0,ORANGE));
            days.add(day);
        });
        add(content,card("Unfinished orders due    /    next seven days",days));
        add(content,label("Order value uses current final prices, excluding cancellations. On time uses finished orders with a due date.",13,false));
        return content;
    }

    private JButton link(String title,List<Job> jobs) {
        JButton b=new JButton();
        b.setLayout(new BorderLayout(6,0));
        b.setContentAreaFilled(false);
        b.setOpaque(true);
        b.setBackground(tableStripe());
        b.setBorder(new EmptyBorder(5,10,5,10));
        b.setPreferredSize(new Dimension(260,32));
        b.getAccessibleContext().setAccessibleName(title+" ("+jobs.size()+")");
        b.add(label(title,13,false));
        JLabel count=label(jobs.size()+(jobs.isEmpty()?"":"   ›"),15,true);
        if(!jobs.isEmpty()) {
            Color accent=title.startsWith("Overdue") || title.startsWith("Delivered with")?CORAL:BLUE;
            count.setForeground(blend(text(),accent,dark()?.55:.77));
            b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            b.getModel().addChangeListener(e->b.setBackground(b.getModel().isRollover() || b.getModel().isPressed()
                    ? tileHover(accent) : tableStripe()));
        }
        b.add(count,BorderLayout.EAST);
        b.setEnabled(!jobs.isEmpty());
        b.addActionListener(e->details(title,jobs));
        return b;
    }

    private void details(String title,List<Job> jobs) {
        var model=model("Order","Customer","Due","Status","Assigned to","Ready since","Balance","Credit");
        for(Job j:jobs) model.addRow(new Object[]{j.number(),j.customer(),j.due(),j.status(),staff(j),
                j.status().equals("READY")?j.ready():null,j.pending()?"Price pending":format(j.balance()),j.onAccount()?"On account":""});
        JTable table=table(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowSelectionInterval(0,0);
        JScrollPane pane=scroll(table,320);
        pane.setPreferredSize(new Dimension(Math.min(940,Math.max(640,owner.getWidth()-120)),320));
        boolean open=PermissionManager.hasPermission("MANAGE_CUSTOM_ORDERS") ||
                PermissionManager.hasPermission("VIEW_ASSIGNED_CUSTOM_ORDERS") || PermissionManager.hasPermission("CREATE_CUSTOM_ORDER");
        if(!open) {
            JOptionPane.showMessageDialog(owner,pane,title,JOptionPane.PLAIN_MESSAGE);
            return;
        }
        int choice=JOptionPane.showOptionDialog(owner,pane,title,JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,
                null,new String[]{"Open selected order","Close"},"Close");
        if(choice==0 && table.getSelectedRow()>=0) {
            Job j=jobs.get(table.convertRowIndexToModel(table.getSelectedRow()));
            NavigationManager.openOrders(owner,j.id(),j.number());
        }
    }

    private JPanel trend() {
        var start=data.current.start();
        var end=data.current.end();
        int days=(int)(end.toEpochDay()-start.toEpochDay()+1);
        int step=(days+6)/7;
        if(days==1) start=end.minusDays(6);
        List<OrderInsights.Period> points=new ArrayList<>();
        for(var d=start;!d.isAfter(end);d=d.plusDays(step)) {
            var last=d.plusDays(step-1);
            points.add(data.period(d,last.isAfter(end)?end:last));
        }
        int peak=points.stream().mapToInt(p->Math.max(p.received().size(),p.finished().size())).max().orElse(0);
        JPanel body=new JPanel(new BorderLayout(0,6));
        body.setOpaque(false);
        JPanel legend=new JPanel(new FlowLayout(FlowLayout.LEFT,8,0));
        legend.setOpaque(false);
        legend.add(key("Received",BLUE));
        legend.add(key("Finished",GREEN));
        body.add(legend,BorderLayout.NORTH);
        JPanel columns=grid(1,points.size());
        for(var p:points) {
            JPanel col=new JPanel(new BorderLayout());
            col.setOpaque(false);
            int a=p.received().size(),b=p.finished().size();
            JComponent graph=new JComponent() {
                @Override protected void paintComponent(Graphics g) {
                    int w=Math.max(2,Math.min(22,getWidth()/2-2));
                    int mid=getWidth()/2;
                    for(int i=0;i<2;i++) {
                        int count=i==0?a:b;
                        int h=(getHeight()-24)*count/Math.max(1,peak);
                        int x=i==0?mid-w-1:mid+1;
                        g.setColor(i==0?BLUE:GREEN);
                        g.fillRoundRect(x,getHeight()-h,w,h,5,5);
                        g.setColor(text());
                        String s=""+count;
                        g.drawString(s,x+(w-g.getFontMetrics().stringWidth(s))/2,getHeight()-h-5);
                    }
                }
            };
            graph.setPreferredSize(new Dimension(42,144));
            graph.setToolTipText(p.start()+" – "+p.end()+"   /   "+a+" received, "+b+" finished");
            col.add(graph);
            JLabel date=label(p.start().format(DateTimeFormatter.ofPattern("d MMM")),11,false);
            date.setHorizontalAlignment(SwingConstants.CENTER);
            col.add(date,BorderLayout.SOUTH);
            columns.add(col);
        }
        body.add(columns);
        JPanel note=grid(0,1);
        note.add(label(days==1?"Seven days ending "+end:step==1?"Daily totals":"Totals per "+step+" days from each date shown",12,false));
        JLabel change=label("Selected period · "+change(data.report.periodDelta()),13,true);
        change.setToolTipText("New orders plus recorded reopenings, less transitions out of production including cancellations.");
        note.add(change);
        body.add(note,BorderLayout.SOUTH);
        return body;
    }

    private static JLabel key(String name,Color accent) {
        JLabel label=label("  "+name,13,false);
        label.setBorder(BorderFactory.createMatteBorder(0,8,0,0,accent));
        return label;
    }

    private JPanel production() {
        JPanel content=stack();
        var stages=data.active.stream().collect(Collectors.groupingBy(j->j.status().equals("READY")?"READY":j.stage()));
        JPanel bars=grid(0,1);
        var sorted=stages.entrySet().stream().sorted((a,b)->Integer.compare(b.getValue().size(),a.getValue().size())).toList();
        if(sorted.isEmpty()) bars.add(label("No active orders",14,false));
        for(var entry:sorted) {
            String stage=entry.getKey();
            var rows=entry.getValue();
            var age=rows.stream().map(j->j.stageSince()==null && unstarted(j)?j.created():j.stageSince())
                    .filter(Objects::nonNull).mapToLong(d->data.today.toEpochDay()-d.toEpochDay()).average();
            JPanel line=new JPanel(new BorderLayout(12,0));
            line.setOpaque(false);
            JButton name=link(stage.equals("MIXED")?"Multiple stages":CustomOrderProductionStages.label(stage),rows);
            name.setPreferredSize(new Dimension(235,36));
            line.add(name,BorderLayout.WEST);
            JProgressBar bar=new JProgressBar(0,data.active.size());
            bar.setValue(rows.size());
            bar.setForeground(BLUE);
            bar.setStringPainted(true);
            line.add(bar);
            JLabel timing=label(age.isPresent()?String.format("%.1f days",age.getAsDouble()):"—",14,true);
            timing.setPreferredSize(new Dimension(104,32));
            line.add(timing,BorderLayout.EAST);
            bars.add(line);
        }
        add(content,card("Active orders    /    share of workload and average days since last production update",bars));
        add(content,label("Unstarted orders use creation date. Unknown times are excluded. Multiple stages means lines differ.",13,false));
        var staff=model("Assigned to","Active now","Overdue","Finished","On time","Avg. days to finish");
        var people=new TreeSet<String>();
        data.active.forEach(j->people.add(staff(j)));
        data.current.finished().forEach(j->people.add(staff(j)));
        for(String person:people) {
            var active=filter(data.active,j->staff(j).equals(person));
            var done=filter(data.current.finished(),j->staff(j).equals(person));
            var duration=done.stream().mapToLong(j->j.finished().toEpochDay()-j.created().toEpochDay()).average();
            staff.addRow(new Object[]{person,active.size(),filter(active,j->j.unfinished() && j.due()!=null &&
                    j.due().isBefore(data.today)).size(),done.size(),rate(done),
                    duration.isPresent()?String.format("%.1f",duration.getAsDouble()):"—"});
        }
        add(content,card("Staff workload    /    current assignments and selected period results",scroll(table(staff),220)));
        add(content,label("Counts use the current assignee and latest recorded finish. They do not measure job complexity.",13,false));
        return content;
    }

    private static String staff(Job j) { return j.staffId()==null ? (j.staff().isBlank()?"Unassigned":j.staff()) : j.staff()+" (#"+j.staffId()+")"; }

    private JPanel financials() {
        JPanel content=stack();
        var live=model("Current position","Orders","Amount");
        var priced=filter(data.active,j->!j.pending());
        var unfinished=filter(data.active,j->!j.status().equals("READY") && !j.pending());
        var ready=filter(data.ready,j->!j.pending());
        live.addRow(new Object[]{"Active orders with final prices",priced.size(),format(sum(priced,Job::value))});
        live.addRow(new Object[]{"Payments on all active orders",data.active.size(),format(sum(data.active,Job::paid))});
        live.addRow(new Object[]{"Balance on orders not yet ready",unfinished.size(),format(due(unfinished))});
        live.addRow(new Object[]{"Balance on orders ready for pickup",ready.size(),format(due(ready))});
        live.addRow(new Object[]{"Delivered with outstanding balance",data.deliveredDue.size(),format(due(data.deliveredDue))});
        live.addRow(new Object[]{"Total known balance",null,format(due(data.active).add(due(data.deliveredDue)))});
        add(content,card("Money tied up in orders    /    now",scroll(table(live),212)));
        add(content,label("Balances include orders charged to accounts. Pending prices are excluded. Payments include recorded deposits.",13,false));
        var period=grid(1,3);
        var refunds=data.report.exceptions().stream().filter(r->"REFUND".equals(r.type())).toList();
        period.add(metric("Order value",format(data.current.value()),format(data.previous.value())));
        period.add(card("Refunds",label(format(refunds.stream().map(r->r.amount().abs()).reduce(BigDecimal.ZERO,BigDecimal::add)),22,true)));
        period.add(card("Cancellations",label(""+(data.report.exceptions().size()-refunds.size()),22,true)));
        add(content,label("Selected period",15,true));
        add(content,period);
        add(content,link("Review delivered orders with balances",data.deliveredDue));
        add(content,link("Review orders awaiting collection",data.ready));
        add(content,link("Delivered in selected period",data.current.delivered()));
        return content;
    }

    private JPanel activity() {
        JPanel content=stack();
        var events=model("Time","Type","Order","Customer","Amount","Staff","Reason");
        for(var r:data.report.exceptions()) events.addRow(new Object[]{time(r.atEpochMillis()),r.type(),r.orderNumber(),
                r.customer(),format(r.amount()),r.user(),r.reason()});
        add(content,card("Refunds and cancellations    /    selected period",scroll(table(events),206)));
        var audit=model("Time","Order","Action","Field","Before","After","Staff","Device","Reason");
        for(var r:data.report.audit()) audit.addRow(new Object[]{time(r.atEpochMillis()),r.orderNumber(),r.action(),
                r.field(),r.oldValue(),r.newValue(),r.user(),r.device(),r.reason()});
        add(content,card("Audit log    /    latest 150 changes in selected period",scroll(table(audit),318)));
        return content;
    }

    private String time(long ms) { return TIME.format(Instant.ofEpochMilli(ms).atZone(zone)); }

    static JLabel label(String name,int size,boolean bold) {
        JLabel l=new JLabel(name);
        l.setFont(l.getFont().deriveFont(bold?Font.BOLD:Font.PLAIN,(float)size));
        l.setForeground(bold?text():muted());
        return l;
    }

    private static JPanel metric(String name,Object value,Object before) {
        JPanel numbers=grid(0,1);
        JLabel amount=label(value.toString(),21,true);
        amount.setToolTipText(value.toString());
        numbers.add(amount);
        numbers.add(label("Previous   "+before,12,false));
        return card(name,numbers);
    }

    private static JPanel card(String title,JComponent body) {
        JPanel panel=new JPanel(new BorderLayout(0,8));
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(border()),new EmptyBorder(12,14,12,14)));
        panel.setBackground(surface());
        panel.add(label(title,15,true),BorderLayout.NORTH);
        panel.add(body);
        return panel;
    }

    private static JPanel grid(int rows,int cols) {
        JPanel p=new JPanel(new GridLayout(rows,cols,10,5));
        p.setOpaque(false);
        return p;
    }

    private static JPanel stack() {
        JPanel p=new JPanel();
        p.setLayout(new BoxLayout(p,BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(12,12,12,12));
        p.setBackground(background());
        return p;
    }

    private static void add(JPanel p,JComponent c) {
        c.setAlignmentX(0);
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE,c.getPreferredSize().height));
        p.add(c);
        p.add(Box.createVerticalStrut(10));
    }

    private static JScrollPane page(JPanel content) {
        JPanel holder=new JPanel(new BorderLayout());
        holder.setBackground(background());
        holder.add(content,BorderLayout.NORTH);
        JScrollPane pane=new JScrollPane(holder);
        pane.getVerticalScrollBar().setUnitIncrement(20);
        pane.setBorder(null);
        return pane;
    }

    private static DefaultTableModel model(String... titles) {
        return new DefaultTableModel(titles,0) {
            @Override public boolean isCellEditable(int row,int col) { return false; }
        };
    }

    private static JTable table(DefaultTableModel model) {
        JTable table=new JTable(model) {
            @Override public String getToolTipText(java.awt.event.MouseEvent e) {
                int row=rowAtPoint(e.getPoint()),col=columnAtPoint(e.getPoint());
                return row<0 || col<0?null:Objects.toString(getValueAt(row,col),"");
            }
        };
        table.setRowHeight(30);
        table.setFillsViewportHeight(true);
        table.setAutoCreateRowSorter(true);
        for(int i=0;i<model.getColumnCount();i++) {
            String name=model.getColumnName(i);
            table.getColumnModel().getColumn(i).setPreferredWidth(switch(name) {
                case "Current position" -> 340;
                case "Time","Reason","Customer" -> 160;
                default -> 96;
            });
        }
        return table;
    }

    private static JScrollPane scroll(JTable table,int height) {
        JScrollPane pane=new JScrollPane(table);
        pane.setPreferredSize(new Dimension(690,height));
        return pane;
    }
}

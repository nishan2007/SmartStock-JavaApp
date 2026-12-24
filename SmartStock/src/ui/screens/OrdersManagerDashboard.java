package ui.screens;

import managers.SessionManager;
import services.LanApiClient;
import ui.components.AppMenuBar;
import ui.helpers.StoreTimeZoneHelper;
import ui.helpers.UiTaskRunner;
import ui.helpers.WindowHelper;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import static ui.design.DeckersPalette.*;

public class OrdersManagerDashboard extends JFrame {
    private final ZoneId zone=StoreTimeZoneHelper.getStoreZone();
    private final JPanel root=new JPanel(new BorderLayout(12,12));
    private final JComboBox<String> period=new JComboBox<>(new String[]{"Today","This week","This month","Custom range…"});
    private final JLabel status=new JLabel();
    private final JButton refresh=SalesTaskVisuals.button("Refresh","refresh",true);
    private final JTabbedPane tabs=new JTabbedPane();
    private LocalDate customStart,customEnd;
    private int selection=1;
    private final javax.swing.Timer rollover=new javax.swing.Timer(60000,e->checkDate());
    private LocalDate loadedDay;

    public OrdersManagerDashboard() {
        super("Orders Dashboard");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setJMenuBar(AppMenuBar.create(this,"OrdersManagerDashboard"));
        root.setBorder(new EmptyBorder(14,18,10,18));
        root.setBackground(background());
        root.add(header(),BorderLayout.NORTH);
        root.add(tabs);
        root.add(status,BorderLayout.SOUTH);
        setContentPane(root);
        WindowHelper.configurePosWindow(this);
        load();
        rollover.start();
    }

    @Override public void dispose() {
        rollover.stop();
        super.dispose();
    }

    private void checkDate() {
        if(isShowing() && refresh.isEnabled() && loadedDay!=null && !LocalDate.now(zone).equals(loadedDay)) load();
    }

    private JPanel header() {
        JPanel row=new JPanel(new BorderLayout());
        row.setOpaque(false);
        JPanel titles=new JPanel(new GridLayout(2,1));
        titles.setOpaque(false);
        titles.add(OrdersReportPanel.label("Orders Dashboard",24,true));
        titles.add(OrdersReportPanel.label(SessionManager.getCurrentLocationName()+"   /   Custom orders   /   "+zone,13,false));
        row.add(titles);
        JPanel tools=new JPanel(new FlowLayout(FlowLayout.RIGHT,8,8));
        tools.setOpaque(false);
        period.setSelectedIndex(selection);
        period.getAccessibleContext().setAccessibleName("Reporting period");
        period.addActionListener(e->{
            int index=period.getSelectedIndex();
            if(index==3 && !chooseDates()) {
                if(selection!=3) period.setSelectedIndex(selection);
                return;
            }
            selection=index;
            load();
        });
        tools.add(period);
        refresh.addActionListener(e->load());
        tools.add(refresh);
        JButton more=new JButton("More ▾");
        JPopupMenu menu=new JPopupMenu();
        menu.add("Pair Orders Device").addActionListener(e->new EmployeeWebDialog(this,true).setVisible(true));
        menu.add("Overseas Orders").addActionListener(e->{
            if(!WindowHelper.focusIfAlreadyOpen(OverseasOrders.class)) new OverseasOrders().setVisible(true);
        });
        more.addActionListener(e->menu.show(more,0,more.getHeight()));
        tools.add(more);
        row.add(tools,BorderLayout.EAST);
        return row;
    }

    private boolean chooseDates() {
        LocalDate today=LocalDate.now(zone);
        JTextField from=new JTextField((customStart==null?today.minusDays(6):customStart).toString());
        JTextField to=new JTextField((customEnd==null?today:customEnd).toString());
        Object[] fields={"From (YYYY-MM-DD)",from,"Through (YYYY-MM-DD)",to};
        while(JOptionPane.showConfirmDialog(this,fields,"Select reporting dates",JOptionPane.OK_CANCEL_OPTION)==JOptionPane.OK_OPTION) {
            try {
                var a=LocalDate.parse(from.getText().trim());
                var b=LocalDate.parse(to.getText().trim());
                if(!a.isAfter(b) && !b.isAfter(today) && b.toEpochDay()-a.toEpochDay()<366) {
                    customStart=a; customEnd=b; return true;
                }
            } catch(DateTimeException ignored) { }
            JOptionPane.showMessageDialog(this,"Enter valid dates covering 1 to 366 days through today.");
        }
        return false;
    }

    private void load() {
        LocalDate today=LocalDate.now(zone);
        LocalDate start=switch(selection) {
            case 0 -> today;
            case 1 -> today.with(DayOfWeek.MONDAY);
            case 2 -> today.withDayOfMonth(1);
            default -> customStart;
        };
        LocalDate end=selection==3?customEnd:today;
        refresh.setEnabled(false);
        period.setEnabled(false);
        status.setText("Loading store report…");
        loadedDay=null;
        UiTaskRunner.submit(this,"orders-dashboard.management",
                ()->new OrderInsights(LanApiClient.loadOrdersManagement(start,end)),data->{
            int index=Math.max(0,tabs.getSelectedIndex());
            tabs.removeAll();
            new OrdersReportPanel(this,data,zone).populate(tabs);
            tabs.setSelectedIndex(index);
            loadedDay=data.today;
            status.setText("Reporting period   "+start+"  –  "+end+"      •      Updated "+
                    ZonedDateTime.now(zone).format(DateTimeFormatter.ofPattern("d MMM, h:mm a"))+
                    "      •      Summary, alerts, workload and balances show current conditions.");
            refresh.setEnabled(true);
            period.setEnabled(true);
        },error->{
            tabs.removeAll();
            status.setText("Unable to load report. "+error.getMessage());
            status.setToolTipText(status.getText());
            refresh.setEnabled(true);
            period.setEnabled(true);
        });
    }
}

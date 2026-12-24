package ui.screens;

import org.junit.jupiter.api.Test;
import services.OrdersManagementReport;
import services.OrdersManagementReport.Job;
import javax.swing.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OrderInsightsTest {
    private final LocalDate today=LocalDate.of(2026,12,18);
    private Job job(int id,String status,int due,boolean pending) {
        boolean done=List.of("READY","DELIVERED").contains(status);
        return new Job(id,"O"+id,"Example","Alex",status,done?"READY":"NOT_STARTED",
                today.minusDays(done?12:1),today.plusDays(due),done?today.minusDays(9):null,
                done?today.minusDays(8):null,null,status.equals("DELIVERED")?today:null,pending,
                BigDecimal.valueOf(5000),BigDecimal.valueOf(1000),BigDecimal.valueOf(4000),id==1?2:0,false,1);
    }
    private OrderInsights report(List<Job> jobs) {
        return new OrderInsights(new OrdersManagementReport(today,today.minusDays(6),today,jobs,List.of(),List.of(),0,0));
    }

    @Test void separatesCurrentRiskFromPeriodAndHandlesPendingPricing() {
        var data=report(List.of(job(1,"NEW",0,false),job(2,"READY",-5,false),job(3,"DELIVERED",-10,false),
                job(4,"CANCELLED",0,false),job(5,"NEW",-2,true)));
        assertEquals(3,data.active.size());
        assertEquals(1,data.forecast.get(today).size());
        assertEquals(1,data.alerts.get("Overdue production").size());
        assertEquals(1,data.alerts.get("Ready for over 7 days").size());
        assertEquals(1,data.alerts.get("Deadline extended at least twice").size());
        assertEquals(1,data.deliveredDue.size());
        assertEquals(3,data.current.received().size());
        assertEquals(BigDecimal.valueOf(5000),data.current.value());
        assertEquals(BigDecimal.valueOf(8000),OrderInsights.due(data.active));
        assertEquals("—",data.current.onTime());
        assertEquals("50%",data.previous.onTime());
        assertTrue(data.summary().contains("Yesterday the store received 3"));
        assertTrue(report(List.of()).summary().contains("No unfinished work"));
    }

    @Test void rendersAllTabs() throws Exception {
        var data=report(List.of(job(1,"NEW",0,false),job(2,"READY",-5,false),job(3,"DELIVERED",-10,false),
                job(4,"ASSIGNED",2,false),job(5,"NEW",-2,true)));
        SwingUtilities.invokeAndWait(()->{
            var tabs=new JTabbedPane();
            new OrdersReportPanel(null,data,ZoneId.of("America/Guyana")).populate(tabs);
            assertEquals(4,tabs.getTabCount());
            tabs.setSize(1210,800);
            tabs.addNotify();
            try {
                for(int i=0;i<4;i++) {
                    tabs.setSelectedIndex(i);
                    tabs.validate();
                    BufferedImage image=new BufferedImage(1210,800,BufferedImage.TYPE_INT_RGB);
                    var g=image.createGraphics();
                    tabs.printAll(g);
                    g.dispose();
                    if(System.getProperty("orders.preview")!=null) {
                        try { javax.imageio.ImageIO.write(image,"png",new File(System.getProperty("orders.preview"),"tab"+i+".png")); }
                        catch(java.io.IOException ex) { throw new AssertionError(ex); }
                    }
                }
            } finally { tabs.removeNotify(); }
        });
    }
}

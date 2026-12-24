package ui.screens;

import services.OrdersManagementReport;
import services.OrdersManagementReport.Job;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.*;
import static utils.CurrencyFormatter.format;

final class OrderInsights {
    final OrdersManagementReport report;
    final LocalDate today;
    final List<Job> jobs, active, work, ready, deliveredDue;
    final Map<String,List<Job>> alerts=new LinkedHashMap<>();
    final Map<LocalDate,List<Job>> forecast=new LinkedHashMap<>();
    final Period current, previous;

    OrderInsights(OrdersManagementReport report) {
        this.report=report;
        today=report.today();
        jobs=report.jobs();
        active=filter(jobs,Job::active);
        work=filter(active,Job::unfinished);
        ready=filter(active,j->j.status().equals("READY"));
        deliveredDue=filter(jobs,j->j.status().equals("DELIVERED") && !j.pending() && j.balance().signum()>0);
        current=period(report.start(),report.end());
        previous=period(report.start().minusDays(report.end().toEpochDay()-report.start().toEpochDay()+1),
                report.start().minusDays(1));
        alerts.put("Overdue production",filter(work,j->j.due()!=null && j.due().isBefore(today)));
        alerts.put("Delivered with a balance",deliveredDue);
        alerts.put("Due today or tomorrow · not started",filter(work,j->unstarted(j) &&
                (today.equals(j.due()) || today.plusDays(1).equals(j.due()))));
        alerts.put("Ready for over 7 days",filter(ready,j->j.ready()!=null && j.ready().isBefore(today.minusDays(7))));
        alerts.put("Price pending",filter(jobs,j->j.pending() && !j.status().equals("CANCELLED")));
        alerts.put("Deadline extended at least twice",filter(active,j->j.extensions()>=2));
        for(int i=0;i<7;i++) {
            LocalDate day=today.plusDays(i);
            forecast.put(day,filter(work,j->day.equals(j.due())));
        }
    }

    static boolean unstarted(Job j) { return j.stage().equals("NOT_STARTED") && !j.status().equals("IN_PROGRESS"); }

    record Period(LocalDate start, LocalDate end, List<Job> received, List<Job> finished, List<Job> delivered) {
        BigDecimal value() {
            return sum(filter(received,j->!j.pending() && !j.status().equals("CANCELLED")),Job::value);
        }
        String onTime() { return rate(finished); }
    }

    Period period(LocalDate start, LocalDate end) {
        Predicate<LocalDate> in=d->d!=null && !d.isBefore(start) && !d.isAfter(end);
        return new Period(start,end,filter(jobs,j->in.test(j.created())),filter(jobs,j->in.test(j.finished())),
                filter(jobs,j->j.status().equals("DELIVERED") && in.test(j.delivered())));
    }

    static String rate(List<Job> finished) {
        var dated=filter(finished,j->j.due()!=null);
        return dated.isEmpty() ? "—" : Math.round(100.0*dated.stream().filter(j->!j.finished().isAfter(j.due())).count()/dated.size())+"%";
    }

    static List<Job> filter(List<Job> rows,Predicate<Job> condition) {
        return rows.stream().filter(condition).toList();
    }

    static BigDecimal sum(List<Job> rows,Function<Job,BigDecimal> amount) {
        return rows.stream().map(amount).reduce(BigDecimal.ZERO,BigDecimal::add);
    }

    static BigDecimal due(List<Job> rows) { return sum(filter(rows,j->!j.pending()),Job::balance); }

    String summary() {
        var yesterday=period(today.minusDays(1),today.minusDays(1));
        var dueToday=forecast.get(today);
        var busiest=Collections.max(forecast.entrySet(),Comparator.comparingInt(e->e.getValue().size()));
        int peak=busiest.getValue().size();
        String next=peak==0 ? "No unfinished work is due in the next seven days."
                : orders(peak)+(peak==1?" is":" are")+" due on "+
                busiest.getKey().format(DateTimeFormatter.ofPattern("EEE d MMM"))+", the highest count in the next seven days.";
        int late=alerts.get("Overdue production").size();
        String risk=late==0?"": " "+late+(late==1?" is":" are")+" overdue.";
        int waiting=filter(dueToday,OrderInsights::unstarted).size();
        return "The store has "+orders(active.size())+" open."+risk+" Due today and unfinished: "+
                dueToday.size()+" ("+waiting+" not started). Yesterday the store received "+
                orders(yesterday.received().size())+" and finished "+yesterday.finished().size()+". "+
                change(report.yesterdayDelta())+" Ready for pickup: "+ready.size()+" with "+format(due(ready))+" in known balances. "+next;
    }

    static String change(int n) {
        if(n==0) return "The production backlog held steady.";
        return "The production backlog "+(n>0?"grew":"fell")+" by "+Math.abs(n)+".";
    }

    private static String orders(int n) {
        return n+(n==1?" order":" orders");
    }
}

package services;

import java.lang.management.ManagementFactory;
import java.util.*;

/** Safe status DTOs shared by the LAN screen; operational details stay on the server. */
final class WebStatusService {
    private static final Map<String,String> startupFailures=new java.util.concurrent.ConcurrentHashMap<>();
    static void failed(String id,Exception failure){startupFailures.put(id,failureMessage(failure));}
    static void recovered(String id){startupFailures.remove(id);}
    static Map<String,Object> resourceUsage(){
        var memory=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var result=new LinkedHashMap<String,Object>();result.put("uptimeMs",ManagementFactory.getRuntimeMXBean().getUptime());
        result.put("heapUsed",memory.getUsed());result.put("heapMax",memory.getMax());
        result.put("threads",ManagementFactory.getThreadMXBean().getThreadCount());
        var os=ManagementFactory.getOperatingSystemMXBean();
        result.put("cpuPercent",cpuPercent(os));
        return result;
    }
    // Older installed runtimes omit jdk.management. Its optional CPU provider
    // must not prevent the rest of the authenticated status response loading.
    static double cpuPercent(java.lang.management.OperatingSystemMXBean os){
        try{return os instanceof com.sun.management.OperatingSystemMXBean extended ? extended.getProcessCpuLoad()*100 : -1;}
        catch(LinkageError unavailable){
            // ProcessHandle is in java.base, so older packaged runtimes can
            // still report CPU usage without the optional management provider.
            return fallbackCpuPercent();
        }
    }
    private static long previousCpuNanos,previousWallNanos;
    private static synchronized double fallbackCpuPercent(){
        var duration=ProcessHandle.current().info().totalCpuDuration();
        if(duration.isEmpty())return -1;
        long cpu=duration.get().toNanos(),now=System.nanoTime();
        long elapsed=previousWallNanos==0?java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(ManagementFactory.getRuntimeMXBean().getUptime()):now-previousWallNanos;
        long used=cpu-previousCpuNanos;previousCpuNanos=cpu;previousWallNanos=now;
        return elapsed<=0?-1:Math.max(0,Math.min(100,100.0*used/elapsed/Runtime.getRuntime().availableProcessors()));
    }
    static Map<String,Object> service(String id,String name,String description,boolean running,String url,
                                       boolean controllable,String note){
        var row=new LinkedHashMap<String,Object>();row.put("id",id);row.put("name",name);row.put("description",description);
        row.put("group",WebStatusGroup.forService(id).heading);
        row.put("running",running);row.put("url",url);row.put("controllable",controllable);row.put("note",note);
        String failure=startupFailures.get(id);
        if(!running&&failure!=null)row.put("error",failure);
        row.put("metrics",WebRuntimeMetrics.snapshot(id));return row;
    }
    static Map<String,Object> picsUploads(boolean listening){
        var row=service("picsUploads","Photo uploads","Store listener for the SmartStudio photo queue",listening,"",false,
            "Shares the Customer Website listener. Uploads also need a working route to this store.");
        if(!listening)row.put("error","The upload listener is stopped. Check Customer Website on the active server.");
        return row;
    }
    static Map<String,Object> gateway(String id,String name,String description,Map<String,Object> state,boolean control){
        boolean enabled=Boolean.TRUE.equals(state.get("enabled"));
        boolean running=enabled&&Boolean.TRUE.equals(state.get("running"));
        var row=service(id,name,description,running,running?state.get("url").toString():"",control,
            "Port "+state.get("port")+" · Stopping or restarting signs users out.");
        row.put("enabled",enabled);
        if(!enabled)row.remove("error");
        else if(!running)row.putIfAbsent("error","Enabled, waiting for a gateway heartbeat. If this persists, check the server service and port.");
        return row;
    }
    static String failureMessage(Exception ex){
        if(ex instanceof WebTunnelControl.TunnelException)return ex.getMessage();
        if(ex instanceof java.net.BindException)return "The listener could not bind. Check the address and whether another service is using the port.";
        if(ex instanceof java.sql.SQLException)return "The store database could not apply the change. Check the server log and database migrations.";
        if(ex instanceof java.io.IOException)return "Check the server account permissions and installed service files.";
        return "Check the service configuration and server log ("+ex.getClass().getSimpleName()+").";
    }
    static void validateControl(String id,String action){
        if(WebTunnelControl.managed(id)&&"STOP".equals(action))
            throw new IllegalArgumentException("Managed connectors restart automatically.");
        if(!Set.of("website","mobile","registration","scheduler","employee").contains(id)&&!WebTunnelControl.IDS.contains(id))
            throw new IllegalArgumentException("Choose a supported web service.");
        if(!Set.of("START","STOP","RESTART").contains(action))throw new IllegalArgumentException("Choose Start, Stop, or Restart.");
    }
}

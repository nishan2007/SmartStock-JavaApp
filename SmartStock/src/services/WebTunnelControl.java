package services;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Fixed installed tasks only. Browser/register input can never become a shell command. */
final class WebTunnelControl {
    static final List<String> IDS=List.of("managedNetworkTunnel","managedStorefrontTunnel","websiteTunnel","schedulerTunnel");
    static boolean managed(String id){return "managedNetworkTunnel".equals(id)||"managedStorefrontTunnel".equals(id);}
    static final class TunnelException extends IllegalStateException {
        TunnelException(String message){super(message);}
        TunnelException(String message,Throwable cause){super(message,cause);}
    }
    static String task(String id){return switch(id){case "websiteTunnel"->"SmartStockStorefrontTunnel";
        case "schedulerTunnel"->"SmartStockSchedulerTunnel";
        case "managedNetworkTunnel"->"SmartStockManagedNetworkTunnel";
        case "managedStorefrontTunnel"->"SmartStockManagedStorefrontTunnel";
        default->throw new IllegalArgumentException("Unknown tunnel.");};}
    static Path directory(String id){task(id);return Path.of(System.getProperty("user.home"),".smartstock",
            switch(id){
                case "managedNetworkTunnel"->"network-provisioning/connector-token";
                case "managedStorefrontTunnel"->"network-provisioning/storefront-connector-token";
                case "websiteTunnel"->"storefront-tunnel";
                default->"scheduler-tunnel";
            }).toAbsolutePath().normalize();}
    static boolean configured(String id){return managed(id)?Files.isRegularFile(directory(id)):Files.isDirectory(directory(id));}
    static boolean windows(){return System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("windows");}
    static List<ProcessHandle> connectors(String id){
        String expected=directory(id).toString().toLowerCase(Locale.ROOT);
        if(windows())return windowsConnectors(expected);
        return ProcessHandle.allProcesses().filter(p->{var info=p.info();
            String command=info.command().orElse("").toLowerCase(Locale.ROOT);
            String line=info.commandLine().orElse("").toLowerCase(Locale.ROOT);
            return command.endsWith("cloudflared.exe")&&line.contains(expected);
        }).toList();
    }
    private static List<ProcessHandle> windowsConnectors(String expected){
        // Windows Java ProcessHandle does not expose commandLine reliably.
        // CIM verifies the executable name and installed tunnel directory;
        // only process IDs leave the child process, never connector tokens.
        var exe=Path.of(System.getenv("SystemRoot"),"System32","WindowsPowerShell","v1.0","powershell.exe");
        String script="$ErrorActionPreference='Stop';Get-CimInstance Win32_Process -Filter \"Name='cloudflared.exe'\" | Where-Object { $_.Name -eq 'cloudflared.exe' -and $_.CommandLine -and $_.CommandLine.ToLowerInvariant().Contains($env:SMARTSTOCK_TUNNEL_DIRECTORY) } | ForEach-Object { [Console]::WriteLine($_.ProcessId) }";
        Process process=null;
        try{
            var builder=new ProcessBuilder(exe.toString(),"-NoProfile","-NonInteractive","-Command",script).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("SMARTSTOCK_TUNNEL_DIRECTORY",expected);process=builder.start();
            if(!process.waitFor(5,TimeUnit.SECONDS))throw new TunnelException("Tunnel status check timed out.");
            if(process.exitValue()!=0)throw new TunnelException("Tunnel process status could not be checked.");
            String output=new String(process.getInputStream().readNBytes(4096),java.nio.charset.StandardCharsets.US_ASCII);
            return output.lines().filter(line->line.matches("[0-9]+"))
                    .map(Long::parseLong).map(ProcessHandle::of).flatMap(Optional::stream).filter(ProcessHandle::isAlive).toList();
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new TunnelException("Tunnel status check interrupted.",e);}
        catch(java.io.IOException e){throw new TunnelException("Tunnel process status could not be checked.",e);}
        finally{if(process!=null&&process.isAlive())process.destroyForcibly();}
    }
    static Map<String,Object> row(String id,boolean control){
        String name=switch(id){
            case "managedNetworkTunnel" -> "SmartStock connector";
            case "managedStorefrontTunnel" -> "Managed storefront connector";
            case "websiteTunnel" -> "Legacy website tunnel";
            case "schedulerTunnel" -> "Legacy scheduler and applications tunnel";
            default -> throw new IllegalArgumentException("Unknown connector.");
        };
        var row=WebStatusService.service(id,name,"Secure public connection to this store",false,"",false,
            managed(id)?"Automatic setup restarts this connector if stopped.":"Managed by Windows Task Scheduler.");
        row.put("canStop",!managed(id));
        try{
            var state=status(id);
            row.put("running",state.get("running"));row.put("startedAt",state.get("startedAt"));
            row.put("controllable",control&&windows());
            row.put("description",state.get("connectors")+" connector process(es) · CPU time "+state.get("cpuSeconds")+" seconds");
            if(managed(id)&&!Boolean.TRUE.equals(state.get("running")))row.put("error","No connector process detected. Check automatic network setup.");
        }catch(RuntimeException failure){
            row.put("unknown",true);row.put("error",WebStatusService.failureMessage(failure));
        }
        return row;
    }
    static Map<String,Object> status(String id){
        var processes=connectors(id);var out=new LinkedHashMap<String,Object>();
        out.put("running",!processes.isEmpty());out.put("connectors",processes.size());
        out.put("startedAt",processes.stream().map(p->p.info().startInstant().orElse(Instant.now()).toEpochMilli()).min(Long::compare).orElse(0L));
        out.put("cpuSeconds",processes.stream().mapToDouble(p->p.info().totalCpuDuration().orElse(java.time.Duration.ZERO).toMillis()/1000.0).sum());
        out.put("supported",windows());return out;
    }
    static synchronized void control(String id,String action)throws Exception{
        String name=task(id);if(!windows())throw new TunnelException("Tunnel controls currently require the Windows store server.");
        if(!Set.of("START","STOP","RESTART").contains(action))throw new IllegalArgumentException("Unknown tunnel action.");
        WebStatusService.validateControl(id,action);
        if(!configured(id))throw new TunnelException("This connector is not configured for the server account.");
        if(action.equals("START")&&!connectors(id).isEmpty())return;
        if(managed(id))StoreNetworkProvisioning.controlConnector(id,action.equals("RESTART"));
        else if(!action.equals("START")){
            powershell("Stop-ScheduledTask -TaskName '"+name+"'");
            for(var process:connectors(id)){
                process.destroy();try{process.onExit().get(5,TimeUnit.SECONDS);}catch(java.util.concurrent.TimeoutException ex){
                    process.destroyForcibly();process.onExit().get(5,TimeUnit.SECONDS);
                }
            }
            if(!connectors(id).isEmpty())throw new TunnelException("The connector did not stop. Check the server account permissions.");
        }
        if(!action.equals("STOP")){
            if(!managed(id))powershell("Start-ScheduledTask -TaskName '"+name+"'");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(connectors(id).isEmpty()&&System.nanoTime()<deadline)Thread.sleep(200);
            if(connectors(id).isEmpty())throw new TunnelException("The installed tunnel task did not start a connector. Check its last result on the server.");
        }
    }
    private static void powershell(String command)throws Exception{
        String systemRoot=System.getenv("SystemRoot");if(systemRoot==null)throw new TunnelException("Windows PowerShell is unavailable.");
        var exe=Path.of(systemRoot,"System32","WindowsPowerShell","v1.0","powershell.exe");
        Process p=new ProcessBuilder(exe.toString(),"-NoProfile","-NonInteractive","-Command","$ErrorActionPreference='Stop';"+command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if(!p.waitFor(15,TimeUnit.SECONDS)){p.destroyForcibly();throw new TunnelException("Tunnel control timed out.");}
        if(p.exitValue()!=0)throw new TunnelException("Could not control the installed tunnel task. Check that it is installed for this server account.");
    }
}

package services;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Unauthenticated, bounded connectivity checks; does not attempt a staff login. */
final class WebPublicHealth {
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    private static final java.util.concurrent.ExecutorService PROBES = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "web-public-health");
        thread.setDaemon(true);
        return thread;
    });
    private static long checked;
    private static boolean refreshing;
    private static List<Map<String,Object>> cached=List.of();
    static synchronized List<Map<String,Object>> status(){
        return status(WebPublicHealth::probe);
    }
    static synchronized List<Map<String,Object>> status(java.util.function.Supplier<List<Map<String,Object>>> probe){
        if(cached.isEmpty()) cached=List.of(pending("downloads","Installer download website"),
            pending("managedStaff","Staff web connection"),pending("pics","PICS upload page"));
        if(!refreshing && System.currentTimeMillis()-checked>=15000){
            refreshing=true;
            PROBES.execute(() -> {
                try {
                    var result=List.copyOf(probe.get());
                    synchronized(WebPublicHealth.class){cached=result;checked=System.currentTimeMillis();}
                } finally {
                    synchronized(WebPublicHealth.class){refreshing=false;}
                }
            });
        }
        return cached;
    }
    private static Map<String,Object> pending(String id,String name){
        var row=WebStatusService.service(id,name,"Public connectivity check",false,"",false,
            "Checking public connectivity in the background. Local service status remains available.");
        row.put("pending",true);return row;
    }
    private static List<Map<String,Object>> probe(){
        var rows=new ArrayList<Map<String,Object>>();
        rows.add(check("downloads","Installer download website","https://downloads.deckers.gy/download/windows",401));
        String staff=StoreNetworkProvisioning.assignedWebsite();
        if(staff!=null)rows.add(check("managedStaff","Staff web connection",staff+"/employees/health",200));
        else rows.add(WebStatusService.service("managedStaff","Staff web connection","Staff access through the SmartStock tunnel",
            false,"",false,"The server has not received a managed employee hostname."));
        rows.add(check("pics","PICS upload page","https://pic.deckers.gy/",200));
        String error=StoreNetworkProvisioning.networkError();
        if(!error.isBlank()){
            var row=WebStatusService.service("networkSetup","Automatic network setup","Managed store routes",false,"",false,"Setup retries automatically.");
            row.put("error",error);rows.add(row);
        }
        return List.copyOf(rows);
    }
    private static Map<String,Object> check(String id,String name,String url,int expected){
        int code=0;
        String error="";
        try{var request=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
            .method(id.equals("downloads")?"HEAD":"GET",HttpRequest.BodyPublishers.noBody()).build();
            var response=HTTP.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()){
                code=response.statusCode();
                if(code!=expected&&!(id.equals("downloads")&&code==200))
                    error="Unexpected HTTP "+code+". Check the public route and connector.";
                else if(id.equals("pics")&&!isPicsPage(body.readNBytes(1024)))
                    error="The public address responded but did not return the PICS upload page.";
                else if(id.equals("managedStaff")&&!matchesStore(body.readNBytes(1024),data.DatabaseConfig.load().locationId()))
                    error="The staff endpoint did not confirm this store. Check its routing.";
            }
        }catch(InterruptedException ex){Thread.currentThread().interrupt();error="Public check interrupted.";}
        catch(HttpTimeoutException ex){error="Public check timed out. Check internet access and the connector.";}
        catch(javax.net.ssl.SSLException ex){error="TLS verification failed. Check the public certificate.";}
        catch(Exception ex){error="Could not connect. Check DNS, internet access and the connector.";}
        var row=WebStatusService.service(id,name,"Public connectivity check",error.isBlank(),url,false,
            error.isBlank()?"Reachable · HTTP "+code+" is an expected response. No login was attempted.":"");
        if(id.equals("pics")&&error.isBlank())row.put("note","The upload page is reachable. No photo was sent.");
        row.put("error",error);return row;
    }
    static boolean isPicsPage(byte[] prefix){
        String html=new String(prefix,java.nio.charset.StandardCharsets.UTF_8);
        return html.contains("/photo.webmanifest")&&html.contains("PICS");
    }
    static boolean matchesStore(byte[] body,Integer location){
        if(location==null||location<=0)return false;
        try{
            var health=com.google.gson.JsonParser.parseString(new String(body,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            return health.get("ok").getAsBoolean()&&health.get("locationId").getAsInt()==location;
        }catch(RuntimeException invalid){return false;}
    }
}

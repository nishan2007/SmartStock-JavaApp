package services;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WebStatusServiceTest {
    @Test void groupNamesAndSharedUploadListenerMatchTheConsole(){
        for(String id:java.util.List.of("employee","scheduler","mobile","managedStaff","managedNetworkTunnel","registration","schedulerTunnel"))
            assertEquals("Deckers Web App",WebStatusGroup.forService(id).heading);
        for(String id:java.util.List.of("website","websiteTunnel","managedStorefrontTunnel"))
            assertEquals("Customer Website",WebStatusGroup.forService(id).heading);
        for(String id:java.util.List.of("lan","downloads","networkSetup"))
            assertEquals("Store Infrastructure",WebStatusGroup.forService(id).heading);
        var stopped=WebStatusService.picsUploads(false);
        assertEquals("PICS Web App",stopped.get("group"));
        assertEquals(false,stopped.get("controllable"));
        assertTrue(stopped.get("error").toString().contains("listener"));
        assertFalse(WebStatusService.picsUploads(true).containsKey("error"));
    }
    @Test void onlyKnownServicesAndActionsCanBeControlled(){
        for(String id:java.util.List.of("employee","website","mobile","registration","scheduler","websiteTunnel","schedulerTunnel"))
            for(String action:java.util.List.of("START","STOP","RESTART"))assertDoesNotThrow(()->WebStatusService.validateControl(id,action));
        for(String id:java.util.List.of("pics","picsUploads","lan","postgres","../website","website;Stop-Process", ""))
            assertThrows(IllegalArgumentException.class,()->WebStatusService.validateControl(id,"STOP"));
        assertThrows(IllegalArgumentException.class,()->WebStatusService.validateControl("website","DELETE"));
    }
    @Test void managedConnectorsCannotBePermanentlyStopped(){
        for(String id:java.util.List.of("managedNetworkTunnel","managedStorefrontTunnel")){
            assertDoesNotThrow(()->WebStatusService.validateControl(id,"START"));
            assertDoesNotThrow(()->WebStatusService.validateControl(id,"RESTART"));
            assertThrows(IllegalArgumentException.class,()->WebStatusService.validateControl(id,"STOP"));
        }
    }
    @Test void missingHeartbeatDoesNotDisableTheStopSwitch(){
        var row=WebStatusService.gateway("employee","Staff","",java.util.Map.of("enabled",true,"running",false,"url","old","port",8445),true);
        assertEquals(true,row.get("enabled"));assertEquals(false,row.get("running"));
        assertEquals("",row.get("url"));assertTrue(row.get("error").toString().contains("heartbeat"));
        assertFalse(WebStatusService.failureMessage(new java.io.IOException("private detail")).contains("private detail"));
    }
    @Test void tunnelTaskNamesCannotBeInjected(){
        assertEquals("SmartStockStorefrontTunnel",WebTunnelControl.task("websiteTunnel"));
        assertEquals("SmartStockSchedulerTunnel",WebTunnelControl.task("schedulerTunnel"));
        assertThrows(IllegalArgumentException.class,()->WebTunnelControl.task("websiteTunnel';Stop-Process"));
    }
    @Test void statusExposesOnlyAggregateMetrics(){
        WebRuntimeMetrics.started("test");var metrics=WebRuntimeMetrics.snapshot("test");
        assertEquals(true,metrics.get("available"));assertEquals(0L,metrics.get("requests"));
        assertTrue((Long)metrics.get("startedAt")>0);
        assertEquals(java.util.Set.of("available","startedAt","requests","errors","responseBytes"),metrics.keySet());
        assertEquals(false,WebRuntimeMetrics.snapshot("unknown").get("available"));
    }
    @Test void usageReportsRealServerUptimeAndHeap(){
        var usage=WebStatusService.resourceUsage();assertTrue((Long)usage.get("uptimeMs")>0);
        assertTrue((Long)usage.get("heapUsed")>0);assertTrue((Integer)usage.get("threads")>0);
    }
    @Test void actualResponsesCountRequestsBytesAndServerFailures()throws Exception{
        String id="test-http";WebRuntimeMetrics.started(id);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var recorded=new java.util.concurrent.CountDownLatch(2);
        server.createContext("/",x->{try{
            int code=x.getRequestURI().getPath().equals("/failure")?503:200;
            byte[] body="hello".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            x.sendResponseHeaders(code,body.length);x.getResponseBody().write(body);
        }finally{WebRuntimeMetrics.record(id,x);x.close();recorded.countDown();}});
        server.start();try{
            var http=java.net.http.HttpClient.newHttpClient();String base="http://127.0.0.1:"+server.getAddress().getPort();
            for(String path:java.util.List.of("/ok","/failure"))http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base+path)).GET().build(),java.net.http.HttpResponse.BodyHandlers.discarding());
            assertTrue(recorded.await(5,java.util.concurrent.TimeUnit.SECONDS));
            var metrics=WebRuntimeMetrics.snapshot(id);assertEquals(2L,metrics.get("requests"));assertEquals(1L,metrics.get("errors"));assertEquals(10L,metrics.get("responseBytes"));
            assertEquals(503,metrics.get("lastErrorCode"));assertTrue((Long)metrics.get("lastErrorAt")>0);
        }finally{server.stop(0);}
    }
}

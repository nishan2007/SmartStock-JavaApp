package services;

import com.google.gson.*;
import data.DatabaseConfig;
import data.DatabaseMode;
import data.EnvironmentProfile;
import utils.SecureCredentialStore;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Outbound, certificate-authenticated provisioning. Never distributes cloud DNS credentials. */
public final class StoreNetworkProvisioning {
    private static final Gson JSON=new Gson();
    private static final Path ROOT=Path.of(System.getProperty("user.home"),".smartstock","network-provisioning");
    private static final String ORIGIN="https://networking.deckers.gy";
    private static final String STORE_KEYS_RELAY="/v1/store-keys/relay";
    enum StorePeer {
        LOYALTY("loyalty"), OVERSEAS("overseas"), CUSTOM_ORDERS("custom-orders");
        final String name;
        StorePeer(String name){this.name=name;}
        String credential(){return EnvironmentProfile.active().secretKey("store-network-"+name+"-relay");}
    }
    private static ScheduledExecutorService worker;
    private static Runnable refreshed=()->{};
    private static volatile Process provisioningProcess;
    private StoreNetworkProvisioning() { }
    static String remoteAdministratorInstaller()throws Exception{
        try(var input=StoreNetworkProvisioning.class.getResourceAsStream("/server-network/install-remote-admin.ps1")){
            if(input==null)throw new IllegalStateException("Missing remote administrator installer.");
            return new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
    }

    public static synchronized void start(Runnable onRefresh, boolean storeKeyRouting) {
        if(worker!=null || !System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("win"))return;
        refreshed=onRefresh;
        worker=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"smartstock-store-network");t.setDaemon(true);return t;});
        worker.scheduleWithFixedDelay(()->reconcile(storeKeyRouting),1,60,TimeUnit.SECONDS);
    }
    public static synchronized void close(){
        if(worker!=null){worker.shutdownNow();worker=null;}
        Process process=provisioningProcess;if(process!=null)process.destroyForcibly();
        fenceRemote();
    }
    static String assignedWebsite(){
        try {
            Integer location=DatabaseConfig.load().locationId();
            if(location==null)return null;
            JsonObject saved=endpointSummary();
            String expected="store-"+location+"-web.deckers.gy";
            return saved.has("remoteReady")&&saved.get("remoteReady").getAsBoolean()&&expected.equals(saved.get("websiteHost").getAsString())?"https://"+expected:null;
        }catch(Exception ignored){return null;}
    }
    private static volatile boolean setupFailed;
    static String networkError(){
        try{
            var saved=endpointSummary();
            var errors=new java.util.ArrayList<String>();
            if(setupFailed)errors.add("Network setup failed. Check the server network setup log.");
            if(saved.has("lanError")&&!saved.get("lanError").isJsonNull())errors.add("LAN DNS setup failed. Check the selected network adapter.");
            if(saved.has("remoteError")&&!saved.get("remoteError").isJsonNull())errors.add("Staff connector setup failed. Check network provisioning.");
            if(saved.has("storefrontError")&&!saved.get("storefrontError").isJsonNull())errors.add("Storefront setup failed. Check enrollment and the connector task.");
            return String.join(" ",errors);
        }catch(Exception failure){return "Unable to read the store network setup status.";}
    }
    private static JsonObject endpointSummary()throws Exception{
        Path file=ROOT.resolve("endpoints.json");
        if(!Files.isRegularFile(file)||Files.size(file)>8192)return new JsonObject();
        return JsonParser.parseString(Files.readString(file,StandardCharsets.UTF_8).replace("\uFEFF","")).getAsJsonObject();
    }
    public static void prepareNewWindowsEmployeeWeb()throws Exception{
        if(EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION||!PostgresRuntimeService.isWindowsRuntime()
            ||ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY)return;
        DatabaseConfig config=DatabaseConfig.load();
        if(config.mode()!=DatabaseMode.SERVER||config.locationId()==null)return;
        var task=PostgresRuntimeService.syncServiceStatus();
        if(!task.success()||PostgresRuntimeService.isSyncServiceInstalled(task.output()))return;
        Path settings=ROOT.getParent().resolve("employee-web.properties");
        if(Files.exists(settings))return;
        try(var c=data.DB.getConnection();var statement=c.prepareStatement("""
                UPDATE employee_web_runtime SET enabled=TRUE, changed_at=CURRENT_TIMESTAMP
                WHERE runtime_id=1 AND NOT enabled AND changed_by_user_id IS NULL AND gateway_heartbeat_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM employee_web_devices)
                """)){
            c.setAutoCommit(false);
            if(statement.executeUpdate()==1){
                Files.writeString(settings,"public.origin=https://store-"+config.locationId()+"-web.deckers.gy\n",StandardOpenOption.CREATE_NEW);
                c.commit();
            }
        }
    }
    public static String setupSummary(){
        try{
            Integer location=DatabaseConfig.load().locationId();
            String website=assignedWebsite();
            String staff=website!=null&&verifyStaff(website,location)?"✓ SmartStock staff route verified":"… SmartStock staff route pending (retries automatically)";
            JsonObject endpoints=endpointSummary();
            if(endpoints.has("storefrontHost")&&!endpoints.get("storefrontHost").isJsonNull()||
               endpoints.has("storefrontError")&&!endpoints.get("storefrontError").isJsonNull())
                staff+="\n… Managed storefront connector configured or retrying. Public website routing needs separate verification.";
            return staff;
        }catch(Exception e){return "… Cloud connections are setting up in the background.";}
    }
    private static boolean verifyStaff(String origin,int location){
        try{
            var request=HttpRequest.newBuilder(URI.create(origin+"/employees/health")).timeout(Duration.ofSeconds(3)).GET().build();
            var response=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER)
                .build().send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()){
                if(response.statusCode()!=200)return false;
                return WebPublicHealth.matchesStore(body.readNBytes(1024),location);
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();return false;}catch(Exception e){return false;}
    }
    public static void fenceRemote(){
        if(!System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("win"))return;
        try {
            Path code=Path.of(StoreNetworkProvisioning.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if(!Files.isRegularFile(code)||EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION||DatabaseConfig.load().mode()!=DatabaseMode.SERVER)return;
            var builder=new ProcessBuilder("powershell.exe","-NoProfile","-NonInteractive","-Command",
                "$ErrorActionPreference='Stop'; foreach($name in @('SmartStockManagedNetworkTunnel','SmartStockManagedStorefrontTunnel')){ $t=Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue; if($t -and $t.Actions.Count -eq 1 -and $t.Actions[0].Arguments.Contains($env:SMARTSTOCK_NETWORK_DIRECTORY)){Stop-ScheduledTask -TaskName $name} }; Get-CimInstance Win32_Process -Filter \"Name='cloudflared.exe'\" | Where-Object {$_.CommandLine -and $_.CommandLine.Contains($env:SMARTSTOCK_NETWORK_DIRECTORY)} | ForEach-Object {Stop-Process -Id $_.ProcessId -Force}")
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("SMARTSTOCK_NETWORK_DIRECTORY",ROOT.toString());
            Process p=builder.start();if(!p.waitFor(10,TimeUnit.SECONDS))p.destroyForcibly();
        }catch(InterruptedException e){Thread.currentThread().interrupt();}catch(Exception ignored){}
    }
    private static void reconcile(boolean storeKeyRouting){
        try {
            if(EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION||DatabaseConfig.load().mode()!=DatabaseMode.SERVER||ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY)return;
            Path jar=Path.of(StoreNetworkProvisioning.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if(!Files.isRegularFile(jar))return; // IDE/tests cannot publish DNS or install machine tasks.
            try {
                resumeConnector(jar,"SmartStockManagedNetworkTunnel","connector-token");
                resumeConnector(jar,"SmartStockManagedStorefrontTunnel","storefront-connector-token");
            }
            catch(InterruptedException e){throw e;}
            catch(Exception e){System.err.println("Managed tunnel restart will retry during provisioning: "+e.getClass().getSimpleName());}
            String address=null;
            try {address=selectAddress();}
            catch(InterruptedException e){throw e;}
            catch(Exception e){System.err.println("LAN browser address needs attention: "+e.getClass().getSimpleName());}
            Integer location=DatabaseConfig.load().locationId();
            if(location==null||location<=0)return;
            String lanHost="store-"+location+"-lan.deckers.gy";
            Files.createDirectories(ROOT);
            protectDirectory();
            writeResource("SmartStock.ps1");writeResource("setup.ps1");
            var bootstrap=new JsonObject();bootstrap.addProperty("java",Path.of(System.getProperty("java.home"),"bin","java.exe").toString());
            bootstrap.addProperty("jar",jar.toString());bootstrap.addProperty("environment",EnvironmentProfile.active().id());
            bootstrap.addProperty("lanAddress",address);bootstrap.addProperty("lanHost",lanHost);
            bootstrap.addProperty("storeKeyRouting",storeKeyRouting);
            boolean legacyStorefront=StorefrontConfig.hasExplicitSettings();
            bootstrap.addProperty("storefrontRouting",legacyStorefront);
            bootstrap.addProperty("enrollStorefront",!legacyStorefront);
            Files.writeString(ROOT.resolve("bootstrap.json"),JSON.toJson(bootstrap),StandardCharsets.UTF_8);
            Process process=new ProcessBuilder("powershell.exe","-NoProfile","-NonInteractive","-ExecutionPolicy","Bypass",
                "-File",ROOT.resolve("setup.ps1").toString()).redirectErrorStream(true)
                .redirectOutput(ROOT.resolve("last-run.log").toFile()).start();
            provisioningProcess=process;
            if(!process.waitFor(8,TimeUnit.MINUTES)){process.destroyForcibly();throw new IllegalStateException("Network setup timed out.");}
            if(process.exitValue()!=0)throw new IllegalStateException("Network setup needs attention; see the server network setup log.");
            provisioningProcess=null;
            SecureCredentialStore.invalidate(StorefrontConfig.managedCredential());
            refreshed.run();
            setupFailed=false;
            boolean live=address!=null&&verifyBrowser(lanHost);
            if(live)retireLegacyRenewal(address);
            Files.writeString(ROOT.resolve("status.txt"),(live?"Browser HTTPS verified at ":"Certificate prepared; browser HTTPS verification pending at ")+java.time.Instant.now());
        }catch(InterruptedException e){Process p=provisioningProcess;if(p!=null)p.destroyForcibly();Thread.currentThread().interrupt();}
        catch(Exception e){
            setupFailed=true;
            // A failed cloud operation cannot interrupt local sales or change server role.
            System.err.println("Store network provisioning will retry: "+e.getClass().getSimpleName());
        }finally{
            provisioningProcess=null;
            SecureCredentialStore.invalidate(StoreKeyPeer.relayCredentialName());
            for(var peer:StorePeer.values())SecureCredentialStore.invalidate(peer.credential());
        }
    }
    static void controlConnector(String id,boolean restart)throws Exception{
        Path jar=Path.of(StoreNetworkProvisioning.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if(!WebTunnelControl.managed(id)||!Files.isRegularFile(jar)||EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION)
            throw new WebTunnelControl.TunnelException("Use the installed production server to manage this connector.");
        resumeConnector(jar,WebTunnelControl.task(id),WebTunnelControl.directory(id).getFileName().toString(),restart);
    }
    private static void resumeConnector(Path jar,String name,String tokenFile)throws Exception {
        resumeConnector(jar,name,tokenFile,false);
    }
    private static void resumeConnector(Path jar,String name,String tokenFile,boolean restart)throws Exception {
        if(!Files.isRegularFile(ROOT.resolve(tokenFile)))return;
        Path executable=jar.getParent().resolve("dependency/cloudflared/windows-amd64/cloudflared.exe");
        String script="""
            $ErrorActionPreference='Stop'
            $task=Get-ScheduledTask -TaskName $env:SMARTSTOCK_CONNECTOR_TASK -ErrorAction SilentlyContinue
            if(!$task){exit 3}
            if($task.State -eq 'Running' -and $env:SMARTSTOCK_CONNECTOR_RESTART -ne 'true'){exit 0}
            $expected='tunnel --no-autoupdate run --token-file '+[char]34+$env:SMARTSTOCK_CONNECTOR_TOKEN_FILE+[char]34
            if($task.Actions.Count -ne 1 -or $task.Actions[0].Execute -ne $env:SMARTSTOCK_CONNECTOR_EXE -or $task.Actions[0].Arguments -cne $expected){exit 2}
            if((Get-FileHash -LiteralPath $env:SMARTSTOCK_CONNECTOR_EXE -Algorithm SHA256).Hash.ToLowerInvariant() -ne 'c29eee2b121f5436a642eed69fd9767da7e7b8c510fa50aaa130337f931357b5'){exit 2}
            if($task.State -eq 'Running'){Stop-ScheduledTask -InputObject $task}
            Start-ScheduledTask -InputObject $task
            """;
        var builder=new ProcessBuilder("powershell.exe","-NoProfile","-NonInteractive","-Command",script)
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("SMARTSTOCK_CONNECTOR_EXE",executable.toString());
        builder.environment().put("SMARTSTOCK_CONNECTOR_TOKEN_FILE",ROOT.resolve(tokenFile).toString());
        builder.environment().put("SMARTSTOCK_CONNECTOR_TASK",name);
        builder.environment().put("SMARTSTOCK_CONNECTOR_RESTART",Boolean.toString(restart));
        Process process=builder.start();
        try {
            if(!process.waitFor(10,TimeUnit.SECONDS))throw new WebTunnelControl.TunnelException("Managed connector command timed out.");
            switch(process.exitValue()){
                case 0 -> {}
                case 2 -> throw new WebTunnelControl.TunnelException("Connector task or executable failed verification. Check the installation.");
                case 3 -> throw new WebTunnelControl.TunnelException("Connector task is missing. Check automatic network setup.");
                default -> throw new WebTunnelControl.TunnelException("Cannot run the connector task. Check the server account permissions.");
            }
        } finally {if(process.isAlive())process.destroyForcibly();}
    }
    private static boolean verifyBrowser(String host){
        try {
            var request=HttpRequest.newBuilder(URI.create("https://"+host+":8444/mobile-management/")).timeout(Duration.ofSeconds(10)).GET().build();
            return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build()
                .send(request,HttpResponse.BodyHandlers.discarding()).statusCode()==200;
        }catch(InterruptedException e){Thread.currentThread().interrupt();return false;}catch(Exception e){return false;}
    }
    private static void retireLegacyRenewal(String address)throws Exception{
        String script="$t=Get-ScheduledTask -TaskName SmartStockLanCertificateRenewal -ErrorAction SilentlyContinue;"
            +"$needle=[string][char]34+$env:SMARTSTOCK_LEGACY_RENEWAL+[char]34;"
            +"if($t -and $t.State -ne 'Disabled' -and $t.Actions.Count -eq 1 -and (Split-Path $t.Actions[0].Execute -Leaf) -eq 'powershell.exe' "
            +"-and $t.Actions[0].Arguments.IndexOf($needle,[StringComparison]::OrdinalIgnoreCase) -ge 0 "
            +"-and $t.Actions[0].Arguments.Contains('-ServerAddress '+$env:SMARTSTOCK_SELECTED_LAN)){"
            +"$ErrorActionPreference='Stop';Disable-ScheduledTask -TaskName SmartStockLanCertificateRenewal | Out-Null;Stop-ScheduledTask -TaskName SmartStockLanCertificateRenewal}";
        var builder=new ProcessBuilder("powershell.exe","-NoProfile","-NonInteractive","-Command",script)
            .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("SMARTSTOCK_SELECTED_LAN",address);
        builder.environment().put("SMARTSTOCK_LEGACY_RENEWAL",ROOT.getParent().resolve("acme/renew-lan-public-certificate.ps1").toString());
        Process process=builder.start();
        if(!process.waitFor(10,TimeUnit.SECONDS)){process.destroyForcibly();throw new IllegalStateException("Legacy renewal migration timed out.");}
        if(process.exitValue()!=0)throw new IllegalStateException("Could not migrate the previous certificate renewal task.");
    }
    private static void writeResource(String name)throws Exception{
        try(var in=StoreNetworkProvisioning.class.getResourceAsStream("/server-network/"+name)){
            if(in==null)throw new IllegalStateException("Missing packaged network setup resource.");
            Files.copy(in,ROOT.resolve(name),StandardCopyOption.REPLACE_EXISTING);
        }
    }
    private static void protectDirectory()throws Exception{
        String user=System.getenv("USERDOMAIN")+"\\"+System.getenv("USERNAME");
        Process p=new ProcessBuilder("icacls.exe",ROOT.toString(),"/inheritance:r","/grant:r",user+":(OI)(CI)F","*S-1-5-18:(OI)(CI)F")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if(!p.waitFor(10,TimeUnit.SECONDS)){p.destroyForcibly();throw new IllegalStateException("Network directory protection timed out.");}
        if(p.exitValue()!=0)throw new IllegalStateException("Cannot protect the network setup directory.");
    }
    public record NetworkChoice(String address,String label,String adapter){@Override public String toString(){return label;}}
    public static List<NetworkChoice> networkChoices()throws Exception{
        List<NetworkChoice> choices=new ArrayList<>();
        for(var iface:Collections.list(NetworkInterface.getNetworkInterfaces())){
            if(!iface.isUp()||iface.isLoopback()||iface.isVirtual())continue;
            byte[] hardware=iface.getHardwareAddress();
            if(hardware==null||hardware.length==0)continue;
            String adapter=HexFormat.of().formatHex(hardware);
            for(var address:Collections.list(iface.getInetAddresses()))
                if(address instanceof Inet4Address&&address.isSiteLocalAddress())choices.add(new NetworkChoice(address.getHostAddress(),iface.getDisplayName()+" · "+address.getHostAddress(),adapter));
        }
        return List.copyOf(choices);
    }
    public static String savedAddress()throws Exception{
        var properties=networkSettings();
        String selected=properties.getProperty("lan.address", "").trim();
        var choices=networkChoices();
        if(choices.isEmpty())return "";
        try{return selectAddress(choices,selected,properties.getProperty("lan.adapter",""));}
        catch(IllegalStateException e){return "";}
    }
    public static void saveAddress(String address)throws Exception{
        var choice=networkChoices().stream().filter(c->c.address().equals(address)).findFirst()
            .orElseThrow(()->new IllegalArgumentException("Choose an address currently assigned to this server."));
        Properties properties=networkSettings();Path settings=ROOT.resolve("network.properties");
        if(address.equals(properties.getProperty("lan.address"))&&choice.adapter().equals(properties.getProperty("lan.adapter")))return;
        Files.createDirectories(ROOT);protectDirectory();
        properties.setProperty("lan.address",address);
        properties.setProperty("lan.adapter",choice.adapter());
        Path pending=Files.createTempFile(ROOT,"network-",".properties");
        try{
            try(var out=Files.newOutputStream(pending)){properties.store(out,"Selected store network");}
            Files.move(pending,settings,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(pending);}
    }
    private static Properties networkSettings()throws Exception{
        var properties=new Properties();Path settings=ROOT.resolve("network.properties");
        if(Files.isRegularFile(settings))try(var in=Files.newInputStream(settings)){properties.load(in);}
        return properties;
    }
    static String selectAddress()throws Exception{
        Properties properties=networkSettings();
        String address=selectAddress(networkChoices(),properties.getProperty("lan.address","").trim(),properties.getProperty("lan.adapter",""));
        saveAddress(address);
        return address;
    }
    static String selectAddress(List<NetworkChoice> choices,String preferred,String adapter){
        var candidates=choices.stream().filter(choice->adapter.isBlank()||adapter.equals(choice.adapter())).toList();
        for(var candidate:candidates)if(candidate.address().equals(preferred))return preferred;
        if(candidates.size()==1&&(preferred.isBlank()||!adapter.isBlank()))return candidates.get(0).address();
        throw new IllegalStateException("Choose the store network address in Server Setup.");
    }
    static String canonical(String path,String time,String nonce,String body)throws Exception{
        return "POST\n"+path+"\n"+time+"\n"+nonce+"\n"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
    }
    public static JsonObject call(String path,JsonObject fields)throws Exception{
        if(!Set.of("/v1/provision","/v1/dns/present","/v1/dns/cleanup").contains(path))throw new IllegalArgumentException("Unknown network provisioning operation.");
        fields.addProperty("managedRouting",true);
        if(path.equals("/v1/provision")){
            try(var c=data.DB.getConnection();var statement=c.prepareStatement("SELECT name FROM locations WHERE location_id=?")){
                Integer location=DatabaseConfig.load().locationId();
                if(location!=null){
                    statement.setInt(1,location);
                    try(var rows=statement.executeQuery()){if(rows.next())fields.addProperty("storeName",rows.getString(1));}
                }
            }catch(java.sql.SQLException ignored){/* Network provisioning can continue while store labels are unavailable. */}
        }
        HttpResponse<String> response=signedCall(path,fields,Duration.ofSeconds(90));
        if(response.statusCode()!=200)throw new IllegalStateException("Network provisioning returned HTTP "+response.statusCode()+".");
        if(response.body().length()>32768)throw new IllegalStateException("Invalid network provisioning response.");
        JsonObject result=JsonParser.parseString(response.body()).getAsJsonObject();
        if(path.equals("/v1/provision")){
            for(String kind:List.of("lan","web","admin")){
                String field=kind.equals("web")?"websiteHost":kind+"Host";
                String expected="store-"+fields.get("locationId").getAsInt()+"-"+kind+".deckers.gy";
                if(!result.has(field)||!expected.equals(result.get(field).getAsString()))throw new IllegalStateException("Unexpected assigned store hostname.");
            }
            if(result.has("storefrontHost")&&!result.get("storefrontHost").getAsString().equals("store-"+
                fields.get("locationId").getAsInt()+"-shop.deckers.gy"))throw new IllegalStateException("Unexpected assigned storefront hostname.");
            var storefrontSettings=result.remove("storefrontSettings");
            if(storefrontSettings!=null){
                if(!fields.has("enrollStorefront")||!fields.get("enrollStorefront").getAsBoolean()||StorefrontConfig.hasExplicitSettings())
                    throw new IllegalStateException("Unexpected managed storefront enrollment.");
                StorefrontConfig.saveManaged(storefrontSettings.getAsJsonObject(),fields.get("serverInstanceId").getAsString());
            }
            var relayKey=result.remove("storeKeyRelayKey");
            if(relayKey!=null){
                String value=relayKey.getAsString();
                if(!value.matches("[0-9a-f]{64}")||!fields.has("storeKeyRouting")||!fields.get("storeKeyRouting").getAsBoolean())
                    throw new IllegalStateException("Invalid Store Keys relay credential.");
                SecureCredentialStore.write(StoreKeyPeer.relayCredentialName(),value);
            }
            var peerKeys=result.remove("storePeerKeys");
            if(peerKeys!=null){
                if(!fields.has("storePeerRouting")||!fields.get("storePeerRouting").getAsBoolean())
                    throw new IllegalStateException("Unexpected managed peer routing credentials.");
                var credentials=peerKeys.getAsJsonObject();
                for(var peer:StorePeer.values()){
                    if(peer==StorePeer.CUSTOM_ORDERS&&!credentials.has(peer.name))continue;
                    String value=credentials.get(peer.name).getAsString();
                    if(!value.matches("[0-9a-f]{64}"))throw new IllegalStateException("Invalid managed peer routing credential.");
                    SecureCredentialStore.write(peer.credential(),value);
                }
            }
        }
        return result;
    }

    static HttpResponse<String> relayStoreKeys(int target,JsonObject request)throws Exception{
        return relay(STORE_KEYS_RELAY,target,request,Duration.ofSeconds(16));
    }
    static String managedPeerKey(StorePeer peer){
        return EnvironmentProfile.active()==EnvironmentProfile.PRODUCTION?SecureCredentialStore.read(peer.credential()):null;
    }
    static HttpResponse<String> relay(StorePeer peer,int target,JsonObject request)throws Exception{
        return relay("/v1/"+peer.name+"/relay",target,request,Duration.ofSeconds(25));
    }
    private static HttpResponse<String> relay(String path,int target,JsonObject request,Duration timeout)throws Exception{
        var body=new JsonObject();
        body.addProperty("targetLocationId",target);
        body.addProperty("request",request.toString());
        return signedCall(path,body,timeout);
    }

    private static HttpResponse<String> signedCall(String path,JsonObject fields,Duration timeout)throws Exception{
        DatabaseConfig config=DatabaseConfig.load();
        if(EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION)throw new IllegalStateException("Production network provisioning requires the production profile.");
        if(config.mode()!=DatabaseMode.SERVER||config.locationId()==null)throw new IllegalStateException("An assigned store server is required.");
        String instance=CloudServerRegistryService.currentInstanceId();
        if(instance==null)throw new IllegalStateException("The store server must be registered first.");
        fields.addProperty("locationId",config.locationId());fields.addProperty("serverInstanceId",instance);
        String password=SecureCredentialStore.read("lan-api-keystore-password");
        if(password==null)throw new IllegalStateException("An existing server identity is required.");
        KeyStore store=KeyStore.getInstance("PKCS12");
        char[] chars=password.toCharArray();
        try {
            try(var in=Files.newInputStream(ROOT.getParent().resolve("lan-api.p12"))){store.load(in,chars);}
            var certificate=store.getCertificate("smartstock-lan");
            String body=JSON.toJson(fields),time=Long.toString(System.currentTimeMillis()),nonce=UUID.randomUUID().toString();
            Signature signer=Signature.getInstance("SHA256withRSA");
            signer.initSign((PrivateKey)store.getKey("smartstock-lan",chars));
            signer.update(canonical(path,time,nonce,body).getBytes(StandardCharsets.UTF_8));
            HttpRequest request=HttpRequest.newBuilder(URI.create(ORIGIN+path)).timeout(timeout)
                .header("Content-Type","application/json").header("X-SmartStock-Time",time).header("X-SmartStock-Nonce",nonce)
                .header("X-SmartStock-Certificate",Base64.getEncoder().encodeToString(certificate.getEncoded()))
                .header("X-SmartStock-Signature",Base64.getEncoder().encodeToString(signer.sign()))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER)
                .build().send(request,HttpResponse.BodyHandlers.ofString());
        }finally{Arrays.fill(chars,'\0');}
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=1)throw new IllegalArgumentException("Expected a provisioning operation.");
        byte[] input=System.in.readNBytes(16385);
        if(input.length>16384)throw new IllegalArgumentException("Request too large.");
        JsonObject fields=JsonParser.parseString(new String(input,StandardCharsets.UTF_8)).getAsJsonObject();
        System.out.println(JSON.toJson(call(args[0],fields)));
    }
}

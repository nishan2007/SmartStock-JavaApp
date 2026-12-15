package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;

/** Server-only approved-device administration. */
final class LanDeviceAdminService{
    private static final Gson GSON=new Gson();private LanDeviceAdminService(){}
    static Map<String,Object>list(Connection c,int userId)throws Exception{require(c,userId);return map("devices",DeviceManagementService.getAllDevices(c),"lanSupport",LanSupportService.status(c));}
    static Map<String,Object>sessions(Connection c,JsonObject b,int userId)throws Exception{require(c,userId);return map("sessions",DeviceManagementService.getDeviceSessionHistory(c,required(b,"deviceId"),25));}
    static Map<String,Object>support(Connection c,JsonObject b,int userId,java.util.UUID currentDevice)throws Exception{
        require(c,userId);
        try {
            switch (required(b,"action")) {
                case "LAN_SUPPORT_OPERATOR" -> LanSupportService.registerOperator(c,currentDevice,required(b,"publicKey"));
                case "LAN_SUPPORT_CLEAR_OPERATOR" -> LanSupportService.clearOperator(c,java.util.UUID.fromString(required(b,"deviceId")));
                case "LAN_SUPPORT_ASSIGN" -> {
                    String operator=text(b,"maintenanceDeviceId");
                    LanSupportService.assign(c,java.util.UUID.fromString(required(b,"deviceId")),
                            operator.isBlank()?null:java.util.UUID.fromString(operator));
                }
                default -> throw rule(400,"VALIDATION_ERROR","LAN support action is invalid.");
            }
        } catch (IllegalArgumentException ex) {
            throw rule(400,"VALIDATION_ERROR","LAN support device ID is invalid.");
        }
        return map("updated",true);
    }
    static Map<String,Object>update(Connection c,JsonObject b,int userId)throws Exception{require(c,userId);String action=required(b,"action"),id=required(b,"deviceId");
        switch(action){
            case "ACCESS"->{DeviceManagementService.updateDeviceApproval(c,id,userId,
                    bool(b,"approved"),bool(b,"persistentLoginAllowed"),
                    bool(b,"autoLogoutEnabled"),autoLogoutMinutes(b),
                    bool(b,"allowSales"),bool(b,"allowOrders"),text(b,"notes"),
                    b.has("autoLaunchEnabled") && !b.get("autoLaunchEnabled").isJsonNull() ? bool(b,"autoLaunchEnabled") : null);
                if(b.has("allowStudio")&&!b.get("allowStudio").isJsonNull()) {
                    boolean studio=bool(b,"allowStudio");
                    try(var p=c.prepareStatement("UPDATE devices SET allow_studio=? WHERE device_id=?::uuid")){p.setBoolean(1,studio);p.setString(2,id);p.executeUpdate();}
                    if(!studio)try(var p=c.prepareStatement("UPDATE lan_api_sessions SET revoked_at=now() WHERE device_id=?::uuid AND client_application='smartstudio' AND revoked_at IS NULL")){p.setString(1,id);p.executeUpdate();}
                    SyncOutboxService.recordEvent(c,"DEVICE_STUDIO_ACCESS_UPDATED",Map.of("device_id",id,"allow_studio",studio));
                }
            }
            case "BLOCK"->{DeviceManagementService.blockDevice(c,id,userId,text(b,"notes"));DeviceCredentialService.revokeCredential(c,id,userId);LanSupportService.revokeDevice(c,java.util.UUID.fromString(id));}
            case "NAME"->DeviceManagementService.updateDeviceFriendlyName(c,id,required(b,"deviceName"));
            case "RECEIPT_CODE"->DeviceManagementService.updateDeviceReceiptCode(c,id,required(b,"receiptCode"));
            case "ROTATE"->DeviceCredentialService.requestRotation(c,id,userId);
            default->throw rule(400,"VALIDATION_ERROR","Device action is invalid.");}
        return map("updated",true);
    }
    static Map<String,Object>security(Connection c,int userId)throws Exception{require(c,userId);SecurityStatusService.Report r=SecurityStatusService.inspect(c);
        return map("healthy",r.healthy(),"tls",r.tls(),"credentialStore",r.credentialStore(),"pendingCredentials",r.pendingCredentials(),
                "issuedCredentials",r.issuedCredentials(),"claimedCredentials",r.claimedCredentials(),"blockedDevices",r.blockedDevices(),
                "broadAuthenticatedPolicies",r.broadAuthenticatedPolicies(),"exposedTablesWithoutRls",r.exposedTablesWithoutRls(),
                "publicSecurityDefiners",r.publicSecurityDefiners(),"latestAuditEpochMillis",r.latestAudit()==null?0:r.latestAudit().toEpochMilli(),
                "latestBackupEpochMillis",r.latestBackup()==null?0:r.latestBackup().toEpochMilli(),"pairingPhrase",r.pairingPhrase(),
                "lanCertificateFingerprint",r.lanCertificateFingerprint(),"warnings",r.warnings());}
    private static void require(Connection c,int userId)throws Exception{try(PreparedStatement ps=c.prepareStatement("SELECT 1 FROM users u JOIN role_permissions rp ON rp.role_id=u.role_id JOIN permissions p ON p.permission_id=rp.permission_id WHERE u.user_id=? AND UPPER(p.permission_key)='DEVICE_MANAGEMENT' LIMIT 1")){ps.setInt(1,userId);try(ResultSet rs=ps.executeQuery()){if(rs.next())return;}}throw rule(403,"PERMISSION_DENIED","You do not have permission to manage devices.");}
    private static String required(JsonObject b,String k)throws RuleViolation{String v=text(b,k);if(v.isBlank())throw rule(400,"VALIDATION_ERROR",k+" is required.");return v;}
    private static String text(JsonObject b,String k){return b.has(k)&&!b.get(k).isJsonNull()?b.get(k).getAsString().trim():"";}
    private static boolean bool(JsonObject b,String k){return b.has(k)&&b.get(k).getAsBoolean();}
    private static int autoLogoutMinutes(JsonObject b)throws RuleViolation{
        String value=text(b,"autoLogoutMinutes");
        if(!value.matches("\\d+"))throw rule(400,"VALIDATION_ERROR","autoLogoutMinutes must be a whole number.");
        try{
            int minutes=Integer.parseInt(value);
            if(minutes<1||minutes>480)throw rule(400,"VALIDATION_ERROR","Automatic logout must be between 1 and 480 minutes.");
            return minutes;
        }catch(NumberFormatException ex){throw rule(400,"VALIDATION_ERROR","Automatic logout must be between 1 and 480 minutes.");}}
    private static Map<String,Object>map(Object...v){Map<String,Object>m=new LinkedHashMap<>();for(int i=0;i<v.length;i+=2)m.put((String)v[i],v[i+1]);return m;}
    private static RuleViolation rule(int s,String c,String m){return new RuleViolation(s,c,m);}
    static final class RuleViolation extends Exception{private final int status;private final String code;private final String safeMessage;RuleViolation(int s,String c,String m){super(m);status=s;code=c;safeMessage=m;}int status(){return status;}String code(){return code;}String safeMessage(){return safeMessage;}}
}

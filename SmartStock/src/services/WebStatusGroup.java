package services;

/** Stable display order shared by the store console and Deckers workspace. */
public enum WebStatusGroup {
    DECKERS("Deckers Web App","employee","scheduler","mobile","managedStaff","managedNetworkTunnel","registration","schedulerTunnel"),
    WEBSITE("Customer Website","website","managedStorefrontTunnel","websiteTunnel"),
    PICS("PICS Web App","pics","picsUploads"),
    INFRASTRUCTURE("Store Infrastructure","lan","downloads","downloadAuth","networkSetup");

    public final String heading;
    private final java.util.List<String> services;
    WebStatusGroup(String heading,String... ids){
        this.heading=heading;
        this.services=java.util.List.of(ids);
    }
    public static WebStatusGroup forService(String id){
        for(var group:values())if(group.services.contains(id))return group;
        return INFRASTRUCTURE;
    }
    static int position(String id){
        int index=forService(id).services.indexOf(id);
        return index<0?Integer.MAX_VALUE:index;
    }
}

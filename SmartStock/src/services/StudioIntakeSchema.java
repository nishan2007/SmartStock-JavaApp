package services;

import java.sql.*;

/** Installed on store servers by the same provisioning hook as customer_auth. */
final class StudioIntakeSchema {
    private StudioIntakeSchema(){}
    static void ensure(Connection c)throws SQLException{
        try(var p=c.prepareStatement("SELECT to_regclass('studio_intake.events')");var r=p.executeQuery()){
            if(r.next()&&r.getObject(1)!=null)return;
        }
        if(!c.getAutoCommit())throw new SQLException("Install the document queue on a dedicated connection.");
        c.setAutoCommit(false);
        try{
            try(var statement=c.createStatement()){statement.execute("SELECT pg_advisory_xact_lock(734891233)");}
            SqlScriptRunner.runResource(c,"database/studio-intake/001_schema.sql");
            c.commit();
        }catch(Exception error){
            c.rollback();throw new SQLException("Document queue installation failed.",error);
        }finally{c.setAutoCommit(true);}
    }
}

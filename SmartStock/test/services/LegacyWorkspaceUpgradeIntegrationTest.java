package services;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises a previous local contract only in an empty disposable database. */
@EnabledIfSystemProperty(named = "smartstock.test.legacyWorkspaceJdbc",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/smartstock_legacy_workspace_test_[a-z0-9]+")
class LegacyWorkspaceUpgradeIntegrationTest {
    @Test
    void startupCompletesTheUpgradeBeforeLanAndRejectsUnrecordedChanges() throws Exception {
        try (var c = DriverManager.getConnection(System.getProperty("smartstock.test.legacyWorkspaceJdbc"),
                "permission_test", ""); var statement = c.createStatement()) {
            try (var rows = statement.executeQuery("SELECT count(*) FROM pg_tables WHERE schemaname='public'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1), "The fixture must be an empty test database");
            }
            SchemaContractService.installLocalBaseline(c);
            // Reproduce a pre-employee-web, pre-Studio store and its recorded catalog.
            statement.execute("""
                    DROP TABLE employee_web_sessions, employee_web_devices, employee_web_auth_attempts,
                        employee_web_runtime, employee_web_grants, product_image_coverage,
                        studio_badge_print_records, studio_template_submissions,
                        studio_template_submission_sessions, studio_template_submission_links;
                    DELETE FROM role_mobile_permissions WHERE permission_key IN ('ACCESS_EMPLOYEE_WEB','VIEW_ALL_EMPLOYEE_WEB');
                    DELETE FROM mobile_permissions WHERE permission_key IN ('ACCESS_EMPLOYEE_WEB','VIEW_ALL_EMPLOYEE_WEB');
                    ALTER TABLE scheduler_web_runtime DROP COLUMN last_notified_origin, DROP COLUMN last_notified_recipient;
                    ALTER TABLE company_customization DROP COLUMN require_cost_price_on_new_item,
                        DROP COLUMN round_custom_orders_to_nearest_twenty, DROP COLUMN round_sales_to_nearest_twenty;
                    """);
            try (var p = c.prepareStatement("""
                    UPDATE smartstock_schema_metadata SET catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL'
                    """)) {
                p.setString(1, SchemaContractService.catalogFingerprint(c, List.of("public")));
                assertEquals(1, p.executeUpdate());
            }
            SchemaContractService.requireLocalReady(c);
            assertTrue(SchemaContractService.validateLocal(c).ready());
            // Resolve the same relations and columns used by authenticated handlers.
            statement.execute("""
                    SELECT remember_device,auth_assurance FROM employee_web_sessions LIMIT 0;
                    SELECT product_id,image_reference FROM product_image_coverage LIMIT 0;
                    SELECT record_id FROM studio_badge_print_records LIMIT 0;
                    SELECT submission_id FROM studio_template_submissions LIMIT 0;
                    SELECT last_notified_origin,last_notified_recipient FROM scheduler_web_runtime LIMIT 0;
                    SELECT require_cost_price_on_new_item,round_custom_orders_to_nearest_twenty,
                        round_sales_to_nearest_twenty FROM company_customization LIMIT 0;
                    """);
            try (var rows = statement.executeQuery("""
                    SELECT count(*) FROM role_mobile_permissions JOIN roles USING(role_id)
                    WHERE UPPER(role_name)='ADMIN' AND permission_key IN ('ACCESS_EMPLOYEE_WEB','VIEW_ALL_EMPLOYEE_WEB')
                    """)) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
            }
            String before = SchemaContractService.catalogFingerprint(c, List.of("public"));
            LanApiSchemaInstaller.ensureSchema(c);
            assertEquals(before, SchemaContractService.catalogFingerprint(c, List.of("public")));
            c.setAutoCommit(false);
            try {
                statement.execute("ALTER TABLE customer_accounts DROP COLUMN whatsapp_consent_phone");
                assertThrows(SQLException.class, () -> SchemaContractService.ensureWhatsAppSalesDocumentsUpgrade(c));
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
            assertTrue(SchemaContractService.validateLocal(c).ready());
        }
    }
}

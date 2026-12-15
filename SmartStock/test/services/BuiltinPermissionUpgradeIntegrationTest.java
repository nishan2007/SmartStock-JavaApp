package services;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class BuiltinPermissionUpgradeIntegrationTest {
    @Test
    void existingStoreMissingManualEntryPermissionRepairsAndStarts() throws Exception {
        String url = System.getProperty("smartstock.permission.test.jdbc", "");
        assumeTrue(!url.isBlank()); // A dedicated disposable database only.
        try (var connection = DriverManager.getConnection(url, "permission_test", "")) {
            SchemaContractService.installLocalBaseline(connection);
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("""
                        DELETE FROM role_permissions WHERE permission_id IN (
                            SELECT permission_id FROM permissions WHERE permission_key IN
                            ('MANUAL_CUSTOM_ORDER_ENTRY','PROCESS_TEMPLATE_SUBMISSIONS','RESET_TEMPLATE_QUEUE_CODE'));
                        DELETE FROM permissions WHERE permission_key IN
                            ('MANUAL_CUSTOM_ORDER_ENTRY','PROCESS_TEMPLATE_SUBMISSIONS','RESET_TEMPLATE_QUEUE_CODE');
                        """);
            }
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("""
                        DELETE FROM role_permissions WHERE permission_id IN (
                            SELECT permission_id FROM permissions
                            WHERE permission_key IN ('VIEW_SALES_TASKS', 'SALES_TASK_PAYMENT', 'SALES_TASK_REFUND',
                                'SALES_TASK_COLLECT', 'OVERSEAS_ORDERS_ISSUE', 'OVERSEAS_ORDERS_REFUND'));
                        DELETE FROM permissions WHERE permission_key IN (
                            'VIEW_SALES_TASKS', 'SALES_TASK_PAYMENT', 'SALES_TASK_REFUND', 'SALES_TASK_COLLECT',
                            'OVERSEAS_ORDERS_ISSUE', 'OVERSEAS_ORDERS_REFUND');
                        UPDATE permissions SET permission_group = 'Orders' WHERE permission_key LIKE 'OVERSEAS_ORDERS_%';
                        INSERT INTO roles (role_id, role_name) VALUES (971, 'TASK INTAKE TEST'), (972, 'LEGACY CASHIER TEST');
                        INSERT INTO role_permissions(role_id, permission_id)
                        SELECT 971, permission_id FROM permissions WHERE permission_key = 'MANAGE_SALES_TASKS'
                        UNION ALL
                        SELECT 972, permission_id FROM permissions WHERE permission_key IN
                            ('MANAGE_SALES_TASKS', 'MAKE_SALE', 'OVERSEAS_ORDERS_QUOTE');
                        """);
            }
            SchemaContractService.requireLocalReady(connection);
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                    SELECT COUNT(*) FROM permissions p JOIN role_permissions rp USING(permission_id)
                    JOIN roles r USING(role_id)
                    WHERE p.permission_key='MANUAL_CUSTOM_ORDER_ENTRY' AND UPPER(r.role_name)='ADMIN'
                    """)) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            assertEquals(5, permissionCount(connection, 1, "Sales Tasks"));
            assertEquals(8, permissionCount(connection, 1, "Overseas Orders"));
            assertEquals(2, permissionCount(connection, 971, "Sales Tasks"));
            assertEquals(4, permissionCount(connection, 972, "Sales Tasks"));
            assertEquals(3, permissionCount(connection, 972, "Overseas Orders"));
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                    SELECT COUNT(*) FILTER (WHERE UPPER(r.role_name) = 'ADMIN'),
                           COUNT(*) FILTER (WHERE r.role_id IN (971, 972))
                    FROM permissions p JOIN role_permissions rp USING(permission_id)
                    JOIN roles r USING(role_id)
                    WHERE p.permission_key IN ('PROCESS_TEMPLATE_SUBMISSIONS','RESET_TEMPLATE_QUEUE_CODE')
                    """)) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
                assertEquals(0, rows.getInt(2));
            }
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("""
                        DELETE FROM role_permissions WHERE role_id=972 AND permission_id IN (
                            SELECT permission_id FROM permissions WHERE permission_key='SALES_TASK_PAYMENT')
                        """);
            }
            SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261201120000_order_workflow_permissions.sql");
            assertEquals(3, permissionCount(connection, 972, "Sales Tasks"));
            assertTrue(SchemaContractService.validateLocal(connection).ready());
            SchemaContractService.requireLocalReady(connection);
        }
    }

    private static int permissionCount(java.sql.Connection connection, int role, String category) throws Exception {
        try (var query = connection.prepareStatement("""
                SELECT COUNT(*) FROM role_permissions JOIN permissions USING(permission_id)
                WHERE role_id=? AND permission_group=?
                """)) {
            query.setInt(1, role);
            query.setString(2, category);
            try (var count = query.executeQuery()) {
                count.next();
                return count.getInt(1);
            }
        }
    }
}

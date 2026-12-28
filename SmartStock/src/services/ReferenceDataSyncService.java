package services;

import managers.SessionManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Canonical recovery-table manifest and local tombstone writer.
 *
 * <p>Pre-v1 direct PostgreSQL-to-PostgreSQL copying and schema repair were
 * intentionally removed. Runtime cloud exchange is owned by the authenticated
 * HTTPS queue/mirror services, while the lists below define complete recovery
 * snapshot coverage.</p>
 */
public final class ReferenceDataSyncService {
    private static final List<String> TABLES = List.of(
            "roles",
            "permissions",
            "role_permissions",
            "mobile_permissions",
            "role_mobile_permissions",
            "company_info",
            "locations",
            "company_customization",
            "image_cloud_configuration",
            "image_assets",
            "image_asset_references",
            "users",
            "user_locations",
            "employee_registrations",
            "employee_registration_reviews",
            "employee_application_events",
            "employee_application_revisions",
            "employee_application_attachments",
            "employee_wallet_credentials",
            "time_clock_auto_close_settings",
            "employee_payroll_settings",
            "employee_schedule_shifts",
            "employee_schedule_holidays",
            "employee_schedule_assignments",
            "employee_time_clock",
            "employee_time_clock_adjustments",
            "employee_daily_pay_days",
            "devices",
            "register_transfers",
            "device_sessions",
            "categories",
            "item_types",
            "item_brands",
            "shelf_locations",
            "vendors",
            "product_tag_definitions", "product_groups",
            "products",
            "product_lifecycle_audit",
            "product_shelf_assignments",
            "product_barcodes", "product_tags",
            "inventory",
            "customer_accounts",
            "customer_phone_ownership",
            "customer_account_merges",
            "customer_credit_holds",
            "product_merges", "product_merge_applications", "product_stock_commands", "product_stock_command_results",
            "store_keys", "store_key_custody", "store_key_events",
            "cash_drawers",
            "cash_drawer_device_assignments",
            "change_basket_updates",
            "email_outbox",
            "email_outbox_events"
    );
    private static final List<String> CLOUD_PULL_ORDER = List.of(
            "roles",
            "permissions",
            "mobile_permissions",
            "role_permissions",
            "role_mobile_permissions",
            "company_info",
            "locations",
            "company_customization",
            "image_cloud_configuration",
            "image_assets",
            "image_asset_references",
            "customer_types",
            "users",
            "user_locations",
            "employee_registrations",
            "employee_registration_reviews",
            "employee_application_events",
            "employee_application_revisions",
            "employee_application_attachments",
            "employee_wallet_credentials",
            "time_clock_auto_close_settings",
            "employee_payroll_settings",
            "employee_schedule_shifts",
            "employee_schedule_holidays",
            "employee_schedule_assignments",
            "devices",
            "register_transfers",
            "device_sessions",
            "categories",
            "item_types",
            "item_brands",
            "shelf_locations",
            "vendors",
            "product_tag_definitions", "product_groups",
            "products",
            "product_lifecycle_audit",
            "product_shelf_assignments",
            "product_barcodes", "product_tags",
            "inventory",
            "customer_accounts",
            "customer_phone_ownership",
            "customer_account_merges",
            "customer_credit_holds",
            "product_merges", "product_merge_applications", "product_stock_commands", "product_stock_command_results",
            "store_keys", "store_key_custody", "store_key_events",
            "cash_drawers",
            "cash_drawer_device_assignments",
            "cash_drawer_sessions",
            "cash_drawer_handovers",
            "cash_drawer_count_events",
            "change_basket_updates",
            "receiving_batches",
            "stock_ledger_entries",
            "sales",
            "sales_tasks", "sales_task_payments", "sales_task_events", "sales_task_files",
            "phone_minutes_sales",
            "sale_items",
            "sale_returns",
            "sale_return_items",
            "sale_audit_log",
            "custom_order_items",
            "custom_order_item_barcodes",
            "custom_order_item_variants",
            "item_customer_rules", "item_customer_accounts", "item_customer_types",
            "custom_item_inventory", "custom_variant_inventory", "custom_inventory_legacy_migration",
            "custom_order_item_variant_barcodes",
            "custom_order_print_materials",
            "custom_order_print_size_presets",
            "custom_order_design_placements",
            "custom_orders",
            "overseas_orders", "overseas_order_lines", "overseas_order_images", "overseas_order_events", "overseas_order_requests", "overseas_cash_fund",
            "custom_order_held_carts",
            "custom_order_held_files",
            "custom_order_lines",
            "custom_order_spoils",
            "custom_order_spoil_photos",
            "publication_projects",
            "custom_order_design_documents",
            "custom_order_design_document_revisions",
            "custom_order_line_print_addons",
            "custom_order_payments",
            "custom_order_inventory_reservations",
            "custom_order_status_history",
            "custom_order_line_deliveries",
            "custom_order_line_production_history",
            "custom_order_line_returns",
            "custom_order_item_movements",
            "custom_order_audit_log",
            "quotations",
            "quotation_lines",
            "quotation_status_history",
            "quotation_audit_log",
            "invoices",
            "invoice_lines",
            "invoice_payments",
            "invoice_delivery_events",
            "invoice_delivery_lines",
            "invoice_status_history",
            "invoice_audit_log",
            "inventory_movements",
            "customer_account_transactions",
            "customer_charge_authorizations",
            "customer_account_payment_allocations",
            "phone_minutes_credit_uses",
            "phone_minutes_web_requests",
            "balance_sheet_bf_overrides",
            "balance_sheet_submissions",
            "balance_sheet_drawer_sessions",
            "balance_sheet_submission_revisions",
            "balance_sheet_workspaces", "balance_sheet_workspace_snapshots", "balance_sheet_workspace_events",
            "cheque_bank_deposits",
            "expenses",
            "other_income_entries",
            "employee_time_clock",
            "employee_time_clock_adjustments",
            "employee_daily_pay_days",
            "employee_payroll_bonuses",
            "payroll_payments",
            "bank_transactions",
            "held_carts",
            "held_cart_items",
            "store_transfers",
            "store_transfer_items",
            "maintenance_machines",
            "maintenance_parts",
            "maintenance_machine_parts",
            "maintenance_tickets",
            "email_outbox",
            "email_outbox_events"
    );
    private static final List<String> LOCAL_PUSH_ORDER = List.of(
            "roles",
            "permissions",
            "mobile_permissions",
            "role_permissions",
            "role_mobile_permissions",
            "company_info",
            "locations",
            "company_customization",
            "image_cloud_configuration",
            "image_assets",
            "image_asset_references",
            "users",
            "user_locations",
            "employee_registrations",
            "employee_registration_reviews",
            "employee_application_events",
            "employee_application_revisions",
            "employee_application_attachments",
            "employee_wallet_credentials",
            "time_clock_auto_close_settings",
            "employee_payroll_settings",
            "employee_schedule_shifts",
            "employee_schedule_holidays",
            "employee_schedule_assignments",
            "device_sessions",
            "store_keys", "store_key_custody", "store_key_events",
            "cash_drawers",
            "cash_drawer_device_assignments",
            "customer_accounts",
            "customer_phone_ownership",
            "customer_account_merges",
            "customer_credit_holds",
            "product_merges", "product_merge_applications", "product_stock_commands", "product_stock_command_results",
            "cash_drawer_sessions",
            "cash_drawer_handovers",
            "cash_drawer_count_events",
            "change_basket_updates",
            "categories",
            "item_types",
            "item_brands",
            "shelf_locations",
            "product_tag_definitions", "product_groups",
            "products",
            "product_lifecycle_audit",
            "product_shelf_assignments",
            "product_barcodes", "product_tags",
            "receiving_batches",
            "stock_ledger_entries",
            "sales",
            "sales_tasks", "sales_task_payments", "sales_task_events", "sales_task_files",
            "phone_minutes_sales",
            "sale_items",
            "sale_returns",
            "sale_return_items",
            "sale_audit_log",
            "inventory",
            "custom_order_items",
            "custom_order_item_barcodes",
            "custom_order_item_variants",
            "item_customer_rules", "item_customer_accounts", "item_customer_types",
            "custom_item_inventory", "custom_variant_inventory", "custom_inventory_legacy_migration",
            "custom_order_item_variant_barcodes",
            "custom_order_print_materials",
            "custom_order_print_size_presets",
            "custom_order_design_placements",
            "custom_orders",
            "overseas_orders", "overseas_order_lines", "overseas_order_images", "overseas_order_events", "overseas_order_requests", "overseas_cash_fund",
            "custom_order_held_carts",
            "custom_order_held_files",
            "custom_order_lines",
            "custom_order_spoils",
            "custom_order_spoil_photos",
            "publication_projects",
            "custom_order_design_documents",
            "custom_order_design_document_revisions",
            "custom_order_line_print_addons",
            "custom_order_payments",
            "custom_order_inventory_reservations",
            "custom_order_status_history",
            "custom_order_line_deliveries",
            "custom_order_line_production_history",
            "custom_order_line_returns",
            "custom_order_item_movements",
            "custom_order_audit_log",
            "quotations",
            "quotation_lines",
            "quotation_status_history",
            "quotation_audit_log",
            "invoices",
            "invoice_lines",
            "invoice_payments",
            "invoice_delivery_events",
            "invoice_delivery_lines",
            "invoice_status_history",
            "invoice_audit_log",
            "inventory_movements",
            "customer_account_transactions",
            "customer_charge_authorizations",
            "customer_account_payment_allocations",
            "phone_minutes_credit_uses",
            "phone_minutes_web_requests",
            "balance_sheet_bf_overrides",
            "balance_sheet_submissions",
            "balance_sheet_drawer_sessions",
            "balance_sheet_submission_revisions",
            "balance_sheet_workspaces", "balance_sheet_workspace_snapshots", "balance_sheet_workspace_events",
            "cheque_bank_deposits",
            "expenses",
            "other_income_entries",
            "employee_time_clock",
            "employee_time_clock_adjustments",
            "employee_daily_pay_days",
            "employee_payroll_bonuses",
            "payroll_payments",
            "bank_transactions",
            "held_carts",
            "held_cart_items",
            "store_transfers",
            "store_transfer_items",
            "maintenance_machines",
            "maintenance_parts",
            "maintenance_machine_parts",
            "maintenance_tickets",
            "email_outbox",
            "email_outbox_events"
    );

    private ReferenceDataSyncService() {
    }

    static List<String> cloudPullOrderForApi() {
        return CLOUD_PULL_ORDER;
    }

    static List<String> cloudMirrorTablesForApi() {
        LinkedHashMap<String, Boolean> tables = new LinkedHashMap<>();
        CLOUD_PULL_ORDER.forEach(table -> tables.put(table, Boolean.TRUE));
        LOCAL_PUSH_ORDER.forEach(table -> tables.put(table, Boolean.TRUE));
        TABLES.forEach(table -> tables.put(table, Boolean.TRUE));
        List.of("cross_store_refund_requests", "cross_store_refund_lines",
                "cross_store_refund_reconciliation", "security_audit_events", "register_transfers", "catalog_source_ids")
                .forEach(table -> tables.put(table, Boolean.TRUE));
        return List.copyOf(tables.keySet());
    }

    public static void recordTombstone(Connection connection, String tableName,
                                       Map<String, ?> keyData) throws SQLException {
        if (connection == null || tableName == null || tableName.isBlank()
                || keyData == null || keyData.isEmpty()) {
            return;
        }
        SchemaContractService.requireLocalReady(connection);
        String sql = """
                INSERT INTO sync_tombstones (table_name, key_data, origin_device_id)
                VALUES (?, ?::jsonb, ?)
                ON CONFLICT (table_name, key_data)
                DO UPDATE SET
                    deleted_at = GREATEST(sync_tombstones.deleted_at, EXCLUDED.deleted_at),
                    origin_device_id = COALESCE(EXCLUDED.origin_device_id,
                                                sync_tombstones.origin_device_id)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tableName);
            statement.setString(2, SyncJson.object(keyData));
            statement.setString(3, currentDeviceId());
            statement.executeUpdate();
        }
    }

    private static String currentDeviceId() {
        try {
            String deviceId = SessionManager.getCurrentDeviceId();
            return deviceId == null || deviceId.isBlank() ? null : deviceId;
        } catch (Exception ignored) {
            return null;
        }
    }
}

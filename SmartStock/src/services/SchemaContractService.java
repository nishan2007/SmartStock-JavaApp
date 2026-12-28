package services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Installs fresh v1 candidates and validates live schemas without repairing them. */
public final class SchemaContractService {
    public static final int BASELINE_VERSION = 1;
    private static final String RESOURCE_FINGERPRINT_TOKEN =
            "__SMARTSTOCK_RESOURCE_FINGERPRINT__";
    private static final Set<String> PRE_RETURN_RECEIPT_LOCAL_FINGERPRINTS = Set.of(
            "61fab3e60b61c1dfc6aea5b8087c81e946b64ba415bdb1cc08d642677131be9f",
            "09e4ddc87f31f8add4d7550b7058cc087c086b6872aec3853233b6e4dfb47584");
    private static final String INTERIM_RETURN_RECEIPT_LOCAL_FINGERPRINT =
            "46b3ac2ec24b641a81394def39ac5ecb9bc7707a4eb748df67ef9e285d1cbc27";
    private static final String PRE_CUSTOMER_HISTORY_CACHE_LOCAL_FINGERPRINT =
            "d42e78efda7385ce1b2a1b31770ff8c9b20bc08bc8d9ca9e37dfecfdd1a006b8";
    private static final List<String> LOCAL_BASELINE = List.of(
            "database/v1/local/001_schema.sql",
            "database/v1/local/002_seed.sql",
            "database/v1/local/003_metadata.sql"
    );
    private static final List<String> CLOUD_BASELINE = List.of(
            "database/v1/cloud/001_schema.sql",
            "database/v1/cloud/002_storage.sql",
            "database/v1/cloud/003_metadata.sql"
    );
    private static final String ONE_TIME_CUSTOMER_MIGRATION =
            "database/migrations/v1_after/20261109120000_custom_order_one_time_customer.sql";
    private static final List<String> LOCAL_POST_V1 = List.of(
            "database/migrations/v1_after/20261026120000_print_preset_guide_sizes.sql",
            "database/migrations/v1_after/20261025120000_sales_tasks.sql",
            "database/migrations/v1_after/20260811130000_separate_custom_order_credit.sql",
            "database/migrations/v1_after/20260811190000_add_register_transfers.sql",
            "database/migrations/v1_after/20260811220000_add_custom_variant_barcodes.sql",
            "database/migrations/v1_after/20260811230000_add_custom_items_to_quotations.sql",
            "database/migrations/v1_after/20260811233000_add_store_transfer_uuid.sql",
            "database/migrations/v1_after/20260811233200_add_cross_store_time_clock_identity.sql",
            "database/migrations/v1_after/20260818120000_mobile_item_web.sql",
            "database/migrations/v1_after/20260819120000_onedrive_image_provider.sql",
            "database/migrations/v1_after/20260820170000_first_admin_setup_state.sql",
            "database/migrations/v1_after/20260820220000_complete_builtin_permissions.sql",
            "database/migrations/v1_after/20260823123000_optional_new_item_cost_price.sql",
            "database/migrations/v1_after/20260824160000_effective_dated_pay_rates.sql",
            "database/migrations/v1_after/20260824170000_backfill_missing_payroll_baselines.sql",
            "database/migrations/v1_after/20260826120000_configurable_twenty_dollar_rounding.sql"
            ,"database/migrations/v1_after/20260826180000_misc_sale_items.sql"
            ,"database/migrations/v1_after/20260921120000_custom_items_in_pos.sql"
            ,"database/migrations/v1_after/20260827130000_customer_type_receipt_printing.sql"
            ,"database/migrations/v1_after/20260827150000_customer_card_templates.sql"
            ,"database/migrations/v1_after/20260827160000_share_card_and_badge_templates.sql"
            ,"database/migrations/v1_after/20260827170000_rename_individual_customer_template.sql"
            ,"database/migrations/v1_after/20260828190000_scheduler_web_app.sql"
            ,"database/migrations/v1_after/20260831210000_scheduler_web_devices.sql"
            ,"database/migrations/v1_after/20260830120000_customer_photos_card_expiry_government.sql"
            ,"database/migrations/v1_after/20260831120000_apple_wallet_badges.sql"
            ,"database/migrations/v1_after/20260831150000_wallet_template.sql"
            ,"database/migrations/v1_after/20260831170000_product_archiving.sql"
            ,"database/migrations/v1_after/20260902170000_wallet_session_auth_sources.sql"
            ,"database/migrations/v1_after/20260902180000_wallet_location_relevance.sql"
            ,"database/migrations/v1_after/20260903120000_whatsapp_sales_documents.sql"
            ,"database/migrations/v1_after/20260904120000_scheduler_link_email_notifications.sql"
            ,"database/migrations/v1_after/20260904150000_cash_drawer_count_history.sql"
            ,"database/migrations/v1_after/20261025160000_balance_sheet_workspaces.sql"
            ,"database/migrations/v1_after/20260906120000_product_variants.sql"
            ,"database/migrations/v1_after/20260907120000_customer_charge_authorizations.sql"
            ,"database/migrations/v1_after/20260908120000_employee_registration.sql"
            ,"database/migrations/v1_after/20260909120000_employment_portal.sql"
            ,"database/migrations/v1_after/20260910120000_product_group_barcodes.sql"
            ,"database/migrations/v1_after/20260910140000_inventory_item_color.sql"
            ,"database/migrations/v1_after/20260911010000_sale_receipt_visibility.sql"
            ,"database/migrations/v1_after/20260911120000_inventory_item_flavor.sql"
            ,"database/migrations/v1_after/20260911180000_sale_quick_pick_item_types.sql"
            ,"database/migrations/v1_after/20260918120000_custom_item_size_color.sql"
            ,"database/migrations/v1_after/20260919120000_custom_variant_brand.sql"
            ,"database/migrations/v1_after/20260919180000_name_custom_item_permission.sql"
            ,"database/migrations/v1_after/20260920120000_sale_quick_pick_sizes.sql"
            ,"database/migrations/v1_after/20260924120000_allow_same_name_custom_variants.sql"
            ,"database/migrations/v1_after/20260926120000_catalog_photo_galleries.sql"
            ,"database/migrations/v1_after/20261004120000_catalog_studio_shared_reviews.sql"
            ,"database/migrations/v1_after/20261007120000_custom_order_media.sql"
            ,"database/migrations/v1_after/20261008120000_custom_order_design_workspace.sql"
            ,"database/migrations/v1_after/20261008160000_studio_device_access.sql"
            ,"database/migrations/v1_after/20261008170000_custom_order_spoils.sql"
            ,"database/migrations/v1_after/20261008180000_custom_order_signature_controls.sql"
            ,"database/migrations/v1_after/20261008190000_manual_custom_order_entry.sql"
            ,"database/migrations/v1_after/20261003173205_cross_store_egress_local.sql"
            ,"database/migrations/v1_after/20261011120000_custom_order_pending_pricing.sql"
            ,"database/migrations/v1_after/20261022180000_custom_order_inventory_products.sql"
            ,"database/migrations/v1_after/20261130130000_custom_order_quick_picks.sql"
            ,"database/migrations/v1_after/20261116120000_custom_inventory_per_store.sql"
            ,"database/migrations/v1_after/20261125120000_rosehall_custom_stock_correction.sql"
            ,"database/migrations/v1_after/20261116160000_customer_type_account_classification.sql"
            ,"database/migrations/v1_after/20261011140000_custom_item_archiving.sql"
            ,"database/migrations/v1_after/20261011160000_custom_order_held_carts.sql"
            ,"database/migrations/v1_after/20261012120000_publication_workspace.sql"
            ,"database/migrations/v1_after/20261013120000_shirt_designer.sql"
            ,"database/migrations/v1_after/20261021150000_sublimation_products.sql"
            ,"database/migrations/v1_after/20261021160000_print_service_products.sql"
            ,"database/migrations/v1_after/20261021170000_single_custom_item_category.sql"
            ,"database/migrations/v1_after/20261021180000_stock_ledgers.sql"
            ,"database/migrations/v1_after/20261022120000_historical_stock_losses.sql"
            ,"database/migrations/v1_after/20261015120000_daily_half_days.sql"
            ,"database/migrations/v1_after/20261016120000_print_material_colors.sql"
            ,"database/migrations/v1_after/20261016160000_customer_custom_order_deposit_exemption.sql"
            ,"database/migrations/v1_after/20261017120000_custom_order_production_steps.sql"
            ,"database/migrations/v1_after/20261019160000_custom_order_call_status.sql"
            ,"database/migrations/v1_after/20261018220000_catalog_sync_identity.sql"
            ,"database/migrations/v1_after/20261019120000_customer_phone_ownership.sql"
            ,"database/migrations/v1_after/20261019130000_customer_account_merges.sql"
            ,"database/migrations/v1_after/20261019140000_studio_badge_records.sql"
            ,"database/migrations/v1_after/20261019150000_studio_template_submissions.sql"
            ,"database/migrations/v1_after/20261019150100_studio_submission_permissions.sql"
            ,"database/migrations/v1_after/20261108120000_smartdrive_permission.sql"
            ,"database/migrations/v1_after/20261020120000_employee_web.sql"
            ,"database/migrations/v1_after/20261120120000_employee_web_remember_device.sql"
            ,"database/migrations/v1_after/20261203150000_employee_web_session_assurance.sql"
            ,"database/migrations/v1_after/20261204120000_custom_order_amendments.sql"
            ,"database/migrations/v1_after/20261207120000_schedule_lunch_duration.sql"
            ,"database/migrations/v1_after/20261209120000_schedule_day_lunch_settings.sql"
            ,"database/migrations/v1_after/20261209130000_schedule_store_assignments.sql"
            ,"database/migrations/v1_after/20261209140000_studio_image_gen.sql"
            ,"database/migrations/v1_after/20261211150000_remote_override_codes.sql"
            ,"database/migrations/v1_after/20261211120000_cross_store_orders.sql"
            ,"database/migrations/v1_after/20261211130000_cross_store_order_tills.sql"
            ,"database/migrations/v1_after/20261211140000_cross_store_order_stock.sql"
            ,"database/migrations/v1_after/20261212120000_customer_files.sql"
            ,"database/migrations/v1_after/20261212220000_customer_photo_frames.sql"
            ,"database/migrations/v1_after/20261120200000_mobile_device_remember_login.sql"
            ,"database/migrations/v1_after/20261120210000_mobile_device_info.sql"
            ,"database/migrations/v1_after/20261020120100_employee_web_permissions.sql"
            ,"database/migrations/v1_after/20261021120000_overseas_orders.sql"
            ,"database/migrations/v1_after/20261021130000_overseas_sellers.sql"
            ,"database/migrations/v1_after/20261122230000_overseas_digital_items.sql"
            ,"database/migrations/v1_after/20261021140000_overseas_cash.sql"
            ,"database/migrations/v1_after/20261021190000_customer_loyalty.sql"
            ,"database/migrations/v1_after/20261024120000_release_removed_customer_phones.sql"
            ,"database/migrations/v1_after/20261119120000_customer_additional_phones.sql"
            ,"database/migrations/v1_after/20261025120000_sales_tasks.sql"
            ,"database/migrations/v1_after/20261025140000_sales_task_asap.sql","database/migrations/v1_after/20261030120000_display_devices.sql"
            ,"database/migrations/v1_after/20261105120000_phone_minutes.sql"
            ,"database/migrations/v1_after/20261105183000_phone_minutes_web.sql"
            ,"database/migrations/v1_after/20261107120000_phone_minutes_optional_account_phone.sql"
            ,ONE_TIME_CUSTOMER_MIGRATION
            ,"database/migrations/v1_after/20261112120000_order_payment_reversal_permission.sql"
            ,"database/migrations/v1_after/20261113120000_product_image_coverage.sql"
            ,"database/migrations/v1_after/20261113150000_product_merges.sql"
            ,"database/migrations/v1_after/20261115120000_product_ad_drafts.sql"
            ,"database/migrations/v1_after/20261115130000_product_ad_rejection_reason.sql"
            ,"database/migrations/v1_after/20261215120000_product_ad_review_claims.sql"
            ,"database/migrations/v1_after/20261222120000_custom_store_transfers.sql"
            ,"database/migrations/v1_after/20261222130000_permanent_custom_skus.sql"
            ,"database/migrations/v1_after/20261223120000_deckers_tv.sql"
            ,"database/migrations/v1_after/20261223130000_deckers_tv_playlists.sql"
            ,"database/migrations/v1_after/20261223150000_deckers_tv_presentation.sql"
            ,"database/migrations/v1_after/20261227120000_item_customer_access.sql"
            ,"database/migrations/v1_after/20261119120000_shared_mobile_management.sql"
            ,"database/migrations/v1_after/20261119130000_mobile_home_screen_links.sql"
            ,"database/migrations/v1_after/20261121120000_employee_photo_framing.sql"
            ,"database/migrations/v1_after/20261121140000_payroll_web_requests.sql"
            ,"database/migrations/v1_after/20261122120000_store_keys.sql"
            ,"database/migrations/v1_after/20261125180000_customer_account_web_requests.sql"
            ,"database/migrations/v1_after/20261123120000_product_tags.sql"
            ,"database/migrations/v1_after/20261125140000_document_cancellation_permissions.sql"
            ,"database/migrations/v1_after/20261125200000_store_expense_checkout.sql"
            ,"database/migrations/v1_after/20261127120000_smartstudio_record_permissions.sql"
            ,"database/migrations/v1_after/20261127130000_custom_item_heating_settings.sql"
            ,"database/migrations/v1_after/20261127140000_store_key_peer_requests.sql"
            ,"database/migrations/v1_after/20261127150000_custom_order_store_expenses.sql"
            ,"database/migrations/v1_after/20261130120000_sales_document_usd.sql"
            ,"database/migrations/v1_after/20261130140000_customer_credit_holds.sql"
            ,"database/migrations/v1_after/20261201120000_order_workflow_permissions.sql"
            ,"database/migrations/v1_after/20261202120000_display_power_schedule.sql"
            ,"database/migrations/v1_after/20261202130000_device_auto_launch.sql"
            ,"database/migrations/v1_after/20261202140000_lan_support.sql"
            ,"database/migrations/v1_after/20261223140000_employee_social_profiles.sql"
    );
    private static final List<String> CLOUD_POST_V1 = List.of(
            "database/migrations/v1_after/20260809190000_revoke_anon_security_definer_execute.sql",
            "database/migrations/v1_after/20260809192551_restrict_service_only_rpc_execute.sql",
            "database/migrations/v1_after/20260809211000_cloud_return_receipt_numbers.sql",
            "database/migrations/v1_after/20260811190000_add_register_transfers.sql",
            "database/migrations/v1_after/20260811190100_secure_cloud_register_transfers.sql",
            "database/migrations/v1_after/20260811233100_route_store_transfer_receipts.sql",
            "database/migrations/v1_after/20260819120000_onedrive_image_provider.sql",
            "database/migrations/v1_after/20260819230000_onedrive_shared_identifiers.sql",
            "database/migrations/v1_after/20260820030000_bound_store_snapshot_retention.sql",
            "database/migrations/v1_after/20260820213000_seed_cloud_builtin_roles.sql",
            "database/migrations/v1_after/20260820220000_complete_builtin_permissions.sql"
            ,"database/migrations/v1_after/20260831120000_apple_wallet_badges.sql"
            ,"database/migrations/v1_after/20260902180000_wallet_location_relevance.sql"
            ,"database/migrations/v1_after/20260908120000_employee_registration.sql"
            ,"database/migrations/v1_after/20260909120000_employment_portal.sql"
            ,"database/migrations/v1_after/20260919180000_name_custom_item_permission.sql"
            ,"database/migrations/v1_after/20260927120000_storefront_private_creative_storage.sql"
            ,"database/migrations/v1_after/20261007120100_custom_order_private_storage.sql"
            ,"database/migrations/v1_after/20261008130000_fast_cloud_sync_schema_status.sql"
            ,"database/migrations/v1_after/20261008140000_store_mirror_clone_timeout.sql"
            ,"database/migrations/v1_after/20261008150000_guard_payroll_event_ownership.sql"
            ,"database/migrations/v1_after/20261008160000_studio_device_access.sql"
            ,"database/migrations/v1_after/20261008170100_custom_order_spoil_permissions.sql"
            ,"database/migrations/v1_after/20261008190000_manual_custom_order_entry.sql"
            ,"database/migrations/v1_after/20261003173203_cross_store_egress_cloud.sql"
            ,"database/migrations/v1_after/20261011120100_custom_order_pending_pricing_permissions.sql"
            ,"database/migrations/v1_after/20261019150100_studio_submission_permissions.sql"
            ,"database/migrations/v1_after/20261108120000_smartdrive_permission.sql"
            ,"database/migrations/v1_after/20261020120100_employee_web_permissions.sql"
            ,"database/migrations/v1_after/20261021120000_overseas_orders.sql"
            ,"database/migrations/v1_after/20261021130000_overseas_sellers.sql"

            ,"database/migrations/v1_after/20261021140000_overseas_cash.sql"
            ,"database/migrations/v1_after/20261021190100_loyalty_refund_metadata_cloud.sql"
            ,"database/migrations/v1_after/20261022180000_custom_order_inventory_products.sql"
            ,"database/migrations/v1_after/20261025120100_sales_task_permissions.sql"
            ,"database/migrations/v1_after/20261025160100_balance_sheet_history_permission.sql","database/migrations/v1_after/20261030120000_display_devices.sql"
            ,"database/migrations/v1_after/20261105120100_phone_minutes_permission.sql"
            ,ONE_TIME_CUSTOMER_MIGRATION
            ,"database/migrations/v1_after/20261112120000_order_payment_reversal_permission.sql"
            ,"database/migrations/v1_after/20261121120000_employee_photo_framing.sql"
            ,"database/migrations/v1_after/20261122120100_store_key_permissions_cloud.sql"
            ,"database/migrations/v1_after/20261125140000_document_cancellation_permissions.sql"
            ,"database/migrations/v1_after/20261125180100_customer_order_history_snapshot_cloud.sql"
            ,"database/migrations/v1_after/20261127120000_smartstudio_record_permissions.sql"
            ,"database/migrations/v1_after/20261201120000_order_workflow_permissions.sql"
            ,"database/migrations/v1_after/20261202120000_display_power_schedule.sql"
            ,"database/migrations/v1_after/20261202130000_device_auto_launch.sql"
            ,"database/migrations/v1_after/20261209140100_studio_image_gen_permission_cloud.sql"
            ,"database/migrations/v1_after/20261223140000_employee_social_profiles.sql"
    );
    private static final Set<String> VALIDATED_LOCAL_DATABASES =
            ConcurrentHashMap.newKeySet();
    private static final Set<String> REQUIRED_BUILTIN_PERMISSION_KEYS = Set.of(
            "CANCEL_QUOTATIONS", "CANCEL_INVOICES", "CANCEL_INVOICE_DELIVERIES", "CANCEL_INVOICE_PAYMENTS",
            "PROCESS_TEMPLATE_SUBMISSIONS", "RESET_TEMPLATE_QUEUE_CODE",
            "REPRINT_STUDIO_RECORDS", StudioImageGeneration.PERMISSION,
            "VIEW_SALES_TASKS", "MANAGE_SALES_TASKS", "SALES_TASK_PAYMENT", "SALES_TASK_REFUND", "SALES_TASK_COLLECT",
            "OVERSEAS_ORDERS_VIEW", "OVERSEAS_ORDERS_QUOTE", "OVERSEAS_ORDERS_ISSUE", "OVERSEAS_ORDERS_PAYMENT",
            "OVERSEAS_ORDERS_REFUND", "OVERSEAS_ORDERS_SHIP", "OVERSEAS_ORDERS_COLLECT", "OVERSEAS_ORDERS_ADJUST",
            "MAKE_SALE", "VIEW_SALES", "VIEW_INVENTORY", "NEW_ITEM", "EDIT_ITEM", "PRODUCT_ARCHIVE",
            "RECEIVING_INVENTORY", "VIEW_RECEIVING_HISTORY", "CUSTOMER_ACCOUNTS",
            "SET_CREDIT_LIMIT", "EDIT_ACCOUNT_NUMBER", "VIEW_ITEM_DETAILS",
            "EMPLOYEE_MANAGEMENT", "ROLE_MANAGEMENT", "VIEW_REPORTS", "CHANGE_STORE",
            "COMPANY_CUSTOMIZATION", "LOCAL_DEVICE_SETTINGS", "CUSTOM_ORDER_PRICE_OVERRIDE",
            "CUSTOM_ORDER_ITEMS", "MANAGE_CUSTOM_ORDER_ITEMS", "ADD_MISC_SALE_ITEM", "VIEW_DRAWER_HISTORY",
            "REMOVE_CUSTOM_ORDER_FILES", "CUSTOM_ORDER_FILE_SIZE_OVERRIDE",
            "RECORD_CUSTOM_ORDER_SPOILS", "REVERSE_CUSTOM_ORDER_SPOILS", "MANUAL_CUSTOM_ORDER_ENTRY",
            "CUSTOM_ORDER_DEFER_PRICING", "CUSTOM_ORDER_UNPRICED_DELIVERY_OVERRIDE", "MANAGE_SMARTDRIVE",
            "STORE_KEYS_SELF", "STORE_KEYS_ASSIST", "STORE_KEYS_CONFIGURE", "STORE_KEYS_FORCE_RETURN", "STORE_KEYS_HISTORY");


    private SchemaContractService() {
    }

    public static List<String> localBaselineResources() {
        return LOCAL_BASELINE;
    }

    public static List<String> cloudBaselineResources() {
        return CLOUD_BASELINE;
    }

    public static List<String> localContractResources() {
        List<String> resources=new ArrayList<>(LOCAL_BASELINE);resources.addAll(LOCAL_POST_V1);return List.copyOf(resources);
    }

    public static List<String> cloudPostV1MigrationResources() {
        return CLOUD_POST_V1;
    }

    public static List<String> cloudContractResources() {
        List<String> resources = new ArrayList<>(CLOUD_BASELINE);
        resources.addAll(CLOUD_POST_V1);
        return List.copyOf(resources);
    }

    public static void installLocalBaseline(Connection connection) throws Exception {
        installBaseline(connection, localContractResources(), "LOCAL", List.of("public"));
        StorefrontSchema.ensure(connection);
    }

    public static Readiness validateLocal(Connection connection) throws SQLException {
        return validate(connection, "LOCAL", localContractResources(), List.of("public"), false);
    }

    /** Safely advances an otherwise-valid local v1 schema to the mobile item web contract. */
    public static void ensureSharedMobileManagementUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","smartstock_schema_metadata") || tableExists(connection,"public","mobile_managed_devices")) return;
        String storedResource,storedCatalog;
        try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()){if(!r.next())return;storedResource=r.getString(1);storedCatalog=r.getString(2);}
        }
        if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog)) throw new SQLException("The local schema has drifted; automatic mobile management installation is blocked.","55000");
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261119120000_shared_mobile_management.sql"));
            try(var p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Schema metadata changed during mobile management installation.");
            }
            connection.commit();
        }catch(Exception e){connection.rollback();if(e instanceof SQLException sql)throw sql;throw new SQLException("Mobile management installation failed.",e);}
        finally{connection.setAutoCommit(auto);}
    }

    /** Applies the remembered-login column to existing stores, not only fresh baselines. */
    public static void ensureEmployeeWebRememberDeviceUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || !tableExists(connection,"public","employee_web_sessions")
                || columnExists(connection,"public","employee_web_sessions","remember_device"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982168)")){lock.execute();}
            if(columnExists(connection,"public","employee_web_sessions","remember_device")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; remembered-login upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; remembered-login upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261120120000_employee_web_remember_device.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during remembered-login upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Remembered-login upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    /** Applies the device login policy column to existing stores, not only fresh baselines. */
    public static void ensureMobileDeviceRememberLoginUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || !tableExists(connection,"public","mobile_managed_devices")
                || columnExists(connection,"public","mobile_managed_devices","remember_login"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982169)")){lock.execute();}
            if(columnExists(connection,"public","mobile_managed_devices","remember_login")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; device login policy upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; device login policy upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261120200000_mobile_device_remember_login.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during device login policy upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Remembered-login upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    /** Applies the mobile device information column to existing stores, not only fresh baselines. */
    public static void ensureMobileDeviceInfoUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || !tableExists(connection,"public","mobile_managed_devices")
                || columnExists(connection,"public","mobile_managed_devices","device_info_updated_at"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982170)")){lock.execute();}
            if(columnExists(connection,"public","mobile_managed_devices","device_info_updated_at")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; mobile device information upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; mobile device information upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261120210000_mobile_device_info.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during mobile device information upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Remembered-login upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureEmployeePhotoFramingUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || !tableExists(connection,"public","users")
                || columnExists(connection,"public","users","employee_photo_frame"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982171)")){lock.execute();}
            if(columnExists(connection,"public","users","employee_photo_frame")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; employee photo framing upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; employee photo framing upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261121120000_employee_photo_framing.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during employee photo framing upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Employee photo framing upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensurePayrollWebUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || tableExists(connection,"public","payroll_web_requests"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982172)")){lock.execute();}
            if(tableExists(connection,"public","payroll_web_requests")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; payroll web upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; payroll web upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261121140000_payroll_web_requests.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during payroll web upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Payroll web upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureStoreKeysUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || tableExists(connection,"public","store_key_events"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982173)")){lock.execute();}
            if(tableExists(connection,"public","store_key_events")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; store keys upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; store keys upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261122120000_store_keys.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during store keys upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Store keys upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerAccountWebUpgrade(Connection connection) throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || tableExists(connection,"public","customer_account_web_requests"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            try(var lock=connection.prepareStatement("SELECT pg_advisory_xact_lock(734982174)")){lock.execute();}
            if(tableExists(connection,"public","customer_account_web_requests")){connection.commit();return;}
            String storedResource,storedCatalog;
            try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE")) {
                p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                    if(!r.next())throw new SQLException("Local schema metadata is missing; customer account web upgrade was not applied.","55000");
                    storedResource=r.getString(1);storedCatalog=r.getString(2);
                }
            }
            if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog))
                throw new SQLException("The local schema has drifted; customer account web upgrade is blocked.","55000");
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261125180000_customer_account_web_requests.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during customer account web upgrade.");
            }
            connection.commit();
        }catch(Exception failure){connection.rollback();if(failure instanceof SQLException sql)throw sql;throw new SQLException("Customer account web upgrade failed.",failure);}
        finally{connection.setAutoCommit(auto);}
    }

    static void ensureStoreKeyPeerRequestsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || tableExists(connection, "public", "store_key_peer_requests")) return;
        boolean originalAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(734982175)")) { lock.execute(); }
            if (!tableExists(connection, "public", "store_key_peer_requests")) {
                String storedCatalog;
                try (var p = connection.prepareStatement("""
                        SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata
                        WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE
                        """)) {
                    p.setInt(1, BASELINE_VERSION);
                    try (var r = p.executeQuery()) {
                        if (!r.next()) throw new SQLException("Local schema metadata is missing.", "55000");
                        storedCatalog = r.getString(1);
                    }
                }
                if (!catalogFingerprint(connection, List.of("public"), false).equals(storedCatalog))
                    throw new SQLException("The local schema has drifted; cross-store key upgrade is blocked.", "55000");
                SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                        "database/migrations/v1_after/20261127140000_store_key_peer_requests.sql"));
                try (var p = connection.prepareStatement("""
                        UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                        WHERE schema_scope='LOCAL' AND baseline_version=?
                        """)) {
                    p.setString(1, resourceFingerprint(localContractResources()));
                    p.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    p.setInt(3, BASELINE_VERSION);
                    if (p.executeUpdate() != 1) throw new SQLException("Local schema metadata changed during cross-store key upgrade.");
                }
            }
            connection.commit();
        } catch (Exception e) {
            connection.rollback();
            if (e instanceof SQLException sql) throw sql;
            throw new SQLException("Cross-store key upgrade failed.", e);
        } finally {
            connection.setAutoCommit(originalAutoCommit);
        }
    }

    public static void ensureMobileHomeScreenLinksUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","smartstock_schema_metadata") || tableExists(connection,"public","mobile_device_links")) return;
        String storedResource,storedCatalog;
        try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()){if(!r.next())return;storedResource=r.getString(1);storedCatalog=r.getString(2);}
        }
        if(!catalogFingerprint(connection,List.of("public"),false).equals(storedCatalog)) throw new SQLException("The local schema has drifted; automatic mobile home-screen link installation is blocked.","55000");
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261119130000_mobile_home_screen_links.sql"));
            try(var p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.setString(4,storedResource);
                if(p.executeUpdate()!=1)throw new SQLException("Schema metadata changed during mobile home-screen link installation.");
            }
            connection.commit();
        }catch(Exception e){connection.rollback();if(e instanceof SQLException sql)throw sql;throw new SQLException("Mobile home-screen link installation failed.",e);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureMobileItemWebUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || tableExists(connection, "public", "mobile_item_web_runtime")) return;
        String storedResource;
        String storedCatalog;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256
                FROM public.smartstock_schema_metadata
                WHERE schema_scope='LOCAL' AND baseline_version=?
                """)) {
            ps.setInt(1, BASELINE_VERSION);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return;
                storedResource = rs.getString(1);
                storedCatalog = rs.getString(2);
            }
        }
        if (!catalogFingerprint(connection, List.of("public"), false).equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic mobile item web installation is blocked.", "55000");
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260818120000_mobile_item_web.sql"));
            String resource = resourceFingerprint(localContractResources());
            String catalog = catalogFingerprint(connection, List.of("public"), false);
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?
                    """)) {
                update.setString(1, resource); update.setString(2, catalog);
                update.setInt(3, BASELINE_VERSION); update.setString(4, storedResource);
                if (update.executeUpdate() != 1) throw new SQLException("Local schema metadata changed during mobile web installation.");
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The mobile item web schema could not be installed.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureOptionalNewItemCostPriceUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "company_customization")
                || columnExists(connection, "public", "company_customization", "require_cost_price_on_new_item")) return;
        String storedResource = null, storedCatalog = null;
        if (tableExists(connection, "public", "smartstock_schema_metadata")) {
            try (PreparedStatement ps = connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setInt(1, BASELINE_VERSION);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) { storedResource=rs.getString(1); storedCatalog=rs.getString(2); } }
            }
        }
        String actual = catalogFingerprint(connection, List.of("public"), false);
        if (storedCatalog != null && !actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic cost-price preference installation is blocked.", "55000");
        String expected;
        try { expected = resourceFingerprint(localContractResources()); }
        catch (Exception ex) { throw new SQLException("The packaged local schema is unreadable.", ex); }
        boolean auto = connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource("database/migrations/v1_after/20260823123000_optional_new_item_cost_price.sql"));
            if (storedResource != null) try (PreparedStatement ps = connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                ps.setString(1, expected); ps.setString(2, catalogFingerprint(connection,List.of("public"),false));
                ps.setInt(3, BASELINE_VERSION); ps.setString(4, storedResource);
                if (ps.executeUpdate()!=1) throw new SQLException("Local schema metadata changed during cost-price preference installation.");
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback(); if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The cost-price preference could not be installed.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureConfigurableTwentyDollarRoundingUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "company_customization")
                || (columnExists(connection, "public", "company_customization", "round_sales_to_nearest_twenty")
                && columnExists(connection, "public", "company_customization", "round_custom_orders_to_nearest_twenty"))) return;
        String storedResource = null, storedCatalog = null;
        if (tableExists(connection, "public", "smartstock_schema_metadata")) {
            try (PreparedStatement ps = connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setInt(1, BASELINE_VERSION);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) { storedResource=rs.getString(1); storedCatalog=rs.getString(2); } }
            }
        }
        String actual = catalogFingerprint(connection, List.of("public"), false);
        if (storedCatalog != null && !actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic rounding-preference installation is blocked.", "55000");
        String expected;
        try { expected = resourceFingerprint(localContractResources()); }
        catch (Exception ex) { throw new SQLException("The packaged local schema is unreadable.", ex); }
        boolean auto = connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource("database/migrations/v1_after/20260826120000_configurable_twenty_dollar_rounding.sql"));
            if (storedResource != null) try (PreparedStatement ps = connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                ps.setString(1, expected); ps.setString(2, catalogFingerprint(connection,List.of("public"),false));
                ps.setInt(3, BASELINE_VERSION); ps.setString(4, storedResource);
                if (ps.executeUpdate()!=1) throw new SQLException("Local schema metadata changed during rounding-preference installation.");
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback(); if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The rounding preferences could not be installed.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureEffectiveDatedPayRatesUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "employee_payroll_settings")
                || columnExists(connection, "public", "employee_payroll_settings", "pay_rate")) return;
        String storedResource = null, storedCatalog = null;
        if (tableExists(connection, "public", "smartstock_schema_metadata")) {
            try (PreparedStatement ps = connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setInt(1, BASELINE_VERSION);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) { storedResource=rs.getString(1); storedCatalog=rs.getString(2); } }
            }
        }
        String actual = catalogFingerprint(connection, List.of("public"), false);
        if (storedCatalog != null && !actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic pay-rate history installation is blocked.", "55000");
        String expected;
        try { expected = resourceFingerprint(localContractResources()); }
        catch (Exception ex) { throw new SQLException("The packaged local schema is unreadable.", ex); }
        boolean auto = connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource("database/migrations/v1_after/20260824160000_effective_dated_pay_rates.sql"));
            if (storedResource != null) try (PreparedStatement ps = connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                ps.setString(1, expected); ps.setString(2, catalogFingerprint(connection,List.of("public"),false));
                ps.setInt(3, BASELINE_VERSION); ps.setString(4, storedResource);
                if (ps.executeUpdate()!=1) throw new SQLException("Local schema metadata changed during pay-rate history installation.");
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback(); if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The pay-rate history schema could not be installed.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureMissingPayrollBaselinesUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "employee_payroll_settings")
                || !columnExists(connection, "public", "employee_payroll_settings", "pay_rate")) return;
        String storedResource = null, storedCatalog = null;
        if (tableExists(connection, "public", "smartstock_schema_metadata")) {
            try (PreparedStatement ps = connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setInt(1, BASELINE_VERSION);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) { storedResource=rs.getString(1); storedCatalog=rs.getString(2); } }
            }
        }
        String actual = catalogFingerprint(connection, List.of("public"), false);
        if (storedCatalog != null && !actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic payroll baseline repair is blocked.", "55000");
        String expected;
        try { expected = resourceFingerprint(localContractResources()); }
        catch (Exception ex) { throw new SQLException("The packaged local schema is unreadable.", ex); }
        boolean auto = connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260824170000_backfill_missing_payroll_baselines.sql"));
            if (storedResource != null) try (PreparedStatement ps = connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")) {
                ps.setString(1, expected); ps.setString(2, catalogFingerprint(connection,List.of("public"),false));
                ps.setInt(3, BASELINE_VERSION); ps.setString(4, storedResource);
                if (ps.executeUpdate()!=1) throw new SQLException("Local schema metadata changed during payroll baseline repair.");
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback(); if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The payroll baseline repair could not be installed.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureMiscSaleItemsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","sale_items")
                || (columnExists(connection,"public","sale_items","item_name")
                && columnExists(connection,"public","sale_items","is_misc_item")
                && columnExists(connection,"public","held_cart_items","is_misc_item")
                && columnExists(connection,"public","sync_cross_store_sale_items_cache","is_misc_item")
                && miscSaleDataInstalled(connection))) return;
        String storedResource=null,storedCatalog=null;
        if(tableExists(connection,"public","smartstock_schema_metadata")){
            try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(rs.next()){storedResource=rs.getString(1);storedCatalog=rs.getString(2);}}
            }
        }
        String actual=catalogFingerprint(connection,List.of("public"),false);
        if(storedCatalog!=null&&!actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic misc-sale-item installation is blocked.","55000");
        String expected;
        try{expected=resourceFingerprint(localContractResources());}
        catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260826180000_misc_sale_items.sql"));
            if(storedResource!=null)try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                ps.setString(1,expected);ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.setString(4,storedResource);
                if(ps.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during misc-sale-item installation.");
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The misc sale item schema could not be installed.",ex);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerTypeReceiptPrintingUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","customer_types")
                || columnExists(connection,"public","customer_types","auto_print_sale_receipt")) return;
        String storedResource=null,storedCatalog=null;
        if(tableExists(connection,"public","smartstock_schema_metadata")){
            try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(rs.next()){storedResource=rs.getString(1);storedCatalog=rs.getString(2);}}
            }
        }
        String actual=catalogFingerprint(connection,List.of("public"),false);
        if(storedCatalog!=null&&!actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic customer-type receipt preference installation is blocked.","55000");
        String expected;
        try{expected=resourceFingerprint(localContractResources());}
        catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260827130000_customer_type_receipt_printing.sql"));
            if(storedResource!=null)try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                ps.setString(1,expected);ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.setString(4,storedResource);
                if(ps.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during customer-type receipt preference installation.");
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The customer-type receipt preference could not be installed.",ex);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerCardTemplatesUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","company_customization")||!tableExists(connection,"public","customer_types")) return;
        boolean installed=columnExists(connection,"public","company_customization","customer_card_template_layout_data")
                && columnExists(connection,"public","customer_types","customer_card_template_slot")
                && columnExists(connection,"public","customer_accounts","customer_since");
        String storedResource=null,storedCatalog=null;
        if(tableExists(connection,"public","smartstock_schema_metadata")){
            try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(rs.next()){storedResource=rs.getString(1);storedCatalog=rs.getString(2);}}
            }
        }
        String actual=catalogFingerprint(connection,List.of("public"),false),expected;
        try{expected=resourceFingerprint(localContractResources());}
        catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        if(installed&&actual.equals(storedCatalog)&&expected.equals(storedResource))return;
        if(storedCatalog!=null&&!actual.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic customer-card template installation is blocked.","55000");
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260827150000_customer_card_templates.sql"));
            if(storedResource!=null)try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                ps.setString(1,expected);ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.setString(4,storedResource);
                if(ps.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during customer-card template installation.");
            }
            connection.commit();
        } catch(Exception ex) {
            connection.rollback();
            if(ex instanceof SQLException sql) throw sql;
            throw new SQLException("Customer-card templates could not be installed.",ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureSharedCardAndBadgeTemplatesUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","company_info")||!tableExists(connection,"public","company_customization"))return;
        boolean installed=columnExists(connection,"public","company_info","company_template_sharing_version");
        if(installed)try(PreparedStatement ps=connection.prepareStatement("SELECT COALESCE(company_template_sharing_version,0) FROM company_info WHERE company_info_id=1");ResultSet rs=ps.executeQuery()){if(rs.next()&&rs.getInt(1)>=1)return;}
        String storedResource=null,storedCatalog=null;if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(rs.next()){storedResource=rs.getString(1);storedCatalog=rs.getString(2);}}}
        String actual=catalogFingerprint(connection,List.of("public"),false);if(storedCatalog!=null&&!actual.equals(storedCatalog))throw new SQLException("The local schema has drifted; automatic shared-template installation is blocked.","55000");
        String expected;try{expected=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260827160000_share_card_and_badge_templates.sql"));
            if(storedResource!=null)try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){ps.setString(1,expected);ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.setString(4,storedResource);if(ps.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during shared-template installation.");}connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Shared card and badge templates could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureIndividualCustomerTemplateRename(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","company_info")||!tableExists(connection,"public","company_customization")||!tableExists(connection,"public","customer_types"))return;
        boolean installed=columnExists(connection,"public","company_info","individual_customer_template_rename_version");
        if(installed)try(PreparedStatement ps=connection.prepareStatement("SELECT COALESCE(individual_customer_template_rename_version,0) FROM company_info WHERE company_info_id=1");ResultSet rs=ps.executeQuery()){if(rs.next()&&rs.getInt(1)>=1)return;}
        String storedResource=null,storedCatalog=null;if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(rs.next()){storedResource=rs.getString(1);storedCatalog=rs.getString(2);}}}
        String actual=catalogFingerprint(connection,List.of("public"),false);if(storedCatalog!=null&&!actual.equals(storedCatalog))throw new SQLException("The local schema has drifted; automatic Individual customer-template rename is blocked.","55000");
        String expected;try{expected=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260827170000_rename_individual_customer_template.sql"));
            if(storedResource!=null)try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){ps.setString(1,expected);ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.setString(4,storedResource);if(ps.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during the Individual customer-template rename.");}connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The Individual customer-template rename could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static boolean miscSaleDataInstalled(Connection connection)throws SQLException{
        try(PreparedStatement ps=connection.prepareStatement("""
                SELECT EXISTS(SELECT 1 FROM public.permissions WHERE permission_key='ADD_MISC_SALE_ITEM'),
                       EXISTS(SELECT 1 FROM public.products WHERE sku='SMARTSTOCK-MISC'
                         AND product_type='NON_INVENTORY' AND is_active=FALSE)
                """);ResultSet rs=ps.executeQuery()){
            return rs.next()&&rs.getBoolean(1)&&rs.getBoolean(2);
        }
    }

    /** Blocks database-dependent work unless this database matches the packaged v1 baseline. */
    public static void requireLocalReady(Connection connection) throws SQLException {
        ensureFirstAdminSetupUpgrade(connection);
        String key = connection.getMetaData().getURL() + "|" + connection.getMetaData().getUserName();
        if (VALIDATED_LOCAL_DATABASES.contains(key)) return;
        upgradePreReturnReceiptBaseline(connection);
        normalizeInterimReturnReceiptFingerprint(connection);
        upgradeCustomerHistoryCacheBaseline(connection);
        upgradeCustomOrderCreditSeparation(connection);
        upgradeRegisterTransfers(connection);
        upgradeCustomVariantBarcodes(connection);
        upgradeQuotationCustomItems(connection);
        upgradeStoreTransferUuid(connection);
        upgradeCrossStoreTimeClockIdentity(connection);
        ensureMobileItemWebUpgrade(connection);
        if (tableExists(connection, "public", "smartstock_schema_metadata")) {
            ensureOptionalNewItemCostPriceUpgrade(connection);
            ensureConfigurableTwentyDollarRoundingUpgrade(connection);
            if (!columnExists(connection, "public", "employee_payroll_settings", "pay_rate")) {
                ensureEffectiveDatedPayRatesUpgrade(connection);
                ensureMissingPayrollBaselinesUpgrade(connection);
            }
        }
        ensureOneDriveImageUpgrade(connection);
        ensureWhatsAppSalesDocumentsUpgrade(connection);
        ensureCashDrawerCountHistoryUpgrade(connection);
        ensureProductVariantsUpgrade(connection);
        ensureProductGroupBarcodesUpgrade(connection);
        ensureInventoryItemColorUpgrade(connection);
        ensureInventoryItemFlavorUpgrade(connection);
        ensureSaleReceiptVisibilityUpgrade(connection);
        ensureSaleQuickPickItemTypesUpgrade(connection);
        ensureCustomItemSizeColorUpgrade(connection);
        ensureCustomVariantBrandUpgrade(connection);
        ensureSameNameCustomVariantsUpgrade(connection);
        ensureCustomItemsInPosUpgrade(connection);
        ensureCatalogPhotoGalleriesUpgrade(connection);
        ensureCatalogStudioSharedReviewsUpgrade(connection);
        ensureOverseasOrdersUpgrade(connection);
        ensureOverseasSellersUpgrade(connection); ensureOverseasDigitalUpgrade(connection);
        ensureOverseasCashUpgrade(connection);
        ensureLoyaltyUpgrade(connection);
        ensureCustomOrderMediaUpgrade(connection);
        ensureCustomOrderDesignWorkspaceUpgrade(connection);
        ensureCustomOrderSpoilsUpgrade(connection);
        ensureCustomOrderSignatureControlsUpgrade(connection);
        ensureStudioDeviceAccessUpgrade(connection);
        ensureCustomerChargeAuthorizationUpgrade(connection);
        ensureAutomaticCustomerDiscountUpgrade(connection);
        ensureCustomerCustomOrderDepositExemptionUpgrade(connection);
        ensureCustomOrderPendingPricingUpgrade(connection);
        ensureCustomOrderInventoryUpgrade(connection);
        ensureCustomOrderQuickPicksUpgrade(connection);
        ensureCustomInventoryStoreUpgrade(connection);
        ensureRosehallCustomStockCorrection(connection);
        ensureCustomItemArchivingUpgrade(connection);
        ensureCustomOrderHeldCartsUpgrade(connection);
        ensurePublicationWorkspaceUpgrade(connection);
        ensureShirtDesignerUpgrade(connection);
        ensureSublimationUpgrade(connection);
        ensurePrintServiceProductsUpgrade(connection);
        ensureSingleCustomItemCategoryUpgrade(connection);
        ensureStockLedgerUpgrade(connection);
        ensureHistoricalStockLossUpgrade(connection);
        ensurePrintMaterialColorsUpgrade(connection);
        ensurePrintPresetGuidesUpgrade(connection);
        ensureDisplayDevicesUpgrade(connection);
        ensureCustomOrderProductionStepsUpgrade(connection);
        ensureCustomOrderCallStatusUpgrade(connection);
        ensureCatalogSyncIdentityUpgrade(connection);
        ensureCustomerPhoneOwnershipUpgrade(connection);
        ensureBalanceSheetWorkspacesUpgrade(connection);
        // The merge migration discovers customer references in the tables
        // already installed. Install the sales and minutes tables first.
        ensureSalesTasksUpgrade(connection);
        ensureSalesTaskAsapUpgrade(connection);
        ensurePhoneMinutesUpgrade(connection);
        ensurePhoneMinutesWebUpgrade(connection);
        ensurePhoneMinutesOptionalPhoneUpgrade(connection);
        ensureCustomerAccountMergesUpgrade(connection);
        ensureCustomerCreditHoldsUpgrade(connection);
        ensureRemovedCustomerPhonesUpgrade(connection);
        ensureAdditionalCustomerPhonesUpgrade(connection);
        ensureOneTimeCustomOrderCustomerUpgrade(connection);
        ensureCustomOrderAmendmentsUpgrade(connection);
        ensureDailyHalfDaysUpgrade(connection);
        ensureEmployeeRegistrationUpgrade(connection);
        ensureEmploymentPortalUpgrade(connection);
        ensureStudioImageGenerationUpgrade(connection);
        ensureLocalColumnUpgrade(connection, "custom_orders", "assigned_store_id",
                "database/migrations/v1_after/20261211120000_cross_store_orders.sql");
        ensureLocalColumnUpgrade(connection, "custom_order_payments", "payment_store_id",
                "database/migrations/v1_after/20261211130000_cross_store_order_tills.sql");
        ensureLocalColumnUpgrade(connection, "custom_order_lines", "stock_source_store_id",
                "database/migrations/v1_after/20261211140000_cross_store_order_stock.sql");
        ensureLocalColumnUpgrade(connection, "lan_override_codes", "code_digest",
                "database/migrations/v1_after/20261211150000_remote_override_codes.sql");
        ensureLocalColumnUpgrade(connection, "customer_files", "file_id", "database/migrations/v1_after/20261212120000_customer_files.sql");
        ensureLocalColumnUpgrade(connection, "customer_files", "photo_frames", "database/migrations/v1_after/20261212220000_customer_photo_frames.sql");
        ensureLocalUpgrade(connection, "studio intake", () ->
                        tableExists(connection, "public", "studio_badge_print_records")
                        && tableExists(connection, "public", "studio_template_submission_links")
                        && tableExists(connection, "public", "studio_template_submission_sessions")
                        && tableExists(connection, "public", "studio_template_submissions"),
                "database/migrations/v1_after/20261019140000_studio_badge_records.sql",
                "database/migrations/v1_after/20261019150000_studio_template_submissions.sql",
                "database/migrations/v1_after/20261019150100_studio_submission_permissions.sql");
        ensureBuiltinPermissionsUpgrade(connection);
        ensureCustomItemPermissionNameUpgrade(connection);
        ensureSaleQuickPickSizesUpgrade(connection);
        ensureProductArchivingUpgrade(connection);
        ensureMiscSaleItemsUpgrade(connection);
        ensureCustomerTypeReceiptPrintingUpgrade(connection);
        ensureCustomerCardTemplatesUpgrade(connection);
        ensureSharedCardAndBadgeTemplatesUpgrade(connection);
        ensureIndividualCustomerTemplateRename(connection);
        ensureSchedulerWebUpgrade(connection);
        ensureSchedulerLinkEmailUpgrade(connection);
        ensureCustomerPhotoCardExpiryUpgrade(connection);
        ensureCustomerTypeAccountClassificationUpgrade(connection);
        ensureAppleWalletBadgeUpgrade(connection);
        ensureWalletTemplateUpgrade(connection);
        ensureWalletSessionAuthSourcesUpgrade(connection);
        ensureWalletLocationRelevanceUpgrade(connection);
        ensureCrossStoreEgressUpgrade(connection);
        ensureLocalColumnUpgrade(connection, "product_image_coverage", "product_id",
                "database/migrations/v1_after/20261113120000_product_image_coverage.sql");
        ensureProductTagsUpgrade(connection);
        ensureProductMergesUpgrade(connection);
        ensureProductAdDraftsUpgrade(connection);
        ensureLocalColumnUpgrade(connection, "product_ad_drafts", "review_until", "database/migrations/v1_after/20261215120000_product_ad_review_claims.sql");
        ensureLocalColumnUpgrade(connection, "store_transfer_items", "custom_variant_id", "database/migrations/v1_after/20261222120000_custom_store_transfers.sql");
        ensureLocalUpgrade(connection, "permanent custom SKUs", () -> {
            try (var ps = connection.prepareStatement("SELECT to_regprocedure('public.assign_permanent_custom_sku()') IS NOT NULL");
                 var rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }, "database/migrations/v1_after/20261222130000_permanent_custom_skus.sql");
        ensureLocalColumnUpgrade(connection, "deckers_tv_screens", "revision",
                "database/migrations/v1_after/20261223120000_deckers_tv.sql");
        ensureLocalColumnUpgrade(connection, "deckers_tv_screens", "catalog_ads",
                "database/migrations/v1_after/20261223130000_deckers_tv_playlists.sql");
        ensureLocalColumnUpgrade(connection, "deckers_tv_screens", "presentation",
                "database/migrations/v1_after/20261223150000_deckers_tv_presentation.sql");
        ensureLocalColumnUpgrade(connection, "item_customer_types", "rule_id", "database/migrations/v1_after/20261227120000_item_customer_access.sql");
        ensureSharedMobileManagementUpgrade(connection);
        ensureMobileHomeScreenLinksUpgrade(connection);
        ensureLocalUpgrade(connection, "employee web", () ->
                        tableExists(connection, "public", "employee_web_runtime")
                        && tableExists(connection, "public", "employee_web_auth_attempts")
                        && tableExists(connection, "public", "employee_web_devices")
                        && tableExists(connection, "public", "employee_web_sessions")
                        && tableExists(connection, "public", "employee_web_grants"),
                "database/migrations/v1_after/20261020120000_employee_web.sql",
                "database/migrations/v1_after/20261020120100_employee_web_permissions.sql");
        ensureEmployeeWebRememberDeviceUpgrade(connection);
        if (tableExists(connection,"public","employee_web_sessions")) {
            ensureLocalColumnUpgrade(connection,"employee_web_sessions","auth_assurance",
                    "database/migrations/v1_after/20261203150000_employee_web_session_assurance.sql");
        }
        ensureMobileDeviceRememberLoginUpgrade(connection);
        ensureMobileDeviceInfoUpgrade(connection);
        ensureEmployeePhotoFramingUpgrade(connection);
        ensureLocalColumnUpgrade(connection, "users", "social_profiles", "database/migrations/v1_after/20261223140000_employee_social_profiles.sql");
        ensurePayrollWebUpgrade(connection);
        ensureStoreKeysUpgrade(connection);
        ensureCustomerAccountWebUpgrade(connection);
        ensureStoreExpenseCheckoutUpgrade(connection);
        ensureCustomItemHeatingSettingsUpgrade(connection);
        ensureStoreKeyPeerRequestsUpgrade(connection);
        ensureCustomOrderStoreExpensesUpgrade(connection);
        ensureSalesDocumentUsdUpgrade(connection);
        ensureLocalColumnUpgrade(connection, "company_customization", "display_off_minute",
                "database/migrations/v1_after/20261202120000_display_power_schedule.sql");
        ensureLocalColumnUpgrade(connection, "devices", "auto_launch_enabled",
                "database/migrations/v1_after/20261202130000_device_auto_launch.sql");
        ensureLocalColumnUpgrade(connection, "lan_support_devices", "device_id",
                "database/migrations/v1_after/20261202140000_lan_support.sql");
        ensureLocalColumnUpgrade(connection, "employee_schedule_assignments", "lunch_duration_minutes",
                "database/migrations/v1_after/20261207120000_schedule_lunch_duration.sql");
        ensureLocalColumnUpgrade(connection, "employee_schedule_assignments", "day_minimum_working",
                "database/migrations/v1_after/20261209120000_schedule_day_lunch_settings.sql");
        ensureLocalColumnUpgrade(connection, "employee_schedule_assignments", "origin_location_id",
                "database/migrations/v1_after/20261209130000_schedule_store_assignments.sql");
        Readiness readiness = validateLocal(connection);
        if (!readiness.ready()) throw new SQLException(readiness.message(), "55000");
        VALIDATED_LOCAL_DATABASES.add(key);
    }

    /** Applies a packaged migration only to an exact, undrifted previous contract. */
    public static void ensureCrossStoreEgressUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","smartstock_schema_metadata")
                || tableExists(connection,"public","sync_cross_store_refresh")) return;
        String migration="database/migrations/v1_after/20261003173205_cross_store_egress_local.sql";
        List<String> previous=new ArrayList<>(localContractResources());previous.remove(migration);
        try {
            String resource=resourceFingerprint(previous);
            String catalog=catalogFingerprint(connection,List.of("public"),false);
            try(PreparedStatement p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
                p.setInt(1,BASELINE_VERSION);try(ResultSet r=p.executeQuery()){
                    if(!r.next() || (!resource.equals(r.getString(1))
                            && !resourceFingerprint(localContractResources()).equals(r.getString(1)))
                            || !catalog.equals(r.getString(2)))
                        throw new SQLException("Local schema drift blocks the cross-store egress migration.","55000");
                }
            }
            if(!connection.getAutoCommit())throw new SQLException("Cross-store schema upgrade needs an independent transaction.");
            connection.setAutoCommit(false);
            try {
                SqlScriptRunner.runResource(connection,migration);
                try(PreparedStatement p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                    p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                    p.setInt(3,BASELINE_VERSION);p.executeUpdate();
                }
                connection.commit();
            }catch(Exception ex){connection.rollback();throw ex;}
            finally{connection.setAutoCommit(true);}
        }catch(Exception ex){if(ex instanceof SQLException sql)throw sql;throw new SQLException("Cross-store egress migration failed.",ex);}
    }

    public static void ensureEmploymentPortalUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","employee_application_attachments"))return;
        try(PreparedStatement p=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            p.setInt(1,BASELINE_VERSION);try(ResultSet r=p.executeQuery()){if(!r.next()||!catalogFingerprint(connection,List.of("public"),false).equals(r.getString(1)))throw new SQLException("The local schema has drifted; application portal upgrade is blocked.","55000");}
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260909120000_employment_portal.sql"));
            try(PreparedStatement p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();if(e instanceof SQLException sql)throw sql;throw new SQLException("Application portal could not be installed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureEmployeeRegistrationUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","employee_registrations"))return;
        try(PreparedStatement p=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            p.setInt(1,BASELINE_VERSION);try(ResultSet r=p.executeQuery()){if(!r.next()||!catalogFingerprint(connection,List.of("public"),false).equals(r.getString(1)))throw new SQLException("The local schema has drifted; automatic employee registration installation is blocked.","55000");}
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260908120000_employee_registration.sql"));
            try(PreparedStatement p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();if(e instanceof SQLException sql)throw sql;throw new SQLException("Employee registration could not be installed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureProductVariantsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","product_groups"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic variant installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260906120000_product_variants.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Product variants could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureProductGroupBarcodesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","product_groups","additional_barcodes"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic group barcode installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260910120000_product_group_barcodes.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Group barcodes could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureInventoryItemColorUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","products","color"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic item color installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260910140000_inventory_item_color.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Item color could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureInventoryItemFlavorUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","products","flavor"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic item flavor installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260911120000_inventory_item_flavor.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Inventory item Flavor could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSaleReceiptVisibilityUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","company_customization","sale_receipt_visibility"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic receipt visibility installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260911010000_sale_receipt_visibility.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Receipt visibility could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSaleQuickPickItemTypesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","company_customization","sale_quick_pick_item_type_ids"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic sale quick-pick installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260911180000_sale_quick_pick_item_types.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Sale quick-pick preferences could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSaleQuickPickSizesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||(columnExists(connection,"public","company_customization","sale_quick_pick_size_item_type_ids")
                &&columnExists(connection,"public","company_customization","sale_quick_pick_photo_item_type_ids")))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next()||!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                    throw new SQLException("The local schema has drifted; automatic sale quick-pick size installation is blocked.","55000");
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260920120000_sale_quick_pick_sizes.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Sale quick-pick size preferences could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomItemSizeColorUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||(columnExists(connection,"public","custom_order_items","size")
                &&columnExists(connection,"public","custom_order_items","color")
                &&columnExists(connection,"public","custom_order_item_variants","size")
                &&columnExists(connection,"public","custom_order_item_variants","color")
                &&columnExists(connection,"public","custom_order_lines","item_size")
                &&columnExists(connection,"public","custom_order_lines","item_color")))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260918120000_custom_item_size_color.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom item size and color support could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomVariantBrandUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","custom_order_item_variants","brand_id"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260919120000_custom_variant_brand.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom variant brand support could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSameNameCustomVariantsUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","custom_order_item_variants"))return;
        try(PreparedStatement ps=connection.prepareStatement("SELECT 1 FROM pg_constraint WHERE conrelid='public.custom_order_item_variants'::regclass AND conname='custom_order_item_variants_item_name_uidx'");ResultSet rs=ps.executeQuery()){
            if(!rs.next())return;
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260924120000_allow_same_name_custom_variants.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Same-name custom variants could not be enabled.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCatalogPhotoGalleriesUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","products")||!tableExists(connection,"public","custom_order_items"))return;
        if(columnExists(connection,"public","products","additional_image_urls")
                &&columnExists(connection,"public","custom_order_items","additional_image_urls")
                &&columnExists(connection,"public","custom_order_item_variants","additional_image_urls"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260926120000_catalog_photo_galleries.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Catalog photo galleries could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCatalogStudioSharedReviewsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "products")
                || tableExists(connection, "public", "catalog_studio_reviews")) return;
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20261004120000_catalog_studio_shared_reviews.sql"));
            if (tableExists(connection, "public", "smartstock_schema_metadata"))
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                    ps.setString(1, resourceFingerprint(localContractResources()));
                    ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    ps.setInt(3, BASELINE_VERSION);
                    ps.executeUpdate();
                }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Shared catalog photo reviews could not be installed.", ex);
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    public static void ensureCustomOrderMediaUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","custom_orders")||!tableExists(connection,"public","custom_order_lines"))return;
        if(tableExists(connection,"public","custom_order_files")&&tableExists(connection,"public","custom_order_design_proofs")
                &&columnExists(connection,"public","company_customization","custom_order_file_limit_bytes"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261007120000_custom_order_media.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom order media could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomOrderSignatureControlsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "company_customization")
                || (columnExists(connection, "public", "company_customization", "custom_order_slip_show_team_member_signature")
                && columnExists(connection, "public", "company_customization", "custom_order_slip_show_customer_signature"))) return;
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20261008180000_custom_order_signature_controls.sql"));
            if (tableExists(connection, "public", "smartstock_schema_metadata")) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                    ps.setString(1, resourceFingerprint(localContractResources()));
                    ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    ps.setInt(3, BASELINE_VERSION);
                    ps.executeUpdate();
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Custom order signature controls could not be installed.", ex);
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    public static void ensureCustomOrderSpoilsUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","custom_order_lines")||tableExists(connection,"public","custom_order_spoils"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261008170000_custom_order_spoils.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();throw new SQLException("Custom order spoils could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomOrderDesignWorkspaceUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","custom_order_lines"))return;
        if(tableExists(connection,"public","custom_order_design_documents")
                &&columnExists(connection,"public","custom_order_items","template_width"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261008120000_custom_order_design_workspace.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom order design workspace could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureStudioDeviceAccessUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","devices")) return;
        if (tableExists(connection,"public","studio_device_clients") && columnExists(connection,"public","lan_api_sessions","client_application")) return;
        boolean auto=connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261008160000_studio_device_access.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata")) try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) { connection.rollback(); throw new SQLException("Studio device access could not be installed.",ex); }
        finally { connection.setAutoCommit(auto); }
    }

    public static void ensureCustomItemsInPosUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","custom_order_items")||!tableExists(connection,"public","sale_items"))return;
        boolean ready=columnExists(connection,"public","custom_order_items","sell_in_pos")
                &&columnExists(connection,"public","sale_items","catalog_source")
                &&columnExists(connection,"public","sale_items","custom_item_id")
                &&columnExists(connection,"public","sale_items","custom_variant_id")
                &&columnExists(connection,"public","sale_return_items","custom_item_id")
                &&columnExists(connection,"public","custom_order_item_movements","sale_item_id");
        if(ready)return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260921120000_custom_items_in_pos.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom items in normal sales could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerChargeAuthorizationUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||(tableExists(connection,"public","customer_charge_authorizations")
                &&columnExists(connection,"public","customer_accounts","require_charge_authorization")
                &&columnExists(connection,"public","company_customization","account_signature_retention_years")))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260907120000_customer_charge_authorizations.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();}
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Customer charge authorization support could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensurePublicationWorkspaceUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata") || tableExists(connection,"public","publication_projects")) return;
        String storedResource=null,storedCatalog=null;
        try(var p=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()){if(r.next()){storedResource=r.getString(1);storedCatalog=r.getString(2);}}
        }
        if(storedCatalog!=null && !storedCatalog.equals(catalogFingerprint(connection,List.of("public"),false)))throw new SQLException("The local schema has drifted; publication installation is blocked.","55000");
        boolean auto=connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261012120000_publication_workspace.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) { connection.rollback();throw new SQLException("Publication workspace could not be installed.",ex); }
        finally { connection.setAutoCommit(auto); }
    }

    public static void ensureCustomOrderHeldCartsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","custom_order_held_carts"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261011160000_custom_order_held_carts.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) {connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Held custom order carts could not be installed.",ex);} finally {connection.setAutoCommit(auto);}
    }

    public static void ensureShirtDesignerUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_items","is_shirt"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261013120000_shirt_designer.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Shirt designer upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSublimationUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_items","is_sublimation"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021150000_sublimation_products.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Sublimation catalog upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensurePrintServiceProductsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||(columnExists(connection,"public","custom_order_items","is_business_cards")&&columnExists(connection,"public","custom_order_items","is_large_format_printing")&&columnExists(connection,"public","custom_order_items","is_laser")))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021160000_print_service_products.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Print service catalog upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureStudioImageGenerationUpgrade(Connection connection) throws SQLException {
        ensureLocalColumnUpgrade(connection, "studio_image_gen_jobs", "reference_count",
                "database/migrations/v1_after/20261209140000_studio_image_gen.sql");
    }

    private static void ensureLocalColumnUpgrade(Connection connection, String table, String column,
                                                 String... migrations) throws SQLException {
        ensureLocalUpgrade(connection, table + "." + column,
                () -> columnExists(connection, "public", table, column), migrations);
    }

    @FunctionalInterface
    private interface LocalSchemaCheck {
        boolean ready() throws SQLException;
    }

    private static void ensureLocalUpgrade(Connection connection, String feature, LocalSchemaCheck check,
                                           String... migrations) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata") || check.ready()) return;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (var statement = connection.prepareStatement("""
                    SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata
                    WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE
                    """)) {
                statement.setInt(1, BASELINE_VERSION);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next() || !catalogFingerprint(connection, List.of("public"), false).equals(rows.getString(1))) {
                        throw new SQLException("Local schema drift blocks " + feature + " upgrade.", "55000");
                    }
                }
            }
            if (!check.ready()) {
                for (String migration : migrations) SqlScriptRunner.runResource(connection, migration);
                if (!check.ready()) throw new SQLException("Incomplete local migration for " + feature, "55000");
                try (var statement = connection.prepareStatement("""
                        UPDATE public.smartstock_schema_metadata
                        SET resource_fingerprint_sha256=?, catalog_fingerprint_sha256=?
                        WHERE schema_scope='LOCAL' AND baseline_version=?
                        """)) {
                    statement.setString(1, resourceFingerprint(localContractResources()));
                    statement.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    statement.setInt(3, BASELINE_VERSION);
                    if (statement.executeUpdate() != 1) throw new SQLException("Local schema metadata is missing.");
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Local schema upgrade failed for " + feature + ".", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void ensureSalesDocumentUsdUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || columnExists(connection, "public", "invoices", "usd_exchange_rate")) return;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (var ps = connection.prepareStatement("""
                    SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata
                    WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE
                    """)) {
                ps.setInt(1, BASELINE_VERSION);
                try (var rows = ps.executeQuery()) {
                    if (!rows.next() || !catalogFingerprint(connection, List.of("public"), false).equals(rows.getString(1))) {
                        throw new SQLException("Local schema drift blocks the sales document currency upgrade.", "55000");
                    }
                }
            }
            if (!columnExists(connection, "public", "invoices", "usd_exchange_rate")) {
                SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261130120000_sales_document_usd.sql");
                try (var ps = connection.prepareStatement("""
                        UPDATE public.smartstock_schema_metadata
                        SET resource_fingerprint_sha256=?, catalog_fingerprint_sha256=?
                        WHERE schema_scope='LOCAL' AND baseline_version=?
                        """)) {
                    ps.setString(1, resourceFingerprint(localContractResources()));
                    ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    ps.setInt(3, BASELINE_VERSION);
                    ps.executeUpdate();
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Sales document currency upgrade failed.", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void ensureCustomOrderStoreExpensesUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || columnExists(connection, "public", "expenses", "signature_png")) return;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (var ps = connection.prepareStatement("""
                    SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata
                    WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE
                    """)) {
                ps.setInt(1, BASELINE_VERSION);
                try (var rows = ps.executeQuery()) {
                    if (!rows.next() || !catalogFingerprint(connection, List.of("public"), false).equals(rows.getString(1))) {
                        throw new SQLException("Local schema drift blocks the custom order store expense upgrade.", "55000");
                    }
                }
            }
            if (!columnExists(connection, "public", "expenses", "signature_png")) {
                SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261127150000_custom_order_store_expenses.sql");
                try (var ps = connection.prepareStatement("""
                        UPDATE public.smartstock_schema_metadata
                        SET resource_fingerprint_sha256=?, catalog_fingerprint_sha256=?
                        WHERE schema_scope='LOCAL' AND baseline_version=?
                        """)) {
                    ps.setString(1, resourceFingerprint(localContractResources()));
                    ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    ps.setInt(3, BASELINE_VERSION);
                    ps.executeUpdate();
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Custom order store expense upgrade failed.", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void ensureStoreExpenseCheckoutUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || columnExists(connection, "public", "stock_ledger_entries", "expense_checkout_id")) return;
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20261125200000_store_expense_checkout.sql"));
            try (var ps = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,
                        catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?
                    """)) {
                ps.setString(1, resourceFingerprint(localContractResources()));
                ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                ps.setInt(3, BASELINE_VERSION);
                ps.executeUpdate();
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Store expense checkout upgrade failed.", ex);
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    public static void ensureHistoricalStockLossUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata") || columnExists(connection,"public","stock_ledger_entries","source_movement_id"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261022120000_historical_stock_losses.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Historical stock loss import failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureStockLedgerUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata") || tableExists(connection,"public","stock_ledger_entries"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021180000_stock_ledgers.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Stock ledger upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSingleCustomItemCategoryUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        try(var p=connection.prepareStatement("SELECT 1 FROM pg_constraint WHERE conrelid='public.custom_order_items'::regclass AND conname='custom_item_single_category'");var rows=p.executeQuery()){if(rows.next())return;}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021170000_single_custom_item_category.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Print service catalog upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    static void ensureCustomItemHeatingSettingsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || columnExists(connection, "public", "custom_order_items", "heating_settings")) return;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (var statement = connection.prepareStatement("""
                    SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata
                    WHERE schema_scope='LOCAL' AND baseline_version=? FOR UPDATE
                    """)) {
                statement.setInt(1, BASELINE_VERSION);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next() || !catalogFingerprint(connection, List.of("public"), false).equals(rows.getString(1))) {
                        throw new SQLException("Local schema drift blocks the heating settings upgrade.", "55000");
                    }
                }
            }
            SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261127130000_custom_item_heating_settings.sql");
            try (var statement = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=?
                    """)) {
                statement.setString(1, resourceFingerprint(localContractResources()));
                statement.setString(2, catalogFingerprint(connection, List.of("public"), false));
                statement.setInt(3, BASELINE_VERSION);
                statement.executeUpdate();
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Custom item heating settings upgrade failed.", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    public static void ensureCustomerCreditHoldsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || tableExists(connection, "public", "customer_credit_holds")) return;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20261130140000_customer_credit_holds.sql"));
            try (var update = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,
                        catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?
                    """)) {
                update.setString(1, resourceFingerprint(localContractResources()));
                update.setString(2, catalogFingerprint(connection, List.of("public"), false));
                update.setInt(3, BASELINE_VERSION);
                update.executeUpdate();
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw new SQLException("Customer credit hold upgrade failed.", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    public static void ensureCustomerAccountMergesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","customer_account_merges"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261019130000_customer_account_merges.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Customer account merge upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureBalanceSheetWorkspacesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","balance_sheet_workspaces"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261025160000_balance_sheet_workspaces.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Balance sheet history upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    private static void ensureCustomOrderAmendmentsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","custom_orders")) return;
        try (var p=connection.prepareStatement("""
                SELECT 1 FROM pg_constraint
                WHERE conrelid='public.custom_orders'::regclass AND conname='custom_orders_payment_balance_chk'
                """); var r=p.executeQuery()) {
            if (r.next()) return;
        }
        try {
            SqlScriptRunner.runResource(connection,"database/migrations/v1_after/20261204120000_custom_order_amendments.sql");
        } catch (java.io.IOException e) {
            throw new SQLException("Could not load the custom order amendments migration.",e);
        }
    }

    private static void ensureOneTimeCustomOrderCustomerUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")) return;
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM pg_attribute
                WHERE attrelid = 'public.custom_orders'::regclass AND attname = 'customer_id' AND attnotnull
                """); var rows = statement.executeQuery()) {
            if (!rows.next()) return;
        }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(ONE_TIME_CUSTOMER_MIGRATION));
            try (var statement = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256 = ?, catalog_fingerprint_sha256 = ?
                    WHERE schema_scope = 'LOCAL' AND baseline_version = ?
                    """)) {
                statement.setString(1, resourceFingerprint(localContractResources()));
                statement.setString(2, catalogFingerprint(connection, List.of("public"), false));
                statement.setInt(3, BASELINE_VERSION);
                statement.executeUpdate();
            }
            connection.commit();
        } catch (Exception failure) {
            connection.rollback();
            throw new SQLException("One-time custom-order customer upgrade failed.", failure);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void ensurePhoneMinutesOptionalPhoneUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")) return;
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM pg_constraint
                WHERE conrelid = 'public.phone_minutes_sales'::regclass
                  AND conname = 'phone_minutes_destination_phone_by_customer'
                """); var rows = statement.executeQuery()) {
            if (rows.next()) return;
        }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20261107120000_phone_minutes_optional_account_phone.sql"));
            try (var statement = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256 = ?, catalog_fingerprint_sha256 = ?
                    WHERE schema_scope = 'LOCAL' AND baseline_version = ?
                    """)) {
                statement.setString(1, resourceFingerprint(localContractResources()));
                statement.setString(2, catalogFingerprint(connection, List.of("public"), false));
                statement.setInt(3, BASELINE_VERSION);
                statement.executeUpdate();
            }
            connection.commit();
        } catch (Exception failure) {
            connection.rollback();
            throw new SQLException("Optional destination phone upgrade failed.", failure);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    public static void ensurePhoneMinutesWebUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","phone_minutes_web_requests"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261105183000_phone_minutes_web.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Phone minutes upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensurePhoneMinutesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","phone_minutes_sales"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261105120000_phone_minutes.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Phone minutes upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSalesTasksUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","sales_tasks"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261025120000_sales_tasks.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Sales tasks upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSalesTaskAsapUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","sales_tasks","due_asap"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261025140000_sales_task_asap.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Sales tasks upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureRemovedCustomerPhonesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        try(var p=connection.prepareStatement("SELECT 1 FROM pg_trigger WHERE tgrelid='public.customer_accounts'::regclass AND tgname='customer_phone_release'");var r=p.executeQuery()) {
            if(r.next())return;
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261024120000_release_removed_customer_phones.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Removed customer phone upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureAdditionalCustomerPhonesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                || !tableExists(connection,"public","customer_accounts"))return;
        if(columnExists(connection,"public","customer_accounts","additional_phone_2_label"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261119120000_customer_additional_phones.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));
                p.setString(2,catalogFingerprint(connection,List.of("public"),false));
                p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Additional customer phones upgrade failed.",e);}
        finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerPhoneOwnershipUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","customer_phone_ownership"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261019120000_customer_phone_ownership.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Customer phone ownership upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerTypeAccountClassificationUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||!columnExists(connection,"public","customer_accounts","is_business"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261116160000_customer_type_account_classification.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Customer type account-classification upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerCustomOrderDepositExemptionUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","customer_accounts","custom_order_deposit_exempt"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261016160000_customer_custom_order_deposit_exemption.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Customer custom-order deposit exemption upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomOrderCallStatusUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        try(var p=connection.prepareStatement("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='public.custom_order_lines'::regclass AND conname='custom_order_lines_delivery_status_chk'");var r=p.executeQuery()) {
            if(r.next() && r.getString(1).contains("'CALLED'") && r.getString(1).contains("'CALLED_NO_ANSWER'"))return;
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261019160000_custom_order_call_status.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Custom order call status upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomOrderProductionStepsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        try(var p=connection.prepareStatement("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='public.custom_order_lines'::regclass AND conname='custom_order_lines_production_status_chk'");var r=p.executeQuery()) {
            if(r.next() && r.getString(1).contains("'STARTED'") && r.getString(1).contains("'WAITING_FOR_APPROVAL'"))return;
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261017120000_custom_order_production_steps.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Custom order production steps upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureProductMergesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","product_merges"))return;
        if(!connection.getAutoCommit())throw new SQLException("Product merge installation requires an independent transaction.","25000");
        try(var p=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                if(!r.next()||!catalogFingerprint(connection,List.of("public"),false).equals(r.getString(1)))
                    throw new SQLException("Schema drift blocks the product merge upgrade.","55000");
            }
        }
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runResource(connection,"database/migrations/v1_after/20261113150000_product_merges.sql");
            try(var p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Product merge installation failed.",ex);}
        finally{connection.setAutoCommit(true);}
    }

    public static void ensureProductAdDraftsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","product_ad_drafts","rejection_reason"))return;
        if(!connection.getAutoCommit())throw new SQLException("Ad draft installation requires an independent transaction.","25000");
        try(var p=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                if(!r.next()||!catalogFingerprint(connection,List.of("public"),false).equals(r.getString(1)))
                    throw new SQLException("Schema drift blocks the ad draft upgrade.","55000");
            }
        }
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runResource(connection,"database/migrations/v1_after/20261115120000_product_ad_drafts.sql");
            SqlScriptRunner.runResource(connection,"database/migrations/v1_after/20261115130000_product_ad_rejection_reason.sql");
            try(var p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Ad draft installation failed.",ex);}
        finally{connection.setAutoCommit(true);}
    }

    public static void ensureProductTagsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","product_tags"))return;
        if(!connection.getAutoCommit())throw new SQLException("Product tag installation requires an independent transaction.","25000");
        try(var p=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
            p.setInt(1,BASELINE_VERSION);try(var r=p.executeQuery()) {
                if(!r.next()||!catalogFingerprint(connection,List.of("public"),false).equals(r.getString(1)))
                    throw new SQLException("Schema drift blocks the product tag upgrade.","55000");
            }
        }
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runResource(connection,"database/migrations/v1_after/20261123120000_product_tags.sql");
            try(var p=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Product tag installation failed.",ex);}
        finally{connection.setAutoCommit(true);}
    }

    public static void ensureCatalogSyncIdentityUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","catalog_source_ids"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261018220000_catalog_sync_identity.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Catalog synchronization identity upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureDisplayDevicesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        try(var p=connection.prepareStatement("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='public.devices'::regclass AND conname='devices_access_mode_check'");var rs=p.executeQuery()){
            if(rs.next() && rs.getString(1).contains("DISPLAY"))return;
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261030120000_display_devices.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Display device upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensurePrintPresetGuidesUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_print_size_presets","guide_height_in"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261026120000_print_preset_guide_sizes.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Print preset guide sizes upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensurePrintMaterialColorsUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_print_materials","available_colors"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261016120000_print_material_colors.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Print material colors upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureDailyHalfDaysUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","employee_daily_pay_days"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261015120000_daily_half_days.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Daily half-day upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomItemArchivingUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_items","is_archived"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261011140000_custom_item_archiving.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) {connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom item archiving could not be installed.",ex);} finally {connection.setAutoCommit(auto);}
    }

    public static void ensureLoyaltyUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","loyalty_settings"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021190000_customer_loyalty.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Loyalty upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }
    public static void ensureOverseasCashUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","cash_drawers","handles_overseas_cash"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021140000_overseas_cash.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Overseas cash upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }
    public static void ensureOverseasDigitalUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","overseas_order_lines","digital"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261122230000_overseas_digital_items.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Overseas digital items upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }
    public static void ensureOverseasSellersUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","overseas_order_lines","seller"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021130000_overseas_sellers.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Overseas seller upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }
    public static void ensureOverseasOrdersUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","overseas_orders"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261021120000_overseas_orders.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        }catch(Exception e){connection.rollback();throw new SQLException("Overseas orders upgrade failed.",e);}finally{connection.setAutoCommit(auto);}
    }
    public static void ensureRosehallCustomStockCorrection(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","custom_inventory_legacy_migration"))return;
        boolean auto=connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            if(!columnExists(connection,"public","custom_inventory_legacy_migration","rosehall_stock_corrected_at")) {
                SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261125120000_rosehall_custom_stock_correction.sql"));
                try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                    p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
                }
            }
            var config=data.DatabaseConfig.load();
            if(data.EnvironmentProfile.active()==data.EnvironmentProfile.PRODUCTION
                    && config.mode()==data.DatabaseMode.SERVER && Integer.valueOf(2).equals(config.locationId())) {
                SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/maintenance/rosehall_custom_stock_correction.sql"));
            }
            if(auto)connection.commit();
        }catch(Exception e){if(auto)connection.rollback();throw new SQLException("Rosehall custom stock correction failed; no partial correction was committed.",e);}
        finally{if(auto)connection.setAutoCommit(true);}
    }

    public static void ensureCustomInventoryStoreUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        boolean auto=connection.getAutoCommit();
        if(!tableExists(connection,"public","custom_item_inventory")) {
            connection.setAutoCommit(false);
            try {
                SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261116120000_custom_inventory_per_store.sql"));
                try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                    p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
                }
                if(auto)connection.commit();
            }catch(Exception e){if(auto)connection.rollback();throw new SQLException("Store-specific custom inventory could not be installed.",e);}finally{if(auto)connection.setAutoCommit(true);}
        }
        Integer local=data.DatabaseConfig.load().locationId();
        if(local==null||local<=0)return;
        try(var p=connection.prepareStatement("SELECT 1 FROM custom_inventory_legacy_migration");var r=p.executeQuery()){if(r.next())return;}
        try(var p=connection.prepareStatement("SELECT 1 FROM locations WHERE location_id=?")){p.setInt(1,local);try(var r=p.executeQuery()){if(!r.next())return;}}
        connection.setAutoCommit(false);
        try {CustomItemStockService.migrateLegacy(connection,local);if(auto)connection.commit();}
        catch(SQLException e){if(auto)connection.rollback();throw e;}finally{if(auto)connection.setAutoCommit(true);}
    }

    public static void ensureCustomOrderInventoryUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_lines","inventory_product_id"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261022180000_custom_order_inventory_products.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) {connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom order inventory could not be installed.",ex);} finally {connection.setAutoCommit(auto);}
    }

    public static void ensureCustomOrderQuickPicksUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_order_lines","quick_pick_snapshot"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261130130000_custom_order_quick_picks.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) {connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Custom Order Quick Picks could not be installed.",ex);} finally {connection.setAutoCommit(auto);}
    }

    public static void ensureCustomOrderPendingPricingUpgrade(Connection connection)throws SQLException {
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","custom_orders","pricing_state"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261011120000_custom_order_pending_pricing.sql"));
            try(var p=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                p.setString(1,resourceFingerprint(localContractResources()));p.setString(2,catalogFingerprint(connection,List.of("public"),false));p.setInt(3,BASELINE_VERSION);p.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) {connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Pending order pricing could not be installed.",ex);} finally {connection.setAutoCommit(auto);}
    }

    public static void ensureAutomaticCustomerDiscountUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")||(columnExists(connection,"public","customer_accounts","sales_discount_enabled")&&columnExists(connection,"public","customer_accounts","invoice_discount_enabled")&&columnExists(connection,"public","customer_accounts","custom_order_discount_enabled")&&columnExists(connection,"public","sales","customer_discount_applied")&&columnExists(connection,"public","quotations","customer_discount_applied")&&columnExists(connection,"public","invoices","customer_discount_applied")&&columnExists(connection,"public","custom_orders","customer_discount_applied")))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260911150000_automatic_customer_discounts.sql"));try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();}connection.commit();}catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Automatic customer discounts could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCashDrawerCountHistoryUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","cash_drawer_count_events"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260904150000_cash_drawer_count_history.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();}
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Cash drawer count history could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureSchedulerLinkEmailUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "company_customization")
                || !tableExists(connection, "public", "scheduler_web_runtime")) return;
        ensureLocalUpgrade(connection, "scheduler link email", () ->
                        columnExists(connection, "public", "company_customization", "scheduler_link_email_enabled")
                        && columnExists(connection, "public", "company_customization", "scheduler_link_notification_email")
                        && columnExists(connection, "public", "scheduler_web_runtime", "last_notified_origin")
                        && columnExists(connection, "public", "scheduler_web_runtime", "last_notified_recipient"),
                "database/migrations/v1_after/20260904120000_scheduler_link_email_notifications.sql");
    }

    public static void ensureWhatsAppSalesDocumentsUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "customer_accounts")) return;
        ensureLocalUpgrade(connection, "WhatsApp sales documents", () ->
                        columnExists(connection, "public", "customer_accounts", "whatsapp_opt_in")
                        && columnExists(connection, "public", "customer_accounts", "whatsapp_consent_phone")
                        && columnExists(connection, "public", "customer_accounts", "whatsapp_consent_at")
                        && columnExists(connection, "public", "customer_accounts", "whatsapp_consent_by_user_id")
                        && tableExists(connection, "public", "whatsapp_configuration")
                        && tableExists(connection, "public", "whatsapp_outbox"),
                "database/migrations/v1_after/20260903120000_whatsapp_sales_documents.sql");
    }

    public static void ensureProductArchivingUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","products")||!tableExists(connection,"public","permissions"))return;
        boolean ready=columnExists(connection,"public","products","archived_at")
                &&columnExists(connection,"public","products","archived_by_user_id")
                &&columnExists(connection,"public","products","archive_reason")
                &&tableExists(connection,"public","product_lifecycle_audit");
        if(ready)return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260831170000_product_archiving.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=?
                    """)){
                ps.setString(1,resourceFingerprint(localContractResources()));
                ps.setString(2,catalogFingerprint(connection,List.of("public"),false));
                ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){
            connection.rollback();
            if(ex instanceof SQLException sql)throw sql;
            throw new SQLException("Product archiving schema could not be installed.",ex);
        }finally{connection.setAutoCommit(auto);}
    }

    public static void ensureCustomerPhotoCardExpiryUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","customer_accounts")||!tableExists(connection,"public","customer_types"))return;
        if(columnExists(connection,"public","customer_accounts","customer_photo_url")
                &&columnExists(connection,"public","customer_accounts","customer_card_issued_on")
                &&columnExists(connection,"public","customer_accounts","customer_card_expires_on"))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260830120000_customer_photos_card_expiry_government.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Customer photos and card expiry could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureWalletTemplateUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "company_customization")
                || (columnExists(connection, "public", "company_customization", "wallet_template_json")
                && columnExists(connection, "public", "employee_wallet_enrollments", "location_id"))) return;
        String storedCatalog = null;
        if (tableExists(connection, "public", "smartstock_schema_metadata")) {
            try (PreparedStatement ps = connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setInt(1, BASELINE_VERSION);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) storedCatalog = rs.getString(1); }
            }
        }
        if (storedCatalog != null && !storedCatalog.equals(catalogFingerprint(connection, List.of("public"), false)))
            throw new SQLException("Local schema drift blocks Wallet template installation.", "55000");
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource("database/migrations/v1_after/20260831150000_wallet_template.sql"));
            if (storedCatalog != null) try (PreparedStatement ps = connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")) {
                ps.setString(1, resourceFingerprint(localContractResources()));
                ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                ps.setInt(3, BASELINE_VERSION); ps.executeUpdate();
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("Wallet template could not be installed.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    public static void ensureAppleWalletBadgeUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","users")
                || (tableExists(connection,"public","employee_wallet_credentials")
                && tableExists(connection,"public","employee_wallet_enrollments")))return;
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260831120000_apple_wallet_badges.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata"))try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources()));ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.executeUpdate();
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("Apple Wallet badge tables could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    public static void ensureWalletSessionAuthSourcesUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "lan_api_sessions")) return;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT pg_get_constraintdef(oid, true)
                FROM pg_constraint
                WHERE conrelid='public.lan_api_sessions'::regclass
                  AND conname='lan_api_sessions_auth_source_check'
                """); ResultSet rs = ps.executeQuery()) {
            if (rs.next() && rs.getString(1).contains("WALLET_BARCODE")) return;
        }
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260902170000_wallet_session_auth_sources.sql"));
            if (tableExists(connection, "public", "smartstock_schema_metadata")) {
                try (PreparedStatement ps = connection.prepareStatement("""
                        UPDATE public.smartstock_schema_metadata
                        SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                        WHERE schema_scope='LOCAL' AND baseline_version=?
                        """)) {
                    ps.setString(1, resourceFingerprint(localContractResources()));
                    ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                    ps.setInt(3, BASELINE_VERSION);
                    ps.executeUpdate();
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("Wallet session authentication sources could not be installed.", ex);
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    public static void ensureWalletLocationRelevanceUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "locations")
                || (columnExists(connection, "public", "locations", "wallet_relevance_latitude")
                && columnExists(connection, "public", "locations", "wallet_relevance_longitude"))) return;
        boolean auto=connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260902180000_wallet_location_relevance.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata")) try(PreparedStatement ps=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setString(1,resourceFingerprint(localContractResources())); ps.setString(2,catalogFingerprint(connection,List.of("public"),false)); ps.setInt(3,BASELINE_VERSION); ps.executeUpdate();
            }
            connection.commit();
        } catch(Exception ex) { connection.rollback(); if(ex instanceof SQLException sql) throw sql; throw new SQLException("Wallet location relevance could not be installed.",ex); }
        finally { connection.setAutoCommit(auto); }
    }

    /** Installs the owner scheduler through the ordered local migration and advances metadata. */
    public static void ensureSchedulerWebUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection,"public","smartstock_schema_metadata")
                || !tableExists(connection,"public","mobile_permissions")
                || !tableExists(connection,"public","role_mobile_permissions")) return;
        boolean installed=tableExists(connection,"public","scheduler_web_runtime")
                && tableExists(connection,"public","scheduler_web_sessions")
                && tableExists(connection,"public","scheduler_web_devices")
                && tableExists(connection,"public","scheduler_web_auth_attempts")
                && tableExists(connection,"public","scheduler_web_idempotency");
        String storedResource,storedCatalog;
        try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;storedResource=rs.getString(1);storedCatalog=rs.getString(2);}
        }
        String expected;try{expected=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        String actual=catalogFingerprint(connection,List.of("public"),false);
        if(installed&&expected.equals(storedResource)&&actual.equals(storedCatalog))return;
        if(!actual.equals(storedCatalog))throw new SQLException("The local schema has drifted; automatic scheduler web installation is blocked.","55000");
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);
        try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260828190000_scheduler_web_app.sql"));
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260831210000_scheduler_web_devices.sql"));
            try(PreparedStatement ps=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                ps.setString(1,expected);ps.setString(2,catalogFingerprint(connection,List.of("public"),false));ps.setInt(3,BASELINE_VERSION);ps.setString(4,storedResource);
                if(ps.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during scheduler web installation.");
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The scheduler web schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void ensureCustomItemPermissionNameUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || !tableExists(connection, "public", "permissions")) return;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT 1 FROM public.permissions
                WHERE permission_key='MANAGE_CUSTOM_ORDER_ITEMS'
                  AND permission_name='Add/Edit Custom Items'
                """)) {
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) return; }
        }
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260919180000_name_custom_item_permission.sql"));
            try (PreparedStatement ps = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=?
                    """)) {
                ps.setString(1, resourceFingerprint(localContractResources()));
                ps.setString(2, catalogFingerprint(connection, List.of("public"), false));
                ps.setInt(3, BASELINE_VERSION);
                ps.executeUpdate();
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("Custom item permission label could not be updated.", ex);
        } finally { connection.setAutoCommit(auto); }
    }

    /** Repairs the incomplete v1 permission seed and advances existing local metadata. */
    private static void ensureBuiltinPermissionsUpgrade(Connection connection)
            throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || !tableExists(connection, "public", "permissions")
                || !tableExists(connection, "public", "roles")
                || !tableExists(connection, "public", "role_permissions")) return;
        String storedResource;
        String storedCatalog;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256
                FROM public.smartstock_schema_metadata
                WHERE schema_scope='LOCAL' AND baseline_version=?
                """)) {
            statement.setInt(1, BASELINE_VERSION);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return;
                storedResource = rows.getString(1);
                storedCatalog = rows.getString(2);
            }
        }
        String actualCatalog = catalogFingerprint(connection, List.of("public"), false);
        if (!actualCatalog.equals(storedCatalog)) {
            throw new SQLException("The local schema has drifted; automatic built-in permission repair is blocked.", "55000");
        }
        String expectedResource;
        try {
            expectedResource = resourceFingerprint(localContractResources());
        } catch (Exception ex) {
            throw new SQLException("The packaged local schema is unreadable.", ex);
        }
        if (expectedResource.equals(storedResource) && builtinAdminPermissionsComplete(connection)) {
            return;
        }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260820220000_complete_builtin_permissions.sql"));
            // This permission-only migration has no table/column marker. Existing
            // stores must apply it before checking the current required catalog.
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20261008190000_manual_custom_order_entry.sql"));
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261011120100_custom_order_pending_pricing_permissions.sql"));
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261108120000_smartdrive_permission.sql"));
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261112120000_order_payment_reversal_permission.sql"));
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261125140000_document_cancellation_permissions.sql"));
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20261122120100_store_key_permissions_cloud.sql"));
            // Releases before the template queue need its original ADMIN grants
            // before applying the newer record and reprint permissions.
            SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261019150100_studio_submission_permissions.sql");
            SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261127120000_smartstudio_record_permissions.sql");
            SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261209140100_studio_image_gen_permission_cloud.sql");
            SqlScriptRunner.runResource(connection, "database/migrations/v1_after/20261201120000_order_workflow_permissions.sql");
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=?
                      AND resource_fingerprint_sha256=? AND catalog_fingerprint_sha256=?
                    """)) {
                update.setString(1, expectedResource);
                update.setString(2, catalogFingerprint(connection, List.of("public"), false));
                update.setInt(3, BASELINE_VERSION);
                update.setString(4, storedResource);
                update.setString(5, storedCatalog);
                if (update.executeUpdate() != 1) {
                    throw new SQLException("Local schema metadata changed during built-in permission repair.");
                }
            }
            if (!builtinAdminPermissionsComplete(connection)) {
                throw new SQLException("The built-in ADMIN permission repair did not complete.");
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The built-in permissions could not be repaired.", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static boolean builtinAdminPermissionsComplete(Connection connection)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT 1 FROM public.permissions
                    WHERE UPPER(permission_key)=?
                )
                """)) {
            for (String permissionKey : REQUIRED_BUILTIN_PERMISSION_KEYS) {
                statement.setString(1, permissionKey);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next() || !rows.getBoolean(1)) return false;
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COUNT(*) = 0
                FROM public.permissions permission
                WHERE NOT EXISTS (
                    SELECT 1
                    FROM public.roles role
                    JOIN public.role_permissions assignment
                      ON assignment.role_id=role.role_id
                    WHERE UPPER(role.role_name)='ADMIN'
                      AND assignment.permission_id=permission.permission_id
                )
                """); ResultSet rows = statement.executeQuery()) {
            return rows.next() && rows.getBoolean(1);
        }
    }

    private static void ensureFirstAdminSetupUpgrade(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")
                || tableExists(connection, "public", "smartstock_first_admin_setup")) return;
        String storedResource;
        String storedCatalog;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256
                FROM public.smartstock_schema_metadata
                WHERE schema_scope='LOCAL' AND baseline_version=?
                """)) {
            ps.setInt(1, BASELINE_VERSION);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return;
                storedResource = rs.getString(1);
                storedCatalog = rs.getString(2);
            }
        }
        String actualCatalog = catalogFingerprint(connection, List.of("public"), false);
        if (!actualCatalog.equals(storedCatalog)) {
            throw new SQLException("The local schema has drifted; automatic first-administrator setup installation is blocked.", "55000");
        }
        String expectedResource;
        try {
            expectedResource = resourceFingerprint(localContractResources());
        } catch (Exception ex) {
            throw new SQLException("The packaged local schema is unreadable.", ex);
        }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            SqlScriptRunner.runSql(connection, SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260820170000_first_admin_setup_state.sql"));
            String nextCatalog = catalogFingerprint(connection, List.of("public"), false);
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=?
                      AND resource_fingerprint_sha256=? AND catalog_fingerprint_sha256=?
                    """)) {
                update.setString(1, expectedResource);
                update.setString(2, nextCatalog);
                update.setInt(3, BASELINE_VERSION);
                update.setString(4, storedResource);
                update.setString(5, storedCatalog);
                if (update.executeUpdate() != 1) {
                    throw new SQLException("Local first-administrator setup metadata changed during upgrade.");
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            if (ex instanceof SQLException sql) throw sql;
            throw new SQLException("The first-administrator setup state could not be installed.", ex);
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void ensureOneDriveImageUpgrade(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","image_assets"))return;
        boolean providerUpgrade=!columnExists(connection,"public","image_assets","cloud_provider");
        boolean sharedConfigurationUpgrade=!tableExists(connection,"public","image_cloud_configuration");
        String expectedResource;
        try{expectedResource=resourceFingerprint(localContractResources());}
        catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        String storedResource=null,storedCatalog=null;
        if(tableExists(connection,"public","smartstock_schema_metadata")){
            try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(rs.next()){storedResource=rs.getString(1);storedCatalog=rs.getString(2);}}
            }
        }
        String actualBefore=catalogFingerprint(connection,List.of("public"),false);
        if(!providerUpgrade&&!sharedConfigurationUpgrade){
            // A later migration may already have changed the catalog while its
            // contract metadata is still being reconciled below.  Once the
            // OneDrive objects themselves are complete, this older upgrade
            // must not block those newer idempotent migrations from running.
            if(storedResource!=null&&!expectedResource.equals(storedResource)
                    &&(storedCatalog==null||actualBefore.equals(storedCatalog))){
                try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=? AND catalog_fingerprint_sha256=?")){
                    update.setString(1,expectedResource);update.setInt(2,BASELINE_VERSION);update.setString(3,storedResource);update.setString(4,actualBefore);
                    if(update.executeUpdate()!=1)throw new SQLException("Local OneDrive schema metadata changed during normalization.");
                }
            }
            return;
        }
        if(storedCatalog!=null&&!actualBefore.equals(storedCatalog))
            throw new SQLException("The local schema has drifted; automatic OneDrive image installation is blocked.","55000");
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{
            if(providerUpgrade)SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260819120000_onedrive_image_provider.sql"));
            if(sharedConfigurationUpgrade)SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource(
                    "database/migrations/v1_after/20260819230000_onedrive_shared_identifiers.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata")){
                String catalog=catalogFingerprint(connection,List.of("public"),false);
                try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                    update.setString(1,expectedResource);update.setString(2,catalog);update.setInt(3,BASELINE_VERSION);update.executeUpdate();
                }
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The OneDrive image schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void upgradeStoreTransferUuid(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")
                ||columnExists(connection,"public","store_transfers","transfer_uuid"))return;
        String stored,catalog;try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;stored=rs.getString(1);catalog=rs.getString(2);}}
        if(!catalogFingerprint(connection,List.of("public"),false).equals(catalog))throw new SQLException("The local schema has drifted; automatic store-transfer UUID installation is blocked.","55000");
        String resource;try{resource=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260811233000_add_store_transfer_uuid.sql"));String next=catalogFingerprint(connection,List.of("public"),false);try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){update.setString(1,resource);update.setString(2,next);update.setInt(3,BASELINE_VERSION);update.setString(4,stored);if(update.executeUpdate()!=1)throw new SQLException("Local store-transfer metadata changed during upgrade.");}connection.commit();}catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The store-transfer UUID schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void upgradeCrossStoreTimeClockIdentity(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","employee_time_clock")
                ||(columnExists(connection,"public","employee_time_clock","clock_uuid")
                &&columnExists(connection,"public","payroll_payments","sync_uuid")))return;
        if(tableExists(connection,"public","smartstock_schema_metadata")){
            try(PreparedStatement ps=connection.prepareStatement("SELECT catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
                ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){
                    if(rs.next()&&!catalogFingerprint(connection,List.of("public"),false).equals(rs.getString(1)))
                        throw new SQLException("The local schema has drifted; automatic cross-store time-clock installation is blocked.","55000");
                }
            }
        }
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260811233200_add_cross_store_time_clock_identity.sql"));
            if(tableExists(connection,"public","smartstock_schema_metadata")){
                String resource=resourceFingerprint(localContractResources()),next=catalogFingerprint(connection,List.of("public"),false);
                try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                    update.setString(1,resource);update.setString(2,next);update.setInt(3,BASELINE_VERSION);update.executeUpdate();
                }
            }
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The cross-store time-clock identity schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void upgradeQuotationCustomItems(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")||columnExists(connection,"public","quotations","production_due_date"))return;
        String stored,catalog;try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;stored=rs.getString(1);catalog=rs.getString(2);}}
        if(!catalogFingerprint(connection,List.of("public"),false).equals(catalog))throw new SQLException("The local schema has drifted; automatic quotation custom-item installation is blocked.","55000");
        String resource;try{resource=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260811230000_add_custom_items_to_quotations.sql"));String next=catalogFingerprint(connection,List.of("public"),false);try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){update.setString(1,resource);update.setString(2,next);update.setInt(3,BASELINE_VERSION);update.setString(4,stored);if(update.executeUpdate()!=1)throw new SQLException("Local quotation custom-item metadata changed during upgrade.");}connection.commit();}catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The quotation custom-item schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void upgradeRegisterTransfers(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","register_transfers"))return;
        String stored,catalog;try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;stored=rs.getString(1);catalog=rs.getString(2);}}
        if(!catalogFingerprint(connection,List.of("public"),false).equals(catalog))throw new SQLException("The local schema has drifted; automatic register-transfer installation is blocked.","55000");
        String resource;try{resource=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260811190000_add_register_transfers.sql"));
            String next=catalogFingerprint(connection,List.of("public"),false);try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                update.setString(1,resource);update.setString(2,next);update.setInt(3,BASELINE_VERSION);update.setString(4,stored);if(update.executeUpdate()!=1)throw new SQLException("Local register-transfer metadata changed during upgrade.");}
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The register-transfer schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void upgradeCustomVariantBarcodes(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata")||tableExists(connection,"public","custom_order_item_variant_barcodes"))return;
        String stored,catalog;try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;stored=rs.getString(1);catalog=rs.getString(2);}}
        if(!catalogFingerprint(connection,List.of("public"),false).equals(catalog))throw new SQLException("The local schema has drifted; automatic custom variant barcode installation is blocked.","55000");
        String resource;try{resource=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try{
            SqlScriptRunner.runSql(connection,SqlScriptRunner.readResource("database/migrations/v1_after/20260811220000_add_custom_variant_barcodes.sql"));
            String next=catalogFingerprint(connection,List.of("public"),false);try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                update.setString(1,resource);update.setString(2,next);update.setInt(3,BASELINE_VERSION);update.setString(4,stored);if(update.executeUpdate()!=1)throw new SQLException("Local schema metadata changed during custom variant barcode installation.");}
            connection.commit();
        }catch(Exception ex){connection.rollback();if(ex instanceof SQLException sql)throw sql;throw new SQLException("The custom variant barcode schema could not be installed.",ex);}finally{connection.setAutoCommit(auto);}
    }

    private static void upgradeCustomOrderCreditSeparation(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","customer_account_transactions"))return;
        boolean transactionReady=columnExists(connection,"public","customer_account_transactions","credit_applied_amount");
        boolean cacheCreditReady=columnExists(connection,"public","sync_cross_store_customer_history_cache","credit_applied_amount");
        boolean cacheBalanceReady=columnExists(connection,"public","sync_cross_store_customer_history_cache","document_balance");
        if(transactionReady&&cacheCreditReady&&cacheBalanceReady)return;
        String stored,catalog;try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;stored=rs.getString(1);catalog=rs.getString(2);}}
        if(!catalogFingerprint(connection,List.of("public"),false).equals(catalog))throw new SQLException("The local schema has drifted; automatic custom-order credit separation is blocked.","55000");
        String resource;try{resource=resourceFingerprint(localContractResources());}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try(Statement s=connection.createStatement()){
            s.execute("ALTER TABLE customer_account_transactions ADD COLUMN IF NOT EXISTS credit_applied_amount numeric(12,2) NOT NULL DEFAULT 0");
            s.execute("ALTER TABLE sync_cross_store_customer_history_cache ADD COLUMN IF NOT EXISTS credit_applied_amount numeric(12,2) NOT NULL DEFAULT 0");
            s.execute("ALTER TABLE sync_cross_store_customer_history_cache ADD COLUMN IF NOT EXISTS document_balance numeric(12,2) NOT NULL DEFAULT 0");
            s.execute("UPDATE customer_account_transactions SET transaction_type='CUSTOM_ORDER_BALANCE',credit_applied_amount=0 WHERE transaction_type='CUSTOM_ORDER_CREDIT'");
            s.execute("UPDATE customer_account_transactions t SET credit_applied_amount=CASE WHEN t.transaction_type='PAYMENT' AND t.custom_order_id IS NULL THEN GREATEST(ABS(COALESCE(t.amount,0))-COALESCE((SELECT SUM(a.amount) FROM customer_account_payment_allocations a WHERE a.payment_transaction_id=t.transaction_id AND a.custom_order_id IS NOT NULL),0),0) ELSE 0 END");
            s.execute("UPDATE customer_account_transactions SET transaction_type='CUSTOM_ORDER_PAYMENT',credit_applied_amount=0 WHERE transaction_type='PAYMENT' AND custom_order_id IS NOT NULL");
            String next=catalogFingerprint(connection,List.of("public"),false);try(PreparedStatement u=connection.prepareStatement("UPDATE smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=? AND resource_fingerprint_sha256=?")){
                u.setString(1,resource);u.setString(2,next);u.setInt(3,BASELINE_VERSION);u.setString(4,stored);if(u.executeUpdate()!=1)throw new SQLException("Local custom-order credit separation metadata changed during upgrade.");}
            connection.commit();
        }catch(SQLException ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(auto);}
    }

    /** Accepts the released 1.0.45 catalog while normalizing its SQL resource bytes. */
    private static void normalizeInterimReturnReceiptFingerprint(Connection connection)
            throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")) return;
        String storedResource;
        String storedCatalog;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256
                FROM public.smartstock_schema_metadata
                WHERE schema_scope='LOCAL' AND baseline_version=?
                """)) {
            ps.setInt(1, BASELINE_VERSION);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return;
                storedResource = rs.getString(1);
                storedCatalog = rs.getString(2);
            }
        }
        if (!INTERIM_RETURN_RECEIPT_LOCAL_FINGERPRINT.equals(storedResource)) return;
        String actualCatalog = catalogFingerprint(connection, List.of("public"), false);
        if (!actualCatalog.equals(storedCatalog)) {
            throw new SQLException("The interim return-receipt schema has drifted; fingerprint normalization is blocked.", "55000");
        }
        try (PreparedStatement update = connection.prepareStatement("""
                UPDATE public.smartstock_schema_metadata
                SET resource_fingerprint_sha256=?
                WHERE schema_scope='LOCAL' AND baseline_version=?
                  AND resource_fingerprint_sha256=?
                """)) {
            update.setString(1, PRE_CUSTOMER_HISTORY_CACHE_LOCAL_FINGERPRINT);
            update.setInt(2, BASELINE_VERSION);
            update.setString(3, INTERIM_RETURN_RECEIPT_LOCAL_FINGERPRINT);
            if (update.executeUpdate() != 1) {
                throw new SQLException("The interim return-receipt fingerprint changed during normalization.");
            }
        }
    }

    /** Exact-contract upgrade adding the read-only cross-store customer history cache. */
    private static void upgradeCustomerHistoryCacheBaseline(Connection connection)throws SQLException{
        if(!tableExists(connection,"public","smartstock_schema_metadata"))return;
        String stored,catalog;try(PreparedStatement ps=connection.prepareStatement("SELECT resource_fingerprint_sha256,catalog_fingerprint_sha256 FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL' AND baseline_version=?")){
            ps.setInt(1,BASELINE_VERSION);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return;stored=rs.getString(1);catalog=rs.getString(2);}}
        if(!PRE_CUSTOMER_HISTORY_CACHE_LOCAL_FINGERPRINT.equals(stored))return;
        if(!catalogFingerprint(connection,List.of("public"),false).equals(catalog))throw new SQLException("The previous local schema has drifted; automatic customer-history cache upgrade is blocked.","55000");
        String resource;try{resource=resourceFingerprint(LOCAL_BASELINE);}catch(Exception ex){throw new SQLException("The packaged local schema is unreadable.",ex);}
        boolean auto=connection.getAutoCommit();connection.setAutoCommit(false);try(Statement s=connection.createStatement()){
            s.execute("CREATE TABLE public.sync_cross_store_customer_history_cache (source_location_id integer NOT NULL,event_key text NOT NULL,customer_id integer NOT NULL,event_type text NOT NULL,source_id bigint,document_number text,source_created_at timestamp with time zone,store_name text NOT NULL,user_name text,device_name text,cash_drawer_name text,payment_method text,payment_reference text,amount numeric(12,2) DEFAULT 0 NOT NULL,payment_status text,document_status text,document_total numeric(12,2) DEFAULT 0 NOT NULL,note text,cache_refreshed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,cache_status text DEFAULT 'CURRENT' NOT NULL,PRIMARY KEY(source_location_id,event_key))");
            s.execute("CREATE INDEX sync_cross_store_customer_history_customer_idx ON public.sync_cross_store_customer_history_cache(customer_id,source_created_at DESC)");
            s.execute("CREATE TABLE public.sync_cross_store_customer_history_status (source_location_id integer NOT NULL PRIMARY KEY,store_name text NOT NULL,row_count integer DEFAULT 0 NOT NULL,status text NOT NULL,last_error text,refreshed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL)");
            s.execute("UPDATE customer_account_transactions t SET location_id=s.location_id FROM sales s WHERE t.sale_id=s.sale_id AND t.location_id IS NULL");
            s.execute("UPDATE customer_account_transactions t SET location_id=o.location_id FROM custom_orders o WHERE t.custom_order_id=o.custom_order_id AND t.location_id IS NULL");
            s.execute("UPDATE customer_account_transactions t SET location_id=i.location_id FROM invoices i WHERE t.invoice_id=i.invoice_id AND t.location_id IS NULL");
            String nextCatalog=catalogFingerprint(connection,List.of("public"),false);try(PreparedStatement update=connection.prepareStatement("UPDATE public.smartstock_schema_metadata SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=? WHERE schema_scope='LOCAL' AND baseline_version=?")){
                update.setString(1,resource);update.setString(2,nextCatalog);update.setInt(3,BASELINE_VERSION);if(update.executeUpdate()!=1)throw new SQLException("Local customer-history cache contract could not be upgraded.");}
            connection.commit();
        }catch(SQLException ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(auto);}
    }

    /** One-time, exact-contract upgrade from the accepted pre-return-receipt v1 baseline. */
    private static void upgradePreReturnReceiptBaseline(Connection connection) throws SQLException {
        if (!tableExists(connection, "public", "smartstock_schema_metadata")) return;
        int version;
        String storedResource;
        String storedCatalog;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT baseline_version,resource_fingerprint_sha256,catalog_fingerprint_sha256
                FROM public.smartstock_schema_metadata WHERE schema_scope='LOCAL'
                """); ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) return;
            version = rs.getInt(1); storedResource = rs.getString(2); storedCatalog = rs.getString(3);
        }
        if (version != BASELINE_VERSION || !isPreReturnReceiptFingerprint(storedResource)) return;
        String actualBefore = catalogFingerprint(connection, List.of("public"), false);
        if (!actualBefore.equals(storedCatalog)) {
            throw new SQLException("The previous local schema has drifted; automatic return-receipt upgrade is blocked.", "55000");
        }
        String newResource;
        try { newResource = resourceFingerprint(LOCAL_BASELINE); }
        catch (Exception ex) { throw new SQLException("The packaged local schema is unreadable.", ex); }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE public.sale_returns ADD COLUMN return_receipt_number text, ADD COLUMN receipt_device_id text, ADD COLUMN receipt_sequence integer");
            statement.execute("CREATE UNIQUE INDEX sale_returns_receipt_number_uidx ON public.sale_returns(return_receipt_number) WHERE COALESCE(return_receipt_number,'')<>''");
            statement.execute("ALTER TABLE public.cross_store_refund_requests ADD COLUMN return_receipt_number text, ADD COLUMN receipt_device_id text, ADD COLUMN receipt_sequence integer");
            statement.execute("CREATE UNIQUE INDEX cross_store_refund_requests_receipt_number_uidx ON public.cross_store_refund_requests(return_receipt_number) WHERE COALESCE(return_receipt_number,'')<>''");
            statement.execute("ALTER TABLE public.sync_cross_store_returns_cache ADD COLUMN return_receipt_number text");
            statement.execute("CREATE TABLE public.sync_cross_store_customer_history_cache (source_location_id integer NOT NULL,event_key text NOT NULL,customer_id integer NOT NULL,event_type text NOT NULL,source_id bigint,document_number text,source_created_at timestamp with time zone,store_name text NOT NULL,user_name text,device_name text,cash_drawer_name text,payment_method text,payment_reference text,amount numeric(12,2) DEFAULT 0 NOT NULL,payment_status text,document_status text,document_total numeric(12,2) DEFAULT 0 NOT NULL,note text,cache_refreshed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,cache_status text DEFAULT 'CURRENT' NOT NULL,PRIMARY KEY(source_location_id,event_key))");
            statement.execute("CREATE INDEX sync_cross_store_customer_history_customer_idx ON public.sync_cross_store_customer_history_cache(customer_id,source_created_at DESC)");
            statement.execute("CREATE TABLE public.sync_cross_store_customer_history_status (source_location_id integer NOT NULL PRIMARY KEY,store_name text NOT NULL,row_count integer DEFAULT 0 NOT NULL,status text NOT NULL,last_error text,refreshed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL)");
            statement.execute("UPDATE customer_account_transactions t SET location_id=s.location_id FROM sales s WHERE t.sale_id=s.sale_id AND t.location_id IS NULL");
            statement.execute("UPDATE customer_account_transactions t SET location_id=o.location_id FROM custom_orders o WHERE t.custom_order_id=o.custom_order_id AND t.location_id IS NULL");
            statement.execute("UPDATE customer_account_transactions t SET location_id=i.location_id FROM invoices i WHERE t.invoice_id=i.invoice_id AND t.location_id IS NULL");
            String newCatalog = catalogFingerprint(connection, List.of("public"), false);
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE public.smartstock_schema_metadata
                    SET resource_fingerprint_sha256=?,catalog_fingerprint_sha256=?
                    WHERE schema_scope='LOCAL' AND baseline_version=?
                    """)) {
                update.setString(1, newResource); update.setString(2, newCatalog); update.setInt(3, BASELINE_VERSION);
                if (update.executeUpdate() != 1) throw new SQLException("Local schema contract could not be upgraded.");
            }
            connection.commit();
        } catch (SQLException ex) {
            connection.rollback();
            throw ex;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    static boolean isPreReturnReceiptFingerprint(String fingerprint) {
        return PRE_RETURN_RECEIPT_LOCAL_FINGERPRINTS.contains(fingerprint);
    }

    private static boolean columnExists(Connection connection,String schema,String table,String column)throws SQLException{
        try(ResultSet rs=connection.getMetaData().getColumns(null,schema,table,column)){return rs.next();}
    }

    public static Readiness validateCloud(Connection connection) throws SQLException {
        return validate(connection, "CLOUD", cloudContractResources(),
                List.of("public", "smartstock_private"), true);
    }

    static Readiness validateCloudApplied(Connection connection, List<String> resources)
            throws SQLException {
        boolean grantFingerprint = resources.contains(
                "database/migrations/v1_after/20260809190000_revoke_anon_security_definer_execute.sql");
        return validate(connection, "CLOUD", resources,
                List.of("public", "smartstock_private"), grantFingerprint);
    }

    static void installCloudBaseline(Connection connection) throws Exception {
        installBaseline(connection, CLOUD_BASELINE, "CLOUD",
                List.of("public", "smartstock_private"));
    }

    static void refreshCloudContract(Connection connection) throws Exception {
        refreshCloudContract(connection, cloudContractResources());
    }

    static void refreshCloudContract(Connection connection, List<String> resources)
            throws Exception {
        String resourceFingerprint = resourceFingerprint(resources);
        String catalogFingerprint = catalogFingerprint(connection,
                List.of("public", "smartstock_private"), resources.contains(
                        "database/migrations/v1_after/20260809190000_revoke_anon_security_definer_execute.sql"));
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE smartstock_private.smartstock_schema_metadata
                SET resource_fingerprint_sha256=?, catalog_fingerprint_sha256=?
                WHERE schema_scope='CLOUD' AND baseline_version=?
                """)) {
            statement.setString(1, resourceFingerprint);
            statement.setString(2, catalogFingerprint);
            statement.setInt(3, BASELINE_VERSION);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Cloud schema metadata could not be refreshed.");
            }
        }
    }

    static boolean repairKnownInterruptedCloudCheckpoint(Connection connection,
                                                          List<String> resources)
            throws Exception {
        List<String> interrupted = new ArrayList<>(CLOUD_BASELINE);
        interrupted.addAll(CLOUD_POST_V1.subList(0, 3));
        if (!resources.equals(interrupted)) return false;
        String baselineFingerprint = resourceFingerprint(CLOUD_BASELINE);
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT resource_fingerprint_sha256
                FROM smartstock_private.smartstock_schema_metadata
                WHERE schema_scope='CLOUD' AND baseline_version=?
                """)) {
            statement.setInt(1, BASELINE_VERSION);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || !baselineFingerprint.equals(rows.getString(1))) {
                    return false;
                }
            }
        }
        refreshCloudContract(connection, resources);
        return true;
    }

    private static void installBaseline(Connection connection, List<String> resources,
                                        String scope, List<String> schemas) throws Exception {
        String resourceFingerprint = resourceFingerprint(resources);
        boolean originalAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            for (String resource : resources) {
                String sql = SqlScriptRunner.readResource(resource)
                        .replace(RESOURCE_FINGERPRINT_TOKEN, resourceFingerprint);
                // Appended baseline features can allocate permission IDs above the original dump's
                // sequence value. Do not rewind that sequence before the seed's additional grants.
                if (resource.equals("database/v1/local/002_seed.sql")) {
                    sql=sql.replace("SELECT pg_catalog.setval('public.permissions_permission_id_seq', 72, true);",
                            "SELECT pg_catalog.setval('public.permissions_permission_id_seq', GREATEST(72, (SELECT COALESCE(MAX(permission_id),72) FROM public.permissions)), true);");
                }
                SqlScriptRunner.runSql(connection, sql);
            }
            // The already-applied v1 baseline predates grant fingerprinting. The
            // first post-v1 hardening migration upgrades the contract atomically.
            String catalogFingerprint = catalogFingerprint(connection, schemas, false);
            String metadataTable = "CLOUD".equals(scope)
                    ? "smartstock_private.smartstock_schema_metadata"
                    : "public.smartstock_schema_metadata";
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE %s
                    SET catalog_fingerprint_sha256=?
                    WHERE schema_scope=? AND baseline_version=?
                    """.formatted(metadataTable))) {
                statement.setString(1, catalogFingerprint);
                statement.setString(2, scope);
                statement.setInt(3, BASELINE_VERSION);
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("SmartStock schema metadata was not installed.");
                }
            }
            connection.commit();
        } catch (Exception ex) {
            connection.rollback();
            throw ex;
        } finally {
            connection.setAutoCommit(originalAutoCommit);
        }
    }

    private static Readiness validate(Connection connection, String scope,
                                      List<String> resources, List<String> schemas)
            throws SQLException {
        return validate(connection, scope, resources, schemas,
                "CLOUD".equals(scope));
    }

    private static Readiness validate(Connection connection, String scope,
                                      List<String> resources, List<String> schemas,
                                      boolean includeGrants)
            throws SQLException {
        String metadataSchema = "CLOUD".equals(scope) ? "smartstock_private" : "public";
        if (!tableExists(connection, metadataSchema, "smartstock_schema_metadata")) {
            return new Readiness(false, null, null, null,
                    "Schema metadata is missing. Build and verify a side-by-side v1 candidate.");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT baseline_version, resource_fingerprint_sha256,
                       catalog_fingerprint_sha256
                FROM %s.smartstock_schema_metadata
                WHERE schema_scope=?
                """.formatted(metadataSchema))) {
            statement.setString(1, scope);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return new Readiness(false, null, null, null,
                            "Schema metadata has no " + scope + " contract.");
                }
                int version = rows.getInt(1);
                String storedResource = rows.getString(2);
                String storedCatalog = rows.getString(3);
                String expectedResource;
                try {
                    expectedResource = resourceFingerprint(resources);
                } catch (Exception ex) {
                    throw new SQLException("Packaged v1 SQL is missing or unreadable: "
                            + ex.getMessage(), ex);
                }
                String actualCatalog = catalogFingerprint(connection, schemas, includeGrants);
                boolean ready = version == BASELINE_VERSION
                        && expectedResource.equals(storedResource)
                        && actualCatalog.equals(storedCatalog);
                String message = ready ? "Schema v1 is ready."
                        : "Schema v1 fingerprint mismatch. Use side-by-side repair; in-place repair is blocked.";
                return new Readiness(ready, version, storedResource, actualCatalog, message);
            }
        }
    }

    static String resourceFingerprint(List<String> resources) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String resource : resources) {
            digest.update(resource.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(SqlScriptRunner.readResource(resource)
                    .getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String catalogFingerprint(Connection connection, List<String> schemas)
            throws SQLException {
        return catalogFingerprint(connection, schemas,
                schemas.contains("smartstock_private"));
    }

    private static String catalogFingerprint(Connection connection, List<String> schemas,
                                             boolean includeGrants) throws SQLException {
        List<String> entries = new ArrayList<>();
        collect(connection, entries, """
                SELECT 'column|'||table_schema||'|'||table_name||'|'||
                       lpad(ordinal_position::text,5,'0')||'|'||column_name||'|'||
                       data_type||'|'||coalesce(udt_schema,'')||'|'||coalesce(udt_name,'')||'|'||
                       is_nullable||'|'||coalesce(column_default,'')
                FROM information_schema.columns
                WHERE table_schema = ANY (?)
                """, schemas);
        collect(connection, entries, """
                SELECT 'constraint|'||n.nspname||'|'||c.relname||'|'||con.conname||'|'||
                       pg_get_constraintdef(con.oid, true)
                FROM pg_constraint con JOIN pg_class c ON c.oid=con.conrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname = ANY (?)
                  -- The fixed storefront contract already fingerprints column nullability.
                  -- PostgreSQL 18 also lists these as constraints. Leave recorded public
                  -- and cloud catalog fingerprints unchanged on every server version.
                  AND NOT (n.nspname='storefront' AND con.contype='n' AND con.convalidated)
                """, schemas);
        collect(connection, entries, """
                SELECT 'index|'||schemaname||'|'||tablename||'|'||indexname||'|'||indexdef
                FROM pg_indexes WHERE schemaname = ANY (?)
                """, schemas);
        collect(connection, entries, """
                SELECT 'trigger|'||n.nspname||'|'||c.relname||'|'||t.tgname||'|'||
                       pg_get_triggerdef(t.oid, true)
                FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE NOT t.tgisinternal AND n.nspname = ANY (?)
                """, schemas);
        collect(connection, entries, """
                SELECT 'function|'||n.nspname||'|'||p.proname||'|'||
                       pg_get_function_identity_arguments(p.oid)||'|'||pg_get_functiondef(p.oid)
                FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
                WHERE p.prokind IN ('f','p') AND n.nspname = ANY (?)
                """, schemas);
        collect(connection, entries, """
                SELECT 'policy|'||schemaname||'|'||tablename||'|'||policyname||'|'||
                       permissive||'|'||coalesce(array_to_string(roles,','),'')||'|'||cmd||'|'||
                       coalesce(qual,'')||'|'||coalesce(with_check,'')
                FROM pg_policies WHERE schemaname = ANY (?)
                """, schemas);
        collect(connection, entries, """
                SELECT 'sequence|'||schemaname||'|'||sequencename||'|'||data_type||'|'||
                       start_value||'|'||min_value||'|'||max_value||'|'||increment_by||'|'||cycle
                FROM pg_sequences WHERE schemaname = ANY (?)
                """, schemas);
        if (schemas.contains("smartstock_private")) {
            if (includeGrants) {
            collect(connection, entries, """
                    SELECT 'relation-grant|'||n.nspname||'|'||c.relname||'|'||
                           coalesce(grantee.rolname,'PUBLIC')||'|'||acl.privilege_type||'|'||
                           acl.is_grantable
                    FROM pg_class c
                    JOIN pg_namespace n ON n.oid=c.relnamespace
                    CROSS JOIN LATERAL aclexplode(c.relacl) acl
                    LEFT JOIN pg_roles grantee ON grantee.oid=acl.grantee
                    WHERE n.nspname = ANY (?)
                      AND coalesce(grantee.rolname,'PUBLIC') = ANY
                          (ARRAY['PUBLIC','anon','authenticated','service_role'])
                    """, schemas);
            collect(connection, entries, """
                    SELECT 'function-grant|'||n.nspname||'|'||p.proname||'|'||
                           pg_get_function_identity_arguments(p.oid)||'|'||
                           coalesce(grantee.rolname,'PUBLIC')||'|'||acl.privilege_type||'|'||
                           acl.is_grantable
                    FROM pg_proc p
                    JOIN pg_namespace n ON n.oid=p.pronamespace
                    CROSS JOIN LATERAL aclexplode(p.proacl) acl
                    LEFT JOIN pg_roles grantee ON grantee.oid=acl.grantee
                    WHERE n.nspname = ANY (?)
                      AND coalesce(grantee.rolname,'PUBLIC') = ANY
                          (ARRAY['PUBLIC','anon','authenticated','service_role'])
                    """, schemas);
            collect(connection, entries, """
                    SELECT 'schema-grant|'||n.nspname||'|'||
                           coalesce(grantee.rolname,'PUBLIC')||'|'||acl.privilege_type||'|'||
                           acl.is_grantable
                    FROM pg_namespace n
                    CROSS JOIN LATERAL aclexplode(n.nspacl) acl
                    LEFT JOIN pg_roles grantee ON grantee.oid=acl.grantee
                    WHERE n.nspname = ANY (?)
                      AND coalesce(grantee.rolname,'PUBLIC') = ANY
                          (ARRAY['PUBLIC','anon','authenticated','service_role'])
                    """, schemas);
            }
            collectWithoutSchemas(connection, entries, """
                    SELECT 'storage-policy|'||schemaname||'|'||tablename||'|'||policyname||'|'||
                           permissive||'|'||coalesce(array_to_string(roles,','),'')||'|'||cmd||'|'||
                           coalesce(qual,'')||'|'||coalesce(with_check,'')
                    FROM pg_policies
                    WHERE schemaname='storage' AND tablename='objects'
                      AND policyname IN (
                        'Anyone can view product images',
                        'Authenticated users can upload product images',
                        'Authenticated users can update product images',
                        'employee files staff insert', 'employee files staff read',
                        'employee files staff update',
                        'smartstock releases admin insert',
                        'smartstock releases admin update',
                        'smartstock releases authenticated read'
                      )
                    """);
            collectWithoutSchemas(connection, entries, """
                    SELECT 'storage-bucket|'||id||'|'||name||'|'||public||'|'||
                           coalesce(file_size_limit::text,'')||'|'||
                           coalesce(array_to_string(allowed_mime_types,','),'')
                    FROM storage.buckets
                    WHERE id IN ('employee files','Product Images','smartstock-releases')
                    """);
        }
        entries.sort(Comparator.naturalOrder());
        return sha256(String.join("\n", entries));
    }

    private static void collect(Connection connection, List<String> target, String sql,
                                List<String> schemas) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, connection.createArrayOf("text", schemas.toArray()));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) target.add(rows.getString(1));
            }
        }
    }

    private static void collectWithoutSchemas(Connection connection, List<String> target,
                                              String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) target.add(rows.getString(1));
        }
    }

    private static boolean tableExists(Connection connection, String schema, String table)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT to_regclass(?) IS NOT NULL")) {
            statement.setString(1, schema + "." + table);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getBoolean(1);
            }
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable.", ex);
        }
    }

    public record Readiness(boolean ready, Integer version, String resourceFingerprint,
                            String catalogFingerprint, String message) {
    }
}

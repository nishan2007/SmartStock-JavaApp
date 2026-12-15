package managers;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import services.LanApiClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Register-side company-customization gateway.
 *
 * <p>The public records and pure formatting/image helpers are inherited from the
 * server repository for source compatibility. Every persistent read or write is
 * sent to the SmartStock LAN service; this class never opens a database
 * connection.</p>
 */
public final class CompanyCustomizationManager extends ServerCompanyCustomizationRepository {
    private static final Gson GSON = new Gson();
    private static ReceiptSettings previewOverrideSettings;

    private CompanyCustomizationManager() { }

    public static ReceiptSettings loadReceiptSettings() {
        return read("RECEIPT", ReceiptSettings.class);
    }

    public static void saveReceiptSettings(ReceiptSettings settings) throws IOException, SQLException {
        save("RECEIPT", settings);
    }

    public static CustomOrderSettings loadCustomOrderSettings() {
        return read("CUSTOM_ORDER", CustomOrderSettings.class);
    }

    public static void saveCustomOrderSettings(CustomOrderSettings settings) throws IOException, SQLException {
        save("CUSTOM_ORDER", settings);
    }

    public static SaleSafetySettings loadSaleSafetySettings() {
        return read("SALE_SAFETY", SaleSafetySettings.class);
    }

    public static void saveSaleSafetySettings(SaleSafetySettings settings) throws IOException, SQLException {
        save("SALE_SAFETY", settings);
    }

    public static CustomOrderSlipSettings loadCustomOrderSlipSettings() {
        return read("CUSTOM_ORDER_SLIP", CustomOrderSlipSettings.class);
    }

    public static void saveCustomOrderSlipSettings(CustomOrderSlipSettings settings) throws IOException, SQLException {
        save("CUSTOM_ORDER_SLIP", settings);
    }

    public static QuotationInvoicePrintSettings loadQuotationInvoicePrintSettings() {
        return read("QUOTATION_INVOICE", QuotationInvoicePrintSettings.class);
    }

    public static void saveQuotationInvoicePrintSettings(QuotationInvoicePrintSettings settings) throws IOException, SQLException {
        save("QUOTATION_INVOICE", settings);
    }

    public static BadgeTemplateSettings loadBadgeTemplateSettings() {
        return read("BADGE_TEMPLATE", BadgeTemplateSettings.class);
    }

    public static services.WalletBadgeTemplate loadWalletTemplate() {
        return services.WalletBadgeTemplate.parse(read("WALLET_TEMPLATE", String.class));
    }

    public static void saveWalletTemplate(services.WalletBadgeTemplate template) throws IOException, SQLException {
        save("WALLET_TEMPLATE", template.json());
    }

    public static void saveBadgeTemplateSettings(BadgeTemplateSettings settings) throws IOException, SQLException {
        save("BADGE_TEMPLATE", settings);
    }

    public static String loadCustomerCardTemplates(){return read("CUSTOMER_CARD_TEMPLATES",String.class);}
    public static void saveCustomerCardTemplates(String value)throws IOException,SQLException{save("CUSTOMER_CARD_TEMPLATES",value);}

    public static BadgeSecuritySettings loadBadgeSecuritySettings() {
        return read("BADGE_SECURITY", BadgeSecuritySettings.class);
    }

    public static void saveBadgeSecuritySettings(BadgeSecuritySettings settings) throws IOException, SQLException {
        save("BADGE_SECURITY", settings);
    }

    public static SchedulerLinkEmailSettings loadSchedulerLinkEmailSettings() {
        return read("SCHEDULER_LINK_EMAIL", SchedulerLinkEmailSettings.class);
    }

    public static void saveSchedulerLinkEmailSettings(SchedulerLinkEmailSettings settings) throws IOException, SQLException {
        save("SCHEDULER_LINK_EMAIL", settings);
    }

    public static services.DisplayPowerSchedule loadDisplayPowerSchedule(int locationId) {
        return read("DISPLAY_SCHEDULE", services.DisplayPowerSchedule.class, locationId);
    }

    public static void saveDisplayPowerSchedule(int locationId, services.DisplayPowerSchedule schedule) throws IOException, SQLException {
        save("DISPLAY_SCHEDULE", schedule, locationId);
    }
    public static ItemTypeQuickPickSettings loadItemTypeQuickPickSettings() {
        try {
            return GSON.fromJson(LanApiClient.companyCustomizationRead("ITEM_TYPE_QUICK_PICK", null).get("settings"), ItemTypeQuickPickSettings.class);
        } catch (Exception ex) { throw unavailable(ex); }
    }
    public static void saveItemTypeQuickPickSettings(List<Integer> itemTypeIds,
                                                      List<Integer> separateBySizeItemTypeIds,
                                                      List<Integer> showPhotosItemTypeIds) throws IOException, SQLException {
        save("ITEM_TYPE_QUICK_PICK", new ItemTypeQuickPickSelection(
                itemTypeIds == null ? List.of() : List.copyOf(itemTypeIds),
                separateBySizeItemTypeIds == null ? List.of() : List.copyOf(separateBySizeItemTypeIds),
                showPhotosItemTypeIds == null ? List.of() : List.copyOf(showPhotosItemTypeIds)));
    }
    public record ItemTypeQuickPickSelection(List<Integer> selectedItemTypeIds,
                                             List<Integer> separateBySizeItemTypeIds,
                                             List<Integer> showPhotosItemTypeIds) { }
    public record ItemTypeOption(int itemTypeId, String name, String departmentName) {
        @Override public String toString() { return name + (departmentName == null || departmentName.isBlank() ? "" : " — " + departmentName); }
    }
    public record ItemTypeQuickPickSettings(List<Integer> selectedItemTypeIds,
                                            List<Integer> separateBySizeItemTypeIds,
                                            List<Integer> showPhotosItemTypeIds,
                                            List<ItemTypeOption> availableItemTypes) {
        public ItemTypeQuickPickSettings {
            selectedItemTypeIds = selectedItemTypeIds == null ? List.of() : List.copyOf(selectedItemTypeIds);
            separateBySizeItemTypeIds = separateBySizeItemTypeIds == null ? List.of() : List.copyOf(separateBySizeItemTypeIds);
            showPhotosItemTypeIds = showPhotosItemTypeIds == null ? List.of() : List.copyOf(showPhotosItemTypeIds);
            availableItemTypes = availableItemTypes == null ? List.of() : List.copyOf(availableItemTypes);
        }
    }
    public static int loadAccountSignatureRetentionYears(){return read("ACCOUNT_SIGNATURE_RETENTION",Integer.class);}
    public static void saveAccountSignatureRetentionYears(int years)throws IOException,SQLException{save("ACCOUNT_SIGNATURE_RETENTION",years);}

    public static List<PriceTagTemplateSettings> loadPriceTagTemplateSettings() {
        try {
            JsonObject response = LanApiClient.companyCustomizationRead("PRICE_TAGS", null);
            List<PriceTagTemplateSettings> values = GSON.fromJson(
                    response.get("settings"), new TypeToken<List<PriceTagTemplateSettings>>() { }.getType());
            return values == null ? List.of() : List.copyOf(values);
        } catch (Exception ex) {
            throw unavailable(ex);
        }
    }

    public static AllSettings loadAllSettings() {
        try {
            JsonObject settings = LanApiClient.companyCustomizationRead("ALL_SETTINGS", null)
                    .getAsJsonObject("settings");
            return new AllSettings(
                    GSON.fromJson(settings.get("receipt"), ReceiptSettings.class),
                    GSON.fromJson(settings.get("saleSafety"), SaleSafetySettings.class),
                    GSON.fromJson(settings.get("customOrder"), CustomOrderSettings.class),
                    GSON.fromJson(settings.get("customOrderSlip"), CustomOrderSlipSettings.class),
                    GSON.fromJson(settings.get("quotationInvoice"), QuotationInvoicePrintSettings.class),
                    GSON.fromJson(settings.get("badgeTemplate"), BadgeTemplateSettings.class),
                    GSON.fromJson(settings.get("badgeSecurity"), BadgeSecuritySettings.class),
                    GSON.fromJson(settings.get("schedulerLinkEmail"), SchedulerLinkEmailSettings.class),
                    GSON.fromJson(settings.get("priceTags"), new TypeToken<List<PriceTagTemplateSettings>>() { }.getType())
            );
        } catch (Exception ex) {
            throw unavailable(ex);
        }
    }

    public record AllSettings(ReceiptSettings receipt, SaleSafetySettings saleSafety,
                              CustomOrderSettings customOrder, CustomOrderSlipSettings customOrderSlip,
                              QuotationInvoicePrintSettings quotationInvoice,
                              BadgeTemplateSettings badgeTemplate,
                              BadgeSecuritySettings badgeSecurity,
                              SchedulerLinkEmailSettings schedulerLinkEmail,
                              List<PriceTagTemplateSettings> priceTags) { }

    public static PriceTagTemplateSettings loadPriceTagTemplateSettings(int slot) {
        List<PriceTagTemplateSettings> settings = loadPriceTagTemplateSettings();
        if (settings.isEmpty()) {
            throw new IllegalStateException("No price-tag templates are configured.");
        }
        return settings.get(Math.max(0, Math.min(settings.size() - 1, slot)));
    }

    public static void savePriceTagTemplateSettings(PriceTagTemplateSettings settings) throws IOException, SQLException {
        List<PriceTagTemplateSettings> templates = new ArrayList<>(loadPriceTagTemplateSettings());
        int slot = 0;
        while (templates.size() <= slot) {
            templates.add(settings);
        }
        templates.set(slot, settings);
        savePriceTagTemplateSettings(templates);
    }

    public static void savePriceTagTemplateSettings(List<PriceTagTemplateSettings> settings) throws IOException, SQLException {
        save("PRICE_TAGS", settings);
    }

    public static BigDecimal loadChangeBasketTargetAmount() {
        Integer locationId = SessionManager.getCurrentLocationId();
        if (locationId == null) {
            return BigDecimal.valueOf(60000);
        }
        try {
            return loadChangeBasketTargetAmount(locationId);
        } catch (SQLException ex) {
            throw unavailable(ex);
        }
    }

    public static BigDecimal loadChangeBasketTargetAmount(int locationId) throws SQLException {
        try {
            JsonObject response = LanApiClient.companyCustomizationRead("CHANGE_BASKET_TARGET", locationId);
            return response.get("settings").getAsBigDecimal();
        } catch (Exception ex) {
            throw sql(ex);
        }
    }

    public static void saveChangeBasketTargetAmount(int locationId, BigDecimal targetAmount) throws SQLException {
        if (targetAmount == null || targetAmount.signum() < 0) {
            throw new IllegalArgumentException("Change basket target cannot be negative.");
        }
        try {
            LanApiClient.companyCustomizationSave("CHANGE_BASKET_TARGET", GSON.toJsonTree(targetAmount),
                    locationId, UUID.randomUUID().toString());
        } catch (Exception ex) {
            throw sql(ex);
        }
    }

    public static ReceiptSettings getPreviewOverrideSettings() {
        return previewOverrideSettings;
    }

    public static void setPreviewOverrideSettings(ReceiptSettings settings) {
        previewOverrideSettings = settings;
    }

    public static void clearPreviewOverrideSettings() {
        previewOverrideSettings = null;
    }

    public static String uploadReceiptLogo(Path sourcePath) throws Exception {
        return uploadCompanyLogo(sourcePath);
    }

    public static String uploadCompanyLogo(Path sourcePath) throws Exception {
        return upload("COMPANY_LOGO", sourcePath);
    }

    public static String uploadBadgeTemplateImage(Path sourcePath) throws Exception {
        return upload("BADGE_TEMPLATE_IMAGE", sourcePath);
    }

    public static List<UploadedImageOption> listUploadedCompanyLogos() throws Exception {
        JsonObject response = LanApiClient.companyCustomizationRead("UPLOADED_IMAGES", null);
        List<UploadedImageOption> values = GSON.fromJson(
                response.get("settings"), new TypeToken<List<UploadedImageOption>>() { }.getType());
        return values == null ? List.of() : List.copyOf(values);
    }

    private static String upload(String action, Path sourcePath) throws Exception {
        if (sourcePath == null || !Files.isRegularFile(sourcePath)) {
            throw new IOException("Image file was not found.");
        }
        byte[] bytes = Files.readAllBytes(sourcePath);
        JsonObject payload = new JsonObject();
        payload.addProperty("fileName", sourcePath.getFileName().toString());
        payload.addProperty("contentBase64", Base64.getEncoder().encodeToString(bytes));
        JsonObject response = LanApiClient.companyCustomizationSave(action, payload, null,
                UUID.randomUUID().toString());
        return response.get("path").getAsString();
    }

    private static <T> T read(String action, Class<T> type) {
        return read(action, type, null);
    }

    private static <T> T read(String action, Class<T> type, Integer locationId) {
        try {
            return GSON.fromJson(LanApiClient.companyCustomizationRead(action, locationId).get("settings"), type);
        } catch (Exception ex) {
            throw unavailable(ex);
        }
    }

    private static void save(String action, Object settings) throws IOException, SQLException {
        save(action, settings, null);
    }

    private static void save(String action, Object settings, Integer locationId) throws IOException, SQLException {
        try {
            LanApiClient.companyCustomizationSave(action, GSON.toJsonTree(settings), locationId,
                    UUID.randomUUID().toString());
        } catch (Exception ex) {
            throw sql(ex);
        }
    }

    private static IllegalStateException unavailable(Exception ex) {
        return new IllegalStateException("SmartStock Server is unavailable. Retry when the store server is reachable.", ex);
    }

    private static SQLException sql(Exception ex) {
        return ex instanceof SQLException sql ? sql : new SQLException(ex.getMessage(), ex);
    }
}

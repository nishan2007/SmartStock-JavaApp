package services;

import java.sql.Connection;
import java.sql.SQLException;

/** Validates the canonical v1 schema for callers retained under the installer API. */
public final class LanApiSchemaInstaller {
    private LanApiSchemaInstaller() {
    }

    public static void ensureSchema(Connection connection) throws SQLException {
        SchemaContractService.ensureMobileItemWebUpgrade(connection);
        SchemaContractService.ensureOptionalNewItemCostPriceUpgrade(connection);
        SchemaContractService.ensureConfigurableTwentyDollarRoundingUpgrade(connection);
        SchemaContractService.ensureEffectiveDatedPayRatesUpgrade(connection);
        SchemaContractService.ensureMissingPayrollBaselinesUpgrade(connection);
        SchemaContractService.ensureMiscSaleItemsUpgrade(connection);
        SchemaContractService.ensureCustomerTypeReceiptPrintingUpgrade(connection);
        SchemaContractService.ensureCustomerCardTemplatesUpgrade(connection);
        SchemaContractService.ensureSharedCardAndBadgeTemplatesUpgrade(connection);
        SchemaContractService.ensureIndividualCustomerTemplateRename(connection);
        SchemaContractService.ensureSchedulerWebUpgrade(connection);
        SchemaContractService.ensureCustomerPhotoCardExpiryUpgrade(connection);
        SchemaContractService.ensureCustomerTypeAccountClassificationUpgrade(connection);
        SchemaContractService.ensureDisplayDevicesUpgrade(connection);
        SchemaContractService.ensureSharedMobileManagementUpgrade(connection);
        SchemaContractService.ensureMobileHomeScreenLinksUpgrade(connection);
        SchemaContractService.ensureEmployeeWebRememberDeviceUpgrade(connection);
        SchemaContractService.ensureMobileDeviceRememberLoginUpgrade(connection);
        SchemaContractService.ensureMobileDeviceInfoUpgrade(connection);
        SchemaContractService.ensureEmployeePhotoFramingUpgrade(connection);
        SchemaContractService.ensurePayrollWebUpgrade(connection);
        SchemaContractService.ensureStoreKeysUpgrade(connection);
        SchemaContractService.ensureCustomerAccountWebUpgrade(connection);
        SchemaContractService.requireLocalReady(connection);
    }
}

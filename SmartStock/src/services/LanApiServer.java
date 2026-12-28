package services;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsServer;
import data.DB;
import data.DatabaseConfig;
import data.EnvironmentProfile;
import data.DatabaseMode;
import managers.ServerTimeClockManager;
import managers.ServerCompanyCustomizationRepository;
import managers.ServerReceiptNumberManager;
import managers.SupabaseSessionManager;
import ui.helpers.PerformanceDiagnostics;

import javax.crypto.Cipher;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Authenticated HTTPS boundary between registers and the store database.
 * This server deliberately exposes named operations only; it has no SQL or
 * generic table endpoint.
 */
public final class LanApiServer implements AutoCloseable {
    public static final int DEFAULT_PORT = 8443;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_STOREFRONT_PROOF_BODY_BYTES = 6 * 1024 * 1024;
    private static final int MAX_IMAGE_BODY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_CLOUD_FILE_BODY_BYTES = 36 * 1024 * 1024;
    private static final Set<String> DEVICE_HEADER_EXEMPT_ROUTES = Set.of(
            "/v1/devices/enroll", "/v1/devices/claim", "/v1/devices/local-claim",
            "/v1/studio/devices/enroll", "/v1/studio/devices/claim");
    private static final Duration SESSION_IDLE_LIFETIME = Duration.ofMinutes(15);
    private static final Duration SESSION_ABSOLUTE_LIFETIME = Duration.ofHours(12);
    private static final Gson GSON = LanJson.create();
    private final ThreadLocal<RemoteOverrideUse> remoteOverride = new ThreadLocal<>();
    private static final HttpClient CLOUD_HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();

    private final HttpsServer server;
    private HttpsServer storeKeyRelayListener;
    private final LanTlsIdentity tlsIdentity;
    private final LanDiscoveryService discoveryService;
    private volatile MobileItemWebServer mobileItemWebServer;
    private String mobileWebRevision;
    private volatile EmployeeRegistrationWebServer employeeRegistrationWebServer;
    private volatile StorefrontRuntime storefrontRuntime;
    private boolean storefrontStopped;
    private final CustomOrderMediaMaintenance customOrderMediaMaintenance=new CustomOrderMediaMaintenance();
    private final CrossStoreOrderViews crossStoreOrderViews = new CrossStoreOrderViews();
    private final QuotationExpiry quotationExpiry = new QuotationExpiry();
    private final StudioImageGeneration studioImageGeneration = new StudioImageGeneration();
    private final StudioDocumentService documentService = new StudioDocumentService();
    private RemoteAdminConnection remoteConnection;
    private volatile HealthReadiness cachedHealthReadiness;
    private final Map<String,String> webCommands=new LinkedHashMap<>();
    private final DeckersTvLive liveTv = new DeckersTvLive();

    private LanApiServer(HttpsServer server, LanTlsIdentity tlsIdentity,
                         LanDiscoveryService discoveryService) {
        this.server = server;
        this.tlsIdentity = tlsIdentity;
        this.discoveryService = discoveryService;
    }

    public static LanApiServer start() throws Exception {
        int port = Integer.getInteger("smartstock.lan.api.port", DEFAULT_PORT);
        LanTlsIdentity identity = LanTlsIdentity.loadOrCreate();
        HttpsServer https = LanHttpsTransport.create(new InetSocketAddress("0.0.0.0", port), identity.sslContext());
        try (Connection connection = DB.getConnection()) {
            LanApiSchemaInstaller.ensureSchema(connection);
            DeviceCredentialSchemaInstaller.ensureSchema(connection);
        }
        LanDiscoveryService discovery = Boolean.getBoolean("smartstock.remote.gateway")
                ? null : LanDiscoveryService.start(port, identity, discoveryIdentity(identity));
        LanApiServer api = new LanApiServer(https, identity, discovery);
        api.installRoutes();
        https.start();
        api.startStoreKeyRelayListener();
        api.remoteConnection = RemoteAdminConnection.start(api);
        if(DatabaseConfig.load().mode()==DatabaseMode.SERVER)LoyaltyWorker.start();
        WebRuntimeMetrics.started("lan");
        api.customOrderMediaMaintenance.start();
        api.crossStoreOrderViews.start();
        api.quotationExpiry.start();
        api.restoreMobileItemWebIfEnabled();
        api.restoreEmployeeRegistrationWeb();
        try {
            try (Connection c=DB.getConnection()) { StorefrontSchema.ensure(c); }
            if(DatabaseConfig.load().mode()==DatabaseMode.SERVER&&!Boolean.getBoolean("smartstock.remote.gateway"))
                api.documentService.start();
            api.storefrontRuntime=StorefrontRuntime.startIfConfigured();
        }
        catch(Exception e) { WebStatusService.failed("website",e);System.err.println("Storefront startup failed: "+e.getClass().getSimpleName()); }
        System.out.println("SmartStock LAN service listening on HTTPS port " + port
                + "; certificate " + identity.fingerprint());
        return api;
    }

    private void startStoreKeyRelayListener() {
        if (EnvironmentProfile.active()!=EnvironmentProfile.PRODUCTION
                || DatabaseConfig.load().mode()!=DatabaseMode.SERVER
                || Boolean.getBoolean("smartstock.remote.gateway")) return;
        HttpsServer relay=null;
        try {
            relay=LanHttpsTransport.create(new InetSocketAddress("127.0.0.1", StoreKeyPeer.RELAY_PORT),tlsIdentity.sslContext());
            relay.createContext(StoreKeyPeer.PATH, exchange -> handle(exchange,x->storeKeyPeer(x,true),false));
            relay.createContext(LoyaltyPeer.PATH, exchange -> handle(exchange,x->loyaltyPeer(x,true),false));
            relay.start();
            storeKeyRelayListener=relay;
        } catch (Exception e) {
            if(relay!=null)relay.stop(0);
            System.err.println("Store Keys relay listener could not start: "+e.getClass().getSimpleName());
        }
    }

    public boolean hasStoreKeyRelayListener() { return storeKeyRelayListener!=null; }

    private static LanDiscoveryService.DiscoveryIdentity discoveryIdentity(
            LanTlsIdentity identity) throws Exception {
        DatabaseConfig config = DatabaseConfig.load();
        String storeName = "Unassigned Store";
        String storeCode = "";
        if (config.locationId() != null) {
            try (Connection connection = DB.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT name, COALESCE(receipt_store_code, '')
                         FROM locations WHERE location_id = ?
                         """)) {
                statement.setInt(1, config.locationId());
                try (ResultSet rows = statement.executeQuery()) {
                    if (rows.next()) {
                        storeName = rows.getString(1);
                        storeCode = rows.getString(2);
                    }
                }
            }
        }
        String computerName;
        try {
            computerName = java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            computerName = LanTlsIdentity.tlsHostName();
        }
        String fingerprint = identity.fingerprint();
        String serverId = fingerprint == null ? "UNKNOWN"
                : fingerprint.substring(0, Math.min(8, fingerprint.length())).toUpperCase();
        return new LanDiscoveryService.DiscoveryIdentity(
                EnvironmentProfile.active().id(), config.locationId(), storeName, storeCode,
                computerName, serverId);
    }

    public String pairingPhrase() {
        return tlsIdentity.currentPairingPhrase();
    }

    public String certificateFingerprint() {
        return tlsIdentity.fingerprint();
    }

    private static boolean remoteGateway(HttpExchange exchange) {
        return exchange instanceof RemoteAdminExchange || Boolean.getBoolean("smartstock.remote.gateway");
    }

    // Deliberately independent of the register route table. A new LAN handler is private by default.
    void remoteRequest(RemoteAdminExchange request) throws IOException {
        if (ServerRoleGuard.state() != ServerRoleGuard.State.PRIMARY) {
            send(request, 503, failure("SERVER_NOT_PRIMARY", ServerRoleGuard.safeMessage(), true));
            return;
        }
        String path = request.getRequestURI().getPath();
        if ("/v1/health".equals(path)) {
            List<String> proofs = tlsIdentity.pairingProofs();
            send(request, 200, success(Map.of("status", "ok", "localSchemaReady", healthReadiness().ready(),
                    "certificateFingerprint", tlsIdentity.fingerprint(), "pairingProof", proofs.get(0),
                    "previousPairingProof", proofs.get(1))));
            return;
        }
        Operation operation = switch (path) {
            case "/v1/devices/enroll" -> this::enroll;
            case "/v1/devices/claim" -> this::claim;
            case "/v1/devices/metadata" -> this::updateDeviceMetadata;
            case "/v1/devices/auto-launch" -> this::deviceAutoLaunch;
            case "/v1/devices/rotate" -> this::rotate;
            case "/v1/sessions/login" -> this::login;
            case "/v1/sessions/wallet-login" -> this::walletLogin;
            case "/v1/sessions/badge-status" -> this::badgeStatus;
            case "/v1/sessions/refresh" -> this::refresh;
            case "/v1/sessions/policy" -> this::sessionPolicy;
            case "/v1/sessions/logout" -> this::logout;
            case "/v1/sessions/stores" -> this::sessionStores;
            case "/v1/sessions/switch-store" -> this::switchSessionStore;
            case "/v1/remote/commands" -> this::remoteCommands;
            case "/v1/session/permissions" -> this::permissions;
            case "/v1/configuration/read" -> this::companyCustomizationRead;
            case "/v1/cloud/update/latest" -> this::latestAppRelease;
            case "/v1/cloud/update/sign" -> this::signAppRelease;
            case "/v1/reports/options" -> this::reportOptions;
            case "/v1/reports/load" -> this::loadReports;
            case "/v1/reports/orders" -> this::orderReport;
            case "/v1/reports/invoices" -> this::invoiceReport;
            case "/v1/studio/branding" -> this::studioBranding;
            case "/v1/studio/models/status" -> x -> studioModels(x, "status");
            case "/v1/sync/status" -> this::syncStatus;
            case "/v1/locations/list" -> this::locationList;
            case "/v1/catalog/search" -> this::searchCatalog;
            case "/v1/catalog/identifier" -> this::catalogIdentifier;
            default -> null;
        };
        if (operation == null) {
            send(request, 403, failure("REMOTE_OPERATION_DENIED", "Unavailable through Remote Admin.", false));
            return;
        }
        handle(request, operation);
    }

    private void installRoutes() {
        server.createContext("/v1/health", this::health);
        server.createContext("/v1/devices/enroll", exchange -> handle(exchange, this::enroll));
        server.createContext("/v1/devices/claim", exchange -> handle(exchange, this::claim));
        server.createContext("/v1/studio/devices/enroll", exchange -> handle(exchange, this::enroll));
        server.createContext("/v1/studio/devices/claim", exchange -> handle(exchange, this::claim));
        server.createContext("/v1/studio/devices/from-register", exchange -> handle(exchange, this::studioFromRegister));
        server.createContext("/v1/studio/device-status", exchange -> handle(exchange, this::studioDeviceStatus));
        server.createContext(StudioImageGeneration.PATH, exchange -> handle(exchange, this::studioImageGeneration));
        server.createContext("/v1/studio/models/status", exchange -> handle(exchange, x -> studioModels(x, "status")));
        server.createContext("/v1/studio/models/refresh", exchange -> handle(exchange, x -> studioModels(x, "refresh")));
        server.createContext("/v1/studio/models/install", exchange -> handle(exchange, x -> studioModels(x, "install")));
        server.createContext("/v1/devices/local-claim", exchange -> handle(exchange, this::localServerClaim));
        server.createContext("/v1/devices/metadata", exchange -> handle(exchange, this::updateDeviceMetadata));
        server.createContext("/v1/devices/auto-launch", exchange -> handle(exchange, this::deviceAutoLaunch));
        server.createContext("/v1/devices/lan-support", exchange -> handle(exchange, this::deviceLanSupport));
        server.createContext("/v1/lan-support/policy", exchange -> handle(exchange, this::windowsLanSupportPolicy));
        server.createContext("/v1/devices/rotate", exchange -> handle(exchange, this::rotate));
        server.createContext("/v1/devices/transfers/prepare", exchange -> handle(exchange, this::prepareRegisterTransfer));
        server.createContext("/v1/devices/transfers/inspect", exchange -> handle(exchange, this::inspectRegisterTransfer));
        server.createContext("/v1/devices/transfers/destinations", exchange -> handle(exchange, this::registerTransferDestinations));
        server.createContext("/v1/devices/transfers/cancel", exchange -> handle(exchange, this::cancelRegisterTransfer));
        server.createContext("/v1/sessions/login", exchange -> handle(exchange, this::login));
        server.createContext("/v1/sessions/wallet-login", exchange -> handle(exchange, this::walletLogin));
        server.createContext("/v1/sessions/badge-status", exchange -> handle(exchange, this::badgeStatus));
        server.createContext("/v1/sessions/badge-pin-setup", exchange -> handle(exchange, this::badgePinSetup));
        server.createContext("/v1/sessions/refresh", exchange -> handle(exchange, this::refresh));
        server.createContext("/v1/sessions/policy", exchange -> handle(exchange, this::sessionPolicy));
        server.createContext("/v1/sessions/logout", exchange -> handle(exchange, this::logout));
        server.createContext("/v1/sessions/stores", exchange -> handle(exchange, this::sessionStores));
        server.createContext("/v1/sessions/switch-store", exchange -> handle(exchange, this::switchSessionStore));
        server.createContext("/v1/remote/commands", exchange -> handle(exchange, this::remoteCommands));
        server.createContext("/v1/session/permissions", exchange -> handle(exchange, this::permissions));
        server.createContext("/v1/approvals", exchange -> handle(exchange, this::approve));
        server.createContext("/v1/catalog/search", exchange -> handle(exchange, this::searchCatalog));
        for (String action : List.of("screens", "configure", "play", "image", "playlists", "playlist",
                "preview", "remove-playlist")) {
            server.createContext("/v1/tv/" + action, exchange -> handle(exchange, x -> deckersTv(x, action)));
        }
        server.createContext("/v1/catalog/identifier", exchange -> handle(exchange, this::catalogIdentifier));
        server.createContext("/v1/catalog/barcodes/generate", exchange -> handle(exchange, this::generateCatalogBarcode));
        server.createContext("/v1/storefront/status", exchange -> handle(exchange, this::storefrontStatus));
        server.createContext("/v1/web/status", exchange -> handle(exchange, this::webStatus));
        server.createContext("/v1/web/mutation", exchange -> handle(exchange, this::webControl));
        server.createContext("/v1/storefront/quote-file", exchange -> handle(exchange, this::storefrontQuoteFile));
        server.createContext("/v1/storefront/mutation", exchange -> handle(exchange, this::storefrontAdmin));
        server.createContext("/v1/customers/accounts", exchange -> handle(exchange, this::customerAccounts));
        server.createContext("/v1/cash-drawers/current", exchange -> handle(exchange, this::currentCashDrawer));
        server.createContext("/v1/sales/settings", exchange -> handle(exchange, this::salesSettings));
        server.createContext("/v1/loyalty/read", exchange -> handle(exchange, this::loyaltyRead));
        server.createContext("/v1/loyalty/update", exchange -> handle(exchange, this::loyaltyUpdate));
        server.createContext(LoyaltyPeer.PATH, exchange -> handle(exchange,x->loyaltyPeer(x,false)));
        server.createContext("/v1/sales/checkout", exchange -> handle(exchange, this::checkout));
        server.createContext("/v1/overrides/attach", exchange -> handle(exchange, x -> overrideCode(x, true)));
        server.createContext("/v1/overrides/end", exchange -> handle(exchange, x -> overrideCode(x, false)));
        server.createContext("/v1/sales-tasks/read", exchange -> handle(exchange, x -> salesTasks(x,false)));
        server.createContext("/v1/display/image", exchange -> handle(exchange, this::displayImage));
        server.createContext("/v1/display/work-queue", exchange -> handle(exchange, this::displayWorkQueue));
        server.createContext("/v1/orders/work-queue", exchange -> handle(exchange, this::ordersWorkQueue));
        server.createContext("/v1/sales-tasks/update", exchange -> handle(exchange, x -> salesTasks(x,true)));
        server.createContext("/v1/sales/search", exchange -> handle(exchange, this::searchSales));
        server.createContext("/v1/sales/advanced-return-search", exchange -> handle(exchange, this::advancedReturnSearch));
        server.createContext("/v1/sales/return-stores", exchange -> handle(exchange, this::returnStores));
        server.createContext("/v1/sales/return-details", exchange -> handle(exchange, this::returnDetails));
        server.createContext("/v1/sales/refund", exchange -> handle(exchange, this::refund));
        server.createContext("/v1/sales/receipt", exchange -> handle(exchange, this::saleReceipt));
        server.createContext("/v1/sales/history", exchange -> handle(exchange, this::salesHistory));
        server.createContext("/v1/sales/details", exchange -> handle(exchange, this::salesDetails));
        server.createContext("/v1/held-carts/create", exchange -> handle(exchange, this::createHeldCart));
        server.createContext("/v1/held-carts/list", exchange -> handle(exchange, this::listHeldCarts));
        server.createContext("/v1/held-carts/resume", exchange -> handle(exchange, this::resumeHeldCart));
        server.createContext("/v1/inventory/lookups", exchange -> handle(exchange, this::inventoryLookups));
        server.createContext("/v1/inventory/cross-store-search", exchange -> handle(exchange, this::crossStoreInventorySearch));
        server.createContext("/v1/inventory/receiving-search", exchange -> handle(exchange, this::receivingSearch));
        server.createContext("/v1/inventory/receiving-barcode", exchange -> handle(exchange, this::addReceivingBarcode));
        server.createContext("/v1/inventory/list", exchange -> handle(exchange, this::inventoryList));
        server.createContext(SocialMediaAccess.PATH, exchange -> handle(exchange, this::socialMediaRead));
        server.createContext("/v1/products/merge", exchange -> handle(exchange, this::mergeProducts));
        server.createContext("/v1/inventory/details", exchange -> handle(exchange, this::inventoryDetails));
        server.createContext("/v1/inventory/receiving-history", exchange -> handle(exchange, this::receivingHistory));
        for(String action:List.of("load","detail","post","reverse","checkout","account-preview","account-transfer")) {
            server.createContext("/v1/stock-ledger/"+action, exchange -> handle(exchange, context -> stockLedger(context,action)));
        }
        server.createContext("/v1/inventory/receive", exchange -> handle(exchange, this::receiveInventory));
        server.createContext("/v1/transfers/destinations", exchange -> handle(exchange, this::transferDestinations));
        server.createContext("/v1/transfers/products", exchange -> handle(exchange, this::transferProducts));
        server.createContext("/v1/transfers/incoming", exchange -> handle(exchange, this::incomingTransfers));
        server.createContext("/v1/transfers/change", exchange -> handle(exchange, this::changeTransfer));
        server.createContext("/v1/transfers/outgoing", exchange -> handle(exchange, this::outgoingTransfers));
        server.createContext("/v1/transfers/items", exchange -> handle(exchange, this::transferItems));
        server.createContext("/v1/transfers/create", exchange -> handle(exchange, this::createTransfer));
        server.createContext("/v1/transfers/receive", exchange -> handle(exchange, this::receiveTransfer));
        server.createContext("/v1/catalog/departments/list", exchange -> handle(exchange, this::catalogDepartments));
        server.createContext("/v1/catalog/departments/save", exchange -> handle(exchange, this::saveCatalogDepartment));
        server.createContext("/v1/catalog/vendors/list", exchange -> handle(exchange, this::catalogVendors));
        server.createContext("/v1/catalog/vendors/save", exchange -> handle(exchange, this::saveCatalogVendor));
        server.createContext("/v1/catalog/customer-types/list", exchange -> handle(exchange, this::catalogCustomerTypes));
        server.createContext("/v1/catalog/customer-types/save", exchange -> handle(exchange, this::saveCatalogCustomerType));
        server.createContext("/v1/products/edit-search", exchange -> handle(exchange, this::editableProductSearch));
        server.createContext("/v1/products/studio-list", exchange -> handle(exchange, this::studioProductList));
        server.createContext("/v1/studio/branding", exchange -> handle(exchange, this::studioBranding));
        StudioPublicationTemplateStore.start();
        StudioPhotoQueue.current();
        server.createContext("/v1/studio/templates", exchange -> handle(exchange, this::studioTemplates));
        server.createContext("/v1/studio/drive-catalog", exchange -> handle(exchange, this::studioDriveCatalog));
        server.createContext(StudioSublimationCatalog.PATH, exchange -> handle(exchange, this::studioSublimationCatalog));
        server.createContext(StudioSublimationCatalog.SIZE_PATH, exchange -> handle(exchange, this::studioSublimationSize));
        server.createContext(StudioSublimationCatalog.SETUP_PATH, exchange -> handle(exchange, this::studioSublimationSetup));
        server.createContext("/v1/studio/fonts", exchange -> handle(exchange, this::studioFonts));
        server.createContext("/v1/studio/phone-capture", exchange -> handle(exchange, this::studioPhoneCapture));
        server.createContext("/v1/printers/labels", exchange -> handle(exchange, this::sharedLabelPrinter));
        server.createContext("/v1/studio/photo-queue", exchange -> handle(exchange, this::studioPhotoQueue));
        server.createContext(StudioDocumentQueue.PATH, exchange -> handle(exchange, this::studioDocumentQueue));
        StudioTemplateStore.current(); // Resume durable OneDrive retries even before a client connects.
        server.createContext("/v1/studio/remove-background", exchange -> handle(exchange, this::studioRemoveBackground));
        server.createContext(StudioPdfOcrService.PATH, exchange -> handle(exchange, this::studioPdfOcr));
        server.createContext(StudioPdfOcrService.STATUS_PATH, exchange -> handle(exchange, this::studioPdfOcr));
        server.createContext("/v1/studio/progress", exchange -> handle(exchange, this::studioProgress));
        server.createContext("/v1/products/studio-source", exchange -> handle(exchange, this::studioProductSource));
        server.createContext("/v1/products/studio-import", exchange -> handle(exchange, this::studioProductImport));
        server.createContext("/v1/products/studio-reviews", exchange -> handle(exchange, this::studioReviews));
        server.createContext("/v1/products/image-coverage", exchange -> handle(exchange, this::imageCoverage));
        server.createContext("/v1/products/image-coverage-assign", exchange -> handle(exchange, this::assignImageCoverage));
        server.createContext("/v1/products/ad-draft", exchange -> handle(exchange, this::adDraft));
        server.createContext("/v1/products/studio-review-photo", exchange -> handle(exchange, this::studioReviewPhoto));
        server.createContext("/v1/products/studio-review-upload", exchange -> handle(exchange, this::studioReviewUpload));
        server.createContext("/v1/products/studio-review-replace", exchange -> handle(exchange, this::studioReviewReplace));
        server.createContext("/v1/products/studio-review-decision", exchange -> handle(exchange, this::studioReviewDecision));
        server.createContext("/v1/products/archived-search", exchange -> handle(exchange, this::archivedProductSearch));
        server.createContext("/v1/products/price-tags", exchange -> handle(exchange, this::priceTagProductSearch));
        server.createContext("/v1/products/price-tag-settings", exchange -> handle(exchange, this::priceTagSettings));
        server.createContext("/v1/products/groups/items", exchange -> handle(exchange, this::variantSetupItems));
        server.createContext("/v1/products/groups/list", exchange -> handle(exchange, this::productGroups));
        server.createContext("/v1/products/groups/save", exchange -> handle(exchange, this::saveProductGroup));
        server.createContext("/v1/items/customer-access", exchange -> handle(exchange, this::itemCustomerAccess));
        server.createContext("/v1/products/create", exchange -> handle(exchange, this::createProduct));
        server.createContext("/v1/products/tags/state", exchange -> handle(exchange, this::productTagsState));
        server.createContext("/v1/products/tags/update", exchange -> handle(exchange, this::productTagsUpdate));
        server.createContext("/v1/products/update", exchange -> handle(exchange, this::updateProduct));
        server.createContext("/v1/products/archive", exchange -> handle(exchange, x -> mutateProductLifecycle(x, true)));
        server.createContext("/v1/products/restore", exchange -> handle(exchange, x -> mutateProductLifecycle(x, false)));
        server.createContext("/v1/products/bulk-archive", exchange -> handle(exchange, this::bulkArchiveProducts));
        server.createContext("/v1/products/clear-barcodes", exchange -> handle(exchange, this::clearProductBarcodes));
        server.createContext("/v1/products/inline-update", exchange -> handle(exchange, this::inlineUpdateProduct));
        server.createContext("/v1/products/non-rounded-prices", exchange -> handle(exchange, this::nonRoundedProductPrices));
        server.createContext("/v1/products/round-prices", exchange -> handle(exchange, this::roundProductPrices));
        server.createContext("/v1/sync/status", exchange -> handle(exchange, this::syncStatus));
        server.createContext("/v1/sync/billing-period", exchange -> handle(exchange, this::syncBillingPeriod));
        server.createContext("/v1/sync/run", exchange -> handle(exchange, this::runSync));
        server.createContext("/v1/sync/resolve", exchange -> handle(exchange, this::resolveSyncConflict));
        server.createContext("/v1/mobile-item-web/status", exchange -> handle(exchange, this::mobileItemWebStatus));
        server.createContext("/v1/mobile-item-web/start", exchange -> handle(exchange, this::mobileItemWebStart));
        server.createContext("/v1/mobile-item-web/stop", exchange -> handle(exchange, this::mobileItemWebStop));
        server.createContext("/v1/mobile-item-web/activation", exchange -> handle(exchange, this::mobileItemWebActivation));
        server.createContext("/v1/mobile-item-web/photo-handoff", exchange -> handle(exchange, this::mobileItemPhotoHandoff));
        server.createContext("/v1/mobile-item-web/photo-handoff/status", exchange -> handle(exchange, this::mobileItemPhotoHandoffStatus));
        server.createContext("/v1/scheduler-web/status", exchange -> handle(exchange, this::schedulerWebStatus));
        server.createContext("/v1/employee-web/admin", exchange -> handle(exchange, this::employeeWebAdmin));
        server.createContext("/v1/scheduler-web/start", exchange -> handle(exchange, this::schedulerWebStart));
        server.createContext("/v1/scheduler-web/stop", exchange -> handle(exchange, this::schedulerWebStop));
        server.createContext("/v1/workstation/settings", exchange -> handle(exchange, this::workstationSettings));
        server.createContext("/v1/workstation/device-code", exchange -> handle(exchange, this::updateWorkstationDeviceCode));
        server.createContext("/v1/workstation/timezone", exchange -> handle(exchange, this::updateWorkstationTimezone));
        server.createContext("/v1/phone-minutes/history", exchange -> handle(exchange, this::phoneMinutesHistory));
        server.createContext("/v1/phone-minutes/create", exchange -> handle(exchange, x -> phoneMinutesMutation(x,false)));
        server.createContext("/v1/phone-minutes/reverse", exchange -> handle(exchange, x -> phoneMinutesMutation(x,true)));
        server.createContext("/v1/customer-accounts/list", exchange -> handle(exchange, this::customerAccountList));
        server.createContext("/v1/customer-accounts/files", exchange -> handle(exchange, this::customerFiles));
        server.createContext("/v1/customer-accounts/details", exchange -> handle(exchange, this::customerAccountDetails));
        server.createContext("/v1/customer-accounts/save", exchange -> handle(exchange, this::saveCustomerAccount));
        server.createContext("/v1/customer-accounts/credit-hold", exchange -> handle(exchange, this::setCustomerCreditHold));
        server.createContext("/v1/customer-accounts/merge", exchange -> handle(exchange, this::mergeCustomerAccounts));
        server.createContext("/v1/customer-accounts/adjust", exchange -> handle(exchange, this::adjustCustomerAccount));
        server.createContext("/v1/customer-accounts/transactions", exchange -> handle(exchange, this::customerAccountTransactions));
        server.createContext("/v1/customer-accounts/payments", exchange -> handle(exchange, this::customerAccountPayments));
        server.createContext("/v1/customer-accounts/open-balances", exchange -> handle(exchange, this::customerAccountOpenBalances));
        server.createContext("/v1/customer-accounts/payment-receipt", exchange -> handle(exchange, this::customerAccountPaymentReceipt));
        server.createContext("/v1/customer-accounts/card-audit", exchange -> handle(exchange, this::customerAccountCardAudit));
        server.createContext("/v1/customer-accounts/card-issue", exchange -> handle(exchange, this::customerAccountCardIssue));
        server.createContext("/v1/employees/change-pin", exchange -> handle(exchange, this::changeEmployeePin));
        server.createContext("/v1/cash/change-basket/state", exchange -> handle(exchange, this::changeBasketState));
        server.createContext("/v1/cash/change-basket/history", exchange -> handle(exchange, this::changeBasketHistory));
        server.createContext("/v1/cash/change-basket/update", exchange -> handle(exchange, this::updateChangeBasket));
        server.createContext("/v1/cash/drawer/state", exchange -> handle(exchange, this::cashDrawerState));
        server.createContext("/v1/cash/drawer/open", exchange -> handle(exchange, this::openCashDrawer));
        server.createContext("/v1/cash/drawer/handover", exchange -> handle(exchange, this::handoverCashDrawer));
        server.createContext("/v1/cash/drawer/close", exchange -> handle(exchange, this::closeCashDrawer));
        server.createContext("/v1/cash/drawer/recent", exchange -> handle(exchange, this::recentCashDrawers));
        server.createContext("/v1/cash/drawer/reprint", exchange -> handle(exchange, this::reprintCashDrawer));
        server.createContext("/v1/cash/drawer/revise", exchange -> handle(exchange, this::reviseCashDrawer));
        server.createContext("/v1/cash/drawer/draft/load", exchange -> handle(exchange, this::loadCashDrawerDraft));
        server.createContext("/v1/cash/drawer/draft/save", exchange -> handle(exchange, this::saveCashDrawerDraft));
        server.createContext("/v1/cash/drawer/history", exchange -> handle(exchange, this::cashDrawerHistory));
        server.createContext("/v1/cash/drawer/admin-state", exchange -> handle(exchange, this::cashDrawerAdminState));
        server.createContext("/v1/cash/drawer/save", exchange -> handle(exchange, this::saveCashDrawer));
        server.createContext("/v1/cash/drawer/assign", exchange -> handle(exchange, this::assignCashDrawer));
        server.createContext("/v1/cash/drawer/unassign", exchange -> handle(exchange, this::unassignCashDrawer));
        server.createContext("/v1/cash/drawer/change-target", exchange -> handle(exchange, this::saveCashDrawerChangeTarget));
        server.createContext("/v1/security/mobile-devices/state", exchange -> handle(exchange, x -> mobileDeviceAdmin(x,"state")));
        server.createContext("/v1/security/mobile-devices/restore", exchange -> handle(exchange, x -> mobileDeviceAdmin(x,"restore")));
        server.createContext("/v1/security/mobile-devices/repair", exchange -> handle(exchange, x -> mobileDeviceAdmin(x,"repair")));
        server.createContext("/v1/security/mobile-devices/issue", exchange -> handle(exchange, x -> mobileDeviceAdmin(x,"issue")));
        server.createContext("/v1/security/mobile-devices/update", exchange -> handle(exchange, x -> mobileDeviceAdmin(x,"update")));
        server.createContext("/v1/security/devices/list", exchange -> handle(exchange, this::deviceAdminList));
        server.createContext("/v1/security/devices/sessions", exchange -> handle(exchange, this::deviceAdminSessions));
        server.createContext("/v1/security/devices/update", exchange -> handle(exchange, this::deviceAdminUpdate));
        server.createContext("/v1/security/scheduler-devices/list", exchange -> handle(exchange, this::schedulerDeviceAdminList));
        server.createContext("/v1/security/scheduler-devices/update", exchange -> handle(exchange, this::schedulerDeviceAdminUpdate));
        server.createContext("/v1/security/servers/list", exchange -> handle(exchange, this::serverAdminList));
        server.createContext("/v1/security/servers/update", exchange -> handle(exchange, this::serverAdminUpdate));
        server.createContext("/v1/security/servers/prepare-standby", exchange -> handle(exchange, x->serverAdminAction(x,"PREPARE_STANDBY")));
        server.createContext("/v1/security/servers/begin-handoff", exchange -> handle(exchange, x->serverAdminAction(x,"BEGIN_HANDOFF")));
        server.createContext("/v1/security/servers/handoff-status", exchange -> handle(exchange, this::serverAdminHandoffStatus));
        server.createContext("/v1/security/servers/emergency-takeover", exchange -> handle(exchange, x->serverAdminAction(x,"EMERGENCY_TAKEOVER")));
        server.createContext("/v1/security/servers/retire", exchange -> handle(exchange, x->serverAdminAction(x,"RETIRE")));
        server.createContext("/v1/security/status", exchange -> handle(exchange, this::deviceSecurityStatus));
        for (String action : List.of("stores","list","resolve","history","count","label","pair","retire","checkout","return","force-return"))
            server.createContext("/v1/store-keys/"+action, exchange -> handle(exchange, x -> storeKeys(x,action)));
        server.createContext(StoreKeyPeer.PATH, exchange -> handle(exchange, x->storeKeyPeer(x,false)));
        server.createContext("/v1/locations/list", exchange -> handle(exchange, this::locationList));
        server.createContext("/v1/locations/save", exchange -> handle(exchange, this::saveLocation));
        server.createContext("/v1/locations/process-email", exchange -> handle(exchange, this::processLocationEmail));
        server.createContext("/v1/locations/gmail/client-status", exchange -> handle(exchange, x -> gmailOperation(x, "CLIENT_STATUS")));
        server.createContext("/v1/locations/gmail/import-client", exchange -> handle(exchange, x -> gmailOperation(x, "IMPORT_CLIENT")));
        server.createContext("/v1/locations/gmail/status", exchange -> handle(exchange, x -> gmailOperation(x, "STATUS")));
        server.createContext("/v1/locations/gmail/begin", exchange -> handle(exchange, x -> gmailOperation(x, "BEGIN")));
        server.createContext("/v1/locations/gmail/complete", exchange -> handle(exchange, x -> gmailOperation(x, "COMPLETE")));
        server.createContext("/v1/locations/gmail/disconnect", exchange -> handle(exchange, x -> gmailOperation(x, "DISCONNECT")));
        server.createContext("/v1/locations/gmail/test", exchange -> handle(exchange, x -> gmailOperation(x, "TEST")));
        server.createContext("/v1/reports/options", exchange -> handle(exchange, this::reportOptions));
        server.createContext("/v1/reports/load", exchange -> handle(exchange, this::loadReports));
        server.createContext("/v1/reports/orders", exchange -> handle(exchange, this::orderReport));
        server.createContext("/v1/reports/invoices", exchange -> handle(exchange, this::invoiceReport));
        server.createContext("/v1/maintenance/parts/list", exchange -> handle(exchange, this::maintenancePartsList));
        server.createContext("/v1/maintenance/parts/save", exchange -> handle(exchange, this::maintenancePartSave));
        server.createContext("/v1/maintenance/parts/delete", exchange -> handle(exchange, this::maintenancePartDelete));
        server.createContext("/v1/maintenance/machines/state", exchange -> handle(exchange, this::machineState));
        server.createContext("/v1/maintenance/machines/detail", exchange -> handle(exchange, this::machineDetail));
        server.createContext("/v1/maintenance/machines/update", exchange -> handle(exchange, this::machineMutation));
        server.createContext("/v1/maintenance/workflow/state", exchange -> handle(exchange, this::maintenanceWorkflowState));
        server.createContext("/v1/maintenance/workflow/detail", exchange -> handle(exchange, this::maintenanceWorkflowDetail));
        server.createContext("/v1/maintenance/workflow/update", exchange -> handle(exchange, this::maintenanceWorkflowMutation));
        server.createContext("/v1/overseas-orders/workflow", exchange -> handle(exchange, this::overseasOrders));
        server.createContext("/v1/custom-orders/catalog", exchange -> handle(exchange, this::customOrderCatalog));
        server.createContext("/v1/custom-orders/create", exchange -> handle(exchange, this::createCustomOrder));
        server.createContext("/v1/custom-orders/dashboard", exchange -> handle(exchange, this::customOrderDashboard));
        server.createContext("/v1/custom-orders/assign", exchange -> handle(exchange, this::assignCustomOrder));
        server.createContext("/v1/custom-orders/holds", exchange -> handle(exchange, this::customOrderHolds));
        server.createContext("/v1/custom-orders/admin/state", exchange -> handle(exchange, this::customCatalogAdminState));
        server.createContext("/v1/custom-orders/admin/update", exchange -> handle(exchange, this::customCatalogAdminMutation));
        server.createContext("/v1/custom-orders/workflow/read", exchange -> handle(exchange, this::customOrderWorkflowRead));
        server.createContext("/v1/custom-orders/cross-store", exchange -> handle(exchange, this::crossStoreOrders));
        server.createContext("/v1/custom-orders/workflow/update", exchange -> handle(exchange, this::customOrderWorkflowMutation));
        server.createContext("/v1/custom-orders/exchange/preview", exchange -> handle(exchange, x -> customOrderExchange(x, false)));
        server.createContext("/v1/custom-orders/exchange/update", exchange -> handle(exchange, x -> customOrderExchange(x, true)));
        server.createContext("/v1/custom-orders/media/read", exchange -> handle(exchange, this::customOrderMediaRead));
        server.createContext("/v1/custom-orders/media/update", exchange -> handle(exchange, this::customOrderMediaMutation));
        server.createContext("/v1/configuration/read", exchange -> handle(exchange, this::companyCustomizationRead));
        server.createContext("/v1/configuration/update", exchange -> handle(exchange, this::companyCustomizationMutation));
        server.createContext("/v1/display/update/latest", exchange -> handle(exchange, this::latestAppRelease));
        server.createContext("/v1/display/update/sign", exchange -> handle(exchange, this::signAppRelease));
        server.createContext("/v1/cloud/update/latest", exchange -> handle(exchange, this::latestAppRelease));
        server.createContext("/v1/cloud/update/sign", exchange -> handle(exchange, this::signAppRelease));
        server.createContext("/v1/cloud/storage/upload", exchange -> handle(exchange, this::uploadCloudFile));
        server.createContext("/v1/cloud/storage/download", exchange -> handle(exchange, this::downloadCloudFile));
        server.createContext("/v1/images/fetch", exchange -> handle(exchange, this::fetchImageAsset));
        server.createContext("/v1/images/list", exchange -> handle(exchange, this::listImageAssets));
        server.createContext("/v1/images/reconcile", exchange -> handle(exchange, this::reconcileImageAssets));
        server.createContext("/v1/images/retain", exchange -> handle(exchange, this::retainImageAsset));
        server.createContext("/v1/images/purge", exchange -> handle(exchange, this::purgeImageAsset));
        server.createContext("/v1/images/onedrive/begin", exchange -> handle(exchange, c -> oneDriveImageAction(c,"BEGIN")));
        server.createContext("/v1/images/onedrive/activate", exchange -> handle(exchange, c -> oneDriveImageAction(c,"ACTIVATE")));
        server.createContext("/v1/images/onedrive/rollback", exchange -> handle(exchange, c -> oneDriveImageAction(c,"ROLLBACK")));
        server.createContext("/v1/images/onedrive/configure", exchange -> handle(exchange, this::configureOneDriveImages));
        server.createContext("/v1/images/onedrive/certificate", exchange -> handle(exchange, this::oneDriveCertificate));
        server.createContext("/v1/accounting/balance-sheet/workspace", exchange -> handle(exchange, this::balanceSheetWorkspace));
        server.createContext("/v1/accounting/balance-sheet/read", exchange -> handle(exchange, this::balanceSheetRead));
        server.createContext("/v1/accounting/balance-sheet/update", exchange -> handle(exchange, this::balanceSheetMutation));
        server.createContext("/v1/email/queue", exchange -> handle(exchange, this::queueEmail));
        server.createContext("/v1/whatsapp/send", exchange -> handle(exchange, this::sendWhatsApp));
        server.createContext("/v1/whatsapp/configuration", exchange -> handle(exchange, this::whatsAppConfiguration));
        server.createContext("/v1/whatsapp/configuration/save", exchange -> handle(exchange, this::saveWhatsAppConfiguration));
        server.createContext("/v1/documents/custom-order-slip", exchange -> handle(exchange, this::customOrderSlip));
        server.createContext("/v1/time-clock/auto-close/settings", exchange -> handle(exchange, this::timeClockAutoCloseSettings));
        server.createContext("/v1/time-clock/auto-close/save-settings", exchange -> handle(exchange, this::saveTimeClockAutoCloseSettings));
        server.createContext("/v1/time-clock/auto-close/reviews", exchange -> handle(exchange, this::timeClockAutoCloseReviews));
        server.createContext("/v1/time-clock/auto-close/notice", exchange -> handle(exchange, this::timeClockAutoCloseNotice));
        server.createContext("/v1/time-clock/auto-close/confirm", exchange -> handle(exchange, this::confirmTimeClockAutoClose));
        server.createContext("/v1/time-clock/auto-close/correct", exchange -> handle(exchange, this::correctTimeClockAutoClose));
        server.createContext("/v1/time-clock/half-day", exchange -> handle(exchange, this::setDailyHalfDay));
        server.createContext("/v1/time-clock/correct", exchange -> handle(exchange, this::correctTimeClockSession));
        server.createContext("/v1/time-clock/manual/employees", exchange -> handle(exchange, this::manualTimeClockEmployees));
        server.createContext("/v1/time-clock/manual/create", exchange -> handle(exchange, this::createManualTimeClock));
        server.createContext("/v1/time-clock/dashboard", exchange -> handle(exchange, this::timeClockDashboard));
        server.createContext(ShiftGreetings.PATH, exchange -> handle(exchange, this::shiftGreetings));
        server.createContext("/v1/time-clock/punch-state", exchange -> handle(exchange, this::timeClockPunchState));
        server.createContext("/v1/time-clock/punch", exchange -> handle(exchange, this::timeClockPunch));
        server.createContext("/v1/payroll/dashboard", exchange -> handle(exchange, this::payrollDashboard));
        server.createContext("/v1/payroll/bonus", exchange -> handle(exchange, this::payrollBonus));
        server.createContext("/v1/payroll/pay", exchange -> handle(exchange, this::payrollPay));
        server.createContext("/v1/employees/badge-data", exchange -> handle(exchange, this::employeeBadgeData));
        server.createContext("/v1/employees/badge-printed", exchange -> handle(exchange, this::employeeBadgePrinted));
        server.createContext("/v1/employees/wallet", exchange -> handle(exchange, this::employeeWallet));
        server.createContext("/v1/employees/admin/state", exchange -> handle(exchange, this::employeeAdminState));
        server.createContext("/v1/employees/registrations", exchange -> handle(exchange, this::employeeRegistrations));
        server.createContext("/v1/employees/admin/update", exchange -> handle(exchange, this::employeeAdminMutation));
        server.createContext("/v1/quotations/read", exchange -> handle(exchange, this::quotationRead));
        server.createContext("/v1/publications", exchange -> handle(exchange, this::publications));
        server.createContext("/v1/quotations/update", exchange -> handle(exchange, this::quotationMutation));
        server.createContext("/v1/documents/quotation-invoice", exchange -> handle(exchange, this::quotationDocument));
        server.createContext("/v1/notifications/list", exchange -> handle(exchange, this::notificationList));
        server.createContext("/v1/notifications/update", exchange -> handle(exchange, this::notificationUpdate));
        server.createContext("/v1/schedule/locations", exchange -> handle(exchange, this::scheduleLocations));
        server.createContext("/v1/schedule/employees", exchange -> handle(exchange, this::scheduleEmployees));
        server.createContext("/v1/schedule/shifts", exchange -> handle(exchange, this::scheduleShifts));
        server.createContext("/v1/schedule/range", exchange -> handle(exchange, this::scheduleRange));
        server.createContext("/v1/schedule/holidays", exchange -> handle(exchange, this::scheduleHolidays));
        server.createContext("/v1/schedule/snapshot", exchange -> handle(exchange, this::scheduleSnapshot));
        server.createContext("/v1/schedule/update", exchange -> handle(exchange, this::scheduleUpdate));
        server.createContext("/v1/schedule/auto-generate", exchange -> handle(exchange, this::autoScheduleGenerate));
        server.createContext("/v1/schedule/auto-apply", exchange -> handle(exchange, this::autoScheduleApply));
        server.createContext("/v1/security/roles/state", exchange -> handle(exchange, this::roleAdminState));
        server.createContext("/v1/security/roles/selected", exchange -> handle(exchange, this::roleAdminSelected));
        server.createContext("/v1/security/roles/save", exchange -> handle(exchange, this::roleAdminSave));
        server.createContext("/v1/security/roles/add", exchange -> handle(exchange, this::roleAdminAdd));
    }

    private ApiResult latestAppRelease(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        boolean displayUpdate=context.exchange().getRequestURI().getPath().startsWith("/v1/display/update/");
        if(displayUpdate && device.studio())throw new ApiException(403,"DISPLAY_DEVICE_REQUIRED","Pair this computer as a display.",false);
        if (!displayUpdate) authenticateSession(context.exchange(), device, true);
        String platform = required(context.body(), "platform", 40).toLowerCase(java.util.Locale.ROOT);
        String application = optional(context.body(), "application", 40);
        if(displayUpdate && application!=null && !application.isBlank())throw new ApiException(403,"UPDATE_ARTIFACT_DENIED","Display devices use SmartStock updates only.",false);
        boolean studioUpdate = device.studio() || "smartstudio".equals(application);
        if (!platform.matches("[a-z0-9._-]+")) throw new ApiException(400, "VALIDATION_ERROR", "The update platform is invalid.", false);
        String query = "select=release_id,version,build_number,platform,artifact_bucket,artifact_path,sha256,file_size_bytes,release_notes,required,minimum_supported_version"
                + "&published=eq.true&platform=in.(" + cloudEncode(platform) + ",all)&order=build_number.desc&limit=1";
        query += studioUpdate ? "&artifact_path=like.smartstudio/*" : "&artifact_path=not.like.smartstudio/*";
        HttpResponse<String> response = cloudRequest(HttpRequest.newBuilder()
                .uri(URI.create(SupabaseSessionManager.getSupabaseUrl() + "/rest/v1/app_releases?" + query))
                .timeout(Duration.ofSeconds(20)).header("Accept", "application/json").GET());
        com.google.gson.JsonArray rows = JsonParser.parseString(response.body()).getAsJsonArray();
        if (rows.isEmpty()) { Map<String,Object> empty=new LinkedHashMap<>();empty.put("release",null);return ApiResult.ok(empty); }
        JsonObject row = rows.get(0).getAsJsonObject();
        AppUpdateService.AppRelease release = new AppUpdateService.AppRelease(
                row.get("release_id").getAsLong(), row.get("version").getAsString(), row.get("build_number").getAsInt(),
                row.get("platform").getAsString(), row.get("artifact_bucket").getAsString(), row.get("artifact_path").getAsString(),
                row.get("sha256").getAsString(), row.get("file_size_bytes").getAsLong(),
                row.has("release_notes") && !row.get("release_notes").isJsonNull() ? row.get("release_notes").getAsString() : "",
                row.has("required") && row.get("required").getAsBoolean(),
                row.has("minimum_supported_version") && !row.get("minimum_supported_version").isJsonNull()
                        ? row.get("minimum_supported_version").getAsString() : "");
        return ApiResult.ok(Map.of("release", release));
    }

    private ApiResult signAppRelease(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        boolean displayUpdate=context.exchange().getRequestURI().getPath().startsWith("/v1/display/update/");
        if(displayUpdate && device.studio())throw new ApiException(403,"DISPLAY_DEVICE_REQUIRED","Pair this computer as a display.",false);
        if (!displayUpdate) authenticateSession(context.exchange(), device, true);
        String bucket = required(context.body(), "bucket", 100);
        String path = required(context.body(), "path", 1000);
        if(displayUpdate && path.startsWith("smartstudio/"))throw new ApiException(403,"UPDATE_ARTIFACT_DENIED","Display devices use SmartStock updates only.",false);
        if (device.studio() && !path.startsWith("smartstudio/"))
            throw new ApiException(403,"UPDATE_ARTIFACT_DENIED","Choose a SmartStudio update.",false);
        if (R2UpdateUrlSigner.handles(bucket)) {
            if (!R2UpdateUrlSigner.R2_BUCKET_REFERENCE.equals(bucket)
                    || path.startsWith("/") || path.contains("..") || path.contains("\\")) {
                throw new ApiException(403, "UPDATE_ARTIFACT_DENIED",
                        "The requested update artifact is not allowed.", false);
            }
            requirePublishedUpdateArtifact(bucket, path);
            return ApiResult.ok(Map.of("url", R2UpdateUrlSigner.createDownloadUrl(bucket, path)));
        }
        if (!"smartstock-releases".equals(bucket) || path.startsWith("/")
                || path.contains("..") || path.contains("\\")) {
            throw new ApiException(403, "UPDATE_ARTIFACT_DENIED", "The requested update artifact is not allowed.", false);
        }
        requirePublishedUpdateArtifact(bucket, path);
        String encodedPath = java.util.Arrays.stream(path.split("/"))
                .filter(part -> !part.isBlank()).map(LanApiServer::cloudEncode)
                .collect(java.util.stream.Collectors.joining("/"));
        HttpResponse<String> response = cloudRequest(HttpRequest.newBuilder()
                .uri(URI.create(SupabaseSessionManager.getSupabaseUrl() + "/storage/v1/object/sign/"
                        + cloudEncode(bucket) + "/" + encodedPath))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"expiresIn\":600}", StandardCharsets.UTF_8)));
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        String signed = body.has("signedURL") ? body.get("signedURL").getAsString() : body.get("signedUrl").getAsString();
        return ApiResult.ok(Map.of("url", AppUpdateService.resolveSignedDownloadUrl(SupabaseSessionManager.getSupabaseUrl(), signed)));
    }

    private static void requirePublishedUpdateArtifact(String bucket, String path) throws Exception {
        String query = "select=release_id"
                + "&published=eq.true"
                + "&artifact_bucket=eq." + cloudEncode(bucket)
                + "&artifact_path=eq." + cloudEncode(path)
                + "&limit=1";
        HttpResponse<String> response = cloudRequest(HttpRequest.newBuilder()
                .uri(URI.create(SupabaseSessionManager.getSupabaseUrl() + "/rest/v1/app_releases?" + query))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .GET());
        com.google.gson.JsonArray rows = JsonParser.parseString(response.body()).getAsJsonArray();
        if (rows.isEmpty()) {
            throw new ApiException(403, "UPDATE_ARTIFACT_DENIED",
                    "The requested update artifact is not published.", false);
        }
    }

    private ApiResult uploadCloudFile(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String bucket = required(context.body(), "bucket", 100);
        String path = required(context.body(), "path", 1000);
        String contentType = required(context.body(), "contentType", 200);
        boolean employeeFile = "employee files".equals(bucket)
                && (path.startsWith("employee photos/") || path.startsWith("ID cards/"));
        boolean customerPhoto = "customer files".equals(bucket) && path.startsWith("customer photos/");
        boolean productImage = "Product Images".equals(bucket) && path.startsWith("products/");
        if ((!employeeFile && !customerPhoto && !productImage) || path.startsWith("/") || path.contains("..")) {
            throw new ApiException(403, "CLOUD_FILE_DENIED", "The requested employee file location is not allowed.", false);
        }
        if (employeeFile) try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "EMPLOYEE_MANAGEMENT");
        }
        if (customerPhoto) try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "CUSTOMER_ACCOUNTS");
        }
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(required(context.body(), "bytesBase64", MAX_CLOUD_FILE_BODY_BYTES)); }
        catch (IllegalArgumentException ex) { throw new ApiException(400, "INVALID_FILE", "The uploaded employee file is invalid.", false); }
        String requestedCategory=context.body().has("category")?context.body().get("category").getAsString():"PRODUCT";
        String category=employeeFile?"EMPLOYEE_PHOTO":customerPhoto?"CUSTOMER_PHOTO":switch(requestedCategory.toUpperCase(java.util.Locale.ROOT)){
            case "CUSTOM_ITEM"->"CUSTOM_ITEM";case "CUSTOM_VARIANT"->"CUSTOM_VARIANT";default->"PRODUCT";};
        if (path.startsWith("ID cards/")) {
            String encodedPath = java.util.Arrays.stream(path.split("/"))
                    .filter(part -> !part.isBlank()).map(LanApiServer::cloudEncode)
                    .collect(java.util.stream.Collectors.joining("/"));
            cloudRequest(HttpRequest.newBuilder().uri(URI.create(SupabaseSessionManager.getSupabaseUrl()
                            + "/storage/v1/object/" + cloudEncode(bucket) + "/" + encodedPath))
                    .timeout(Duration.ofSeconds(60)).header("Content-Type", contentType).header("x-upsert", "true")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)));
            String url = SupabaseSessionManager.getSupabaseUrl() + "/storage/v1/object/authenticated/"
                    + cloudEncode(bucket) + "/" + encodedPath;
            return ApiResult.ok(Map.of("url", url));
        }
        String reference;
        try (Connection connection = DB.getConnection()) {
            reference = ServerImageAssetService.storeUpload(connection, category, bucket, path, contentType,
                    path.substring(path.lastIndexOf('/') + 1),
                    productImage ? "PUBLIC" : "AUTHENTICATED", bytes);
        }
        return ApiResult.ok(Map.of("url", reference, "reference", reference));
    }

    private ApiResult fetchImageAsset(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String reference = required(context.body(), "reference", 100);
        try (Connection connection = DB.getConnection()) {
            try { OverseasOrderService.authorizeImageRead(connection,session.userId(),session.locationId(),reference); }
            catch(SecurityException e){throw new ApiException(403,"ACCESS_DENIED",e.getMessage(),false);}
            if (ServerImageAssetService.isEmployeePhoto(connection, reference)) {
                requireAnyPermission(connection, session.userId(), "EMPLOYEE_MANAGEMENT");
            }
        }
        ServerImageAssetService.AssetBytes asset = ServerImageAssetService.load(reference);
        return ApiResult.ok(Map.of(
                "bytesBase64", Base64.getEncoder().encodeToString(asset.bytes()),
                "contentType", asset.contentType(),
                "sha256", asset.sha256()));
    }

    private ApiResult listImageAssets(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
            return ApiResult.ok(Map.of("assets", ServerImageAssetService.list(connection),
                    "counts", ServerImageAssetService.counts(connection),
                    "oneDriveSetup",ServerImageAssetService.sharedOneDriveSetup(connection)));
        }
    }

    private ApiResult reconcileImageAssets(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
            ServerImageAssetService.SyncResult result = ServerImageAssetService.synchronize(connection);
            return ApiResult.ok(Map.of("result", result));
        }
    }

    private ApiResult retainImageAsset(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        UUID assetId = UUID.fromString(required(context.body(), "assetId", 80));
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
            ServerImageAssetService.retain(connection, assetId);
            return ApiResult.ok(Map.of("updated", true));
        }
    }

    private ApiResult purgeImageAsset(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        UUID assetId = UUID.fromString(required(context.body(), "assetId", 80));
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
            AuthenticatedUser actor = loadUser(connection, session.userId(), session.locationId());
            ServerImageAssetService.purge(connection, assetId, session.userId(), displayName(actor));
            return ApiResult.ok(Map.of("deleted", true));
        }
    }

    private ApiResult oneDriveImageAction(RequestContext context,String action)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            requireAnyPermission(connection,session.userId(),"COMPANY_PREFERENCES","COMPANY_CUSTOMIZATION");
            switch(action){
                case "BEGIN"->ServerImageAssetService.beginOneDriveMigration(connection);
                case "ACTIVATE"->{
                    try{ServerImageAssetService.activateOneDrive(connection);}
                    catch(ServerImageAssetService.OneDriveActivationException ex){
                        if(ex.getCause()!=null)ex.printStackTrace();
                        throw new ApiException(409,ex.code(),ex.getMessage(),false);
                    }
                }
                case "ROLLBACK"->ServerImageAssetService.rollbackToSupabase(connection);
                default->throw new IllegalArgumentException("Unknown OneDrive image action.");
            }
            return ApiResult.ok(Map.of("updated",true,"phase",ServerImageAssetService.phase(connection).name()));
        }
    }

    private ApiResult configureOneDriveImages(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        if(context.exchange().getRemoteAddress()==null||context.exchange().getRemoteAddress().getAddress()==null
                ||!context.exchange().getRemoteAddress().getAddress().isLoopbackAddress())
            throw new ApiException(403,"SERVER_LOCAL_REQUIRED","OneDrive credentials can be configured only from Company Preferences on the store server computer.",false);
        try(Connection connection=DB.getConnection()){
            requireAnyPermission(connection,session.userId(),"COMPANY_PREFERENCES","COMPANY_CUSTOMIZATION");
            try{
                String tenantId=required(context.body(),"tenantId",200),clientId=required(context.body(),"clientId",200),
                        driveId=required(context.body(),"driveId",500);
                ServerImageAssetService.configureOneDrive(tenantId,clientId,driveId,
                        optional(context.body(),"certificatePem",20000),optional(context.body(),"privateKeyPem",30000));
                ImageCloudProvider.ProbeResult probe=ServerImageAssetService.probeOneDrive(connection);
                ServerImageAssetService.publishOneDriveIdentifiers(connection,tenantId,clientId,driveId,
                        session.userId(),displayName(loadUser(connection,session.userId(),session.locationId())));
                ServerImageAssetService.publishCloudOneDriveIdentifiers(tenantId,clientId,driveId);
                return ApiResult.ok(Map.of("configured",true,"ready",probe.ready(),"message",probe.message()));
            }catch(ApiException ex){throw ex;}
            catch(Exception ex){
                String message=ex.getMessage()==null||ex.getMessage().isBlank()?"OneDrive setup failed on the server.":ex.getMessage();
                throw new ApiException(400,"ONEDRIVE_SETUP_FAILED",message,false);
            }
        }
    }

    private ApiResult oneDriveCertificate(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        if(context.exchange().getRemoteAddress()==null||context.exchange().getRemoteAddress().getAddress()==null
                ||!context.exchange().getRemoteAddress().getAddress().isLoopbackAddress())
            throw new ApiException(403,"SERVER_LOCAL_REQUIRED","OneDrive certificates can be generated only on the store server computer.",false);
        try(Connection connection=DB.getConnection()){
            requireAnyPermission(connection,session.userId(),"COMPANY_PREFERENCES","COMPANY_CUSTOMIZATION");
            OneDriveCertificateService.PublicCertificate certificate=ServerImageAssetService.generateOrLoadOneDriveCertificate();
            return ApiResult.ok(Map.of("certificatePem",certificate.certificatePem(),"thumbprint",certificate.thumbprint(),
                    "expiresAtEpochMillis",certificate.expiresAtEpochMillis()));
        }
    }

    private ApiResult downloadCloudFile(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "EMPLOYEE_MANAGEMENT");
        }
        String url = required(context.body(), "url", 4000);
        return ApiResult.ok(Map.of("bytesBase64", Base64.getEncoder().encodeToString(employeeFileBytes(url))));
    }

    static byte[] employeeFileBytes(String url) throws Exception {
        String prefix = SupabaseSessionManager.getSupabaseUrl() + "/storage/v1/object/authenticated/" + cloudEncode("employee files") + "/";
        if (!url.startsWith(prefix) || url.contains("..")) {
            throw new ApiException(403, "CLOUD_FILE_DENIED", "The requested employee file is not allowed.", false);
        }
        HttpRequest.Builder request = HttpRequest.newBuilder().uri(URI.create(url))
                        .timeout(Duration.ofSeconds(60)).GET();
        HttpResponse<byte[]> response = CLOUD_HTTP.send(
                ServerSupabaseCredentials.applyTo(request).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new ApiException(502, "CLOUD_REQUEST_FAILED", "The SmartStock Server could not download the employee file.", response.statusCode() >= 500);
        }
        if (response.body().length > 25L * 1024L * 1024L) throw new ApiException(413, "FILE_TOO_LARGE", "The employee file is too large.", false);
        return response.body();
    }

    private static HttpResponse<String> cloudRequest(HttpRequest.Builder builder) throws Exception {
        if (!ServerSupabaseCredentials.isConfigured()) {
            throw new ApiException(503, "CLOUD_NOT_CONFIGURED",
                    "Cloud services have not been configured on the SmartStock Server.", false);
        }
        HttpResponse<String> response = CLOUD_HTTP.send(
                ServerSupabaseCredentials.applyTo(builder).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new ApiException(502, "CLOUD_REQUEST_FAILED", "The SmartStock Server cloud request failed with HTTP " + response.statusCode() + ".", response.statusCode() >= 500);
        }
        return response;
    }

    private static String cloudEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private void health(HttpExchange exchange) throws IOException {
        if ("HEAD".equals(exchange.getRequestMethod())) {
            try (exchange) {
                exchange.sendResponseHeaders(200, -1);
            }
            return;
        }
        if (!"GET".equals(exchange.getRequestMethod())) {
            send(exchange, 405, failure("METHOD_NOT_ALLOWED", "Use GET for this endpoint.", false));
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("service", "SmartStock LAN Service");
        data.put("status", "ok");
        data.put("appVersion", utils.DeviceUtils.getAppVersion());
        data.put("discoveryReady", discoveryService != null && discoveryService.isReady());
        data.put("apiVersion", "v1");
        HealthReadiness local = healthReadiness();
        data.put("localSchemaVersion", local.version());
        data.put("localSchemaReady", local.ready());
        CloudSyncManifest.SchemaReadiness cloud =
                CloudSyncManifest.latestSchemaReadiness();
        data.put("cloudSchemaVersion", cloud.version());
        data.put("cloudSchemaReady", cloud.ready());
        data.put("certificateFingerprint", tlsIdentity.fingerprint());
        List<String> pairingProofs = tlsIdentity.pairingProofs();
        data.put("pairingProof", pairingProofs.get(0));
        data.put("previousPairingProof", pairingProofs.get(1));
        data.put("locationId", DatabaseConfig.load().locationId());
        data.put("companyName", healthCompanyName());
        send(exchange, 200, success(data));
    }

    private String healthCompanyName() {
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COALESCE(NULLIF(BTRIM(company_name),''),'SmartStock') FROM company_info WHERE company_info_id=1");
             ResultSet rows = statement.executeQuery()) {
            return rows.next() ? rows.getString(1) : "SmartStock";
        } catch (Exception ignored) {
            return "SmartStock";
        }
    }

    private HealthReadiness healthReadiness() {
        HealthReadiness ready = cachedHealthReadiness;
        Instant now = Instant.now();
        if (ready != null && ready.checkedAt().plusSeconds(30).isAfter(now)) return ready;
        synchronized (this) {
            ready = cachedHealthReadiness;
            if (ready != null && ready.checkedAt().plusSeconds(30).isAfter(now)) return ready;
            try (Connection connection = DB.getConnection()) {
                SchemaContractService.Readiness local = SchemaContractService.validateLocal(connection);
                ready = new HealthReadiness(local.version(), local.ready(), now);
            } catch (Exception ex) {
                ready = new HealthReadiness(null, false, now);
            }
            cachedHealthReadiness = ready;
            return ready;
        }
    }

    private record HealthReadiness(Integer version, boolean ready, Instant checkedAt) { }
    private ApiResult enroll(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        JsonObject body = context.body();
        requirePairingPhrase(body);
        String installationId = required(body, "installationId", 160);
        String publicKey = required(body, "publicKey", 8192);
        String fingerprint = optional(body, "deviceFingerprint", 512);
        String deviceName = optional(body, "deviceName", 200);
        String hostname = optional(body, "hostname", 255);
        String osName = optional(body, "osName", 200);
        String osVersion = optional(body, "osVersion", 200);
        String osArch = optional(body, "osArch", 100);
        String javaVersion = optional(body, "javaVersion", 100);
        String localUsername = optional(body, "localUsername", 255);
        String macAddresses = optional(body, "macAddresses", 4000);
        String appVersion = optional(body, "appVersion", 100);
        String requestedMode = optional(body, "accessMode", 30);
        String accessMode = "DISPLAY".equals(requestedMode) ? "DISPLAY" : "REMOTE_ADMIN".equals(requestedMode) ? "REMOTE_ADMIN" : "CLIENT";
        if (remoteGateway(context.exchange()) && (!"REMOTE_ADMIN".equals(accessMode)
                || context.exchange().getRequestURI().getPath().startsWith("/v1/studio/"))) {
            throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "This gateway only enrolls Remote Admin devices.", false);
        }
        String pairingChallenge = LanSecurity.randomToken();
        String pairingChallengeEnvelope = encryptForDevice(publicKey, pairingChallenge);

        if ("/v1/studio/devices/enroll".equals(context.exchange().getRequestURI().getPath())) {
            Integer location=DatabaseConfig.load().locationId();
            if(location==null)throw new ApiException(503,"STORE_NOT_CONFIGURED","This server has no configured store.",false);
            try(Connection c=DB.getConnection()) {
                c.setAutoCommit(false);
                try {
                    var enrolled=StudioDeviceEnrollmentService.enroll(c,body,location,pairingChallenge);
                    auditSecurity(c,"STUDIO_DEVICE_ENROLLMENT",enrolled.deviceId(),null,"Studio credential attached to physical device; Allow Studio controls approval");
                    c.commit();
                    return ApiResult.ok(Map.of("deviceId",enrolled.deviceId().toString(),"status",enrolled.allowed()?"APPROVED":"PENDING_APPROVAL","locationId",location,"pairingChallengeEnvelope",pairingChallengeEnvelope,"employeeActionRequired",false));
                } catch(Exception ex) {c.rollback();throw ex;}
            }
        }

        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
            Integer configuredDestination=DatabaseConfig.load().locationId();
            boolean remote = "REMOTE_ADMIN".equals(accessMode);
            if(configuredDestination!=null && !remote)StudioDeviceEnrollmentService.adoptStudioOnlyDevice(connection,body,configuredDestination);
            String emergencyReason=optional(body,"emergencyReason",1000);
            if (remote && emergencyReason != null) {
                throw new ApiException(403, "PHYSICAL_STORE_ACCESS_REQUIRED",
                        "Register recovery is unavailable to Remote Admin devices.", false);
            }
            if(emergencyReason!=null){if(configuredDestination==null)throw new ApiException(503,"STORE_NOT_CONFIGURED","This server has no configured store.",false);try{RegisterTransferService.importCompanyDeviceForEmergency(connection,installationId,configuredDestination);}catch(RegisterTransferService.RuleViolation ex){throw new ApiException(ex.status,ex.code,ex.getMessage(),false);}}
            else if(configuredDestination!=null && !remote){try{RegisterTransferService.importPreparedTransferForDestination(connection,installationId,configuredDestination);}catch(RegisterTransferService.RuleViolation ex){throw new ApiException(ex.status,ex.code,ex.getMessage(),false);}}
            UUID deviceId;
            boolean approved;
            boolean blocked;
            Integer priorLocation;
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO devices (
                        installation_id, device_fingerprint, device_name, hostname,
                        os_name, os_version, os_arch, java_version, app_version,
                        local_username, mac_addresses, pairing_public_key, api_pairing_challenge_hash,
                        api_pairing_challenge_expires_at, first_seen, last_seen,
                        is_approved, is_blocked, credential_status, access_mode
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP + INTERVAL '24 hours',
                              CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, FALSE, FALSE, 'PENDING', ?)
                    ON CONFLICT (installation_id) DO UPDATE SET
                        device_fingerprint = EXCLUDED.device_fingerprint,
                        device_name = CASE
                            WHEN NULLIF(TRIM(devices.device_name),'') IS NULL
                              OR devices.device_name=devices.hostname
                              OR devices.device_name=devices.local_username
                              OR devices.device_name=EXCLUDED.local_username THEN EXCLUDED.device_name
                            ELSE devices.device_name END,
                        hostname = EXCLUDED.hostname,
                        os_name = EXCLUDED.os_name,
                        os_version = EXCLUDED.os_version,
                        os_arch = EXCLUDED.os_arch,
                        java_version = EXCLUDED.java_version,
                        app_version = EXCLUDED.app_version,
                        local_username = EXCLUDED.local_username,
                        mac_addresses = EXCLUDED.mac_addresses,
                        access_mode = CASE WHEN devices.is_approved THEN devices.access_mode ELSE EXCLUDED.access_mode END,
                        last_seen = CURRENT_TIMESTAMP,
                        api_pairing_challenge_hash = EXCLUDED.api_pairing_challenge_hash,
                        api_pairing_challenge_expires_at = EXCLUDED.api_pairing_challenge_expires_at,
                        pairing_public_key = CASE
                            WHEN devices.is_approved AND devices.pairing_public_key IS NOT NULL
                                THEN devices.pairing_public_key
                            ELSE EXCLUDED.pairing_public_key
                        END
                    RETURNING device_id, is_approved, is_blocked, last_store_id, access_mode
                    """)) {
                statement.setString(1, installationId);
                statement.setString(2, fingerprint);
                statement.setString(3, deviceName);
                statement.setString(4, hostname);
                statement.setString(5, osName);
                statement.setString(6, osVersion);
                statement.setString(7, osArch);
                statement.setString(8, javaVersion);
                statement.setString(9, appVersion);
                statement.setString(10, localUsername);
                statement.setString(11, macAddresses);
                statement.setString(12, publicKey);
                statement.setString(13, LanSecurity.sha256(pairingChallenge));
                statement.setString(14, accessMode);
                try (ResultSet rs = statement.executeQuery()) {
                    rs.next();
                    deviceId = (UUID) rs.getObject("device_id");
                    approved = rs.getBoolean("is_approved");
                    blocked = rs.getBoolean("is_blocked");
                    if (approved && !accessMode.equals(rs.getString("access_mode"))) {
                        throw new ApiException(409, "DEVICE_MODE_MISMATCH",
                                "This device is approved for a different mode. Review its access in Device Management.", false);
                    }
                    priorLocation = (Integer) rs.getObject("last_store_id");
                }
            }
            Integer destination = configuredDestination;
            if (destination == null) throw new ApiException(503,"STORE_NOT_CONFIGURED","This server has no configured store.",false);
            try{RegisterTransferService.enforceEnrollmentDestination(connection,installationId,destination);}catch(RegisterTransferService.RuleViolation ex){throw new ApiException(ex.status,ex.code,ex.getMessage(),false);}
            if(emergencyReason!=null&&destination.equals(priorLocation))throw new ApiException(409,"SAME_STORE_RECOVERY","Emergency recovery must use a different store server.",false);
            if (priorLocation != null && !priorLocation.equals(destination)) {
                try {
                    if (blocked) throw new ApiException(403, "DEVICE_REVOKED", "This device has been revoked.", false);
                    if (emergencyReason != null)
                        RegisterTransferService.createEmergency(connection,deviceId,installationId,destination,emergencyReason);
                    else RegisterTransferService.requirePreparedForDestination(connection,installationId,destination);
                } catch (RegisterTransferService.RuleViolation ex) {
                    throw new ApiException(ex.status,ex.code,ex.getMessage(),false);
                }
            }
            try(var assign=connection.prepareStatement("UPDATE devices SET last_store_id=? WHERE device_id=? AND access_mode IN ('DISPLAY','REMOTE_ADMIN') AND last_store_id IS NULL")) {
                assign.setInt(1,destination);assign.setObject(2,deviceId);assign.executeUpdate();
            }
            String receiptDeviceCode = ("REMOTE_ADMIN".equals(accessMode) || "DISPLAY".equals(accessMode)) ? null
                    : ServerReceiptNumberManager.assignCodeForEnrollment(connection, destination, deviceId);
            auditSecurity(connection, "LAN_DEVICE_ENROLLMENT", deviceId, null,
                    approved ? "Existing approved device requested LAN enrollment" : "Device is pending administrator approval");
            if (blocked) throw new ApiException(403, "DEVICE_REVOKED", "This device has been revoked.", false);
            Map<String,Object> response = new LinkedHashMap<>();
            response.put("deviceId", deviceId.toString());
            response.put("status", approved ? "APPROVED" : "PENDING_APPROVAL");
            response.put("locationId", destination);
            response.put("receiptDeviceCode", receiptDeviceCode);
            response.put("pairingChallengeEnvelope", pairingChallengeEnvelope);
            response.put("employeeActionRequired", false);
            connection.commit();
            return ApiResult.ok(response);
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    private ApiResult claim(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        JsonObject body = context.body();
        String installationId = required(body, "installationId", 160);
        String publicKeyText = required(body, "publicKey", 8192);
        String pairingChallenge = required(body, "pairingChallenge", 256);

        if ("/v1/studio/devices/claim".equals(context.exchange().getRequestURI().getPath())) {
            if (remoteGateway(context.exchange()))
                throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "Use the store server for Studio pairing.", false);
            try(Connection c=DB.getConnection()) {
                c.setAutoCommit(false);
                try {
                    var credential=StudioDeviceEnrollmentService.claim(c,body);
                    String envelope=encryptForDevice(publicKeyText,credential.token());c.commit();
                    return ApiResult.ok(Map.of("deviceId",credential.deviceId().toString(),"locationId",credential.locationId(),"credentialEnvelope",envelope,"expiresAt",credential.expiresAt().toString()));
                }catch(Exception ex){c.rollback();throw ex;}
            }
        }

        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID deviceId;
                boolean approved;
                boolean blocked;
                String registeredKey;
                String challengeHash;
                Timestamp challengeExpiresAt;
                Integer priorLocation;
                try (PreparedStatement ps = connection.prepareStatement("""
                        SELECT device_id, is_approved, is_blocked, pairing_public_key,
                               last_store_id, access_mode,
                               api_pairing_challenge_hash, api_pairing_challenge_expires_at
                        FROM devices WHERE installation_id = ? FOR UPDATE
                        """)) {
                    ps.setString(1, installationId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new ApiException(404, "DEVICE_NOT_ENROLLED", "This device has not been enrolled.", false);
                        deviceId = (UUID) rs.getObject(1);
                        approved = rs.getBoolean(2);
                        blocked = rs.getBoolean(3);
                        registeredKey = rs.getString(4);
                        if (remoteGateway(context.exchange()) && !"REMOTE_ADMIN".equals(rs.getString("access_mode")))
                            throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "Use the store server to pair this device.", false);
                        challengeHash = rs.getString("api_pairing_challenge_hash");
                        challengeExpiresAt = rs.getTimestamp("api_pairing_challenge_expires_at");
                        priorLocation = (Integer) rs.getObject("last_store_id");
                    }
                }
                if (blocked) throw new ApiException(403, "DEVICE_REVOKED", "This device has been revoked.", false);
                if (!approved) throw new ApiException(409, "PAIRING_PENDING", "An administrator must approve this register once.", true);
                if (!LanSecurity.constantTimeEquals(publicKeyText, registeredKey)) {
                    throw new ApiException(409, "DEVICE_IDENTITY_MISMATCH", "The device identity changed; administrator recovery is required.", false);
                }
                if (challengeExpiresAt == null || challengeExpiresAt.toInstant().isBefore(Instant.now())
                        || !LanSecurity.constantTimeEquals(LanSecurity.sha256(pairingChallenge), challengeHash)) {
                    throw new ApiException(403, "PAIRING_CHALLENGE_INVALID", "The one-time pairing approval expired; an administrator must restart setup.", false);
                }

                Integer destination=DatabaseConfig.load().locationId();
                UUID transferId=null;
                if(destination==null)throw new ApiException(503,"STORE_NOT_CONFIGURED","This server has no configured store.",false);
                if(priorLocation!=null&&!priorLocation.equals(destination)){try{transferId=RegisterTransferService.requirePreparedForDestination(connection,installationId,destination);}catch(RegisterTransferService.RuleViolation ex){throw new ApiException(ex.status,ex.code,ex.getMessage(),false);}}
                String token = LanSecurity.randomToken();
                String tokenHash = LanSecurity.sha256(token);
                String envelope = encryptForDevice(publicKeyText, token);
                try (PreparedStatement ps = connection.prepareStatement("""
                        UPDATE devices SET
                            api_previous_credential_hash = api_credential_hash,
                            api_previous_expires_at = LEAST(
                                COALESCE(api_credential_expires_at, CURRENT_TIMESTAMP),
                                CURRENT_TIMESTAMP + INTERVAL '14 days'),
                            api_credential_hash = ?,
                            api_credential_issued_at = CURRENT_TIMESTAMP,
                            api_credential_expires_at = CURRENT_TIMESTAMP + INTERVAL '90 days',
                            api_server_fingerprint = ?,
                            api_pairing_challenge_hash = NULL,
                            api_pairing_challenge_expires_at = NULL,
                            credential_status = 'ISSUED', credential_issued_at = CURRENT_TIMESTAMP
                        WHERE device_id = ?
                        """)) {
                    ps.setString(1, tokenHash);
                    ps.setString(2, tlsIdentity.fingerprint());
                    ps.setObject(3, deviceId);
                    ps.executeUpdate();
                }
                if(transferId!=null){try{RegisterTransferService.complete(connection,transferId,deviceId,destination);}catch(RegisterTransferService.RuleViolation ex){throw new ApiException(ex.status,ex.code,ex.getMessage(),false);}}
                auditSecurity(connection, "LAN_API_CREDENTIAL_ISSUED", deviceId, null,
                        "Issued a 90-day device API credential with a 14-day rotation overlap");
                connection.commit();
                return ApiResult.ok(Map.of(
                        "deviceId", deviceId.toString(),
                        "locationId", destination,
                        "credentialEnvelope", envelope,
                        "certificateFingerprint", tlsIdentity.fingerprint(),
                        "expiresAt", Instant.now().plus(Duration.ofDays(90)).toString()));
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    private ApiResult login(RequestContext context) throws Exception {
        return login(context, false);
    }

    private ApiResult login(RequestContext context, boolean badgeTap) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        JsonObject body = context.body();
        int locationId = requiredInt(body, "locationId");
        String accessToken = badgeTap ? null : optional(body, "supabaseAccessToken", 16384);
        String identifier = badgeTap ? required(body, "badgeId", 512) : optional(body, "identifier", 512);
        String secret = badgeTap ? "" : optional(body, "secret", 2048);
        if (secret == null) secret = "";

        AuthenticatedUser user;
        String source;
        SupabasePasswordResult supabaseTokens = null;
        try (Connection connection = DB.getConnection()) {
            if ((badgeTap || !device.remoteAdmin()) && device.locationId() != null && device.locationId() != locationId) {
                throw new ApiException(403, "DEVICE_STORE_MISMATCH", "This register is assigned to a different store.", false);
            }
            if (accessToken != null) {
                user = authenticateSupabase(connection, accessToken, locationId);
                source = "SUPABASE";
            } else {
                if (identifier == null) {
                    throw new ApiException(400, "LOGIN_REQUIRED", "Login credentials are required.", false);
                }
                LoginSecurityService.requireAllowed(connection, identifier);
                ResolvedLoginUser resolved = resolveLoginUser(connection, identifier, locationId);
                if (resolved == null) {
                    LoginSecurityService.recordFailure(connection, device.deviceId(), identifier, "Unknown LAN API login identifier");
                    throw new ApiException(401, "LOGIN_FAILED", "The login was not accepted.", false);
                }
                boolean badgeLogin = BadgeCredentialService.normalizeBadge(identifier)
                        .equals(BadgeCredentialService.normalizeBadge(resolved.badgeId()));
                if (badgeTap && (!badgeLogin || !BadgeCredentialService.looksLikeGeneratedBadge(
                        BadgeCredentialService.normalizeBadge(identifier)))) {
                    throw new ApiException(401, "LOGIN_FAILED", "The login was not accepted.", false);
                }
                char[] enteredSecret = secret.toCharArray();
                try {
                    if (badgeLogin) {
                        boolean pinRequired = ServerCompanyCustomizationRepository.isBadgePinRequired(connection, locationId);
                        if (badgeTap && pinRequired) {
                            return ApiResult.ok(Map.of("pinRequired", true,
                                    "pinConfigured", LocalAuthCacheService.hasEmployeePin(connection, resolved.userId())));
                        }
                        if (pinRequired && !LocalAuthCacheService.verifyEmployeePin(connection, resolved.userId(), enteredSecret)) {
                            LoginSecurityService.recordFailure(connection, device.deviceId(), identifier, "Badge PIN failed");
                            throw new ApiException(401, "LOGIN_FAILED", "The login was not accepted.", false);
                        }
                        source = pinRequired ? "BADGE_PIN" : "BADGE_ONLY";
                        if (!pinRequired) {
                            auditSecurity(connection, "BADGE_ONLY_LOGIN", device.deviceId(), resolved.userId(),
                                    "Badge-only login accepted by company preference");
                        }
                    } else {
                        supabaseTokens = signInSupabasePassword(resolved.email(), secret);
                        if (supabaseTokens.status() == SupabasePasswordStatus.SUCCESS) {
                            LocalAuthCacheService.savePasswordVerifier(connection, resolved.cachedUser(), enteredSecret);
                            source = "SUPABASE_PASSWORD";
                        } else if (LocalAuthCacheService.verifyEmployeePin(connection, resolved.userId(), enteredSecret)) {
                            source = "EMPLOYEE_PIN";
                            supabaseTokens = null;
                        } else if (supabaseTokens.status() == SupabasePasswordStatus.UNAVAILABLE) {
                            LocalAuthCacheService.CachedUser cached = LocalAuthCacheService.verify(
                                    connection, identifier, enteredSecret, locationId);
                            if (cached == null) {
                                LoginSecurityService.recordFailure(connection, device.deviceId(), identifier, "Offline password verification failed");
                                if(LocalAuthCacheService.hasPasswordVerifier(connection,identifier))
                                    throw new ApiException(401,"LOGIN_FAILED","Incorrect username, password, or employee PIN. Please try again.",false);
                                throw new ApiException(401, "OFFLINE_LOGIN_UNAVAILABLE",
                                        "Online sign-in is unavailable and this account has no current offline login saved. Check the internet connection and try again.", false);
                            }
                            source = "LOCAL_PASSWORD_CACHE";
                            supabaseTokens = null;
                        } else {
                            LoginSecurityService.recordFailure(connection, device.deviceId(), identifier, "Password or employee PIN failed");
                            throw new ApiException(401, "LOGIN_FAILED", "Incorrect username, password, or employee PIN. Please try again.", false);
                        }
                    }
                } finally {
                    java.util.Arrays.fill(enteredSecret, '\0');
                }
                LoginSecurityService.recordSuccess(connection, identifier);
                user = resolved.authenticatedUser();
            }
            SessionGrant session = issueSession(connection, device, user, source);
            List<String> permissions = loadPermissions(connection, user.userId());
            return ApiResult.ok(sessionResponse(session, user, permissions, device.deviceId(), supabaseTokens));
        }
    }

    private ApiResult walletLogin(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        int locationId=requiredInt(context.body(),"locationId");String credential=required(context.body(),"walletCredential",512);
        String method=required(context.body(),"presentationMethod",20).toUpperCase(java.util.Locale.ROOT);
        if(!Set.of("BARCODE","NFC").contains(method))throw new ApiException(400,"VALIDATION_ERROR","Unsupported Wallet presentation method.",false);
        if("NFC".equals(method)&&!AppleWalletConfig.load().nfcReady())throw new ApiException(409,"WALLET_NFC_DISABLED","Apple Wallet NFC is not enabled on this server.",false);
        if(!device.remoteAdmin()&&device.locationId()!=null&&device.locationId()!=locationId)throw new ApiException(403,"DEVICE_STORE_MISMATCH","This register is assigned to a different store.",false);
        String pin=optional(context.body(),"pin",32);char[] entered=(pin==null?"":pin).toCharArray();
        try(Connection c=DB.getConnection()){
            LoginSecurityService.requireAllowed(c,credential);
            AppleWalletBadgeService.AuthenticatedWallet result;
            try{result=AppleWalletBadgeService.authenticate(c,credential,locationId,entered);}finally{java.util.Arrays.fill(entered,'\0');}
            if(result==null){LoginSecurityService.recordFailure(c,device.deviceId(),credential,"Apple Wallet login failed");throw new ApiException(401,"LOGIN_FAILED","The login was not accepted.",false);}
            LoginSecurityService.recordSuccess(c,credential);AuthenticatedUser user=loadUser(c,result.userId(),locationId);
            String source=result.pinRequired()?"WALLET_"+method+"_PIN":"WALLET_"+method;
            if(!result.pinRequired())auditSecurity(c,"WALLET_BADGE_ONLY_LOGIN",device.deviceId(),result.userId(),"Apple Wallet "+method+" login accepted by company preference");
            auditSecurity(c,"APPLE_WALLET_LOGIN",device.deviceId(),result.userId(),"presentation="+method);
            SessionGrant session = issueSession(c, device, user, source);
            return ApiResult.ok(sessionResponse(session, user, loadPermissions(c, user.userId()), device.deviceId(), null));
        }
    }

    private ApiResult badgeStatus(RequestContext context) throws Exception {
        // Only the login window opts in. Approval prompts must never replace the cashier's session.
        if (new com.google.gson.JsonPrimitive(true).equals(context.body().get("loginIfAllowed"))) {
            return login(context, true);
        }
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        int locationId = requiredInt(context.body(), "locationId");
        String badgeId = required(context.body(), "badgeId", 512);
        if (device.locationId() != null && device.locationId() != locationId) {
            throw new ApiException(403, "DEVICE_STORE_MISMATCH", "This register is assigned to a different store.", false);
        }
        try (Connection connection = DB.getConnection()) {
            ResolvedLoginUser user = resolveLoginUser(connection, badgeId, locationId);
            if (user == null || !BadgeCredentialService.normalizeBadge(badgeId)
                    .equals(BadgeCredentialService.normalizeBadge(user.badgeId()))) {
                throw new ApiException(404, "BADGE_NOT_FOUND", "This employee badge is not active at this store.", false);
            }
            return ApiResult.ok(Map.of(
                    "pinConfigured", LocalAuthCacheService.hasEmployeePin(connection, user.userId()),
                    "pinRequired", ServerCompanyCustomizationRepository.isBadgePinRequired(connection, locationId)));
        }
    }

    private ApiResult sessionStores(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        if (!device.remoteAdmin()) {
            throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "Store switching is available only on an enrolled Remote Admin device.", false);
        }
        List<Map<String,Object>> stores = new ArrayList<>();
        try (Connection connection = DB.getConnection(); PreparedStatement ps = connection.prepareStatement("""
                SELECT l.location_id, l.name, COALESCE(l.timezone, ''),
                       CASE WHEN ss.last_seen_at >= CURRENT_TIMESTAMP - INTERVAL '3 minutes' THEN 'Online'
                            WHEN ss.last_seen_at IS NULL THEN 'Never synchronized' ELSE 'Offline' END,
                       ss.last_success_at
                FROM user_locations ul
                JOIN locations l ON l.location_id = ul.location_id
                LEFT JOIN store_sync_status ss ON ss.location_id = l.location_id
                WHERE ul.user_id = ? ORDER BY l.name
                """)) {
            ps.setInt(1, session.userId());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String,Object> row = new LinkedHashMap<>();
                    row.put("locationId", rs.getInt(1)); row.put("name", rs.getString(2));
                    row.put("timezone", rs.getString(3)); row.put("status", rs.getString(4));
                    Timestamp seen = rs.getTimestamp(5); row.put("lastSyncEpochMillis", seen == null ? 0L : seen.getTime());
                    stores.add(row);
                }
            }
        }
        return ApiResult.ok(Map.of("stores", stores, "currentLocationId", session.locationId()));
    }

    private ApiResult switchSessionStore(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, false);
        if (!device.remoteAdmin()) {
            throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "Store switching is available only on an enrolled Remote Admin device.", false);
        }
        int locationId = requiredInt(context.body(), "locationId");
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                AuthenticatedUser user = loadUser(connection, session.userId(), locationId);
                SessionGrant switched = rotateRemoteSession(connection, device, session, locationId);
                List<String> permissions = loadPermissions(connection, user.userId());
                auditSecurity(connection, "REMOTE_ADMIN_STORE_SWITCHED", device.deviceId(), user.userId(),
                        "Remote Admin session switched to location " + locationId);
                connection.commit();
                return ApiResult.ok(sessionResponse(switched, user, permissions, device.deviceId(), null));
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    // A store switch is not a fresh authentication. Preserve the original proof
    // and session deadlines and leave the device enrolled at its gateway store.
    private static SessionGrant rotateRemoteSession(Connection connection, DevicePrincipal device,
                                                    SessionPrincipal session, int locationId) throws Exception {
        String token = LanSecurity.randomToken();
        try (PreparedStatement ps = connection.prepareStatement("""
                WITH previous AS (
                    UPDATE lan_api_sessions SET revoked_at = CURRENT_TIMESTAMP
                    WHERE session_id = ? AND device_id = ? AND user_id = ? AND revoked_at IS NULL
                      AND client_application = 'smartstock'
                      AND expires_at > CURRENT_TIMESTAMP AND absolute_expires_at > CURRENT_TIMESTAMP
                    RETURNING device_id, user_id, expires_at, absolute_expires_at, auth_source
                )
                INSERT INTO lan_api_sessions (session_hash, device_id, user_id, location_id,
                                              expires_at, absolute_expires_at, auth_source)
                SELECT ?, device_id, user_id, ?, expires_at, absolute_expires_at, auth_source FROM previous
                RETURNING expires_at
                """)) {
            ps.setObject(1, session.sessionId());
            ps.setObject(2, device.deviceId());
            ps.setInt(3, session.userId());
            ps.setString(4, LanSecurity.sha256(token));
            ps.setInt(5, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new ApiException(401, "SESSION_INVALID", "Please log in again.", false);
                return new SessionGrant(token, rs.getTimestamp(1).toInstant(), session.grant().policy());
            }
        }
    }

    private ApiResult remoteCommands(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        if (!device.remoteAdmin()) throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "Remote command status requires Remote Admin.", false);
        List<Map<String,Object>> commands = new ArrayList<>();
        try (Connection c = DB.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT command_id,operation,status,details,created_at,applied_at
                FROM remote_admin_commands WHERE location_id=? ORDER BY created_at DESC LIMIT 100
                """)) {
            ps.setInt(1, session.locationId());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String,Object> row = new LinkedHashMap<>();
                    row.put("commandId", rs.getObject(1).toString()); row.put("operation", rs.getString(2));
                    row.put("status", rs.getString(3)); row.put("details", rs.getString(4));
                    row.put("createdAtEpochMillis", rs.getTimestamp(5).getTime());
                    Timestamp applied = rs.getTimestamp(6); row.put("appliedAtEpochMillis", applied == null ? 0L : applied.getTime());
                    commands.add(row);
                }
            }
        }
        return ApiResult.ok(Map.of("commands", commands));
    }

    private ApiResult badgePinSetup(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        JsonObject body = context.body();
        int locationId = requiredInt(body, "locationId");
        String badgeId = required(body, "badgeId", 512);
        String accountPassword = required(body, "accountPassword", 2048);
        String pinText = required(body, "pin", 16);
        char[] pin = pinText.toCharArray();
        if (device.locationId() != null && device.locationId() != locationId) {
            java.util.Arrays.fill(pin, '\0');
            throw new ApiException(403, "DEVICE_STORE_MISMATCH", "This register is assigned to a different store.", false);
        }
        if (!EmployeePinService.validPin(pin)) {
            java.util.Arrays.fill(pin, '\0');
            throw new ApiException(400, "PIN_INVALID", "Use exactly 4â€“8 digits for the employee PIN.", false);
        }
        try (Connection connection = DB.getConnection()) {
            LoginSecurityService.requireAllowed(connection, badgeId);
            ResolvedLoginUser user = resolveLoginUser(connection, badgeId, locationId);
            if (user == null || !BadgeCredentialService.normalizeBadge(badgeId)
                    .equals(BadgeCredentialService.normalizeBadge(user.badgeId()))) {
                LoginSecurityService.recordFailure(connection, device.deviceId(), badgeId, "Unknown badge PIN setup identifier");
                throw new ApiException(401, "BADGE_SETUP_FAILED", "Badge PIN setup was not accepted.", false);
            }
            if (LocalAuthCacheService.hasEmployeePin(connection, user.userId())) {
                throw new ApiException(409, "PIN_ALREADY_CONFIGURED", "This employee already has a badge PIN.", false);
            }
            SupabasePasswordResult passwordResult = signInSupabasePassword(user.email(), accountPassword);
            if (passwordResult.status() != SupabasePasswordStatus.SUCCESS) {
                LoginSecurityService.recordFailure(connection, device.deviceId(), badgeId, "Badge PIN setup password failed");
                throw new ApiException(401, "BADGE_SETUP_FAILED",
                        passwordResult.status() == SupabasePasswordStatus.UNAVAILABLE
                                ? "Internet access is required for first-time badge PIN setup."
                                : "Badge PIN setup was not accepted.", false);
            }
            LocalAuthCacheService.saveEmployeePin(connection, user.cachedUser(), pin);
            LoginSecurityService.recordSuccess(connection, badgeId);
            SessionGrant session = issueSession(connection, device, user.authenticatedUser(), "BADGE_PIN_SETUP");
            List<String> permissions = loadPermissions(connection, user.userId());
            auditSecurity(connection, "EMPLOYEE_BADGE_PIN_CREATED", device.deviceId(), user.userId(),
                    "Employee created a PIN after first badge tap");
            return ApiResult.ok(sessionResponse(session, user.authenticatedUser(), permissions,
                    device.deviceId(), passwordResult));
        } finally {
            java.util.Arrays.fill(pin, '\0');
        }
    }

    private ApiResult localServerClaim(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        if (DatabaseConfig.load().mode() != DatabaseMode.SERVER
                || context.exchange().getRemoteAddress() == null
                || !context.exchange().getRemoteAddress().getAddress().isLoopbackAddress()) {
            throw new ApiException(403,"LOCAL_ACCESS_REQUIRED",
                    "Local server recovery is available only from the physical SmartStock server.",false);
        }
        JsonObject body=context.body();
        String installationId=required(body,"installationId",160);
        String publicKey=required(body,"publicKey",8192);
        String token=LanSecurity.randomToken();
        DatabaseConfig config=DatabaseConfig.load();
        try(Connection connection=DB.getConnection()) {
            UUID deviceId;
            try(PreparedStatement ps=connection.prepareStatement("""
                    INSERT INTO devices (installation_id,device_fingerprint,device_name,hostname,app_version,access_mode,
                      pairing_public_key,first_seen,last_seen,last_store_id,is_approved,is_blocked,approved_at,
                      credential_status,api_credential_hash,api_credential_issued_at,api_credential_expires_at,
                      api_server_fingerprint)
                    VALUES (?,?,?,?,?,'SERVER',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,TRUE,FALSE,CURRENT_TIMESTAMP,
                      'CLAIMED',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP+INTERVAL '90 days',?)
                    ON CONFLICT (installation_id) DO UPDATE SET
                      device_fingerprint=EXCLUDED.device_fingerprint,device_name=EXCLUDED.device_name,
                      hostname=EXCLUDED.hostname,app_version=EXCLUDED.app_version,pairing_public_key=EXCLUDED.pairing_public_key,
                      access_mode='SERVER',
                      last_seen=CURRENT_TIMESTAMP,last_store_id=EXCLUDED.last_store_id,is_approved=TRUE,is_blocked=FALSE,
                      approved_at=COALESCE(devices.approved_at,CURRENT_TIMESTAMP),credential_status='CLAIMED',
                      api_credential_hash=EXCLUDED.api_credential_hash,api_credential_issued_at=CURRENT_TIMESTAMP,
                      api_credential_expires_at=EXCLUDED.api_credential_expires_at,
                      api_server_fingerprint=EXCLUDED.api_server_fingerprint
                    RETURNING device_id
                    """)) {
                ps.setString(1,installationId); ps.setString(2,optional(body,"deviceFingerprint",512));
                ps.setString(3,optional(body,"deviceName",200)); ps.setString(4,optional(body,"hostname",255));
                ps.setString(5,optional(body,"appVersion",100)); ps.setString(6,publicKey);
                if(config.locationId()==null) ps.setNull(7,java.sql.Types.INTEGER); else ps.setInt(7,config.locationId());
                ps.setString(8,LanSecurity.sha256(token)); ps.setString(9,tlsIdentity.fingerprint());
                try(ResultSet rs=ps.executeQuery()){rs.next();deviceId=(UUID)rs.getObject(1);}
            }
            auditSecurity(connection,"LOCAL_SERVER_DEVICE_CLAIMED",deviceId,null,
                    "Physical-server loopback recovery issued a server UI credential");
            return ApiResult.ok(Map.of("deviceId",deviceId.toString(),"credentialEnvelope",encryptForDevice(publicKey,token),
                    "certificateFingerprint",tlsIdentity.fingerprint(),"expiresAt",Instant.now().plus(Duration.ofDays(90)).toString()));
        }
    }

    private ApiResult deviceAutoLaunch(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        try (Connection connection = DB.getConnection()) {
            return ApiResult.ok(Map.of("enabled", !device.studio()
                    && DeviceManagementService.isAutoLaunchEnabled(connection, device.deviceId())));
        }
    }

    private ApiResult deviceLanSupport(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        requireLanSupportSource(x, true);
        DevicePrincipal device = authenticateDevice(x.exchange());
        if (device.studio() || device.remoteAdmin()) throw new ApiException(403,"LAN_SUPPORT_LOCAL_ONLY","Windows LAN support requires a store device.",false);
        try (Connection db = DB.getConnection()) {
            String machineId = optional(x.body(),"machineId",64);
            if (machineId != null && !machineId.isBlank()) LanSupportService.enroll(db, device.deviceId(), machineId);
            return ApiResult.ok(Map.of("targets",LanSupportService.directory(db, device.deviceId())));
        } catch (LanDeviceAdminService.RuleViolation ex) {
            throw apiException(ex);
        }
    }

    private ApiResult windowsLanSupportPolicy(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        String address = requireLanSupportSource(x, false);
        try (Connection db = DB.getConnection()) {
            return ApiResult.ok(LanSupportService.poll(db, x.exchange().getRequestHeaders().getFirst("X-SmartStock-Device"), address, optional(x.body(),"hostKey",80)));
        } catch (LanDeviceAdminService.RuleViolation ex) {
            throw apiException(ex);
        }
    }

    private String requireLanSupportSource(RequestContext x, boolean allowLoopback) throws ApiException {
        var source = x.exchange().getRemoteAddress().getAddress();
        String address = LanSupportService.privateAddress(source);
        if (Boolean.getBoolean("smartstock.remote.gateway") || DatabaseConfig.load().mode()!=DatabaseMode.SERVER
                || ServerRoleGuard.blocksMutations() || (address == null && !(allowLoopback && source.isLoopbackAddress()))) {
            throw new ApiException(403,"LAN_SUPPORT_LOCAL_ONLY","Windows LAN support requires the active store server and a private IPv4 connection.",false);
        }
        return address;
    }

    private ApiResult updateDeviceMetadata(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        JsonObject body=context.body();
        String reportedName=optional(body,"deviceName",200);
        String hostname=optional(body,"hostname",255);
        String osName=optional(body,"osName",200);
        String osVersion=optional(body,"osVersion",200);
        String osArch=optional(body,"osArch",100);
        String javaVersion=optional(body,"javaVersion",100);
        String appVersion=optional(body,"appVersion",100);
        String localUsername=optional(body,"localUsername",255);
        String macAddresses=optional(body,"macAddresses",4000);
        try(Connection connection=DB.getConnection();PreparedStatement ps=connection.prepareStatement("""
                UPDATE devices SET
                  device_name=CASE
                    WHEN NULLIF(TRIM(device_name),'') IS NULL
                      OR device_name=hostname OR device_name=local_username OR device_name=? THEN ?
                    ELSE device_name END,
                  hostname=?,os_name=?,os_version=?,os_arch=?,java_version=?,app_version=?,
                  local_username=?,mac_addresses=?,last_seen=CURRENT_TIMESTAMP,
                  last_store_id=COALESCE(last_store_id, ?)
                WHERE device_id=? RETURNING last_store_id
                """)){
            ps.setString(1,localUsername);ps.setString(2,reportedName);ps.setString(3,hostname);
            ps.setString(4,osName);ps.setString(5,osVersion);ps.setString(6,osArch);
            ps.setString(7,javaVersion);ps.setString(8,appVersion);ps.setString(9,localUsername);
            ps.setString(10,macAddresses);
            // Older gateways issued credentials without persisting the initial
            // store for Remote Admin. Repair only an unassigned remote device.
            ps.setObject(11, device.remoteAdmin() ? DatabaseConfig.load().locationId() : null, java.sql.Types.INTEGER);
            ps.setObject(12,device.deviceId());
            try(ResultSet rows=ps.executeQuery()){
                if(!rows.next())throw new ApiException(404,"DEVICE_NOT_FOUND","This device is no longer enrolled.",false);
                Integer locationId=(Integer)rows.getObject(1);
                Map<String,Object> response=new LinkedHashMap<>();
                response.put("updated",true);response.put("locationId",locationId);
                return ApiResult.ok(response);
            }
        }
    }

    private ApiResult rotate(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String publicKey;
                Timestamp issuedAt;
                String status;
                try (PreparedStatement ps = connection.prepareStatement("""
                        SELECT pairing_public_key, api_credential_issued_at, credential_status
                        FROM devices WHERE device_id = ? FOR UPDATE
                        """)) {
                    ps.setObject(1, device.deviceId());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new ApiException(404, "DEVICE_NOT_FOUND", "This register is no longer enrolled.", false);
                        publicKey = rs.getString(1);
                        issuedAt = rs.getTimestamp(2);
                        status = rs.getString(3);
                    }
                }
                boolean due = issuedAt == null || issuedAt.toInstant().plus(Duration.ofDays(60)).isBefore(Instant.now());
                if (!due && !"ROTATION_PENDING".equals(status)) {
                    throw new ApiException(409, "ROTATION_NOT_DUE", "The device credential does not need renewal yet.", false);
                }
                String token = LanSecurity.randomToken();
                String envelope = encryptForDevice(publicKey, token);
                try (PreparedStatement ps = connection.prepareStatement("""
                        UPDATE devices SET
                            api_previous_credential_hash = api_credential_hash,
                            api_previous_expires_at = CURRENT_TIMESTAMP + INTERVAL '14 days',
                            api_credential_hash = ?, api_credential_issued_at = CURRENT_TIMESTAMP,
                            api_credential_expires_at = CURRENT_TIMESTAMP + INTERVAL '90 days',
                            credential_status = 'CLAIMED', credential_claimed_at = CURRENT_TIMESTAMP
                        WHERE device_id = ?
                        """)) {
                    ps.setString(1, LanSecurity.sha256(token));
                    ps.setObject(2, device.deviceId());
                    ps.executeUpdate();
                }
                auditSecurity(connection, "LAN_API_CREDENTIAL_ROTATED", device.deviceId(), null,
                        "Rotated the device API credential with a 14-day overlap");
                connection.commit();
                return ApiResult.ok(Map.of(
                        "credentialEnvelope", envelope,
                        "expiresAt", Instant.now().plus(Duration.ofDays(90)).toString()));
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    private ApiResult refresh(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            List<String> permissions = loadPermissions(connection, session.userId());
            AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
            return ApiResult.ok(sessionResponse(session.grant(), user, permissions, device.deviceId(), null));
        }
    }

    private ApiResult logout(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, false);
        try (Connection connection = DB.getConnection();
             PreparedStatement ps = connection.prepareStatement("""
                     UPDATE lan_api_sessions SET revoked_at = CURRENT_TIMESTAMP
                     WHERE session_id = ? AND device_id = ?
                     """)) {
            ps.setObject(1, session.sessionId());
            ps.setObject(2, device.deviceId());
            ps.executeUpdate();
            if (!device.studio()) try (PreparedStatement legacy = connection.prepareStatement("""
                    UPDATE device_sessions SET logout_time = CURRENT_TIMESTAMP, session_status = 'ENDED'
                    WHERE device_id = ? AND user_id = ? AND session_status = 'ACTIVE' AND logout_time IS NULL
                    """)) {
                legacy.setObject(1, device.deviceId());
                legacy.setInt(2, session.userId());
                legacy.executeUpdate();
            }
        }
        StudioLiveTemplates.LIVE.logout(session.sessionId());
        return ApiResult.ok(Map.of("loggedOut", true));
    }

    private ApiResult sessionPolicy(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        DeviceSessionPolicy policy = session.grant().policy();
        return ApiResult.ok(Map.of(
                "persistentLoginAllowed", policy.persistentLoginAllowed(),
                "autoLogoutEnabled", policy.autoLogoutEnabled(),
                "autoLogoutMinutes", policy.autoLogoutMinutes()
        ));
    }

    private ApiResult permissions(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "GET");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            return ApiResult.ok(Map.of("permissions", loadPermissions(connection, session.userId())));
        }
    }

    private ApiResult approve(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal requester = authenticateSession(context.exchange(), device, true);
        JsonObject body = context.body();
        String managerIdentifier = required(body, "managerIdentifier", 512);
        String walletCredential = AppleWalletBadgeService.normalizeScannedCredential(managerIdentifier);
        if (!walletCredential.isEmpty()) managerIdentifier = walletCredential;
        String password = optional(body, "password", 2048);
        if (password == null) password = "";
        String permissionKey = required(body, "permissionKey", 160).toUpperCase();
        String actionKey = required(body, "actionKey", 200);
        String resourceHash = required(body, "resourceHash", 128);

        try (Connection connection = DB.getConnection()) {
            int managerUserId;
            String managerName;
            LoginSecurityService.requireAllowed(connection, managerIdentifier);
            if (!walletCredential.isEmpty()) {
                char[] managerPin = password.toCharArray();
                AppleWalletBadgeService.AuthenticatedWallet wallet;
                try {
                    wallet = AppleWalletBadgeService.authenticate(connection, walletCredential,
                            requester.locationId(), managerPin);
                } finally {
                    java.util.Arrays.fill(managerPin, '\0');
                }
                if (wallet == null) {
                    LoginSecurityService.recordFailure(connection, device.deviceId(), managerIdentifier,
                            "Wallet manager confirmation failed");
                    throw new ApiException(401, "MANAGER_LOGIN_FAILED", "Manager confirmation was not accepted.", false);
                }
                managerUserId = wallet.userId();
                managerName = wallet.fullName() == null || wallet.fullName().isBlank()
                        ? wallet.username() : wallet.fullName();
                LoginSecurityService.recordSuccess(connection, managerIdentifier);
                auditSecurity(connection, "WALLET_MANAGER_AUTHENTICATED", device.deviceId(), managerUserId,
                        wallet.pinRequired() ? "Wallet barcode and PIN verified"
                                : "Wallet barcode verified; no PIN required by company preference");
            } else {
                String managerEmail;
                String managerBadgeId;
                try (PreparedStatement ps = connection.prepareStatement("""
                        SELECT u.user_id, u.email, COALESCE(NULLIF(TRIM(u.full_name), ''), u.username, 'Manager'),
                               COALESCE(u.badge_id, '')
                    FROM users u
                    JOIN user_locations ul ON ul.user_id = u.user_id AND ul.location_id = ?
                    WHERE u.is_active = TRUE
                          AND (LOWER(u.username) = LOWER(?) OR LOWER(u.email) = LOWER(?)
                            OR UPPER(REGEXP_REPLACE(COALESCE(u.badge_id, ''), '[^a-zA-Z0-9]', '', 'g'))
                               = UPPER(REGEXP_REPLACE(?, '[^a-zA-Z0-9]', '', 'g')))
                        """)) {
                    ps.setInt(1, requester.locationId());
                    ps.setString(2, managerIdentifier);
                    ps.setString(3, managerIdentifier);
                    ps.setString(4, managerIdentifier);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new ApiException(401, "MANAGER_LOGIN_FAILED", "Manager confirmation was not accepted.", false);
                        managerUserId = rs.getInt(1);
                        managerEmail = rs.getString(2);
                        managerName = rs.getString(3);
                        managerBadgeId = rs.getString(4);
                    }
                }
                boolean badgeLogin = BadgeCredentialService.normalizeBadge(managerIdentifier)
                        .equals(BadgeCredentialService.normalizeBadge(managerBadgeId))
                        && BadgeCredentialService.looksLikeGeneratedBadge(
                                BadgeCredentialService.normalizeBadge(managerIdentifier));
                char[] managerSecret = password.toCharArray();
                boolean managerAccepted;
                boolean managerBadgePinRequired = !badgeLogin
                        || ServerCompanyCustomizationRepository.isBadgePinRequired(
                                connection, requester.locationId());
                try {
                    if (badgeLogin) {
                        managerAccepted = !managerBadgePinRequired
                                || LocalAuthCacheService.verifyEmployeePin(connection, managerUserId, managerSecret);
                    } else {
                        SupabasePasswordResult managerAuth = signInSupabasePassword(managerEmail, password);
                        managerAccepted = managerAuth.status() == SupabasePasswordStatus.SUCCESS;
                        if (!managerAccepted && managerAuth.status() == SupabasePasswordStatus.UNAVAILABLE) {
                            LocalAuthCacheService.CachedUser cachedManager = LocalAuthCacheService.verify(
                                    connection, managerIdentifier, managerSecret, requester.locationId());
                            managerAccepted = cachedManager != null && cachedManager.userId() == managerUserId;
                        }
                    }
                } finally {
                    java.util.Arrays.fill(managerSecret, '\0');
                }
                if (!managerAccepted) {
                    LoginSecurityService.recordFailure(connection, device.deviceId(), managerIdentifier, "LAN API manager confirmation failed");
                    throw new ApiException(401, "MANAGER_LOGIN_FAILED", "Manager confirmation was not accepted.", false);
                }
                LoginSecurityService.recordSuccess(connection, managerIdentifier);
                if (badgeLogin && !managerBadgePinRequired) {
                    auditSecurity(connection, "BADGE_ONLY_MANAGER_APPROVAL", device.deviceId(), managerUserId,
                            "Badge-only manager approval accepted by company preference");
                }
            }
            if (!hasPermission(connection, managerUserId, permissionKey)) {
                throw new ApiException(403, "MANAGER_PERMISSION_DENIED", "That manager does not have permission for this action.", false);
            }
            String approval = LanSecurity.randomToken();
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO lan_api_approvals (
                        approval_hash, device_id, requester_user_id, approver_user_id,
                        location_id, permission_key, action_key, resource_hash, expires_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP + INTERVAL '5 minutes')
                    """)) {
                ps.setString(1, LanSecurity.sha256(approval));
                ps.setObject(2, device.deviceId());
                ps.setInt(3, requester.userId());
                ps.setInt(4, managerUserId);
                ps.setInt(5, requester.locationId());
                ps.setString(6, permissionKey);
                ps.setString(7, actionKey);
                ps.setString(8, resourceHash);
                ps.executeUpdate();
            }
            auditSecurity(connection, "LAN_MANAGER_APPROVAL_ISSUED", device.deviceId(), managerUserId,
                    actionKey + " approved for requester " + requester.userId());
            return ApiResult.ok(Map.of(
                    "approvalToken", approval,
                    "expiresAt", Instant.now().plus(Duration.ofMinutes(5)).toString(),
                    "approverUserId", managerUserId,
                    "approverName", managerName));
        }
    }

    private ApiResult deckersTv(RequestContext x, String action) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        if (device.studio() || device.remoteAdmin() || device.locationId() == null)
            throw new ApiException(403, "STORE_DEVICE_REQUIRED", "Use a paired store computer.", false);
        int store = device.locationId();
        if (action.equals("play") || action.equals("image")) {
            String output = required(x.body(), "output", 160);
            String reference;
            try (Connection c = DB.getConnection()) {
                String format = optional(x.body(), "format", 32);
                if (action.equals("play")) {
                    DeckersTvStore.announce(c, store, device.deviceId(), output);
                    var playlist = DeckersTvStore.playback(c, store, device.deviceId(), output, format);
                    if (x.body().has("report")) {
                        var report = GSON.fromJson(x.body().get("report"), LanApiClient.TvReport.class);
                        liveTv.report(store, device.deviceId(), output, report, playlist);
                    }
                    String known = optional(x.body(), "known", 64);
                    if (known != null && known.equals(playlist.contentTag())) return ApiResult.ok(Map.of("unchanged", true));
                    return ApiResult.ok(playlist);
                }
                reference = required(x.body(), "reference", 100);
                if (!ImageAssetReference.isAssetReference(reference)
                        || !DeckersTvStore.assignedImage(c, store, device.deviceId(), output, format, reference)
                        || ServerImageAssetService.isEmployeePhoto(c, reference))
                    throw new ApiException(403, "TV_IMAGE_DENIED", "Image is unavailable for this TV.", false);
            }
            var asset = ServerImageAssetService.load(reference);
            return ApiResult.ok(Map.of("bytesBase64", Base64.getEncoder().encodeToString(asset.bytes())));
        }
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        if (session.locationId() != store)
            throw new ApiException(403, "STORE_MISMATCH", "Select this computer's store.", false);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "VIEW_INVENTORY");
            if (action.equals("screens")) return ApiResult.ok(Map.of("screens",
                    DeckersTvStore.screens(c, store, device.deviceId(), liveTv)));
            if (action.equals("playlists")) return ApiResult.ok(Map.of("playlists", DeckersTvStore.playlists(c, store)));
            if (action.equals("preview")) return ApiResult.ok(Map.of("ads",
                    DeckersTvStore.catalogPreview(c, store, required(x.body(), "format", 32))));
            requireAnyPermission(c, session.userId(), "EDIT_ITEM", "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
            try {
                if (action.equals("remove-playlist")) {
                    if (!DeckersTvStore.removePlaylist(c, store, required(x.body(), "id", 36),
                            requiredLong(x.body(), "revision")))
                        throw new ApiException(409, "TV_PLAYLIST_IN_USE",
                                "The playlist is linked to a screen or has changed. Refresh and check its assignments.", false);
                    return ApiResult.ok(Map.of("removed", true));
                }
                if (action.equals("playlist")) {
                    var list = GSON.fromJson(x.body(), LanApiClient.TvPlaylist.class);
                    try {
                        var saved = DeckersTvStore.savePlaylist(c, store, list);
                        if (saved == null) throw new ApiException(409, "TV_CHANGED", "Playlist changed. Refresh before saving.", false);
                        return ApiResult.ok(saved);
                    } catch (SQLException duplicate) {
                        if (!"23505".equals(duplicate.getSQLState())) throw duplicate;
                        throw new ApiException(409, "TV_NAME", "Choose a different playlist name.", false);
                    }
                }
                boolean saved;
                if (x.body().has("assignments")) {
                    var batch = readTvSettings(x.body().get("assignments"), LanApiClient.TvSettings[].class);
                    saved = DeckersTvStore.assign(c, store, batch);
                } else {
                    var settings = readTvSettings(x.body(), LanApiClient.TvSettings.class);
                    saved = DeckersTvStore.configure(c, store, settings);
                }
                if (!saved)
                    throw new ApiException(409, "TV_CHANGED", "Screen changed. Refresh before saving.", false);
                return ApiResult.ok(Map.of("saved", true));
            } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) {
                throw new ApiException(400, "TV_SETTINGS", "Invalid screen or playlist settings.", false);
            }
        }
    }

    private static <T> T readTvSettings(com.google.gson.JsonElement input, Class<T> type) throws ApiException {
        try {
            return GSON.fromJson(input, type);
        } catch (RuntimeException invalid) {
            // Gson wraps exceptions from a record constructor, including invalid caption input.
            throw new ApiException(400, "TV_SETTINGS", "Check the screen settings and caption.", false);
        }
    }

    private ApiResult searchCatalog(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String searchText = optional(context.body(), "query", 300);
        if (searchText == null) searchText = "";
        String productType = normalizeCatalogProductTypeFilter(optional(context.body(), "productType", 30));
        try (Connection connection = DB.getConnection()) {
            boolean quickPickAdminSearch = "INVENTORY".equals(productType)
                    && hasAnyPermission(connection,session.userId(),"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");
            if (!quickPickAdminSearch) {
                requireAnyPermission(connection, session.userId(), "MAKE_SALE", "VIEW_INVENTORY",
                        "RECEIVING_INVENTORY", "EDIT_ITEM", "CREATE_CUSTOM_ORDER");
            }
            boolean quickPickServices = searchText.isBlank() && "SERVICE".equals(productType);
            String usageJoin = quickPickServices ? """
                    LEFT JOIN (
                        SELECT si.product_id, SUM(si.quantity) AS quantity_sold
                        FROM sale_items si
                        JOIN sales s ON s.sale_id = si.sale_id
                        WHERE s.location_id = ? AND UPPER(COALESCE(s.status, 'COMPLETED')) = 'COMPLETED'
                        GROUP BY si.product_id
                    ) usage ON usage.product_id = p.product_id
                    """ : "";
            String catalogOrder = quickPickServices
                    ? "COALESCE(usage.quantity_sold, 0) DESC, p.name, p.product_id"
                    : "p.name, p.product_id";
            String resultLimit = searchText.isBlank() ? "" : "LIMIT 250";
            String sql = """
                    SELECT p.product_id, p.name, COALESCE(p.size, '') AS size, p.color, p.flavor,
                           COALESCE(p.description, '') AS description, COALESCE(p.sku, '') AS sku,
                           p.price, COALESCE(p.product_type, 'INVENTORY') AS product_type,
                           p.category_id, COALESCE(i.quantity_on_hand, 0) AS quantity_on_hand,
                           COALESCE(ib.name, '') AS brand_name, COALESCE(p.image_url, '') AS image_url,
                           p.item_type_id, COALESCE(it.name, '') AS item_type_name,
                           %s AS searchable_text
                    FROM products p
                    LEFT JOIN inventory i ON i.product_id = p.product_id AND i.location_id = ?
                    LEFT JOIN item_brands ib ON ib.brand_id = p.brand_id
                    LEFT JOIN item_types it ON it.item_type_id = p.item_type_id
                    %s
                    WHERE p.is_active=TRUE AND (? IS NULL OR UPPER(COALESCE(p.product_type, 'INVENTORY')) = ?)
                      AND %s
                    ORDER BY %s
                    %s
                    """.formatted(ProductSearchHelper.searchableTextExpression("p", session.locationId()),
                    usageJoin, ProductSearchHelper.predicate("p", session.locationId(), searchText),
                    catalogOrder, resultLimit);
            List<Map<String, Object>> rows = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                int parameter = 1;
                ps.setInt(parameter++, session.locationId());
                if (quickPickServices) ps.setInt(parameter++, session.locationId());
                ps.setString(parameter++, productType);
                ps.setString(parameter++, productType);
                ProductSearchHelper.bindTokens(ps, parameter, searchText);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("productId", rs.getInt("product_id"));
                        row.put("name", rs.getString("name"));
                        row.put("size", rs.getString("size")); row.put("color",rs.getString("color")); row.put("flavor",rs.getString("flavor"));
                        row.put("description", rs.getString("description"));
                        row.put("sku", rs.getString("sku"));
                        row.put("price", rs.getBigDecimal("price"));
                        row.put("productType", rs.getString("product_type"));
                        row.put("categoryId", rs.getObject("category_id"));
                        row.put("quantityOnHand", rs.getInt("quantity_on_hand"));
                        row.put("brandName", rs.getString("brand_name"));
                        row.put("imageUrl", rs.getString("image_url"));
                        row.put("itemTypeId", rs.getObject("item_type_id"));
                        row.put("itemTypeName", rs.getString("item_type_name"));
                        row.put("searchableText", rs.getString("searchable_text"));
                        rows.add(row);
                    }
                }
            }
            appendPosCustomCatalog(connection, rows, searchText, productType,session.locationId(),false,null);
            ProductVariantService.annotate(connection,rows);
            return ApiResult.ok(Map.of("products", rows));
        }
    }

    private static void appendPosCustomCatalog(Connection c,List<Map<String,Object>> rows,String search,String type,int locationId,boolean scan,Long familyId)throws SQLException{
        if(type!=null&&!"INVENTORY".equals(type))return;
        try(PreparedStatement check=c.prepareStatement("SELECT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='custom_order_items' AND column_name='sell_in_pos')");ResultSet rs=check.executeQuery()){
            if(!rs.next()||!rs.getBoolean(1))return;
        }
        String sql = ("""
            SELECT ci.custom_item_id,NULL::bigint,ci.item_name,ci.size,ci.color,ci.description,ci.sku,ci.fixed_price,
                   ci.category_id,custom_stock_value(ci.custom_item_id,NULL,__CUSTOM_STORE__,'quantity_on_hand'),COALESCE(br.name,''),ci.image_url,ci.item_type_id,COALESCE(it.name,'')
            FROM custom_order_items ci LEFT JOIN item_brands br ON br.brand_id=ci.brand_id LEFT JOIN item_types it ON it.item_type_id=ci.item_type_id
            WHERE ci.sell_in_pos AND ci.is_active AND ci.is_archived=FALSE AND ci.product_type='INVENTORY' AND NOT ci.has_variants AND ci.fixed_price IS NOT NULL
              AND %s
            UNION ALL
            SELECT ci.custom_item_id,v.custom_variant_id,ci.item_name||' â€” '||v.variant_name,
                   COALESCE(NULLIF(v.size,''),ci.size),COALESCE(NULLIF(v.color,''),ci.color),ci.description,v.sku,
                   COALESCE(v.fixed_price,ci.fixed_price),ci.category_id,custom_stock_value(v.custom_item_id,v.custom_variant_id,__CUSTOM_STORE__,'quantity_on_hand'),COALESCE(vb.name,br.name,''),
                   COALESCE(NULLIF(v.image_url,''),ci.image_url),ci.item_type_id,COALESCE(it.name,'')
            FROM custom_order_item_variants v JOIN custom_order_items ci ON ci.custom_item_id=v.custom_item_id
            LEFT JOIN item_brands br ON br.brand_id=ci.brand_id LEFT JOIN item_brands vb ON vb.brand_id=v.brand_id LEFT JOIN item_types it ON it.item_type_id=ci.item_type_id
            WHERE ci.sell_in_pos AND ci.is_active AND ci.is_archived=FALSE AND v.is_active AND ci.product_type='INVENTORY' AND COALESCE(v.fixed_price,ci.fixed_price) IS NOT NULL
              AND %s
            ORDER BY 3 LIMIT 250
            """).replace("__CUSTOM_STORE__",Integer.toString(locationId)).formatted(
                familyId!=null ? "FALSE" : scan ? LanInventoryService.customScanMatch("ci","custom_order_item_barcodes","custom_item_id")
                     : "LOWER(CONCAT_WS(' ',ci.item_name,ci.size,ci.color,ci.sku,ci.barcode,br.name)) LIKE ?",
                familyId!=null ? "ci.has_variants AND ci.custom_item_id=?" : scan ? LanInventoryService.customScanMatch("v","custom_order_item_variant_barcodes","custom_variant_id")
                     : "LOWER(CONCAT_WS(' ',ci.item_name,v.variant_name,COALESCE(v.size,ci.size),COALESCE(v.color,ci.color),v.sku,v.barcode,COALESCE(vb.name,br.name))) LIKE ?");
        try(PreparedStatement ps=c.prepareStatement(sql)) {
            if (familyId!=null) {
                ps.setLong(1,familyId);
            } else if (scan) {
                var candidates = c.createArrayOf("text", BarcodeNormalizer.lookupCandidates(search).toArray());
                for (int index=1; index<=6; index++) ps.setArray(index,candidates);
            } else {
                String q="%"+(search==null?"":search.trim().toLowerCase(java.util.Locale.ROOT))+"%";
                ps.setString(1,q);
                ps.setString(2,q);
            }
            try(ResultSet rs=ps.executeQuery()){while(rs.next()){
                long item=rs.getLong(1),variant=rs.getLong(2);boolean hasVariant=!rs.wasNull();
                Map<String,Object> row=new LinkedHashMap<>();row.put("productId",hasVariant?-1_000_000_000-(int)variant:-(int)item);
                row.put("name",rs.getString(3));row.put("size",rs.getString(4));row.put("color",rs.getString(5));row.put("flavor","");row.put("description",rs.getString(6));row.put("sku",rs.getString(7));row.put("price",rs.getBigDecimal(8));row.put("productType","INVENTORY");row.put("categoryId",rs.getObject(9));row.put("quantityOnHand",rs.getInt(10));row.put("brandName",rs.getString(11));row.put("imageUrl",rs.getString(12));row.put("itemTypeId",rs.getObject(13));row.put("itemTypeName",rs.getString(14));row.put("searchableText",String.join(" ",row.values().stream().map(String::valueOf).toList()));rows.add(row);
            }}}
    }

    static String normalizeCatalogProductTypeFilter(String value) throws Exception {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().toUpperCase().replace(' ', '_');
        if (!Set.of("INVENTORY", "SERVICE", "NON_INVENTORY").contains(normalized)) {
            throw new ApiException(400, "VALIDATION_ERROR", "The catalog product type is invalid.", false);
        }
        return normalized;
    }

    private ApiResult catalogIdentifier(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String rawIdentifier = required(context.body(), "identifier", 300);
        String normalized = BarcodeNormalizer.normalize(rawIdentifier);
        if (normalized.isBlank()) {
            throw new ApiException(400, "VALIDATION_ERROR", "An item barcode or SKU is required.", false);
        }

        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "MAKE_SALE", "VIEW_INVENTORY",
                    "RECEIVING_INVENTORY", "EDIT_ITEM", "CREATE_CUSTOM_ORDER");
            return ApiResult.ok(resolveCatalogIdentifier(connection,session.locationId(),rawIdentifier));
        }
    }

    static Map<String,Object> resolveCatalogIdentifier(Connection connection,int locationId,String rawIdentifier) throws SQLException {
            String normalized=BarcodeNormalizer.normalize(rawIdentifier);
            List<Map<String, Object>> rows = exactBarcodeProducts(
                    connection, locationId, BarcodeNormalizer.lookupCandidates(rawIdentifier));
            List<UUID> groups=CatalogBarcodeService.matchingGroups(connection,BarcodeNormalizer.lookupCandidates(rawIdentifier),null);
            rows = new ArrayList<>(rows);
            rows.addAll(exactSkuProducts(connection, locationId, normalized));
            appendPosCustomCatalog(connection,rows,rawIdentifier,"INVENTORY",locationId,true,null);
            boolean direct = !rows.isEmpty();
            int families = groups.size();
            try (var ps=connection.prepareStatement("""
                    SELECT ci.custom_item_id FROM custom_order_items ci
                    WHERE ci.has_variants AND ci.is_active AND NOT ci.is_archived
                      AND ci.sell_in_pos AND ci.product_type='INVENTORY' AND
                    """ + LanInventoryService.customScanMatch("ci","custom_order_item_barcodes","custom_item_id"))) {
                var codes=connection.createArrayOf("text",BarcodeNormalizer.lookupCandidates(rawIdentifier).toArray());
                for(int i=1;i<=3;i++) ps.setArray(i,codes);
                try (var rs=ps.executeQuery()) {
                    while (rs.next()) {
                        families++;
                        appendPosCustomCatalog(connection,rows,rawIdentifier,"INVENTORY",locationId,true,rs.getLong(1));
                    }
                }
            }
            for (UUID group : groups) {
                try(PreparedStatement ps=connection.prepareStatement(exactCatalogSql(locationId,"p.group_id=?",500))) {
                    ps.setInt(1,locationId);
                    ps.setObject(2,group);
                    rows.addAll(readCatalogRows(ps));
                }
            }
            var seen = new java.util.HashSet<>();
            rows.removeIf(row -> !seen.add(row.get("productId")));
            ProductVariantService.annotate(connection,rows);
            String status;
            if (families == 1 && !direct) status = "VARIANT_CHOICES";
            else if (rows.isEmpty()) status = "NOT_FOUND";
            else if (families > 0 || rows.size() > 1 || BarcodeNormalizer.reusedLabel(normalized)) status = "AMBIGUOUS";
            else status = "MATCH";
            return Map.of(
                    "status", status,
                    "normalizedIdentifier", normalized,
                    "products", rows);
    }

    private ApiResult generateCatalogBarcode(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "NEW_ITEM", "EDIT_ITEM",
                    "MANAGE_CUSTOM_ORDER_ITEMS", "CUSTOM_ORDER_ITEMS", "MANAGE_CUSTOM_ORDERS");
            try {
                return ApiResult.ok(Map.of("barcode", CatalogBarcodeService.generateAvailable(connection)));
            } catch (SQLException ex) {
                throw new ApiException(409, "BARCODE_GENERATION_FAILED", ex.getMessage(), false);
            }
        }
    }

    private static List<Map<String, Object>> exactBarcodeProducts(Connection connection, int locationId,
                                                            List<String> candidates) throws SQLException {
        if (candidates.isEmpty()) return List.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(candidates.size(), "?"));
        String matchExpression = "UPPER(REGEXP_REPLACE(COALESCE(p.barcode,''), '[\\s-]+', '', 'g')) IN (" + placeholders + ")"
                + " OR EXISTS (SELECT 1 FROM product_barcodes pb WHERE pb.product_id=p.product_id"
                + " AND UPPER(REGEXP_REPLACE(COALESCE(pb.barcode,''), '[\\s-]+', '', 'g')) IN (" + placeholders + "))";
        try (PreparedStatement ps = connection.prepareStatement(exactCatalogSql(locationId, matchExpression))) {
            int index = 1;
            ps.setInt(index++, locationId);
            for (String candidate : candidates) ps.setString(index++, candidate);
            for (String candidate : candidates) ps.setString(index++, candidate);
            return readCatalogRows(ps);
        }
    }

    private static List<Map<String, Object>> exactSkuProducts(Connection connection, int locationId,
                                                        String normalizedIdentifier) throws SQLException {
        String matchExpression = "UPPER(REGEXP_REPLACE(COALESCE(p.sku,''), '[\\s-]+', '', 'g')) = ?";
        try (PreparedStatement ps = connection.prepareStatement(exactCatalogSql(locationId, matchExpression))) {
            ps.setInt(1, locationId);
            ps.setString(2, normalizedIdentifier);
            return readCatalogRows(ps);
        }
    }

    private static String exactCatalogSql(int locationId, String matchExpression) {
        return exactCatalogSql(locationId,matchExpression,500);
    }

    private static String exactCatalogSql(int locationId, String matchExpression,int limit) {
        return """
                SELECT p.product_id, p.name, COALESCE(p.size, '') AS size, p.color, p.flavor,
                       COALESCE(p.description, '') AS description, COALESCE(p.sku, '') AS sku,
                       p.price, COALESCE(p.product_type, 'INVENTORY') AS product_type,
                       p.category_id, COALESCE(i.quantity_on_hand, 0) AS quantity_on_hand,
                       COALESCE(ib.name, '') AS brand_name, COALESCE(p.image_url, '') AS image_url,
                       '' AS searchable_text
                FROM products p
                LEFT JOIN inventory i ON i.product_id = p.product_id AND i.location_id = ?
                LEFT JOIN item_brands ib ON ib.brand_id = p.brand_id
                WHERE p.is_active=TRUE AND %s
                ORDER BY p.product_id
                LIMIT %d
                """.formatted(matchExpression,limit);
    }

    private static List<Map<String, Object>> readCatalogRows(PreparedStatement ps) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("productId", rs.getInt("product_id"));
                row.put("name", rs.getString("name"));
                row.put("size", rs.getString("size")); row.put("color",rs.getString("color")); row.put("flavor",rs.getString("flavor"));
                row.put("description", rs.getString("description"));
                row.put("sku", rs.getString("sku"));
                row.put("price", rs.getBigDecimal("price"));
                row.put("productType", rs.getString("product_type"));
                row.put("categoryId", rs.getObject("category_id"));
                row.put("quantityOnHand", rs.getInt("quantity_on_hand"));
                row.put("brandName", rs.getString("brand_name"));
                row.put("imageUrl", rs.getString("image_url"));
                row.put("searchableText", rs.getString("searchable_text"));
                rows.add(row);
            }
        }
        return rows;
    }

    private ApiResult customerAccounts(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "MAKE_SALE", "CUSTOMER_ACCOUNTS");
            CustomerAccountLedgerService.repairAllBalances(connection);
            List<Map<String, Object>> rows = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement("""
                    SELECT ca.customer_id, ca.account_number, ca.name AS customer_name,
                           ca.credit_limit, ca.current_balance,
                           (ca.credit_limit - GREATEST(ca.current_balance - (COALESCE((SELECT SUM(pm.amount-pm.amount_paid) FROM phone_minutes_sales pm WHERE pm.customer_id=ca.customer_id AND pm.payment_method='CREDIT' AND pm.reversed_at IS NULL),0)+COALESCE((SELECT SUM(mr.document_balance) FROM sync_cross_store_customer_history_cache mr WHERE mr.customer_id=ca.customer_id AND mr.event_type='MINUTES' AND mr.cache_status='CURRENT'),0)),0)) AS available_credit,
                           COALESCE(LOWER(BTRIM(ct.name)) IN ('business','businesses'), FALSE) AS business_account,
                           COALESCE(ct.name, '') AS customer_type_name, COALESCE(ca.phone, '') AS phone,
                           ca.additional_phone_1, ca.additional_phone_2,
                           COALESCE(ca.require_charge_authorization,FALSE) AS require_charge_authorization,
                           COALESCE(ca.sales_discount_enabled,FALSE) AS sales_discount_enabled,
                           COALESCE(ca.sales_discount_percent,0) AS sales_discount_percent
                    FROM customer_accounts ca
                    LEFT JOIN customer_types ct ON ct.customer_type_id = ca.customer_type_id
                    WHERE ca.is_active = TRUE AND ca.internal_expense_location_id IS NULL
                    ORDER BY ca.name
                    """)) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("customerId", rs.getInt("customer_id"));
                        row.put("accountNumber", rs.getString("account_number"));
                        row.put("customerName", rs.getString("customer_name"));
                        row.put("creditLimit", rs.getBigDecimal("credit_limit"));
                        row.put("currentBalance", rs.getBigDecimal("current_balance"));
                        row.put("availableCredit", rs.getBigDecimal("available_credit"));
                        row.put("business", rs.getBoolean("business_account"));
                        row.put("customerTypeName", rs.getString("customer_type_name"));
                        row.put("phone", rs.getString("phone"));
                        row.put("additionalPhone1", rs.getString("additional_phone_1"));
                        row.put("additionalPhone2", rs.getString("additional_phone_2"));
                        row.put("requireChargeAuthorization",rs.getBoolean("require_charge_authorization"));
                        row.put("salesDiscountEnabled",rs.getBoolean("sales_discount_enabled"));
                        row.put("salesDiscountPercent",rs.getBigDecimal("sales_discount_percent"));
                        rows.add(row);
                    }
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("accounts", rows);
            if (LanInventoryService.hasPermission(connection, session.userId(), "MAKE_SALE")
                    && LanInventoryService.hasPermission(connection, session.userId(), "RECORD_STOCK_EXPENSE")) {
                result.put("expenseAccount", Map.of("storeId", session.locationId(),
                        "name", StockLedgerService.expenseAccountName(connection, session.locationId())));
            }
            return ApiResult.ok(result);
        }
    }

    private ApiResult currentCashDrawer(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "MAKE_SALE", "BALANCE_DRAWER",
                    "CASH_DRAWER_MANAGEMENT");
            models.CashDrawerContext drawer = CashDrawerService.resolveDrawerForDevice(
                    connection, session.locationId(), device.deviceId().toString());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("cashDrawerId", drawer.cashDrawerId());
            result.put("drawerName", drawer.drawerName());
            result.put("sessionId", drawer.sessionId());
            result.put("assigned", drawer.isAssigned());
            result.put("activeSession", drawer.hasActiveSession());
            return ApiResult.ok(result);
        }
    }

    private ApiResult salesSettings(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(LanHeldCartService.settings(
                        connection, session.userId(), session.locationId()));
            } catch (LanHeldCartService.RuleViolation ex) {
                throw apiException(ex);
            }
        }
    }

    private ApiResult listHeldCarts(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(Map.of("heldCarts", LanHeldCartService.list(
                        connection, session.userId(), session.locationId())));
            } catch (LanHeldCartService.RuleViolation ex) {
                throw apiException(ex);
            }
        }
    }

    private ApiResult createHeldCart(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String idempotencyKey = requireIdempotencyKey(context, "A valid idempotency key is required to hold a cart.");
        String operationKey = "held-carts.create.v1";
        String requestHash = overrideRequestHash(context.body(), session);
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(),
                        idempotencyKey, operationKey, requestHash);
                if (previous != null) { connection.commit(); return ApiResult.ok(previous); }
                AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
                var override = openDraftOverride(connection, device, session, context.body(), "SALE");
                Map<String, Object> result = LanHeldCartService.create(connection, context.body(), device.deviceId(),
                        session.userId(), displayName(user), session.locationId(),
                        (token, permission, action, reason) -> consumeTransactionApproval(
                                connection, device, session, override, token, permission, action, reason));
                closeOverride(connection, override, "Held cart " + result.get("heldCartId"));
                completeIdempotency(connection, device.deviceId(), idempotencyKey, result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanHeldCartService.RuleViolation ex) {
                connection.rollback(); throw apiException(ex);
            } catch (Exception ex) {
                connection.rollback(); throw ex;
            } finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult resumeHeldCart(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String idempotencyKey = requireIdempotencyKey(context, "A valid idempotency key is required to resume a cart.");
        String operationKey = "held-carts.resume.v1";
        String requestHash = LanSecurity.sha256(GSON.toJson(context.body()));
        int heldCartId = requiredInt(context.body(), "heldCartId");
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(),
                        idempotencyKey, operationKey, requestHash);
                if (previous != null) { connection.commit(); return ApiResult.ok(previous); }
                AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
                Map<String, Object> result = LanHeldCartService.resume(connection, heldCartId, device.deviceId(),
                        session.userId(), displayName(user), session.locationId());
                completeIdempotency(connection, device.deviceId(), idempotencyKey, result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanHeldCartService.RuleViolation ex) {
                connection.rollback(); throw apiException(ex);
            } catch (Exception ex) {
                connection.rollback(); throw ex;
            } finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult salesHistory(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            Integer requested=context.body().has("locationId")&&!context.body().get("locationId").isJsonNull()
                    ?context.body().get("locationId").getAsInt():session.locationId();
            boolean all=context.body().has("allStores")&&context.body().get("allStores").getAsBoolean();
            try {
                List<Map<String,Object>> transactions=new ArrayList<>();
                List<?> stores=List.of();
                if(all||requested==session.locationId())transactions.addAll(LanSalesHistoryService.history(
                        connection,context.body(),session.userId(),session.locationId()));
                if(all||requested!=session.locationId()){
                    CrossStoreSalesService.HistoryResult remote=CrossStoreSalesService.history(connection,
                            session.userId(),session.locationId(),optional(context.body(),"search",300),
                            optional(context.body(),"fromDate",20),optional(context.body(),"toDate",20),
                            all?null:requested);
                    transactions.addAll(remote.transactions());stores=remote.stores();
                }
                transactions.sort((a,b)->Long.compare(((Number)b.get("createdAtEpochMillis")).longValue(),((Number)a.get("createdAtEpochMillis")).longValue()));
                Map<String,Object> result=new LinkedHashMap<>();result.put("transactions",transactions);result.put("stores",stores);
                result.put("currentLocationId",session.locationId());return ApiResult.ok(result);
            } catch (LanSalesHistoryService.RuleViolation ex) {
                throw apiException(ex);
            } catch(CrossStoreSalesService.RuleViolation ex){
                throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);
            }
        }
    }

    private ApiResult salesDetails(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        int saleId = requiredInt(context.body(), "saleId");
        Integer sourceLocationId=context.body().has("sourceLocationId")&&!context.body().get("sourceLocationId").isJsonNull()
                ?context.body().get("sourceLocationId").getAsInt():session.locationId();
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(sourceLocationId==session.locationId()
                        ?LanSalesHistoryService.details(connection,saleId,session.userId(),session.locationId())
                        :CrossStoreSalesService.details(connection,session.userId(),session.locationId(),sourceLocationId,saleId));
            } catch (LanSalesHistoryService.RuleViolation ex) {
                throw apiException(ex);
            } catch(CrossStoreSalesService.RuleViolation ex){throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);
            }
        }
    }

    private ApiResult inventoryLookups(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        Integer categoryId=context.body().has("categoryId")&&!context.body().get("categoryId").isJsonNull()
                ? context.body().get("categoryId").getAsInt():null;
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(LanInventoryService.lookups(connection,session.userId(),session.locationId(),categoryId));}
            catch(LanInventoryService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult productTagsState(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()) {
            requireAnyPermission(c,session.userId(),"VIEW_INVENTORY","MAKE_SALE","EDIT_ITEM");
            return ApiResult.ok(ProductTagService.state(c));
        }
    }

    private ApiResult productTagsUpdate(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required for tag changes.");
        String hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                requireAnyPermission(c,session.userId(),"EDIT_ITEM");
                Map<String,Object> previous=loadIdempotentResult(c,device.deviceId(),key,"products.tags.update.v1",hash);
                if(previous!=null){c.commit();return ApiResult.ok(previous);}
                Map<String,Object> result=ProductTagService.mutate(c,context.body(),device.deviceId(),session.userId(),session.locationId());
                completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
            }catch(IllegalArgumentException ex){c.rollback();throw new ApiException(400,"VALIDATION_ERROR",ex.getMessage(),false);}
            catch(java.sql.SQLException ex){c.rollback();if("23505".equals(ex.getSQLState()))throw new ApiException(409,"TAG_EXISTS","A tag with this name already exists. Choose it or merge these tags.",false);throw ex;}
            catch(Exception ex){c.rollback();throw ex;}
            finally{c.setAutoCommit(true);}
        }
    }

    private ApiResult receivingSearch(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String query=optional(context.body(),"query",300);
        try(Connection connection=DB.getConnection()){
            try{
                if(context.body().has("scan") && context.body().get("scan").getAsBoolean()){
                    var exact=LanInventoryService.receivingSearch(connection,query,session.userId(),session.locationId(),true);
                    if(!exact.isEmpty() || BarcodeNormalizer.reusedLabel(query)) return ApiResult.ok(Map.of("items",exact));
                }
                return ApiResult.ok(Map.of("items",LanInventoryService.receivingSearch(connection,query,session.userId(),session.locationId())));
            }
            catch(LanInventoryService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult addReceivingBarcode(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required for adding a barcode.");
        String operation="inventory.receiving-barcode.v1",hash=LanSecurity.sha256(GSON.toJson(context.body()));
        String itemType=required(context.body(),"itemType",40),barcode=required(context.body(),"barcode",200);
        int itemId=requiredInt(context.body(),"itemId");
        try(Connection connection=DB.getConnection()){
            connection.setAutoCommit(false);try{
                Map<String,Object>previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(previous!=null){connection.commit();return ApiResult.ok(previous);}
                Map<String,Object>result=ReceivingBarcodeService.add(connection,itemType,itemId,barcode,device.deviceId(),session.userId());
                completeIdempotency(connection,device.deviceId(),key,result);connection.commit();return ApiResult.ok(result);
            }catch(ReceivingBarcodeService.RuleViolation ex){connection.rollback();throw new ApiException(ex.status,ex.code,ex.safeMessage,false);}
            catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}
        }
    }

    private ApiResult mergeProducts(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String action=required(context.body(),"action",20);
        try(Connection c=DB.getConnection()) {c.setAutoCommit(false);try {
            if(!List.of("MERGE","SET_STOCK").contains(action))try(var statement=c.createStatement()) {
                statement.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ");
            }
            ProductMergeService.requireAdmin(c,session.userId());
            if("CANDIDATES".equals(action)) {
                String search=optional(context.body(),"search",200);
                var result=ProductMergeService.candidates(c,session.userId(),session.locationId(),search);
                c.commit();return ApiResult.ok(result);
            }
            if("STORE_STOCK".equals(action)) {
                var result=ProductStockCommandService.view(c,session.userId(),session.locationId(),requiredInt(context.body(),"productId"));
                c.commit();return ApiResult.ok(Map.of("stores",result));
            }
            if("STATUS".equals(action)) {
                var result=ProductMergeCoordinator.status(c);c.commit();return ApiResult.ok(result);
            }
            if("SET_STOCK".equals(action)) {
                String key=requireIdempotencyKey(context,"An idempotency key is required for a stock change.");
                String hash=LanSecurity.sha256(GSON.toJson(context.body()));
                Map<String,Object> previous=loadIdempotentResult(c,device.deviceId(),key,"products.store-stock.v1",hash);
                if(previous!=null){c.commit();return ApiResult.ok(previous);}
                var result=ProductStockCommandService.request(c,session.userId(),session.locationId(),requiredInt(context.body(),"locationId"),requiredInt(context.body(),"productId"),requiredInt(context.body(),"expectedQuantity"),requiredInt(context.body(),"quantity"),device.deviceId());
                completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
            }
            if(!"REVIEW".equals(action)&&!"MERGE".equals(action))throw new ApiException(400,"VALIDATION_ERROR","Choose candidates, review or merge.",false);
            int keep=requiredInt(context.body(),"keepId"),source=requiredInt(context.body(),"sourceId");
            if("REVIEW".equals(action)) {
                // A consistent snapshot covers both products and their stock.
                var result=ProductMergeService.review(c,session.userId(),session.locationId(),keep,source);
                c.commit();return ApiResult.ok(result);
            }
            String key=requireIdempotencyKey(context,"An idempotency key is required to merge products.");
            String hash=LanSecurity.sha256(GSON.toJson(context.body()));
            Map<String,Object> previous=loadIdempotentResult(c,device.deviceId(),key,"products.merge.v1",hash);
            if(previous!=null){c.commit();return ApiResult.ok(previous);}
            var result=ProductMergeService.merge(c,session.userId(),session.locationId(),device.deviceId(),keep,source,required(context.body(),"fingerprint",64));
            completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(SQLException ex) {
            c.rollback();String state=ex.getSQLState();
            String message=List.of("42501","40001","55000","22023").contains(state==null?"":state)?ex.getMessage():"The merge conflicted with another change. Refresh the review and try again.";
            throw new ApiException("42501".equals(state)?403:409,"PRODUCT_MERGE_REJECTED",message,false);
        }catch(LanProductAdminService.RuleViolation ex){c.rollback();throw apiException(ex);}
        catch(Exception ex){c.rollback();throw ex;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult socialMediaRead(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        var config=DatabaseConfig.load();
        var grant=remoteGateway(context.exchange()) ? null : SocialMediaAccess.authorize(context.exchange(),config);
        if(grant==null)throw new ApiException(403,"SOCIAL_DENIED","Social access is disabled or not paired.",false);
        context.exchange().setAttribute("smartstock.locationId",grant.location());
        try(Connection c=DB.getConnection()){
            c.setReadOnly(true);
            c.setAutoCommit(false);
            try{return ApiResult.ok(SocialMediaAccess.read(c,grant,context.body()));}
            catch(IllegalArgumentException ex){throw new ApiException(400,"SOCIAL_INPUT","Invalid catalogue request.",false);}
            finally{c.rollback();}
        }
    }

    private ApiResult inventoryList(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(LanInventoryService.inventory(connection,context.body(),session.userId(),session.locationId()));}
            catch(LanInventoryService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult crossStoreInventorySearch(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String query=optional(context.body(),"query",300);
        Integer locationId=context.body().has("locationId")&&!context.body().get("locationId").isJsonNull()
                ? context.body().get("locationId").getAsInt():null;
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(CrossStoreInventoryService.search(
                    connection,session.userId(),session.locationId(),query,locationId));}
            catch(CrossStoreInventoryService.RuleViolation ex){
                throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);
            }
        }
    }

    private ApiResult inventoryDetails(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);int productId=requiredInt(context.body(),"productId");
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(LanInventoryService.details(connection,productId,session.userId(),session.locationId()));}
            catch(LanInventoryService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult receivingHistory(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("records",LanInventoryService.receivingHistory(connection,context.body(),session.userId(),session.locationId())));}
            catch(LanInventoryService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult stockLedger(RequestContext context,String action)throws Exception {
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        boolean mutation=action.equals("post")||action.equals("reverse")||action.equals("checkout")||action.equals("account-transfer");
        String key=mutation?requireIdempotencyKey(context,"A ledger idempotency key is required."):null;
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                // Check permissions before serving a cached mutation response as well.
                if(action.startsWith("account-")) {
                    CompanyExpenseTransferService.require(c,session.userId());
                    LanCustomerAccountService.requireVisible(c, requiredInt(context.body(),"customerId"), session.locationId());
                }
                else if(action.equals("checkout"))StockLedgerService.requireCheckout(c,context.body(),session.userId(),session.locationId());
                else if(mutation)requireAnyPermission(c,session.userId(),action.equals("post")?"RECORD_STOCK_EXPENSE":"REVERSE_STOCK_LEDGER");
                String hash=LanSecurity.sha256(GSON.toJson(context.body()));
                if(mutation){Map<String,Object> previous=loadIdempotentResult(c,device.deviceId(),key,"stock-ledger."+action+".v1",hash);if(previous!=null){c.commit();return ApiResult.ok(previous);}}
                AuthenticatedUser user=loadUser(c,session.userId(),session.locationId());
                Map<String,Object> result=switch(action){
                    case "load" -> StockLedgerService.load(c,context.body(),session.userId(),session.locationId());
                    case "detail" -> StockLedgerService.detail(c,context.body(),session.userId(),session.locationId());
                    case "checkout" -> StockLedgerService.checkout(c,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
                    case "account-preview" -> CompanyExpenseTransferService.preview(c,context.body(),session.userId(),session.locationId());
                    case "account-transfer" -> CompanyExpenseTransferService.transfer(c,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
                    case "post" -> StockLedgerService.post(c,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
                    default -> StockLedgerService.reverse(c,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
                };
                if(mutation)completeIdempotency(c,device.deviceId(),key,result);
                c.commit();return ApiResult.ok(result);
            }catch(LanInventoryService.RuleViolation e){c.rollback();throw apiException(e);}
            catch(LanCustomerAccountService.RuleViolation e){c.rollback();throw apiException(e);}
            catch(LanRefundService.RuleViolation e){c.rollback();throw apiException(e);}
            catch(IllegalArgumentException | java.io.IOException e){c.rollback();throw new ApiException(400,"VALIDATION_ERROR","Invalid ledger request or signature image.",false);}
            catch(Exception e){c.rollback();throw e;}
        }
    }

    private ApiResult receiveInventory(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required for receiving inventory.");
        String operation="inventory.receive.v1";String hash=overrideRequestHash(context.body(),session);
        try(Connection connection=DB.getConnection()){
            connection.setAutoCommit(false);try{
                Map<String,Object>previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(previous!=null){connection.commit();return ApiResult.ok(previous);}
                AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
                var override = openDraftOverride(connection,device,session,context.body(),"RECEIVING");
                Map<String,Object>result=LanInventoryService.receive(connection,context.body(),device.deviceId(),session.userId(),
                        displayName(user),session.locationId(),(token,permission,action,reason)->consumeTransactionApproval(
                                connection,device,session,override,token,permission,action,reason));
                closeOverride(connection,override,"Inventory receiving");
                completeIdempotency(connection,device.deviceId(),key,result);connection.commit();return ApiResult.ok(result);
            }catch(LanInventoryService.RuleViolation ex){connection.rollback();throw apiException(ex);}
            catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}
        }
    }

    private ApiResult transferDestinations(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("locations",LanTransferService.destinations(connection,session.userId(),session.locationId())));}
            catch(LanTransferService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult transferProducts(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);String query=optional(context.body(),"query",300);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("products",LanTransferService.products(connection,query,session.userId(),session.locationId())));}
            catch(LanTransferService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult incomingTransfers(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("transfers",LanTransferService.incoming(connection,session.userId(),session.locationId())));}
            catch(LanTransferService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult outgoingTransfers(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("transfers",LanTransferService.outgoing(connection,session.userId(),session.locationId())));}
            catch(LanTransferService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult transferItems(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);long transferId=requiredLong(context.body(),"transferId");
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("items",LanTransferService.items(connection,transferId,session.userId(),session.locationId())));}
            catch(LanTransferService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult createTransfer(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to create a transfer.");
        String operation="transfers.create.v1";String hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){
            connection.setAutoCommit(false);try{
                Map<String,Object>previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(previous!=null){connection.commit();return ApiResult.ok(previous);}
                AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
                Map<String,Object>result=LanTransferService.create(connection,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
                completeIdempotency(connection,device.deviceId(),key,result);connection.commit();
                connection.setAutoCommit(true);SyncWorker.runOnceNow();return ApiResult.ok(result);
            }catch(LanTransferService.RuleViolation ex){connection.rollback();throw apiException(ex);}
            catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}
        }
    }

    private ApiResult changeTransfer(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to change a transfer.");
        String operation="transfers.change.v1";String hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){
            connection.setAutoCommit(false);try{
                Map<String,Object>previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(previous!=null){connection.commit();return ApiResult.ok(previous);}
                AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
                Map<String,Object>result=LanTransferService.change(connection,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
                completeIdempotency(connection,device.deviceId(),key,result);connection.commit();
                connection.setAutoCommit(true);SyncWorker.runOnceNow();return ApiResult.ok(result);
            }catch(LanTransferService.RuleViolation ex){connection.rollback();throw apiException(ex);}
            catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}
        }
    }

    private ApiResult receiveTransfer(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);long transferId=requiredLong(context.body(),"transferId");
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to receive a transfer.");
        String operation="transfers.receive.v1";String hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){
            connection.setAutoCommit(false);try{
                Map<String,Object>previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(previous!=null){connection.commit();return ApiResult.ok(previous);}
                AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
                Map<String,Object>result=LanTransferService.receive(connection,transferId,device.deviceId(),session.userId(),displayName(user),session.locationId(),context.body());
                completeIdempotency(connection,device.deviceId(),key,result);connection.commit();
                connection.setAutoCommit(true);SyncWorker.runOnceNow();return ApiResult.ok(result);
            }catch(LanTransferService.RuleViolation ex){connection.rollback();throw apiException(ex);}
            catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}
        }
    }

    private ApiResult catalogDepartments(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String search = optional(context.body(), "search", 300);
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(LanCatalogAdminService.departments(
                        connection, search, session.userId(), session.locationId()));
            } catch (LanCatalogAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult saveCatalogDepartment(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String key = requireIdempotencyKey(context, "A valid idempotency key is required to save a department.");
        String operation = "catalog.departments.save.v1";
        String hash = LanSecurity.sha256(GSON.toJson(context.body()));
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(), key, operation, hash);
                if (previous != null) { connection.commit(); return ApiResult.ok(previous); }
                Map<String, Object> result = LanCatalogAdminService.saveDepartment(connection, context.body(),
                        device.deviceId(), session.userId(), session.locationId());
                completeIdempotency(connection, device.deviceId(), key, result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanCatalogAdminService.RuleViolation ex) { connection.rollback(); throw apiException(ex); }
            catch (Exception ex) { connection.rollback(); throw ex; }
            finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult catalogVendors(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String search = optional(context.body(), "search", 300);
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(Map.of("vendors", LanCatalogAdminService.vendors(
                        connection, search, session.userId())));
            } catch (LanCatalogAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult saveCatalogVendor(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String key = requireIdempotencyKey(context, "A valid idempotency key is required to save a vendor.");
        String operation = "catalog.vendors.save.v1";
        String hash = LanSecurity.sha256(GSON.toJson(context.body()));
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(), key, operation, hash);
                if (previous != null) { connection.commit(); return ApiResult.ok(previous); }
                Map<String, Object> result = LanCatalogAdminService.saveVendor(
                        connection, context.body(), device.deviceId(), session.userId());
                completeIdempotency(connection, device.deviceId(), key, result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanCatalogAdminService.RuleViolation ex) { connection.rollback(); throw apiException(ex); }
            catch (Exception ex) { connection.rollback(); throw ex; }
            finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult catalogCustomerTypes(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String search = optional(context.body(), "search", 300);
        boolean activeOnly = context.body().has("activeOnly") && context.body().get("activeOnly").getAsBoolean();
        try (Connection connection = DB.getConnection()) {
            try { return ApiResult.ok(Map.of("customerTypes", LanCatalogAdminService.customerTypes(
                    connection, search, activeOnly, session.userId()))); }
            catch (LanCatalogAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult saveCatalogCustomerType(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String key = requireIdempotencyKey(context, "A valid idempotency key is required to save a customer type.");
        String operation = "catalog.customer-types.save.v1";
        String hash = LanSecurity.sha256(GSON.toJson(context.body()));
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(), key, operation, hash);
                if (previous != null) { connection.commit(); return ApiResult.ok(previous); }
                Map<String, Object> result = LanCatalogAdminService.saveCustomerType(
                        connection, context.body(), device.deviceId(), session.userId());
                completeIdempotency(connection, device.deviceId(), key, result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanCatalogAdminService.RuleViolation ex) { connection.rollback(); throw apiException(ex); }
            catch (Exception ex) { connection.rollback(); throw ex; }
            finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult editableProductSearch(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String search = optional(context.body(), "search", 300);
        try (Connection connection = DB.getConnection()) {
            try { return ApiResult.ok(Map.of("products", LanProductAdminService.searchEditable(
                    connection, search, session.userId(), session.locationId()))); }
            catch (LanProductAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult studioImageGeneration(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(connection, device.deviceId());
            requireAnyPermission(connection, session.userId(), StudioImageGeneration.PERMISSION);
        }
        try {
            return ApiResult.ok(studioImageGeneration.execute(session.locationId(), session.userId(), context.body()));
        } catch (StudioImageGeneration.Missing ex) {
            throw new ApiException(404, "IMAGE_GEN_NOT_FOUND", "That Image Gen item is unavailable.", false);
        } catch (StudioImageGeneration.Unavailable ex) {
            throw new ApiException(503, "IMAGE_GEN_UNAVAILABLE", ex.getMessage(), true);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(400, "IMAGE_GEN_INVALID", ex.getMessage(), false);
        }
    }

    private ApiResult studioDocumentQueue(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        if(!device.studio()||device.remoteAdmin()||!java.util.Objects.equals(device.locationId(),session.locationId())
            ||session.locationId()!=DatabaseConfig.load().locationId())
            throw new ApiException(403,"STUDIO_STORE_REQUIRED","Sign in with SmartStudio at the receiving store.",false);
        try(Connection c=DB.getConnection()){
            StudioDeviceEnrollmentService.requireAllowed(c,device.deviceId());
            if(StorefrontService.rows(c,"SELECT 1 FROM user_locations WHERE user_id=? AND location_id=?",session.userId(),session.locationId()).isEmpty())
                throw new ApiException(403,"STUDIO_STORE_DENIED","Your store assignment does not permit this queue.",false);
            c.setAutoCommit(false);
            try{
                StorefrontRuntime.requirePrimary();
                var response=documentService.request(c,session.locationId(),session.userId(),context.body());
                StorefrontRuntime.requirePrimary();c.commit();
                return ApiResult.ok(response);
            }catch(Exception error){c.rollback();throw error;}
        }catch(IllegalArgumentException ex){throw new ApiException(400,"DOCUMENT_INVALID","Check the file, reference or search and retry.",false);}
        catch(IllegalStateException ex){throw new ApiException(409,"DOCUMENT_UNAVAILABLE",ex.getMessage(),false);}
        catch(IOException ex){throw new ApiException(503,"DOCUMENT_IO","The store could not load this document or QR code. Please retry.",true);}
    }

    private ApiResult studioPhotoQueue(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){StudioDeviceEnrollmentService.requireAllowed(connection,device.deviceId());}
        try{return ApiResult.ok(StudioPhoneCaptureService.queue(context.body(),session.locationId(),session.userId()));}
        catch(IllegalArgumentException ex){throw new ApiException(400,"PHOTO_QUEUE_INVALID",ex.getMessage(),false);}
        catch(IllegalStateException ex){throw new ApiException(409,"PHOTO_QUEUE_UNAVAILABLE",ex.getMessage(),false);}
    }

    private ApiResult studioPhoneCapture(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){StudioDeviceEnrollmentService.requireAllowed(connection,device.deviceId());}
        try{return ApiResult.ok(StudioPhoneCaptureService.execute(context.body(),session.sessionId(),device.deviceId(),session.locationId()));}
        catch(IllegalArgumentException ex){throw new ApiException(400,"PHOTO_CAPTURE_INVALID",ex.getMessage(),false);}
        catch(IllegalStateException ex){throw new ApiException(409,"PHOTO_CAPTURE_UNAVAILABLE",ex.getMessage(),false);}
    }

    private ApiResult studioFonts(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        boolean mutation=!Set.of("LIST","READ").contains(required(context.body(),"action",12));
        try(Connection connection=DB.getConnection()){
            StudioDeviceEnrollmentService.requireAllowed(connection,device.deviceId());
            if(mutation)requireAnyPermission(connection,session.userId(),"COMPANY_PREFERENCES");
        }
        try{return ApiResult.ok(StudioFontLibrary.current().execute(session.userId(),mutation,context.body()));}
        catch(IllegalArgumentException ex){throw new ApiException(400,"FONT_INVALID",ex.getMessage(),false);}
    }

    private ApiResult studioSublimationCatalog(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(connection,device.deviceId());
            return ApiResult.ok(Map.of("templates",StudioSublimationCatalog.list(connection), "setupSupported", true, "modelSupported", true,
                    "canEditSetup", canEditSublimationSetup(connection, session.userId()), "locationId", session.locationId()));
        }
    }

    private boolean canEditSublimationSetup(Connection connection, int user) throws SQLException {
        return hasAnyPermission(connection, user, "MANAGE_CUSTOM_ORDER_ITEMS", "CUSTOM_ORDER_ITEMS", "MANAGE_CUSTOM_ORDERS");
    }

    private ApiResult studioSublimationSize(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        var device = authenticateDevice(context.exchange());
        var session = authenticateSession(context.exchange(), device, true);
        if (requiredLong(context.body(), "locationId") != session.locationId())
            throw new ApiException(409, "STORE_CHANGED", "The active store changed. Reload the catalog.", false);
        try (var connection = DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(connection, device.deviceId());
            if (!canEditSublimationSetup(connection, session.userId()))
                throw new ApiException(403, "FORBIDDEN", "Catalog permission is required to save template sizes.", false);
            connection.setAutoCommit(false);
            try {
                var expected = GSON.fromJson(context.body().get("expected"), LanApiClient.SublimationTemplate.class);
                StudioSublimationCatalog.saveSize(connection, expected, context.body());
                connection.commit();
                return ApiResult.ok(Map.of("saved", true));
            } catch (IllegalArgumentException | com.google.gson.JsonParseException ex) {
                connection.rollback();
                throw new ApiException(400, "VALIDATION_ERROR", ex.getMessage(), false);
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    private ApiResult studioSublimationSetup(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        if (requiredLong(context.body(), "locationId") != session.locationId())
            throw new ApiException(409, "STORE_CHANGED", "The active store changed. Reload the sublimation catalog.", false);
        long item = requiredLong(context.body(), "itemId");
        Long variant = context.body().has("variantId") ? requiredLong(context.body(), "variantId") : null;
        boolean saving = context.body().has("setup");
        try (Connection connection = DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(connection, device.deviceId());
            if (saving && !canEditSublimationSetup(connection, session.userId()))
                throw new ApiException(403, "FORBIDDEN", "Catalog permission is required to edit sublimation setups.", false);
            var template = StudioSublimationCatalog.list(connection).stream()
                    .filter(entry -> entry.itemId() == item && java.util.Objects.equals(entry.variantId(), variant))
                    .findFirst().orElseThrow(() -> new ApiException(404, "NOT_FOUND", "This sublimation variant is unavailable.", false));
            StudioSublimationSetups setups = StudioSublimationSetups.current();
            if (!saving) return ApiResult.ok(Map.of("setup",
                    StudioSublimationCatalog.forCatalog(template, setups.read(session.locationId(), item, variant))));
            try {
                var update = GSON.fromJson(context.body().get("setup"), LanApiClient.SublimationSetup.class);
                if (update != null && update.surfaces() != null && update.surfaces().stream().anyMatch(
                        surface -> surface != null && surface.verified())
                        && !StudioSublimationCatalog.measured(template))
                    throw new IllegalArgumentException("Set the printable width, height and unit in SmartStock before verifying a surface.");
                if (update != null && update.model() != null && update.model().verified()
                        && !StudioSublimationCatalog.matchesMeasuredArea(template, update))
                    throw new IllegalArgumentException("At least one model surface must match the current SmartStock printable dimensions.");
                return ApiResult.ok(Map.of("setup", StudioSublimationCatalog.forCatalog(template,
                        setups.save(session.locationId(), item, variant, update))));
            } catch (StudioSublimationSetups.Conflict ex) {
                throw new ApiException(409, "SETUP_CHANGED", ex.getMessage(), false);
            } catch (IllegalArgumentException | com.google.gson.JsonParseException ex) {
                throw new ApiException(400, "VALIDATION_ERROR", ex.getMessage(), false);
            }
        }
    }

    private ApiResult studioDriveCatalog(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        Set<Integer> allowed=new java.util.HashSet<>();
        try(Connection connection=DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(connection,device.deviceId());
            try(PreparedStatement query=connection.prepareStatement("SELECT location_id FROM user_locations WHERE user_id=?")) {
                query.setInt(1,session.userId());try(ResultSet rows=query.executeQuery()){while(rows.next())allowed.add(rows.getInt(1));}
            }
        }
        JsonObject catalog=SmartDriveLibraryGateway.catalog(allowed,required(context.body(),"kind",20));
        if(catalog.get("enabled").getAsBoolean()&&allowed.contains(session.locationId()))
            catalog.addProperty("writeStoreId",session.locationId());
        return ApiResult.ok(catalog);
    }

    private record LiveGrant(UUID session, StudioLiveTemplates.Key key, Set<Integer> stores) {}
    private final Map<LiveGrant,Long> driveGrants = new java.util.concurrent.ConcurrentHashMap<>();

    private void checkLiveDriveAccess(LiveGrant grant,long now)throws Exception{
        driveGrants.values().removeIf(expiry -> expiry <= now);
        if(driveGrants.containsKey(grant))return;
        var key=grant.key();
        var catalog=SmartDriveLibraryGateway.catalog(grant.stores(),key.kind());
        for(var item:catalog.getAsJsonArray("templates")){
            var row=item.getAsJsonObject();
            if(key.template().toString().equals(row.get("id").getAsString())
                    &&key.kind().equals(row.get("kind").getAsString())
                    &&key.store()==row.get("storageStoreId").getAsInt()){
                driveGrants.put(grant,now+10_000);
                return;
            }
        }
        throw new SecurityException("This template is unavailable.");
    }

    private ApiResult studioTemplates(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String templateAction=required(context.body(),"action",20);
        boolean documents="DOCUMENTS".equals(optional(context.body(),"kind",20));
        boolean designSpace="DESIGN_SPACE".equals(optional(context.body(),"kind",20));
        if(documents&&!Set.of("LIST","GET","READ","BEGIN","CHUNK","FINISH","ABORT","HISTORY").contains(templateAction))
            throw new ApiException(400,"VALIDATION_ERROR","Unknown document operation.",false);
        if(designSpace&&!Set.of("LIST","GET","READ","BEGIN","CHUNK","FINISH","ABORT").contains(templateAction))
            throw new ApiException(400,"VALIDATION_ERROR","Unknown Design Space job operation.",false);
        boolean live=Set.of("LIVE_JOIN","LIVE_SYNC","LIVE_LEAVE").contains(templateAction);
        if(!live&&!designSpace&&!documents&&SmartDriveLibraryGateway.configured()&&!Set.of("LIST","GET","READ").contains(templateAction)&&
                !templateAction.startsWith("QUEUE_")&&!templateAction.startsWith("RECORD_")) {
            throw new ApiException(409,"SMARTDRIVE_CUTOVER","The legacy library is read-only. Open the shared design from SmartDrive, or use Save As to save a new file on the drive.",false);
        }
        Map<Integer,String> stores=new LinkedHashMap<>();Set<Integer> allowed=new java.util.HashSet<>();
        try(Connection connection=DB.getConnection()){
            StudioDeviceEnrollmentService.requireAllowed(connection,device.deviceId());
            // Template editing is a staff workflow; the router enforces store access.
            // Changing ownership/sharing still requires management permission.
            if(Set.of("ASSIGN","DELETE").contains(required(context.body(),"action",20)))requireAnyPermission(connection,session.userId(),"COMPANY_PREFERENCES","MANAGE_CUSTOM_ORDER_ITEMS");
            try(PreparedStatement ps=connection.prepareStatement("SELECT l.location_id,l.name,EXISTS(SELECT 1 FROM user_locations ul WHERE ul.location_id=l.location_id AND ul.user_id=?) FROM locations l ORDER BY l.name")){
                ps.setInt(1,session.userId());try(ResultSet rs=ps.executeQuery()){while(rs.next()){stores.put(rs.getInt(1),rs.getString(2));if(rs.getBoolean(3))allowed.add(rs.getInt(1));}}
            }
        }
        try{
            String kind=optional(context.body(),"kind",20);boolean badge=kind==null||kind.isBlank()||kind.equals("BADGE");
            if(badge)StudioTemplateStore.current().configureStores(stores);else StudioPublicationTemplateStore.current(kind).configureStores(stores);
            StudioTemplateLibraryRouter.Store storage=(location,request)->{
                if(badge&&SmartDriveLibraryGateway.configured()&&"GET".equals(optional(request,"action",20))) {
                    JsonObject current=SmartDriveLibraryGateway.template(allowed,location,java.util.UUID.fromString(required(request,"id",40)),false);
                    if(request.has("sha256")&&!current.get("sha256").getAsString().equals(request.get("sha256").getAsString()))
                        throw new StudioTemplateStore.Conflict("Template changed; refresh the library.");
                    return current;
                }
                Object result=badge?StudioTemplateStore.current().execute(location,request):StudioPublicationTemplateStore.current(kind).execute(location,session.userId(),request);
                if(badge&&"DELETE".equals(optional(request,"action",20)))try(Connection c=DB.getConnection()){
                    try(var revoke=c.prepareStatement("UPDATE studio_template_submission_links SET enabled=FALSE,generation=generation+1,updated_by=?,updated_at=now() WHERE location_id=? AND template_id=?")){
                        revoke.setInt(1,session.userId());revoke.setInt(2,location);revoke.setObject(3,java.util.UUID.fromString(request.get("id").getAsString()));revoke.executeUpdate();
                    }
                }
                return result;
            };
            if(live){
                if(device.remoteAdmin()||!allowed.contains(session.locationId()))
                    throw new SecurityException("Sign in on an approved SmartStudio device.");
                int source=context.body().get("storageStoreId").getAsInt();
                var key=new StudioLiveTemplates.Key(badge?"BADGE":kind,source,
                        UUID.fromString(required(context.body(),"id",36)),badge?session.locationId():0);
                var editor=new StudioLiveTemplates.Editor(session.sessionId(),UUID.fromString(required(context.body(),"window",36)));
                if(!templateAction.equals("LIVE_LEAVE")){
                    if(SmartDriveLibraryGateway.configured()){
                        checkLiveDriveAccess(new LiveGrant(session.sessionId(),key,Set.copyOf(allowed)),System.currentTimeMillis());
                    }else{
                        JsonObject access=new JsonObject();
                        access.addProperty("action","GET");
                        access.addProperty("id",key.template().toString());
                        access.addProperty("storageStoreId",source);
                        StudioTemplateLibraryRouter.Store metadata=badge
                                ?(location,request)->StudioTemplateStore.current().liveMetadata(location,key.template().toString())
                                :storage;
                        new StudioTemplateLibraryRouter(stores,allowed,session.locationId(),metadata).execute(access);
                    }
                }
                return ApiResult.ok(StudioLiveTemplates.LIVE.exchange(key,editor,context.body(),System.currentTimeMillis()));
            }
            if(badge && required(context.body(),"action",20).startsWith("QUEUE_")) {
                JsonObject access=context.body().deepCopy();access.addProperty("action","GET");
                JsonObject head=(JsonObject)new StudioTemplateLibraryRouter(stores,allowed,session.locationId(),storage).execute(access);
                int source=context.body().has("storageStoreId")?context.body().get("storageStoreId").getAsInt():session.locationId();
                String action=required(context.body(),"action",20);
                try(Connection c=DB.getConnection()){
                    if(Set.of("QUEUE_LINK","QUEUE_COPY_LINK","QUEUE_RESET","QUEUE_REVOKE").contains(action)) {
                        int owner=head.has("ownerStoreId")?head.get("ownerStoreId").getAsInt():source;
                        if(!allowed.contains(owner))throw new SecurityException("Owner-store access is required to manage organization links.");
                        if(action.equals("QUEUE_RESET"))requireAnyPermission(c,session.userId(),StudioSubmissionQueue.RESET);
                        else requireAnyPermission(c,session.userId(),"COMPANY_PREFERENCES","MANAGE_CUSTOM_ORDER_ITEMS");
                    }else requireAnyPermission(c,session.userId(),StudioSubmissionQueue.PROCESS);
                    JsonObject result=StudioSubmissionQueue.staff(c,source,session.userId(),head,context.body());
                    auditSecurity(c,"STUDIO_SUBMISSION_"+action,device.deviceId(),session.userId(),"template="+head.get("id").getAsString()+"; store="+source);
                    return ApiResult.ok(result);
                }
            }
            if(badge && required(context.body(),"action",20).startsWith("RECORD_")) {
                JsonObject access=context.body().deepCopy();access.addProperty("action","GET");
                JsonObject head=(JsonObject)new StudioTemplateLibraryRouter(stores,allowed,session.locationId(),storage).execute(access);
                int source=context.body().has("storageStoreId")?context.body().get("storageStoreId").getAsInt():session.locationId();
                try(Connection c=DB.getConnection()){return ApiResult.ok(StudioBadgeRecords.execute(c,source,session.userId(),head,context.body()));}
            }
            Object templateResult=new StudioTemplateLibraryRouter(stores,allowed,session.locationId(),storage).execute(context.body());
            if(templateResult instanceof JsonObject catalog&&"LIST".equals(templateAction))catalog.addProperty("smartDrive",!designSpace&&!documents&&SmartDriveLibraryGateway.configured());
            return ApiResult.ok(templateResult);
        }catch(StudioTemplateStore.Conflict ex){throw new ApiException(409,"TEMPLATE_CONFLICT",ex.getMessage(),false);}
        catch(StudioBadgeRecords.RecordConflict ex){throw new ApiException(409,"RECORD_CHANGED",ex.getMessage(),false);}
        catch(SecurityException ex){throw new ApiException(403,"PERMISSION_DENIED",ex.getMessage(),false);}
        catch(IllegalArgumentException ex){throw new ApiException(400,"VALIDATION_ERROR",ex.getMessage(),false);}
        catch(IllegalStateException ex){throw new ApiException(409,"QUEUE_CHANGED",ex.getMessage(),false);}
    }

    private ApiResult studioBranding(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        try(Connection c=DB.getConnection()) { StudioDeviceEnrollmentService.requireAllowed(c,device.deviceId()); }
        Integer location = device.remoteAdmin() ? authenticateSession(context.exchange(), device, true).locationId() : device.locationId();
        if (location == null) throw new ApiException(403, "DEVICE_STORE_REQUIRED", "Pair this computer with a store first.", false);
        return ApiResult.ok(StudioBackgroundService.branding(location));
    }

    private ApiResult customOrderHolds(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        JsonObject body=context.body();String action=required(body,"action",16);
        boolean resume="RESUME".equals(action);
        String key=resume?requireIdempotencyKey(context,"A resume key is required."):null;
        String operation="custom-orders.hold-resume.v1."+session.locationId();
        try(Connection c=DB.getConnection()){
            requireAnyPermission(c,session.userId(),"CREATE_CUSTOM_ORDER");
            c.setAutoCommit(false);
            try{
                if(resume){var previous=loadIdempotentResult(c,device.deviceId(),key,operation,LanSecurity.sha256(GSON.toJson(body)));if(previous!=null){c.commit();return ApiResult.ok(previous);}}
                var result=CustomOrderHeldCartService.execute(c,body,session.locationId(),session.userId(),device.deviceId().toString());
                if(resume)completeIdempotency(c,device.deviceId(),key,result);
                c.commit();return ApiResult.ok(result);
            }catch(SQLException e){c.rollback();if(e.getMessage()!=null&&(e.getMessage().contains("unavailable or already resumed")||e.getMessage().contains("not found in this store")))throw new ApiException(409,"CUSTOM_HOLD_UNAVAILABLE",e.getMessage(),false);throw e;}
            catch(Exception e){c.rollback();throw e;}
        }
    }

    private ApiResult studioProgress(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){
            StudioDeviceEnrollmentService.requireAllowed(c,device.deviceId());
            requireAnyPermission(c,session.userId(),"NEW_ITEM","EDIT_ITEM","MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");
        }
        return ApiResult.ok(StudioJobs.status(device.deviceId()+":"+session.userId(),required(context.body(),"requestId",36),
                context.body().has("cancel")&&context.body().get("cancel").getAsBoolean()));
    }
    private ApiResult studioPdfOcr(RequestContext context) throws Exception {
        HttpExchange exchange = context.exchange();
        String path = exchange.getRequestURI().getPath();
        boolean status = StudioPdfOcrService.STATUS_PATH.equals(path);
        if (!status && !StudioPdfOcrService.PATH.equals(path))
            throw new ApiException(404, "OCR_ROUTE_NOT_FOUND", "This PDF OCR endpoint does not exist.", false);
        requireMethod(exchange, "POST");
        DevicePrincipal device = authenticateDevice(exchange);
        authenticateSession(exchange, device, true);
        try (Connection c = DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(c, device.deviceId());
        }
        if (!StudioPdfOcrService.tryStart())
            throw new ApiException(429, "OCR_BUSY", "The store server is recognizing another page. Try again shortly.", true);
        try {
            StudioPdfOcrService.Settings settings = StudioPdfOcrService.settings();
            if (status) {
                StudioPdfOcrService.check(settings);
                return ApiResult.ok(Map.of("language", settings.language()));
            }
            JsonObject body = readJson(exchange);
            String encoded = required(body, "pngBase64", StudioPdfOcrService.MAX_BASE64_CHARS);
            var image = StudioPdfOcrService.decodePage(encoded);
            String tsv = StudioPdfOcrService.recognize(settings, image, Duration.ofMinutes(3));
            return ApiResult.ok(Map.of("tsv", tsv));
        } catch (IllegalArgumentException ex) {
            throw new ApiException(400, "OCR_IMAGE_INVALID", ex.getMessage(), false);
        } catch (IOException ex) {
            String message = status
                    ? "OCR is unavailable. Check Tesseract and its language data on the store server."
                    : "The store server could not finish OCR. Check server OCR or try a smaller page.";
            throw new ApiException(503, "OCR_UNAVAILABLE", message, true);
        } finally {
            StudioPdfOcrService.finish();
        }
    }

    private ApiResult studioRemoveBackground(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection c = DB.getConnection()) {
            StudioDeviceEnrollmentService.requireAllowed(c,device.deviceId());
            requireAnyPermission(c, session.userId(), "NEW_ITEM", "EDIT_ITEM", "MANAGE_CUSTOM_ORDER_ITEMS", "CUSTOM_ORDER_ITEMS", "MANAGE_CUSTOM_ORDERS");
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(required(context.body(), "bytesBase64", 8 * 1024 * 1024));
            StudioQuality quality = StudioQuality.parse(optional(context.body(), "quality", 20));
            boolean cleanEdges = context.body().has("cleanEdges") && context.body().get("cleanEdges").getAsBoolean();
            String output = optional(context.body(), "output", 20);
            if (output != null && !output.isBlank() && !output.equals("review-jpeg"))
                throw new IllegalArgumentException("The photo output format is invalid.");
            boolean review = "review-jpeg".equals(output);
            boolean removeBackground = !context.body().has("removeBackground") || context.body().get("removeBackground").getAsBoolean();
            int scale = context.body().has("scale") ? strictStudioScale(context.body().get("scale")) : 1;
            if (review && (!removeBackground || scale != 1))
                throw new IllegalArgumentException("Catalogue review images do not support enhancement.");
            StudioImageEnhancer.Mode mode=context.body().has("processingMode")?StudioImageEnhancer.Mode.valueOf(required(context.body(),"processingMode",10)):StudioImageEnhancer.Mode.AUTO;
            byte[] result;
            if(context.body().has("requestId")&&!review){
                try(var job=StudioJobs.begin(device.deviceId()+":"+session.userId(),required(context.body(),"requestId",36))){
                    result=StudioBackgroundService.transform(bytes,quality,cleanEdges,removeBackground,scale,mode,job);job.success();
                }
            }else result=review?StudioBackgroundService.reviewJpeg(bytes,quality):StudioBackgroundService.transform(bytes,quality,cleanEdges,removeBackground,scale);
            return ApiResult.ok(Map.of("contentType", review ? "image/jpeg" : "image/png", "bytesBase64",
                    Base64.getEncoder().encodeToString(result)));
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "IMAGE_INVALID", e.getMessage(), false);
        } catch(java.util.concurrent.CancellationException e){
            throw new ApiException(409,"STUDIO_CANCELLED","Image processing cancelled.",false);
        } catch (StudioBackgroundService.BusyException e) {
            throw new ApiException(429, "STUDIO_BUSY", e.getMessage(), true);
        } catch (CatalogStudioImageProcessor.ModelUnavailableException e) {
            throw new ApiException(503, "STUDIO_MODEL_UNAVAILABLE", e.getMessage(), false);
        }
    }

    static int strictStudioScale(com.google.gson.JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Choose 1×, 2× or 4×.");
        String scale = value.getAsString();
        return switch (scale) {
            case "1" -> 1; case "2" -> 2; case "4" -> 4;
            default -> throw new IllegalArgumentException("Choose 1×, 2× or 4×.");
        };
    }

    private ApiResult studioFromRegister(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal register = authenticateDevice(context.exchange());
        if (register.studio() || register.remoteAdmin() || register.locationId() == null)
            throw new ApiException(403, "REGISTER_PAIRING_REQUIRED", "Use an approved SmartStock register on this computer.", false);
        JsonObject body = context.body();
        String installation = required(body, "installationId", 128);
        if (installation.equals(register.installationId()))
            throw new ApiException(403, "DEVICE_IDENTITY_MISMATCH", "Studio must have its own installation identity.", false);
        String key = required(body, "publicKey", 10000);
        String challenge = LanSecurity.randomToken();
        String envelope = encryptForDevice(key, challenge);
        try (Connection c = DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement p = c.prepareStatement("SELECT 1 FROM devices WHERE device_id=? AND device_fingerprint=? AND hostname=?")) {
                    p.setObject(1, register.deviceId());
                    p.setString(2, required(body, "deviceFingerprint", 500));
                    p.setString(3, required(body, "hostname", 255));
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next()) throw new ApiException(403, "DEVICE_IDENTITY_MISMATCH", "The register pairing belongs to another computer.", false);
                    }
                }
                var enrolled = StudioDeviceEnrollmentService.enroll(c, body, register.locationId(), challenge);
                if (!enrolled.deviceId().equals(register.deviceId()))
                    throw new ApiException(403, "DEVICE_IDENTITY_MISMATCH", "Studio must use this register's device row.", false);
                auditSecurity(c, "STUDIO_DEVICE_ENROLLMENT", register.deviceId(), null, "Studio enrolled using authenticated register pairing");
                c.commit();
                return ApiResult.ok(Map.of("locationId", register.locationId(), "pairingChallengeEnvelope", envelope));
            } catch (Exception ex) { c.rollback(); throw ex; }
        }
    }

    private ApiResult studioDeviceStatus(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        if(!device.studio())throw new ApiException(409,"STUDIO_PAIRING_REQUIRED","Pair SmartStudio again using a fresh phrase to attach it to this computer's existing device row.",false);
        return ApiResult.ok(Map.of("deviceId",device.deviceId().toString(),"studioAllowed",true));
    }

    private ApiResult studioModels(RequestContext context, String action) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection c = DB.getConnection()) {
            AuthenticatedUser user = loadUser(c, session.userId(), session.locationId());
            if (!StudioModelService.administrator(user.role()))
                throw new ApiException(403, "ADMIN_REQUIRED", "Only an administrator can manage AI models.", false);
        }
        if ("install".equals(action)) {
            String family = optional(context.body(), "family", 20);
            if ("enhancement".equals(family))
                return ApiResult.ok(Map.of("progress", StudioEnhancementModel.current().start()));
            if ("pdf-ocr".equals(family)) {
                if (!StudioPdfOcrRuntime.supported())
                    throw new ApiException(400, "OCR_INSTALL_UNSUPPORTED",
                            "Automatic PDF OCR installation requires an x64 Windows store server.", false);
                return ApiResult.ok(Map.of("progress", StudioPdfOcrRuntime.current().start()));
            }
            if (family != null && !family.isBlank()) throw new ApiException(400, "MODEL_FAMILY_INVALID", "Unknown model family.", false);
            StudioQuality quality;
            try { quality = StudioQuality.parse(required(context.body(), "quality", 20)); }
            catch (IllegalArgumentException e) { throw new ApiException(400, "MODEL_QUALITY_INVALID", e.getMessage(), false); }
            return ApiResult.ok(Map.of("progress", StudioModelService.current().start(quality)));
        }
        StudioModelService store = StudioModelService.current();
        if ("refresh".equals(action)) {
            try { store.refreshCatalogue(); }
            catch (Exception e) { throw new ApiException(503, "MODEL_CATALOGUE_UNAVAILABLE",
                    "Unable to check Deckers AI model updates. Check the server download configuration and retry. Installed models remain available.", true); }
        }
        return ApiResult.ok(Map.of("models", store.status(), "enhancement", StudioEnhancementModel.current().status(),
                "pdfOcr", StudioPdfOcrRuntime.current().status("refresh".equals(action))));
    }

    private ApiResult studioProductList(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        long after=Math.max(0,context.body().has("afterId")?context.body().get("afterId").getAsLong():0);
        try(Connection c=DB.getConnection()){
            requireAnyPermission(c,session.userId(),"EDIT_ITEM");
            List<Map<String,Object>> products=new ArrayList<>();
            try(PreparedStatement p=c.prepareStatement("SELECT product_id,name,image_url,additional_image_urls::text FROM products WHERE product_id>? AND is_active=TRUE AND COALESCE(image_url,'')<>'' AND sku<>'SMARTSTOCK-MISC' ORDER BY product_id LIMIT 100")){
                p.setLong(1,after);
                try(ResultSet r=p.executeQuery()){while(r.next()){
                    Map<String,Object> row=new LinkedHashMap<>();
                    row.put("productId",r.getLong(1));row.put("name",r.getString(2));
                    row.put("imageUrl",r.getString(3));
                    row.put("additionalImageUrls",CatalogPhotoGalleryService.parse(r.getString(4)));
                    products.add(row);
                }}
            }
            return ApiResult.ok(Map.of("products",products));
        }
    }

    private ApiResult studioProductSource(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        long id=requiredStudioId(context.body());
        CatalogStudioTarget target=CatalogStudioTarget.from(id);
        String reference;
        try(Connection c=DB.getConnection()){
            requireAnyPermission(c,session.userId(),"EDIT_ITEM");
            try(PreparedStatement p=c.prepareStatement(target.photoSql(false))){
                p.setLong(1,target.id());try(ResultSet r=p.executeQuery()){
                    if(!r.next()||r.getString(1)==null||r.getString(1).isBlank())
                        throw new ApiException(404,"PHOTO_NOT_FOUND","This product has no photo.",false);
                    reference=r.getString(1);
                }
            }
        }
        ServerImageAssetService.AssetBytes asset=ServerImageAssetService.load(reference);
        if(asset.bytes().length>8*1024*1024)
            throw new ApiException(413,"IMAGE_TOO_LARGE","The original product photo is too large for the studio.",false);
        return ApiResult.ok(Map.of("imageUrl",reference,"sha256",asset.sha256(),
                "bytesBase64",Base64.getEncoder().encodeToString(asset.bytes())));
    }

    private ApiResult studioProductImport(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        long id=requiredStudioId(context.body());
        CatalogStudioTarget target=CatalogStudioTarget.from(id);
        String expected=required(context.body(),"sourceImageUrl",4000);
        String digest=required(context.body(),"sourceSha256",64).toLowerCase(java.util.Locale.ROOT);
        if(!digest.matches("[0-9a-f]{64}"))throw new ApiException(400,"VALIDATION_ERROR","The source photo digest is invalid.",false);
        byte[] bytes;
        try{bytes=Base64.getDecoder().decode(required(context.body(),"bytesBase64",16*1024*1024));}
        catch(IllegalArgumentException e){throw new ApiException(400,"IMAGE_INVALID","The reviewed photo is invalid.",false);}
        if(bytes.length==0||bytes.length>2*1024*1024)throw new ApiException(413,"IMAGE_TOO_LARGE","The reviewed photo must be 2 MB or smaller.",false);
        if(bytes.length<4||(bytes[0]&255)!=0xff||(bytes[1]&255)!=0xd8)
            throw new ApiException(400,"IMAGE_INVALID","The reviewed photo must be a JPEG.",false);
        if(!StudioReviewImageLimits.accepts(bytes))
            throw new ApiException(400,"IMAGE_INVALID","The reviewed photo is invalid.",false);
        String key=requireIdempotencyKey(context,"An import key is required.");
        String hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection c=DB.getConnection()){
            c.setAutoCommit(false);
            try{
                requireAnyPermission(c,session.userId(),"EDIT_ITEM");
                Map<String,Object> previous=loadIdempotentResult(c,device.deviceId(),key,"products.studio-import.v1",hash);
                if(previous!=null){c.commit();return ApiResult.ok(previous);}
                String primary;
                List<String> photos;
                try(PreparedStatement p=c.prepareStatement(target.photoSql(true))){
                    p.setLong(1,target.id());try(ResultSet r=p.executeQuery()){
                        if(!r.next())throw new ApiException(404,"PRODUCT_NOT_FOUND","The product is unavailable.",false);
                        primary=r.getString(1);photos=new ArrayList<>(CatalogPhotoGalleryService.parse(r.getString(2)));
                    }
                }
                if(!expected.equals(primary))throw new ApiException(409,"SOURCE_CHANGED","The primary photo changed. Review this product again.",false);
                String actual=ServerImageAssetService.load(primary).sha256();
                if(!digest.equalsIgnoreCase(actual))throw new ApiException(409,"SOURCE_CHANGED","The primary photo changed. Review this product again.",false);
                try(PreparedStatement p=c.prepareStatement("SELECT decision,preview_jpeg FROM catalog_studio_reviews WHERE product_id=? FOR UPDATE")){
                    p.setLong(1,id);try(ResultSet r=p.executeQuery()){
                        boolean found=r.next();
                        if((id<0&&!found)||(found&&(!"approved".equals(r.getString(1))||!java.util.Arrays.equals(bytes,r.getBytes(2)))))
                            throw new ApiException(409,"REVIEW_CHANGED","Approve the shared preview before adding it.",false);
                    }
                }
                String outputDigest=LanSecurity.sha256(Base64.getEncoder().encodeToString(bytes));
                String filename="studio-"+id+"-"+outputDigest.substring(0,20)+".jpg";
                try(PreparedStatement p=c.prepareStatement("SELECT asset_id FROM image_assets WHERE bucket_name='Product Images' AND object_path=? AND lifecycle_status<>'DELETED'")){
                    p.setString(1,target.folder()+"/"+filename);try(ResultSet r=p.executeQuery()){if(r.next()){
                        String existing=ImageAssetReference.format((UUID)r.getObject(1));
                        if(existing.equals(primary)&&photos.contains(expected)){
                            Map<String,Object> result=Map.of("status","skipped","reference",existing);
                            completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
                        }
                        throw new ApiException(409,"IMPORT_CONFLICT","A previous upload needs review.",false);
                    }}
                }
                if(photos.size()>=20)throw new ApiException(409,"PHOTO_LIMIT","This product already has 20 additional photos.",false);
                String ref=ServerImageAssetService.storeUpload(c,target.category(),"Product Images",target.folder()+"/"+filename,"image/jpeg",filename,"PUBLIC",bytes);
                photos=CatalogPhotoGalleryService.afterPromotion(primary,ref,photos);
                CatalogPhotoGalleryService.save(c,target.table(),target.key(),target.id(),ref,photos);
                try(PreparedStatement p=c.prepareStatement("UPDATE "+target.table()+" SET image_url=?,updated_at=CURRENT_TIMESTAMP WHERE "+target.key()+"=?")){
                    p.setString(1,ref);p.setLong(2,target.id());
                    if(p.executeUpdate()!=1)throw new ApiException(404,"PRODUCT_NOT_FOUND","The product is unavailable.",false);
                }
                try(PreparedStatement p=c.prepareStatement("""
                        UPDATE catalog_studio_reviews SET decision='imported',reference=?,error=NULL,
                        revision=revision+1,updated_at=now() WHERE product_id=?
                        """)){
                    p.setString(1,ref);p.setLong(2,id);p.executeUpdate();
                }
                if (id > 0) ProductMediaSync.announce(c,id,"main",ref,0,0,session.locationId(),device.deviceId(),session.userId());
                Map<String,Object> result=Map.of("status","imported","reference",ref);
                completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
            }catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}
        }
    }

    private ApiResult archivedProductSearch(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("products",LanProductAdminService.searchArchived(connection,
                    optional(context.body(),"search",300),session.userId(),session.locationId())));}
            catch(LanProductAdminService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult publications(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        String action = required(x.body(), "action", 30);
        try (Connection c = DB.getConnection()) {
            if (!Set.of("ORDER_MOCKUP", "ORDER_MOCKUP_READ", "MODEL_INVENTORY", "MODEL_BLANK").contains(action))
                requireAnyPermission(c, session.userId(), "VIEW_INVENTORY", "CREATE_CUSTOM_ORDER", "MANAGE_CUSTOM_ORDERS");
            if ("CUSTOMERS".equals(action)) {
                requireAnyPermission(c, session.userId(), "CUSTOMER_ACCOUNTS");
                List<Map<String,String>> rows = new ArrayList<>();
                try(var p=c.prepareStatement("SELECT customer_id,name,COALESCE(email,''),COALESCE(account_number,'') FROM customer_accounts WHERE is_active=TRUE ORDER BY name LIMIT 1000");var r=p.executeQuery()) {
                    while(r.next()) rows.add(Map.of("customer_id",r.getString(1),"name",r.getString(2),"email",r.getString(3),"account_number",r.getString(4)));
                }
                return ApiResult.ok(Map.of("rows",rows));
            }
            if ("ORDERS".equals(action)) {
                requireAnyPermission(c, session.userId(), "CREATE_CUSTOM_ORDER", "MANAGE_CUSTOM_ORDERS", "CUSTOM_ORDER_LOOKUP");
                List<Map<String,String>> rows = new ArrayList<>();
                try(var p=c.prepareStatement("SELECT custom_order_id,order_number,status FROM custom_orders WHERE location_id=? ORDER BY custom_order_id DESC LIMIT 1000")) {
                    p.setInt(1,session.locationId());try(var r=p.executeQuery()){while(r.next())rows.add(Map.of("order_id",r.getString(1),"order_number",r.getString(2),"status",r.getString(3)));}
                } return ApiResult.ok(Map.of("rows",rows));
            }
            if ("MODEL_INVENTORY".equals(action) || "MODEL_BLANK".equals(action)) {
                requireAnyPermission(c, session.userId(), "VIEW_INVENTORY", "CUSTOM_ORDER_ITEMS", "MANAGE_CUSTOM_ORDER_ITEMS", "MANAGE_CUSTOM_ORDERS");
                var catalog = StudioSublimationCatalog.list(c);
                var setups = StudioSublimationSetups.current();
                if ("MODEL_INVENTORY".equals(action)) {
                    var models = new ArrayList<Map<String, Object>>();
                    for (var entry : catalog) {
                        var setup = StudioSublimationCatalog.forCatalog(entry,
                                setups.read(session.locationId(), entry.itemId(), entry.variantId()));
                        models.add(Map.of("entry", entry, "hasModel", setup.model() != null,
                                "verified", setup.model() != null && setup.model().verified()));
                    }
                    return ApiResult.ok(Map.of("models", models));
                }
                long item = requiredLong(x.body(), "itemId");
                Long variant = x.body().has("variantId") ? requiredLong(x.body(), "variantId") : null;
                var entry = catalog.stream().filter(row -> row.itemId() == item && java.util.Objects.equals(row.variantId(), variant))
                        .findFirst().orElseThrow(() -> new ApiException(404, "NOT_FOUND", "This sublimation item or variant is unavailable.", false));
                return ApiResult.ok(Map.of("setup", StudioSublimationCatalog.forCatalog(entry,
                        setups.read(session.locationId(), item, variant))));
            }
            if ("ORDER_MOCKUP_READ".equals(action)) {
                requireAnyPermission(c, session.userId(), "CREATE_CUSTOM_ORDER", "MANAGE_CUSTOM_ORDERS", "CUSTOM_ORDER_LOOKUP");
                long order = requiredLong(x.body(), "orderId"), line = requiredLong(x.body(), "lineId");
                java.util.UUID project;
                try { project = java.util.UUID.fromString(required(x.body(), "projectId", 36)); }
                catch (IllegalArgumentException ex) {
                    throw new ApiException(400, "VALIDATION_ERROR", "Invalid project identifier.", false);
                }
                c.setAutoCommit(false);
                try {
                    if (!SublimationOrderModels.linked(c, session.locationId(), order, line, project))
                        throw new ApiException(404, "NOT_FOUND", "The linked project is unavailable.", false);
                    Object result = PublicationStoreService.execute(c, session.locationId(), session.userId(), "READ", x.body(), false);
                    c.commit();
                    return ApiResult.ok(Map.of("result", result));
                } catch (IllegalArgumentException ex) {
                    c.rollback();
                    throw new ApiException(400, "VALIDATION_ERROR", ex.getMessage(), false);
                } catch (Exception ex) {
                    c.rollback();
                    throw ex;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            if ("ORDER_MOCKUP".equals(action)) {
                requireAnyPermission(c, session.userId(), "CREATE_CUSTOM_ORDER", "MANAGE_CUSTOM_ORDERS", "CUSTOM_ORDER_LOOKUP");
                var result = SublimationOrderModels.read(c, session.locationId(), requiredLong(x.body(), "orderId"),
                        requiredLong(x.body(), "lineId"));
                if (result == null) throw new ApiException(404, "NOT_FOUND", "The order line is unavailable.", false);
                return ApiResult.ok(Map.of("mockup", result));
            }
            if ("ORDER_DESIGNS".equals(action)) {
                requireAnyPermission(c,session.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_LOOKUP");
                return ApiResult.ok(Map.of("documents",CustomOrderDesignService.list(c,requiredLong(x.body(),"orderId"),session.locationId())));
            }
            boolean templates=hasAnyPermission(c,session.userId(),"COMPANY_PREFERENCES","MANAGE_CUSTOM_ORDER_ITEMS");
            boolean orderArtwork = "FINISH".equals(action) && hasAnyPermission(c, session.userId(),
                    "CREATE_CUSTOM_ORDER", "MANAGE_CUSTOM_ORDERS", "CUSTOM_ORDER_PRODUCTION_STEPS", "CUSTOM_ORDER_OVERRIDES");
            c.setAutoCommit(false);
            try {
                Object result=PublicationStoreService.execute(c,session.locationId(),session.userId(),action,x.body(),templates,orderArtwork);
                c.commit(); return ApiResult.ok(Map.of("result",result));
            } catch(PublicationStoreService.Conflict ex) { c.rollback();throw new ApiException(409,"PUBLICATION_CONFLICT",ex.getMessage(),false); }
            catch(SecurityException ex) { c.rollback();throw new ApiException(403,"PERMISSION_DENIED",ex.getMessage(),false); }
            catch(IllegalArgumentException | java.io.IOException ex) { c.rollback();throw new ApiException(400,"VALIDATION_ERROR",ex.getMessage(),false); }
            catch(Exception ex) {c.rollback();throw ex;}
            finally {c.setAutoCommit(true);}
        }
    }

    private ApiResult priceTagProductSearch(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String search = optional(context.body(), "search", 300);
        try (Connection connection = DB.getConnection()) {
            try { return ApiResult.ok(Map.of("items", LanProductAdminService.priceTagItems(
                    connection, search, session.userId(), session.locationId()))); }
            catch (LanProductAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult priceTagSettings(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            try { return ApiResult.ok(LanProductAdminService.priceTagSettings(
                    connection, session.userId(), session.locationId())); }
            catch (LanProductAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult changeBasketState(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanCashOperationsService.changeBasketState(c,session.userId(),session.locationId()));}catch(LanCashOperationsService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult updateChangeBasket(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to update the change basket."),operation="cash.change-basket.update.v1",hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>previous=loadIdempotentResult(c,device.deviceId(),key,operation,hash);if(previous!=null){c.commit();return ApiResult.ok(previous);}
            AuthenticatedUser user=loadUser(c,session.userId(),session.locationId());Map<String,Object>result=LanCashOperationsService.recordChangeBasket(c,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
            completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(LanCashOperationsService.RuleViolation ex){c.rollback();throw apiException(ex);}catch(Exception ex){c.rollback();throw ex;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult changeBasketHistory(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        int offset=context.body().has("offset")?context.body().get("offset").getAsInt():0;
        try(Connection c=DB.getConnection()) {try{return ApiResult.ok(LanCashOperationsService.changeBasketHistory(c,session.userId(),session.locationId(),offset));}
            catch(LanCashOperationsService.RuleViolation ex){throw apiException(ex);}}
    }

    private ApiResult changeEmployeePin(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);String pin=required(context.body(),"pin",8);
        char[]secret=pin.toCharArray();try(Connection c=DB.getConnection()){
            try{LanEmployeeSelfService.changePin(c,session.userId(),session.locationId(),secret);return ApiResult.ok(Map.of("changed",true));}
            catch(LanEmployeeSelfService.RuleViolation ex){throw apiException(ex);}
        }finally{java.util.Arrays.fill(secret,'\0');}
    }

    private ApiResult cashDrawerState(RequestContext x)throws Exception{return cashDrawerRead(x,(c,d,s,u)->LanCashDrawerService.registerState(c,d.deviceId(),s.userId(),s.locationId()));}
    private ApiResult recentCashDrawers(RequestContext x)throws Exception{return cashDrawerRead(x,(c,d,s,u)->LanCashDrawerService.recent(c,s.userId(),s.locationId()));}
    private ApiResult reprintCashDrawer(RequestContext x)throws Exception{return cashDrawerRead(x,(c,d,s,u)->LanCashDrawerService.reprint(c,x.body(),d.deviceId(),s.userId(),s.locationId()));}
    private ApiResult cashDrawerAdminState(RequestContext x)throws Exception{return cashDrawerRead(x,(c,d,s,u)->LanCashDrawerService.adminState(c,x.body(),s.userId()));}
    private ApiResult openCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.open.v1",(c,d,s,u)->LanCashDrawerService.open(c,d.deviceId(),s.userId(),displayName(u),s.locationId()));}
    private ApiResult handoverCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.handover.v1",(c,d,s,u)->LanCashDrawerService.handover(c,x.body(),s.userId(),displayName(u),d.deviceId(),LanCashDrawerService.deviceName(c,d.deviceId()),s.locationId()));}
    private ApiResult closeCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.close.v1",(c,d,s,u)->LanCashDrawerService.close(c,x.body(),s.userId(),displayName(u),d.deviceId(),LanCashDrawerService.deviceName(c,d.deviceId()),s.locationId()));}
    private ApiResult reviseCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.revise.v1",(c,d,s,u)->LanCashDrawerService.revise(c,x.body(),s.userId(),displayName(u),d.deviceId(),LanCashDrawerService.deviceName(c,d.deviceId())));}
    private ApiResult loadCashDrawerDraft(RequestContext x)throws Exception{return cashDrawerRead(x,(c,d,s,u)->CashDrawerCountHistoryService.latest(c,requiredLong(x.body(),"sessionId"),s.locationId(),d.deviceId(),s.userId()));}
    private ApiResult cashDrawerHistory(RequestContext x)throws Exception{return cashDrawerRead(x,(c,d,s,u)->CashDrawerCountHistoryService.history(c,requiredLong(x.body(),"sessionId"),s.locationId(),s.userId()));}
    private ApiResult saveCashDrawerDraft(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.draft.save.v1",(c,d,s,u)->CashDrawerCountHistoryService.save(c,x.body(),s.locationId(),d.deviceId(),LanCashDrawerService.deviceName(c,d.deviceId()),s.userId(),displayName(u)));}
    private ApiResult saveCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.save.v1",(c,d,s,u)->LanCashDrawerService.saveDrawer(c,x.body(),s.userId()));}
    private ApiResult assignCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.assign.v1",(c,d,s,u)->LanCashDrawerService.assign(c,x.body(),s.userId()));}
    private ApiResult unassignCashDrawer(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.unassign.v1",(c,d,s,u)->LanCashDrawerService.unassign(c,x.body(),s.userId()));}
    private ApiResult saveCashDrawerChangeTarget(RequestContext x)throws Exception{return cashDrawerMutation(x,"cash.drawer.change-target.v1",(c,d,s,u)->LanCashDrawerService.saveTarget(c,x.body(),s.userId()));}

    private ApiResult cashDrawerRead(RequestContext x,CashDrawerOperation operation)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(operation.run(c,d,s,loadUser(c,s.userId(),s.locationId())));}catch(LanCashDrawerService.RuleViolation e){throw apiException(e);}}
    }
    private ApiResult cashDrawerMutation(RequestContext x,String operationName,CashDrawerOperation operation)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required for this cash drawer change."),hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operationName,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
            Map<String,Object>result=operation.run(c,d,s,loadUser(c,s.userId(),s.locationId()));completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(LanCashDrawerService.RuleViolation e){c.rollback();throw apiException(e);}catch(CashDrawerCountHistoryService.Conflict e){c.rollback();throw new ApiException(409,"DRAWER_DRAFT_CONFLICT",e.getMessage(),true);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult mobileDeviceAdmin(RequestContext x,String action)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                MobileDeviceService.requireAdmin(c,s.userId());
                String key=null;
                if(!action.equals("state")) {
                    key=requireIdempotencyKey(x,"A valid idempotency key is required for a mobile device change.");
                    if(action.equals("update")||action.equals("repair")||action.equals("restore")) {
                        Map<String,Object> old=loadIdempotentResult(c,d.deviceId(),key,"security.mobile-devices."+action+".v1",LanSecurity.sha256(GSON.toJson(x.body())));
                        if(old!=null){c.commit();return ApiResult.ok(old);}
                    }
                }
                Map<String,Object> result=switch(action) {
                    case "state" -> MobileDeviceService.state(c,s.userId());
                    case "issue" -> MobileDeviceService.issue(c,s.userId(),x.body());
                    case "repair" -> MobileDeviceService.issueRepair(c,s.userId(),x.body());
                    case "restore" -> MobileDeviceService.restore(c,s.userId(),x.body());
                    default -> MobileDeviceService.update(c,s.userId(),x.body());
                };
                if(action.equals("update")||action.equals("repair")||action.equals("restore"))completeIdempotency(c,d.deviceId(),key,result);
                c.commit();return ApiResult.ok(result);
            }catch(MobileDeviceService.Denied e){c.rollback();throw new ApiException(e.status,e.code,e.getMessage(),false);}
            catch(Exception e){c.rollback();throw e;}
        }
    }

    private ApiResult deviceAdminList(RequestContext x)throws Exception{return deviceAdminRead(x,(c,s)->LanDeviceAdminService.list(c,s.userId()));}
    private ApiResult schedulerDeviceAdminList(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(SchedulerWebDeviceAdminService.list(c,s.userId()));}catch(SchedulerWebDeviceAdminService.RuleViolation e){throw new ApiException(e.status,e.code,e.getMessage(),false);}}
    }
    private ApiResult schedulerDeviceAdminUpdate(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required for a Scheduler device change."),operation="security.scheduler-devices.update.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result=SchedulerWebDeviceAdminService.update(c,x.body(),s.userId());completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(SchedulerWebDeviceAdminService.RuleViolation e){c.rollback();throw new ApiException(e.status,e.code,e.getMessage(),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult deviceAdminSessions(RequestContext x)throws Exception{return deviceAdminRead(x,(c,s)->LanDeviceAdminService.sessions(c,x.body(),s.userId()));}
    private ApiResult deviceSecurityStatus(RequestContext x)throws Exception{return deviceAdminRead(x,(c,s)->LanDeviceAdminService.security(c,s.userId()));}
    private ApiResult deviceAdminUpdate(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required for a device security change."),operation="security.devices.update.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
              String action=optional(x.body(),"action",64);
              Map<String,Object>result;
              if(action!=null&&action.startsWith("LAN_SUPPORT_")){
                  requireLanSupportSource(x,true);
                  if(d.remoteAdmin()||d.studio())throw new ApiException(403,"LAN_SUPPORT_LOCAL_ONLY","Use an approved store device to administer LAN support.",false);
                  result=LanDeviceAdminService.support(c,x.body(),s.userId(),d.deviceId());
                  auditSecurity(c,action,d.deviceId(),s.userId(),"LAN support configuration changed");
              }else result=LanDeviceAdminService.update(c,x.body(),s.userId());
              completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(LanDeviceAdminService.RuleViolation e){c.rollback();throw apiException(e);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult prepareRegisterTransfer(RequestContext x)throws Exception{return registerTransferMutation(x,"security.devices.transfer.prepare.v1",(c,d,s)->RegisterTransferService.prepare(c,x.body(),d.deviceId(),s.userId(),s.locationId()));}
    private ApiResult cancelRegisterTransfer(RequestContext x)throws Exception{return registerTransferMutation(x,"security.devices.transfer.cancel.v1",(c,d,s)->RegisterTransferService.cancel(c,x.body(),d.deviceId(),s.userId()));}
    private ApiResult inspectRegisterTransfer(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){try{return ApiResult.ok(RegisterTransferService.inspect(c,d.deviceId(),s.userId()));}catch(RegisterTransferService.RuleViolation e){throw new ApiException(e.status,e.code,e.getMessage(),false);}}}
    private ApiResult registerTransferDestinations(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){try{return ApiResult.ok(RegisterTransferService.destinations(c,s.userId(),s.locationId()));}catch(RegisterTransferService.RuleViolation e){throw new ApiException(e.status,e.code,e.getMessage(),false);}}}
    private ApiResult registerTransferMutation(RequestContext x,String operation,RegisterTransferOperation action)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for a register transfer."),hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result=action.run(c,d,s);completeIdempotency(c,d.deviceId(),key,result);c.commit();if(operation.contains("transfer.prepare"))SyncWorker.runOnceNow();return ApiResult.ok(result);}catch(RegisterTransferService.RuleViolation e){c.rollback();throw new ApiException(e.status,e.code,e.getMessage(),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult deviceAdminRead(RequestContext x,DeviceAdminOperation operation)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(operation.run(c,s));}catch(LanDeviceAdminService.RuleViolation e){throw apiException(e);}}}

    private ApiResult serverAdminList(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanServerAdminService.list(c,s.userId(),s.locationId()));}
        catch(LanServerAdminService.RuleViolation e){throw apiException(e);}
        catch(CloudServerRegistryService.RegistryException e){throw apiException(e);}
        catch(java.io.IOException e){throw new ApiException(503,"SERVER_REGISTRY_UNAVAILABLE","Server inventory is temporarily unavailable.",true);}}
    }
    private ApiResult serverAdminUpdate(RequestContext x)throws Exception{
        return serverAdminMutation(x,null);
    }
    private ApiResult serverAdminAction(RequestContext x,String action)throws Exception{
        return serverAdminMutation(x,action);
    }
    private ApiResult serverAdminMutation(RequestContext x,String forcedAction)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        if(forcedAction!=null)x.body().addProperty("action",forcedAction);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required for a server operation."),operation="security.servers.update.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
            AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());
            Map<String,Object>result=LanServerAdminService.mutate(c,x.body(),s.userId(),displayName(u),s.locationId());
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(LanServerAdminService.RuleViolation e){c.rollback();throw apiException(e);}
        catch(CloudServerRegistryService.RegistryException e){c.rollback();throw apiException(e);}
        catch(java.io.IOException e){c.rollback();throw new ApiException(503,"SERVER_REGISTRY_UNAVAILABLE","Server coordination is temporarily unavailable.",true);}
        catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult serverAdminHandoffStatus(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanServerAdminService.handoffStatus(c,x.body(),s.userId(),s.locationId()));}
        catch(LanServerAdminService.RuleViolation e){throw apiException(e);}
        catch(CloudServerRegistryService.RegistryException e){throw apiException(e);}
        catch(java.io.IOException e){throw new ApiException(503,"SERVER_REGISTRY_UNAVAILABLE","Handoff status is temporarily unavailable.",true);}}
    }

    private ApiResult storeKeys(RequestContext x,String action)throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        if(d.remoteAdmin()||d.studio()||d.locationId()==null||d.locationId()!=s.locationId())
            throw new ApiException(403,"STORE_REGISTER_REQUIRED","Use an enrolled computer at this store for store keys.",false);
        int location = x.body().has("locationId") ? requiredInt(x.body(), "locationId") : s.locationId();
        if (location != s.locationId()) return forwardStoreKeyRequest(x, s, location, action);
        Integer configured = DatabaseConfig.load().locationId();
        if (configured != null && configured != location)
            throw new ApiException(403, "STORE_MISMATCH", "This server does not own the selected store’s keys.", false);
        try(Connection c=DB.getConnection()) {
            try {
                if("stores".equals(action))return ApiResult.ok(ServerStoreKeyService.stores(c,s.userId(),s.locationId()));
                ServerStoreKeyService.access(c,s.userId(),s.locationId());
                if("list".equals(action))return ApiResult.ok(ServerStoreKeyService.list(c,s.userId(),s.locationId()));
                if("history".equals(action))return ApiResult.ok(ServerStoreKeyService.history(c,s.userId(),s.locationId(),x.body()));
                if("resolve".equals(action)) {
                    return ApiResult.ok(Map.of("keyId", ServerStoreKeyService.resolveCard(c, location,
                            required(x.body(), "cardToken", 64)).toString()));
                }
                String key=requireIdempotencyKey(x,"A valid request ID is required for key transactions.");
                String operation="store-keys."+action+".v1";
                String hash=LanSecurity.sha256(s.userId()+":"+s.locationId()+":"+GSON.toJson(x.body()));
                c.setAutoCommit(false);
                try {
                    Map<String,Object> old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);
                    if(old!=null){c.commit();return ApiResult.ok(old);}
                    Map<String,Object> result=ServerStoreKeyService.mutate(c,s.userId(),s.locationId(),action,x.body());
                    completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
                }catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}
            }catch(ServerStoreKeyService.Rule e){throw new ApiException(e.status,e.code,e.getMessage(),false);}
            catch(IllegalArgumentException|IllegalStateException|NullPointerException e){throw new ApiException(400,"INVALID_REQUEST","Invalid store key request.",false);}
            catch(SQLException e){if("23505".equals(e.getSQLState()))throw new ApiException(409,"KEY_STATE_CHANGED","This card or key was already assigned. Refresh and try again.",false);throw e;}
        }
    }

    private ApiResult forwardStoreKeyRequest(RequestContext x, SessionPrincipal session, int target, String action) throws Exception {
        int origin = requireStoreKeyPeerServer();
        if (origin != session.locationId())
            throw new ApiException(403, "STORE_MISMATCH", "Use your assigned store’s server for cross-store key management.", false);
        JsonObject request = new JsonObject();
        request.addProperty("targetLocationId", target);
        request.addProperty("action", action);
        request.add("body", x.body());
        boolean canConfigure;
        try (Connection c = DB.getConnection()) {
            ServerStoreKeyService.access(c, session.userId(), origin);
            ServerStoreKeyService.requireRemoteAction(c, session.userId(), target, action, x.body());
            request.addProperty("actorIdentity", ServerStoreKeyService.remoteActorIdentity(c, session.userId()).toString());
            canConfigure = !"list".equals(action) || ServerStoreKeyService.allowed(c, session.userId(), ServerStoreKeyService.CONFIG);
        } catch (ServerStoreKeyService.Rule e) {
            throw new ApiException(e.status, e.code, e.getMessage(), false);
        }
        if (!"list".equals(action) && !"history".equals(action) && !"resolve".equals(action))
            request.addProperty("requestId", requireIdempotencyKey(x, "A valid request ID is required for key transactions."));
        try {
            JsonObject result = StoreKeyPeer.call(origin, target, request);
            if (!canConfigure) result.addProperty("canConfigure", false);
            return ApiResult.ok(result);
        } catch (StoreKeyPeer.Failure e) {
            throw new ApiException(e.status, e.code, e.getMessage(), e.retryable);
        }
    }

    private ApiResult storeKeyPeer(RequestContext x, boolean relay) throws Exception {
        requireMethod(x.exchange(), "POST");
        if (!StoreKeyPeer.PATH.equals(x.exchange().getRequestURI().getPath()))
            throw new ApiException(404, "NOT_FOUND", "Unknown store key route.", false);
        var headers = x.exchange().getRequestHeaders();
        int origin;
        try { origin = Integer.parseInt(headers.getFirst(StoreKeyPeer.ORIGIN_HEADER)); }
        catch (NumberFormatException e) { origin = 0; }
        String time=headers.getFirst(StoreKeyPeer.TIME_HEADER),signature=headers.getFirst(StoreKeyPeer.SIGNATURE_HEADER);
        String content=x.body().toString();
        boolean verified=relay?StoreKeyPeer.verifyRelay(origin,time,signature,content):StoreKeyPeer.verify(origin,time,signature,content);
        if (!verified)
            throw new ApiException(403, "KEY_PEER_DENIED", "The originating store server is not authorized for Store Keys.", false);
        if (relay) x.exchange().setAttribute("smartstock.storeKeyRelayVerified",true);
        int location = requireStoreKeyPeerServer();
        if (origin == location || requiredInt(x.body(), "targetLocationId") != location)
            throw new ApiException(403, "STORE_MISMATCH", "This server does not own the requested store’s keys.", false);
        String action = required(x.body(), "action", 20);
        if (!x.body().has("body") || !x.body().get("body").isJsonObject())
            throw new ApiException(400, "INVALID_REQUEST", "A store key request body is required.", false);
        JsonObject body = x.body().getAsJsonObject("body");
        if (requiredInt(body, "locationId") != location)
            throw new ApiException(403, "STORE_MISMATCH", "The store key request names a different store.", false);
        UUID identity = uuid(x.body(), "actorIdentity", true);
        try (Connection c = DB.getConnection()) {
            int actor = ServerStoreKeyService.resolveRemoteActor(c, identity);
            x.exchange().setAttribute("smartstock.userId", actor);
            x.exchange().setAttribute("smartstock.locationId", location);
            if ("list".equals(action) || "history".equals(action) || "resolve".equals(action)) {
                ServerStoreKeyService.requireRemoteAction(c, actor, location, action, body);
                if ("resolve".equals(action))
                    return ApiResult.ok(Map.of("keyId", ServerStoreKeyService.resolveCard(c, location,
                            required(body, "cardToken", 64)).toString()));
                return "list".equals(action) ? ApiResult.ok(ServerStoreKeyService.list(c, actor, location))
                        : ApiResult.ok(ServerStoreKeyService.history(c, actor, location, body));
            }
            UUID requestId = uuid(x.body(), "requestId", true);
            c.setAutoCommit(false);
            try {
                JsonObject result = ServerStoreKeyService.mutateFromPeer(c, origin, actor, location, action, requestId, body);
                c.commit();
                return ApiResult.ok(result);
            } catch (Exception e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (ServerStoreKeyService.Rule e) {
            throw new ApiException(e.status, e.code, e.getMessage(), false);
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) {
            throw new ApiException(400, "INVALID_REQUEST", "Invalid store key request.", false);
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState()))
                throw new ApiException(409, "KEY_STATE_CHANGED", "This card or key was already assigned. Refresh and try again.", false);
            throw e;
        }
    }

    private static int requireStoreKeyPeerServer() throws ApiException {
        DatabaseConfig config = DatabaseConfig.load();
        if (config.mode() != DatabaseMode.SERVER || config.locationId() == null
                || ServerRoleGuard.state() != ServerRoleGuard.State.PRIMARY)
            throw new ApiException(503, "SERVER_NOT_PRIMARY", "Cross-store key management requires an active primary store server.", true);
        return config.locationId();
    }

    private ApiResult locationList(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanLocationService.list(c,x.body(),s.userId()));}catch(LanLocationService.RuleViolation e){throw apiException(e);}}}
    private ApiResult processLocationEmail(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());bindServerIdentity(c,d,s,u);try{return ApiResult.ok(LanLocationService.processEmail(c,s.userId()));}catch(LanLocationService.RuleViolation e){throw apiException(e);}finally{ServerRequestIdentity.clear();}}}
    private ApiResult gmailOperation(RequestContext x,String action)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            try{
                Map<String,Object> result=switch(action){
                    case "CLIENT_STATUS"->LanGmailService.clientStatus(c,s.userId());
                    case "IMPORT_CLIENT"->LanGmailService.importClient(c,x.body(),s.userId(),d.deviceId());
                    case "STATUS"->LanGmailService.status(c,x.body(),s.userId());
                    case "BEGIN"->LanGmailService.begin(c,x.body(),s.userId());
                    case "COMPLETE"->LanGmailService.complete(c,x.body(),s.userId(),d.deviceId());
                    case "DISCONNECT"->LanGmailService.disconnect(c,x.body(),s.userId(),d.deviceId());
                    case "TEST"->LanGmailService.sendTest(c,x.body(),s.userId(),d.deviceId());
                    default->throw new ApiException(404,"GMAIL_OPERATION_NOT_FOUND","Unknown Gmail operation.",false);
                };
                return ApiResult.ok(result);
            }catch(LanGmailService.RuleViolation e){throw apiException(e);}
            catch(GmailOAuthService.GmailException e){throw new ApiException(e.authorizationRequired()?409:502,e.category(),e.getMessage(),e.transientFailure());}
            catch(IllegalArgumentException e){throw new ApiException(400,"VALIDATION_ERROR",e.getMessage(),false);}
        }
    }
    private ApiResult saveLocation(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required to save a location."),operation="locations.save.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result=LanLocationService.save(c,x.body(),s.userId());completeIdempotency(c,d.deviceId(),key,result);c.commit();c.setAutoCommit(true);SyncWorker.runOnceNow();return ApiResult.ok(result);
        }catch(LanLocationService.RuleViolation e){c.rollback();throw apiException(e);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}

    private ApiResult reportOptions(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"VIEW_REPORTS");return ApiResult.ok(Map.of("options",ReportDataService.loadOptions(c,s.locationId())));}}
    private ApiResult loadReports(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        ReportDataService.Filters requested=GSON.fromJson(x.body().get("filters"),ReportDataService.Filters.class);if(requested==null)throw new ApiException(400,"VALIDATION_ERROR","Report filters are required.",false);
        try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"VIEW_REPORTS");AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());java.time.ZoneId zone=java.time.ZoneId.of(u.locationTimezone());
            ReportDataService.Filters scoped=new ReportDataService.Filters(requested.from(),requested.to(),zone,s.locationId(),requested.products(),requested.brands(),requested.departments(),requested.itemTypes(),requested.employees(),requested.paymentMethods());
            boolean allRevenue=x.body().has("allRevenue")&&x.body().get("allRevenue").getAsBoolean(),accounting=hasPermission(c,s.userId(),"BALANCE_SHEET");return ApiResult.ok(Map.of("snapshot",ReportDataService.load(c,scoped,allRevenue,accounting)));}}
    private ApiResult orderReport(RequestContext x)throws Exception{return detailedReport(x,true);}
    private ApiResult invoiceReport(RequestContext x)throws Exception{return detailedReport(x,false);}
    private ApiResult detailedReport(RequestContext x,boolean orders)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);java.time.ZonedDateTime from=java.time.ZonedDateTime.parse(required(x.body(),"from",80)),to=java.time.ZonedDateTime.parse(required(x.body(),"to",80));try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"VIEW_REPORTS");return ApiResult.ok(orders?LanReportDetailService.orders(c,from,to,s.locationId()):LanReportDetailService.invoices(c,from,to,s.locationId()));}}
    private ApiResult maintenancePartsList(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanMaintenancePartsService.list(c,x.body(),s.userId()));}catch(LanMaintenancePartsService.RuleViolation e){throw apiException(e);}}}
    private ApiResult maintenancePartSave(RequestContext x)throws Exception{return maintenancePartMutation(x,"maintenance.parts.save.v1",false);}
    private ApiResult maintenancePartDelete(RequestContext x)throws Exception{return maintenancePartMutation(x,"maintenance.parts.delete.v1",true);}
    private ApiResult maintenancePartMutation(RequestContext x,String operation,boolean delete)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this parts change."),hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result=delete?LanMaintenancePartsService.delete(c,x.body(),s.userId()):LanMaintenancePartsService.save(c,x.body(),s.userId());completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(LanMaintenancePartsService.RuleViolation e){c.rollback();throw apiException(e);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult machineState(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"MACHINE_MANAGEMENT","MAINTENANCE_MANAGEMENT");return ApiResult.ok(Map.of("state",LanMachineService.state(c,optional(x.body(),"search",300))));}}
    private ApiResult machineDetail(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"MACHINE_MANAGEMENT","MAINTENANCE_MANAGEMENT");return ApiResult.ok(Map.of("detail",LanMachineService.detail(c,requiredInt(x.body(),"machineId"))));}}
    private ApiResult machineMutation(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this machine change."),operation="maintenance.machine.update.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"MACHINE_MANAGEMENT");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}String action=required(x.body(),"action",30);Map<String,Object>result=new LinkedHashMap<>();switch(action){case "SAVE"->result.put("machineId",LanMachineService.save(c,GSON.fromJson(x.body().get("machine"),LanMachineService.Machine.class)));case "DELETE"->{LanMachineService.delete(c,requiredInt(x.body(),"machineId"));result.put("deleted",true);}case "LINK"->{LanMachineService.link(c,requiredInt(x.body(),"machineId"),requiredInt(x.body(),"partId"),optional(x.body(),"notes",2000));result.put("linked",true);}case "UNLINK"->{LanMachineService.unlink(c,requiredLong(x.body(),"linkId"));result.put("unlinked",true);}default->throw new ApiException(400,"VALIDATION_ERROR","The machine action is invalid.",false);}completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult maintenanceWorkflowState(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"MAINTENANCE_MANAGEMENT");return ApiResult.ok(Map.of("state",LanMaintenanceWorkflowService.state(c,optional(x.body(),"search",300),optional(x.body(),"filter",40))));}}
    private ApiResult maintenanceWorkflowDetail(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"MAINTENANCE_MANAGEMENT");return ApiResult.ok(Map.of("detail",LanMaintenanceWorkflowService.detail(c,required(x.body(),"type",20),requiredInt(x.body(),"id"))));}}
    private ApiResult maintenanceWorkflowMutation(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this maintenance change."),operation="maintenance.workflow.update.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"MAINTENANCE_MANAGEMENT");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}String action=required(x.body(),"action",30);Map<String,Object>result=new LinkedHashMap<>();switch(action){case "SAVE_LOG"->result.put("id",LanMaintenanceWorkflowService.saveLog(c,GSON.fromJson(x.body().get("log"),LanMaintenanceWorkflowService.Log.class),s.userId()));case "SAVE_TICKET"->result.put("id",LanMaintenanceWorkflowService.saveTicket(c,GSON.fromJson(x.body().get("ticket"),LanMaintenanceWorkflowService.Ticket.class),s.userId()));case "CLOSE_TICKET"->{LanMaintenanceWorkflowService.closeTicket(c,requiredInt(x.body(),"id"));result.put("closed",true);}default->throw new ApiException(400,"VALIDATION_ERROR","The maintenance action is invalid.",false);}completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult customOrderCatalog(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES","VIEW_ASSIGNED_CUSTOM_ORDERS","ORDERS_MANAGER_DASHBOARD",
                    "QUOTATIONS_ORDERS","CREATE_QUOTATION");
            String action=required(x.body(),"action",40).toUpperCase(java.util.Locale.ROOT);
            return ApiResult.ok(switch(action) {
                case "BOOTSTRAP" -> {
                    Map<String, Object> catalog = new LinkedHashMap<>();
                    catalog.put("items", ServerCustomOrderDataService.listActiveItems(c));
                    catalog.put("materials", ServerCustomOrderDataService.listActivePrintMaterials(c));
                    catalog.put("placements", ServerCustomOrderDataService.listActiveDesignPlacements(c));
                    catalog.put("initialCustomers", ServerCustomOrderDataService.searchCustomers(c, ""));
                    if (!d.remoteAdmin() && !d.studio()
                            && hasPermission(c,s.userId(),"CREATE_CUSTOM_ORDER")
                            && hasPermission(c,s.userId(),"RECORD_STOCK_EXPENSE")) {
                        catalog.put("expenseAccount", new LanApiClient.StoreExpenseAccount(
                                s.locationId(), StockLedgerService.expenseAccountName(c,s.locationId())));
                    }
                    yield Map.of("catalog", catalog);
                }
                case "QUICK_PICKS" -> {
                    requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER");
                    yield Map.of("quickPicks",CustomOrderQuickPicks.options(c));
                }
                case "ITEMS" -> Map.of("items",ServerCustomOrderDataService.listActiveItems(c));
                case "VARIANTS" -> Map.of("variants",ServerCustomOrderDataService.listActiveVariants(c,requiredLong(x.body(),"customItemId")));
                case "PRINT_MATERIALS" -> Map.of("materials",ServerCustomOrderDataService.listActivePrintMaterials(c));
                case "PRINT_PRESETS" -> Map.of("presets",ServerCustomOrderDataService.listActivePrintSizePresets(c,requiredLong(x.body(),"printMaterialId")));
                case "PLACEMENTS" -> Map.of("placements",ServerCustomOrderDataService.listActiveDesignPlacements(c));
                case "CUSTOMERS" -> Map.of("customers",ServerCustomOrderDataService.searchCustomers(c,optional(x.body(),"search",300)));
                case "CUSTOMER_PHONE" -> OverseasOrderService.customerPhone(c,optional(x.body(),"phone",100),true);
                case "EMPLOYEES" -> Map.of("employees",ServerCustomOrderDataService.listActiveEmployees(c,s.locationId()));
                case "LOOKUP" -> {Map<String,Object>r=new LinkedHashMap<>();r.put("match",ServerCustomOrderDataService.lookupCustomItem(c,optional(x.body(),"search",300)));yield r;}
                case "SEARCH_ITEMS" -> Map.of("items",ServerCustomOrderDataService.searchCustomItems(c,optional(x.body(),"search",300)));
                default -> throw new ApiException(400,"VALIDATION_ERROR","The custom-order catalog action is invalid.",false);
            });
        }
    }
    private static long requireCustomProductionOrder(Connection c,long id,int location)throws Exception {
        try(var p=c.prepareStatement("SELECT order_type FROM custom_orders WHERE custom_order_id=? AND location_id=?")) {
            p.setLong(1,id);p.setInt(2,location);try(var r=p.executeQuery()){if(!r.next()||!"CUSTOM".equals(r.getString(1)))throw new ApiException(409,"ORDER_TYPE_MISMATCH","Open this order from Overseas Orders.",false);}
        }return id;
    }
    private ApiResult overseasOrders(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());bindServerIdentity(c,d,s,u);
                if((d.remoteAdmin()||d.studio())&&Set.of("PAYMENT","COLLECT","REFUND","CANCEL").contains(optional(x.body(),"action",30)))throw new SecurityException("Payments and collection require an enrolled store register.");
                if(!Set.of("LIST","DETAIL","IMAGE","CUSTOMERS","CUSTOMER_PHONE","SELLERS").contains(optional(x.body(),"action",30)))DeviceContextService.requireOrdersAllowed(c);
                var actor=new OverseasOrderService.Actor(s.userId(),displayName(u),s.locationId(),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()),OverseasOrderService.permissions(c,s.userId()),false);
                JsonObject result=OverseasOrderService.execute(c,actor,x.body());c.commit();return ApiResult.ok(result);
            }catch(IllegalArgumentException e){c.rollback();throw new ApiException(409,"OVERSEAS_ORDER_REJECTED",e.getMessage(),false);}
            catch(SecurityException e){c.rollback();throw new ApiException(403,"ACCESS_DENIED",e.getMessage(),false);}
            catch(SQLException e){c.rollback();throw new ApiException(409,"OVERSEAS_ORDER_REJECTED",OverseasOrderService.rejectionMessage(e),false);}
            catch(Exception e){c.rollback();throw e;}finally{ServerRequestIdentity.clear();c.setAutoCommit(true);}
        }
    }
    private ApiResult createCustomOrder(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required to create a custom order."),operation="custom-orders.create.v1",hash=overrideRequestHash(x.body(),s);
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER");
            boolean storeExpense = x.body().has("expenseStoreId");
            if (storeExpense) requireCustomOrderExpense(c,d,s,x.body());
            Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
            var override = openDraftOverride(c,d,s,x.body(),"CUSTOM_ORDER");
            bindOverride(override);
            AuthenticatedUser user=loadUser(c,s.userId(),s.locationId());bindServerIdentity(c,d,s,user);ServerCustomOrderDataService.OrderSaveRequest supplied=GSON.fromJson(x.body(),ServerCustomOrderDataService.OrderSaveRequest.class);
            if(supplied==null)throw new ApiException(400,"VALIDATION_ERROR","Enter a custom order.",false);
            boolean oneTimeCustomer = x.body().has("oneTimeCustomer")
                    && x.body().get("oneTimeCustomer").isJsonPrimitive()
                    && x.body().getAsJsonPrimitive("oneTimeCustomer").isBoolean()
                    && x.body().get("oneTimeCustomer").getAsBoolean();
            var expenseAuthorization = storeExpense ? authorizeCustomOrderExpense(x.body()) : null;
            if (storeExpense && (oneTimeCustomer || supplied.selectedCustomer() != null || supplied.authorization() != null
                    || !"FINAL".equals(supplied.pricingState()) || supplied.amountPaid() == null
                    || supplied.amountPaid().signum() != 0 || !CustomOrderStoreExpense.METHOD.equals(supplied.paymentMethod()))) {
                throw new ApiException(400,"VALIDATION_ERROR","Store expense orders require a final price and zero upfront payment.",false);
            }
            if (!storeExpense && CustomOrderStoreExpense.METHOD.equals(supplied.paymentMethod())) {
                throw new ApiException(400,"VALIDATION_ERROR","Select and authorize the expense account for this store.",false);
            }
            boolean pending="PENDING".equals(supplied.pricingState());
            LanSalesService.Approval deferApproval=pending?approvePricingDeferral(c,d,s,user,supplied.pricingDeferReason(),supplied.pricingDeferApprovalToken()):null;
            String number=ServerCustomOrderDataService.saveCustomOrder(c,
                    trustedCustomOrderRequest(c,d,s,user,supplied,oneTimeCustomer,expenseAuthorization),oneTimeCustomer,
                    message -> approveCustomOrderCredit(c,d,s,x.body(),message),expenseAuthorization);
            if(pending) {
                int approver=deferApproval==null?s.userId():deferApproval.approverUserId();String approverName=deferApproval==null?displayName(user):deferApproval.approverName();
                try(var p=c.prepareStatement("UPDATE custom_orders SET pricing_state='PENDING',pricing_defer_reason=?,pricing_defer_by_user_id=?,pricing_defer_by_name=?,pricing_apply_customer_discount=? WHERE order_number=? AND location_id=? RETURNING custom_order_id")) {
                    p.setString(1,supplied.pricingDeferReason());p.setInt(2,approver);p.setString(3,approverName);p.setBoolean(4,supplied.applyCustomerDiscount());p.setString(5,number);p.setInt(6,s.locationId());try(var r=p.executeQuery()){r.next();CustomOrderPricingService.audit(c,r.getLong(1),"DEFER_PRICING","pricing_state","FINAL","PENDING",supplied.pricingDeferReason()+"; approved by: "+approverName,s.userId(),displayName(user),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()));}
                }
            }
            if (override != null) {
                try (var order = c.prepareStatement("SELECT custom_order_id FROM custom_orders WHERE location_id=? AND order_number=?")) {
                    order.setInt(1, s.locationId());
                    order.setString(2, number);
                    try (var rows = order.executeQuery()) {
                        if (!rows.next()) throw new SQLException("Could not locate the saved custom order.");
                        RemoteOverrideCodes.bindSavedOrder(c,override.register(),override.grant(),rows.getLong(1));
                    }
                }
            }
            Map<String,Object>result=Map.of("orderNumber",number);completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(ApiException e){c.rollback();throw e;}catch(SQLException e){c.rollback();throw customOrderSqlException(e);}catch(Exception e){c.rollback();throw e;}finally{ServerRequestIdentity.clear();c.setAutoCommit(true);}}}
    private void requireCustomOrderExpense(
            Connection c, DevicePrincipal device, SessionPrincipal session, JsonObject body) throws Exception {
        requireAnyPermission(c,session.userId(),"RECORD_STOCK_EXPENSE");
        if (device.remoteAdmin() || device.studio() || requiredInt(body,"expenseStoreId") != session.locationId()) {
            throw new ApiException(403,"ACCESS_DENIED","Select the expense account from an enrolled register at this store.",false);
        }
    }

    private CustomOrderStoreExpense.Authorization authorizeCustomOrderExpense(JsonObject body) throws Exception {
        if (!body.has("expenseAuthorization") || !body.get("expenseAuthorization").isJsonObject()) {
            throw new ApiException(400,"VALIDATION_ERROR","Sign the store expense before saving.",false);
        }
        JsonObject authorization = body.getAsJsonObject("expenseAuthorization");
        String representative = required(authorization,"representativeName",200);
        try {
            byte[] signature = StockLedgerService.validateSignature(required(authorization,"signaturePngBase64",400000));
            return new CustomOrderStoreExpense.Authorization(representative,signature);
        } catch (LanInventoryService.RuleViolation ex) {
            throw apiException(ex);
        } catch (java.io.IOException ex) {
            throw new ApiException(400,"VALIDATION_ERROR","Invalid signature image.",false);
        }
    }

    private LanSalesService.Approval approveCustomOrderCredit(Connection c, DevicePrincipal d,
            SessionPrincipal s, JsonObject body, String message) throws Exception {
        String token = optional(body, "creditApprovalToken", 512);
        if (token == null || token.isBlank()) {
            throw new ApiException(409, "CUSTOM_ORDER_CREDIT_APPROVAL_REQUIRED", message, false);
        }
        return consumeApproval(c, d, s, token, "SET_CREDIT_LIMIT", CustomOrderCredit.APPROVAL_ACTION,
                required(body, "creditApprovalReason", 2000));
    }

    private boolean isCustomerCreditUnavailable(SQLException failure) {
        return "55000".equals(failure.getSQLState()) && failure.getMessage() != null
                && failure.getMessage().startsWith("Customer credit is temporarily unavailable");
    }

    private ApiException customOrderSqlException(SQLException failure) {
        if(failure instanceof ItemCustomerAccess.Denied) return new ApiException(409,"CUSTOM_ORDER_REJECTED",failure.getMessage(),false);
        if (failure instanceof CustomerCreditHold.Rejected hold) return creditHoldRejection(hold);
        if (failure instanceof CustomOrderInventoryService.InsufficientStock)
            return new ApiException(409,"CUSTOM_ORDER_REJECTED",failure.getMessage(),false);
        if (failure instanceof CustomOrderCredit.DepositRequired deposit)
            return new ApiException(409,"CUSTOM_ORDER_DEPOSIT_REQUIRED",deposit.getMessage(),false);
        if (failure instanceof CustomOrderQuickPicks.Unavailable) {
            return new ApiException(409,"CUSTOM_ORDER_QUICK_PICK_CHANGED",failure.getMessage(),false);
        }
        if ("SS001".equals(failure.getSQLState())) {
            return new ApiException(409,"CUSTOM_ORDER_QUICK_PICK_STOCK",failure.getMessage(),false);
        }
        if (isCustomerCreditUnavailable(failure)) return new ApiException(409, "CUSTOM_ORDER_REJECTED", failure.getMessage(), false);
        if(CustomerPhoneOwnership.isConflict(failure))return new ApiException(409,"CUSTOMER_PHONE_IN_USE",CustomerPhoneOwnership.MESSAGE,false);
        String message=failure.getMessage()==null?"":failure.getMessage().trim();
        if(message.startsWith("This device is not assigned to an active cash drawer")
                ||message.startsWith("No active draw session is open for")) {
            return new ApiException(409,"CUSTOM_ORDER_CASH_DRAWER_REQUIRED",message,false);
        }
        if ("Charge exceeds the customer's credit limit.".equals(message)) {
            return new ApiException(409, "CUSTOM_ORDER_REJECTED", message, false);
        }
        if(message.startsWith("This device is not allowed to create orders")
                ||message.startsWith("No active device record found for this workstation")) {
            return new ApiException(409,"CUSTOM_ORDER_DEVICE_NOT_ALLOWED",message,false);
        }
        return new ApiException(409,"CUSTOM_ORDER_REJECTED","The custom order could not be created. Review the order and try again.",false);
    }
    private ServerCustomOrderDataService.OrderSaveRequest trustedCustomOrderRequest(
            Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser user,
            ServerCustomOrderDataService.OrderSaveRequest request,boolean oneTimeCustomer,
            CustomOrderStoreExpense.Authorization expenseAuthorization)throws Exception {
        boolean storeExpense = expenseAuthorization != null;
        if (oneTimeCustomer && !"ADMIN".equalsIgnoreCase(user.role())) {
            throw new ApiException(403,"ADMIN_REQUIRED","Only an administrator can create an order with a one-time customer name.",false);
        }
        if(request==null||request.lines()==null||request.lines().isEmpty())
            throw new ApiException(400,"VALIDATION_ERROR","Add at least one item to the custom order.",false);

        boolean pending="PENDING".equals(request.pricingState());
        if(request.pricingState()!=null&&!List.of("PENDING","FINAL").contains(request.pricingState()))throw new ApiException(400,"VALIDATION_ERROR","Invalid pricing state.",false);
        boolean roundToNearestTwenty=true;
        try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE(round_custom_orders_to_nearest_twenty,TRUE) FROM company_customization WHERE location_id=?")){
            ps.setInt(1,s.locationId());try(ResultSet rs=ps.executeQuery()){if(rs.next())roundToNearestTwenty=rs.getBoolean(1);}
        }
        ServerCustomOrderDataService.CustomerOption customer;
        if (storeExpense) {
            customer = new ServerCustomOrderDataService.CustomerOption(null,
                    StockLedgerService.expenseAccountName(c,s.locationId()),"","","");
        } else if (oneTimeCustomer) {
            String name = request.customerName() == null ? "" : request.customerName().strip();
            if (name.isBlank() || name.length() > 200)
                throw new ApiException(400,"VALIDATION_ERROR","Enter a one-time customer name of up to 200 characters.",false);
            if (request.selectedCustomer() != null || (request.customerPhone() != null && !request.customerPhone().isBlank())
                    || request.authorization() != null)
                throw new ApiException(400,"VALIDATION_ERROR","Enter only the name for a one-time customer.",false);
            customer = new ServerCustomOrderDataService.CustomerOption(null,name,"","","");
        } else {
            customer = trustedCustomOrderCustomer(c,request.selectedCustomer(),request.customerName(),request.customerPhone());
        }
        BigDecimal customerRate=request.applyCustomerDiscount()&&customer.customOrderDiscountEnabled()?customer.customOrderDiscountPercent():BigDecimal.ZERO;
        var prepared = prepareCustomOrderLines(c,d,s,user,request.lines(),pending,customerRate);
        var lines = prepared.lines();
        BigDecimal total = prepared.total();
        BigDecimal customerDiscountAmount = prepared.customerDiscountAmount();

        total=utils.CurrencyFormatter.customOrderTotal(total,roundToNearestTwenty);
        if (storeExpense && (request.total() == null || total.compareTo(request.total()) != 0)) {
            throw new ApiException(409,"VALIDATION_ERROR","The store expense total changed. Reload the order pricing and sign again.",false);
        }
        BigDecimal paid=utils.CurrencyFormatter.normalize(request.amountPaid());
        if(paid.signum()<0||(!pending&&paid.compareTo(total)>0))
            throw new ApiException(400,"VALIDATION_ERROR","The upfront payment must be between zero and the order total.",false);
        BigDecimal balance=pending||storeExpense?BigDecimal.ZERO:utils.CurrencyFormatter.normalize(total.subtract(paid));
        boolean accountCharge="ACCOUNT".equalsIgnoreCase(request.paymentMethod());
        if(accountCharge&&(pending||paid.signum()>0))throw new ApiException(400,"VALIDATION_ERROR","Account charges require a final price and zero upfront payment.",false);
        boolean creditOnHold = customer.customerId() != null && CustomerCreditHold.isOnHold(c, customer.customerId());
        if (creditOnHold && accountCharge) throw new CustomerCreditHold.Rejected();
        BigDecimal requiredDeposit=pending||storeExpense||accountCharge||(!creditOnHold&&customer.customOrderDepositExempt())
                ?BigDecimal.ZERO:CustomOrderCredit.requiredDeposit(c,s.locationId(),total);
        if (creditOnHold) CustomOrderCredit.requireDepositOnHold(paid,requiredDeposit);
        boolean depositOverride=paid.compareTo(requiredDeposit)<0;
        Integer depositBy=depositOverride?s.userId():null;
        String depositName=depositOverride?displayName(user):null;
        if(depositOverride) {
            String reason=request.depositOverrideReason()==null?"":request.depositOverrideReason().trim();
            if(reason.isBlank())throw new ApiException(400,"VALIDATION_ERROR","A deposit override reason is required.",false);
            if(!hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_DEPOSIT_OVERRIDE","CUSTOM_ORDER_OVERRIDES")) {
                LanSalesService.Approval approval=consumeApproval(c,d,s,request.depositApprovalToken(),
                        "CUSTOM_ORDER_DEPOSIT_OVERRIDE","Custom Order Deposit Override",reason);
                depositBy=approval.approverUserId();depositName=approval.approverName();
            }
        }
        String method=accountCharge?"ACCOUNT":paid.signum()==0?null:(request.paymentMethod()==null?"":request.paymentMethod().trim().toUpperCase(java.util.Locale.ROOT));
        if(method!=null&&!List.of("CASH","CARD","CHEQUE","MMG","ACCOUNT").contains(method))
            throw new ApiException(400,"VALIDATION_ERROR","The upfront payment method is invalid.",false);
        if(method!=null&&!"CASH".equals(method)&&!"ACCOUNT".equals(method)&&(request.paymentReference()==null||request.paymentReference().isBlank()))throw new ApiException(400,"VALIDATION_ERROR","A payment reference is required for this payment method.",false);
        String status=storeExpense?"PAID":pending?"PRICE_PENDING":paid.signum()==0?"UNPAID":balance.signum()==0?"PAID":"PARTIAL";
        if (storeExpense) method = CustomOrderStoreExpense.METHOD;
        String reference = storeExpense ? expenseAuthorization.representative() : request.paymentReference();
        return new ServerCustomOrderDataService.OrderSaveRequest(customer,customer.name(),customer.phone(),request.dueDate(),
                total,paid,balance,method,reference,status,s.userId(),displayName(user),s.locationId(),
                user.locationName(),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()),requiredDeposit,
                depositOverride?request.depositOverrideReason():null,depositBy,depositName,request.orderNotes(),lines,null,request.authorization(),request.applyCustomerDiscount(),pending?BigDecimal.ZERO:customerRate,pending?BigDecimal.ZERO:utils.CurrencyFormatter.normalize(customerDiscountAmount),pending?"PENDING":"FINAL",request.pricingDeferReason(),null);
    }
    private record PreparedCustomOrderLines(List<ServerCustomOrderDataService.OrderLineRequest> lines,
            BigDecimal total, BigDecimal customerDiscountAmount) {}

    private PreparedCustomOrderLines prepareCustomOrderLines(Connection c, DevicePrincipal d, SessionPrincipal s,
            AuthenticatedUser user, List<ServerCustomOrderDataService.OrderLineRequest> submittedLines,
            boolean pending, BigDecimal customerRate) throws Exception {
        BigDecimal total=BigDecimal.ZERO,customerDiscountAmount=BigDecimal.ZERO;
        List<ServerCustomOrderDataService.OrderLineRequest> lines=new ArrayList<>();
        Map<String,LanSalesService.Approval> approvals=new LinkedHashMap<>();
        for(ServerCustomOrderDataService.OrderLineRequest submitted:submittedLines) {
            ServerCustomOrderDataService.OrderLineRequest line;
            try {
                line=CustomOrderQuickPicks.validate(c,CustomOrderInventoryService.validate(c,submitted,pending));
            } catch (IllegalArgumentException validation) {
                throw new ApiException(400,"VALIDATION_ERROR",validation.getMessage(),false);
            }
            if(line==null||(!pending&&line.unitPrice()==null)||(line.unitPrice()!=null&&line.unitPrice().signum()<0))
                throw new ApiException(400,"VALIDATION_ERROR","Every custom-order line must have a valid non-negative total.",false);
            try { CustomerSuppliedItem.validate(line,pending); } catch (IllegalArgumentException e) { throw new ApiException(400,"VALIDATION_ERROR",e.getMessage(),false); }
            if (line.customItemId()==null && line.customerItem()==null && line.inventoryProductId()==null && line.quickPick()==null) {
                requireAnyPermission(c,s.userId(),"MANUAL_CUSTOM_ORDER_ENTRY");
                if (line.itemName()==null || line.itemName().isBlank() || line.itemName().length()>200 || line.customVariantId()!=null || !"FIXED".equals(line.pricingType()) || (!pending&&line.baseItemPrice()==null) || (line.baseItemPrice()!=null&&line.baseItemPrice().signum()<0))
                    throw new ApiException(400,"VALIDATION_ERROR","Enter a valid manual item name and non-negative fixed price.",false);
            }
            if (line.printAddons()!=null) for (var addon:line.printAddons()) {
                if (addon==null) throw new ApiException(400,"VALIDATION_ERROR","Invalid print add-on.",false);
                if (addon.printMaterialId()==null) {
                    requireAnyPermission(c,s.userId(),"MANUAL_CUSTOM_ORDER_ENTRY");
                    if (addon.materialName()==null || addon.materialName().isBlank() || addon.materialName().length()>200 || addon.printSizePresetId()!=null || !"FIXED_PRESET".equals(addon.pricingMode()) || addon.printLineCount()!=1 || addon.printCharge()==null || addon.printCharge().signum()<0)
                        throw new ApiException(400,"VALIDATION_ERROR","Enter a valid manual add-on name and non-negative fixed price.",false);
                }
            }
            boolean discounted=!pending&&line.lineDiscountPercent()!=null&&line.lineDiscountPercent().signum()>0;
            Integer discountBy=discounted?s.userId():null;
            String discountName=discounted?displayName(user):null;
            if(discounted&&!hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_DISCOUNT","CUSTOM_ORDER_OVERRIDES")) {
                String reason=line.lineDiscountReason()==null?"":line.lineDiscountReason().trim();
                if(reason.isBlank())throw new ApiException(400,"VALIDATION_ERROR","A line discount reason is required.",false);
                String token=line.lineDiscountApprovalToken();
                String cacheKey="DISCOUNT|"+token+"|"+reason;
                LanSalesService.Approval approval=approvals.get(cacheKey);
                if(approval==null){approval=consumeApproval(c,d,s,token,"CUSTOM_ORDER_LINE_DISCOUNT","Custom Order Line Discount Override",reason);approvals.put(cacheKey,approval);}
                discountBy=approval.approverUserId();discountName=approval.approverName();
            }

            boolean overridden=!pending&&(line.priceOverridePrice()!=null||(line.priceOverrideReason()!=null&&!line.priceOverrideReason().isBlank()));
            Integer priceBy=overridden?s.userId():null;
            String priceName=overridden?displayName(user):null;
            if(overridden&&!hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_PRICE_OVERRIDE","CUSTOM_ORDER_OVERRIDES")) {
                String reason=line.priceOverrideReason()==null?"":line.priceOverrideReason().trim();
                if(reason.isBlank())throw new ApiException(400,"VALIDATION_ERROR","A price override reason is required.",false);
                String token=line.priceOverrideApprovalToken();
                String cacheKey="PRICE|"+token+"|"+reason;
                LanSalesService.Approval approval=approvals.get(cacheKey);
                if(approval==null){approval=consumeApproval(c,d,s,token,"CUSTOM_ORDER_PRICE_OVERRIDE","Custom Order Price Override",reason);approvals.put(cacheKey,approval);}
                priceBy=approval.approverUserId();priceName=approval.approverName();
            }
            BigDecimal originalTotal=utils.CurrencyFormatter.normalize(line.originalLineTotal()==null?(line.unitPrice()==null?BigDecimal.ZERO:line.unitPrice()):line.originalLineTotal());
            BigDecimal manualRate=line.lineDiscountPercent()==null?BigDecimal.ZERO:line.lineDiscountPercent();
            BigDecimal effectiveRate=pending?BigDecimal.ZERO:manualRate.max(customerRate==null?BigDecimal.ZERO:customerRate);
            BigDecimal effectiveReduction=utils.CurrencyFormatter.normalize(originalTotal.multiply(effectiveRate).divide(BigDecimal.valueOf(100),2,java.math.RoundingMode.HALF_UP));
            BigDecimal normalizedUnitPrice=utils.CurrencyFormatter.normalize(originalTotal.subtract(effectiveReduction).max(BigDecimal.ZERO));
            customerDiscountAmount=customerDiscountAmount.add(effectiveReduction.subtract(line.lineDiscountAmount()==null?BigDecimal.ZERO:line.lineDiscountAmount()).max(BigDecimal.ZERO));
            BigDecimal chargedUnitPrice=normalizedUnitPrice;
            if(pending)chargedUnitPrice=BigDecimal.ZERO;
            total=total.add(chargedUnitPrice);
            lines.add(new ServerCustomOrderDataService.OrderLineRequest(
                    line.customItemId(),line.customVariantId(),line.customerItem()==null?line.itemName():line.customerItem().name(),line.variantName(),line.pricingType(),
                    chargedUnitPrice,line.customerItem()==null?line.customizationDetails():line.customerItem().details(),line.orderInstructions(),line.widthValue(),line.lengthValue(),
                    line.dimensionUnit(),line.areaValue(),line.areaUnit(),line.areaPrice(),line.baseItemPrice(),
                    line.printMaterialId(),line.printMaterialName(),line.printSizePresetId(),line.printSizeName(),
                    line.printCharge(),line.printLineCount(),originalTotal,effectiveRate,
                    effectiveReduction,discountBy,discountName,customerRate!=null&&customerRate.compareTo(manualRate)>0?"Automatic customer discount":line.lineDiscountReason(),line.minimumDepositPercent(),
                    line.originalBasePrice(),line.priceOverridePrice(),line.priceOverrideReason(),priceBy,priceName,
                    line.printAddons()==null?List.of():line.printAddons(),null,null,line.customerItem()==null?line.itemSize():line.customerItem().size(),line.customerItem()==null?line.itemColor():line.customerItem().color(),line.customerItem(),line.inventoryProductId(),line.quickPick()));
        }

        return new PreparedCustomOrderLines(lines,total,customerDiscountAmount);
    }

    private ServerCustomOrderDataService.CustomerOption trustedCustomOrderCustomer(Connection c,ServerCustomOrderDataService.CustomerOption selected,String name,String phone)throws Exception {
        String cleanPhone=phone==null?"":phone.trim();
        if(cleanPhone.isBlank())throw new ApiException(400,"VALIDATION_ERROR","Customer phone number is required.",false);
        if(selected==null||selected.customerId()==null){
            String clean=name==null?"":name.trim();
            if(clean.isBlank())throw new ApiException(400,"VALIDATION_ERROR","Customer name is required.",false);
            String email=selected==null||selected.email()==null?"":selected.email().strip();
            if(!email.isEmpty()&&(email.length()>254||!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")))
                throw new ApiException(400,"VALIDATION_ERROR","Check the new customer's email address.",false);
            return new ServerCustomOrderDataService.CustomerOption(null,clean,cleanPhone,"",email);
        }
        try(PreparedStatement ps=c.prepareStatement("SELECT customer_id,name,COALESCE(account_number,''),COALESCE(email,''),COALESCE(require_charge_authorization,FALSE),COALESCE(custom_order_discount_enabled,FALSE),COALESCE(custom_order_discount_percent,0),custom_order_deposit_exempt FROM customer_accounts WHERE customer_id=? AND is_active=TRUE AND internal_expense_location_id IS NULL")){ps.setInt(1,selected.customerId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new ApiException(404,"CUSTOMER_NOT_FOUND","The selected customer account is not active.",false);return new ServerCustomOrderDataService.CustomerOption(rs.getInt(1),rs.getString(2),cleanPhone,rs.getString(3),rs.getString(4),rs.getBoolean(5),rs.getBoolean(6),rs.getBigDecimal(7),rs.getBoolean(8));}}
    }

    private String loadDeviceDisplayName(Connection c,UUID deviceId)throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE(NULLIF(device_name,''),NULLIF(hostname,''),device_id::text) FROM devices WHERE device_id=?")){ps.setObject(1,deviceId);try(ResultSet rs=ps.executeQuery()){return rs.next()?rs.getString(1):deviceId.toString();}}
    }
    private ApiResult customOrderDashboard(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"ORDERS_MANAGER_DASHBOARD","MANAGE_CUSTOM_ORDERS");if("DELIVERED".equals(optional(x.body(),"view",30)))return ApiResult.ok(Map.of("delivered",LanOrdersDashboardService.delivered(c,s.locationId(),"ALL".equals(optional(x.body(),"range",30)))));AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());var zone=java.time.ZoneId.of(u.locationTimezone());
            if ("MANAGEMENT".equals(optional(x.body(),"view",30))) {
                return ApiResult.ok(Map.of("report",OrdersManagementReport.load(c,s.locationId(),zone,
                        date(x.body(),"start"),date(x.body(),"end"))));
            }
            return ApiResult.ok(Map.of("dashboard",LanOrdersDashboardService.load(c,s.locationId(),zone)));
        }
    }
    private ApiResult assignCustomOrder(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this order assignment."),operation="custom-orders.assign.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");if(x.body().has("productionStatus"))requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_PRODUCTION_STEPS","CUSTOM_ORDER_OVERRIDES");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());Integer employee=x.body().has("employeeId")&&!x.body().get("employeeId").isJsonNull()?x.body().get("employeeId").getAsInt():null;LanOrdersDashboardService.assign(c,requireCustomProductionOrder(c,requiredLong(x.body(),"orderId"),s.locationId()),employee,required(x.body(),"status",30),s.userId(),displayName(u),d.deviceId(),loadDeviceDisplayName(c,d.deviceId()),s.locationId());if(x.body().has("productionStatus")){long id=requiredLong(x.body(),"orderId");String stage=required(x.body(),"productionStatus",40);if(!services.CustomOrderProductionStages.CODES.contains(stage))throw new ApiException(400,"VALIDATION_ERROR","Choose a valid production stage.",false);List<Long> ids=LanCustomOrderWorkflowService.productionLines(c,id,s.locationId()).stream().map(LanCustomOrderWorkflowService.ProductionLine::lineId).toList();LanCustomOrderWorkflowService.production(c,id,ids,stage,"Whole order updated from Orders dashboard",s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()));}Map<String,Object>result=Map.of("saved",true);completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult customOrderSlip(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String number=required(x.body(),"orderNumber",100);try(Connection c=DB.getConnection()){try{return ApiResult.ok(Map.of("slip",LanDocumentDataService.customOrderSlip(c,number,s.userId(),s.locationId())));}catch(LanDocumentDataService.RuleViolation e){throw apiException(e);}}}

    private ApiResult manualTimeClockEmployees(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            requireAnyPermission(c,s.userId(),"TIME_CLOCK_MANAGEMENT");
            return ApiResult.ok(Map.of("employees",ManualTimeClockService.employees(c,s.locationId())));
        }
    }
    private ApiResult createManualTimeClock(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required for manual hours.");
        String hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                requireAnyPermission(c,s.userId(),"TIME_CLOCK_MANAGEMENT");
                Map<String,Object> previous=loadIdempotentResult(c,d.deviceId(),key,"time-clock.manual.create.v1",hash);
                if(previous!=null) { c.commit(); return ApiResult.ok(previous); }
                AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());
                int employeeId=requiredInt(x.body(),"employeeId");
                TimeClockAutoCloseService.Correction entry=GSON.fromJson(x.body().get("entry"),TimeClockAutoCloseService.Correction.class);
                long clockId=ManualTimeClockService.create(c,employeeId,s.locationId(),entry);
                auditSecurity(c,"TIME_CLOCK_MANUAL_CREATED",d.deviceId(),s.userId(),
                        GSON.toJson(Map.of("clockId",clockId,"employeeId",employeeId,"locationId",s.locationId(),
                                "manager",displayName(u),"entry",entry)));
                SyncOutboxService.recordEvent(c,"TIME_CLOCK_MANUAL_CREATED",Map.of("clock_id",clockId,"user_id",employeeId,"location_id",s.locationId()));
                Map<String,Object> result=Map.of("clockId",clockId);
                completeIdempotency(c,d.deviceId(),key,result);
                c.commit();
                return ApiResult.ok(result);
            } catch(SQLException e) {
                c.rollback(); throw new ApiException(409,"TIME_CLOCK_CHANGE_REJECTED",safeTimeClockChangeMessage(e),false);
            } catch(Exception e) { c.rollback(); throw e; }
            finally { c.setAutoCommit(true); }
        }
    }
    private ApiResult timeClockAutoCloseSettings(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"COMPANY_PREFERENCES");return ApiResult.ok(Map.of("settings",TimeClockAutoCloseService.loadSettings(c)));}}
    private ApiResult timeClockAutoCloseReviews(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"TIME_CLOCK_MANAGEMENT");return ApiResult.ok(Map.of("reviews",TimeClockAutoCloseService.loadPendingReviews(c)));}}
    private ApiResult timeClockAutoCloseNotice(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){TimeClockAutoCloseService.EmployeeAutoCloseNotice notice=TimeClockAutoCloseService.latestPendingNotice(c,s.userId());Map<String,Object>result=new LinkedHashMap<>();result.put("notice",notice);return ApiResult.ok(result);}}
    private ApiResult saveTimeClockAutoCloseSettings(RequestContext x)throws Exception{return timeClockAutoCloseMutation(x,"time-clock.auto-close.settings.v1",(c,s,u)->{requireAnyPermission(c,s.userId(),"COMPANY_PREFERENCES");TimeClockAutoCloseService.AutoCloseSettings settings=GSON.fromJson(x.body().get("settings"),TimeClockAutoCloseService.AutoCloseSettings.class);if(settings==null)throw new ApiException(400,"VALIDATION_ERROR","Automatic clock-out settings are required.",false);TimeClockAutoCloseService.saveSettings(c,settings,s.userId(),displayName(u));return Map.of("saved",true);});}
    private ApiResult confirmTimeClockAutoClose(RequestContext x)throws Exception{return timeClockAutoCloseMutation(x,"time-clock.auto-close.confirm.v1",(c,s,u)->{requireAnyPermission(c,s.userId(),"TIME_CLOCK_MANAGEMENT");TimeClockAutoCloseService.confirm(c,requiredLong(x.body(),"clockId"),optional(x.body(),"reason",2000),s.userId(),displayName(u));return Map.of("confirmed",true);});}
    private ApiResult correctTimeClockAutoClose(RequestContext x)throws Exception{return timeClockAutoCloseMutation(x,"time-clock.auto-close.correct.v1",(c,s,u)->{requireAnyPermission(c,s.userId(),"TIME_CLOCK_MANAGEMENT");long clockId=requiredLong(x.body(),"clockId");java.time.ZoneId zone;try{zone=java.time.ZoneId.of(required(x.body(),"zoneId",100));}catch(Exception e){throw new ApiException(400,"VALIDATION_ERROR","The location timezone is invalid.",false);}TimeClockAutoCloseService.Correction correction=GSON.fromJson(x.body().get("correction"),TimeClockAutoCloseService.Correction.class);if(correction==null)throw new ApiException(400,"VALIDATION_ERROR","Clock correction details are required.",false);TimeClockAutoCloseService.correct(c,clockId,zone,correction,s.userId(),displayName(u));return Map.of("corrected",true);});}
    private ApiResult correctTimeClockSession(RequestContext x)throws Exception{return timeClockAutoCloseMutation(x,"time-clock.correct.v1",(c,s,u)->{requireAnyPermission(c,s.userId(),"TIME_CLOCK_MANAGEMENT");long clockId=requiredLong(x.body(),"clockId");TimeClockAutoCloseService.Correction correction=GSON.fromJson(x.body().get("correction"),TimeClockAutoCloseService.Correction.class);if(correction==null)throw new ApiException(400,"VALIDATION_ERROR","Clock correction details are required.",false);TimeClockAutoCloseService.correctSession(c,clockId,correction,s.userId(),displayName(u));return Map.of("corrected",true);});}
    private ApiResult timeClockAutoCloseMutation(RequestContext x,String operation,TimeClockAutoCloseMutation action)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this time-clock change."),hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());Map<String,Object>result=action.run(c,s,u);completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(SQLException e){c.rollback();throw new ApiException(409,"TIME_CLOCK_CHANGE_REJECTED",safeTimeClockChangeMessage(e),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private static String safeTimeClockChangeMessage(SQLException error){
        String message=error.getMessage();
        // Validation and stale-review errors raised deliberately by the time-clock
        // service have no SQLSTATE. JDBC/database failures do, and must remain hidden.
        return error.getSQLState()==null&&message!=null&&!message.isBlank()&&message.length()<=500
                ?message:"The time-clock change could not be completed.";
    }

    private ApiResult setDailyHalfDay(RequestContext x)throws Exception {
        return timeClockAutoCloseMutation(x,"time-clock.half-day.v1",(c,s,u)->{
            boolean manager=x.body().has("manager")&&x.body().get("manager").getAsBoolean();
            if(manager) requireAnyPermission(c,s.userId(),"PAYROLL_DASHBOARD");
            int employee=manager?Math.toIntExact(requiredLong(x.body(),"employeeId")):s.userId();
            if(!x.body().has("halfDay") || !x.body().get("halfDay").isJsonPrimitive()
                    || !x.body().getAsJsonPrimitive("halfDay").isBoolean())
                throw new ApiException(400,"VALIDATION_ERROR","Half-day selection is required.",false);
            bindTimeClock(s,u);
            try {
                DailyPayDayService.set(c,employee,date(x.body(),"workDate"),x.body().get("halfDay").getAsBoolean(),s.userId(),s.locationId(),manager);
                return Map.of("saved",true);
            } finally { ServerTimeClockManager.clearRequest(); }
        });
    }

    private ApiResult timeClockDashboard(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());bindTimeClock(s,u);try{return ApiResult.ok(Map.of("dashboard",ServerTimeClockManager.loadDashboard(c,false)));}finally{ServerTimeClockManager.clearRequest();}}}
    private ApiResult timeClockPunchState(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());bindTimeClock(s,u);try{return ApiResult.ok(Map.of("requiresOverride",ServerTimeClockManager.requiresMultipleSessionOverride(c),"requesterCanOverride",ServerTimeClockManager.currentUserCanApproveMultipleSessionOverride(c)));}finally{ServerTimeClockManager.clearRequest();}}}
    private ApiResult timeClockPunch(RequestContext x)throws Exception{return timeClockCoreMutation(x,"time-clock.punch.v1",(c,d,s,u)->{String action=required(x.body(),"action",30).toUpperCase(java.util.Locale.ROOT);bindTimeClock(s,u);try{switch(action){case "CLOCK_IN"->{services.ManagerApprovalService.ApprovalResult approval=null;boolean needs=ServerTimeClockManager.requiresMultipleSessionOverride(c),self=ServerTimeClockManager.currentUserCanApproveMultipleSessionOverride(c);if(needs&&!self){String reason=required(x.body(),"approvalReason",2000);LanSalesService.Approval trusted=consumeApproval(c,d,s,optional(x.body(),"approvalToken",512),ServerTimeClockManager.MULTIPLE_SESSION_OVERRIDE_PERMISSION,"Time Clock Multiple Session Override",reason);approval=new services.ManagerApprovalService.ApprovalResult(trusted.approverUserId(),trusted.approverName(),trusted.reason(),null);}ServerTimeClockManager.clockIn(c,approval);}case "LUNCH_START"->ServerTimeClockManager.lunchStart(c);case "LUNCH_END"->ServerTimeClockManager.lunchEnd(c);case "BREAK_START"->ServerTimeClockManager.breakStart(c);case "BREAK_END"->ServerTimeClockManager.breakEnd(c);case "CLOCK_OUT"->ServerTimeClockManager.clockOut(c);default->throw new ApiException(400,"VALIDATION_ERROR","The time-clock action is invalid.",false);}return Map.of("recorded",true);}catch(ServerTimeClockManager.TimeClockException e){throw new ApiException(409,"TIME_CLOCK_REJECTED",e.getMessage(),false);}finally{ServerTimeClockManager.clearRequest();}});}
    private ApiResult payrollDashboard(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"PAYROLL_DASHBOARD");AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());bindTimeClock(s,u);try{return ApiResult.ok(Map.of("dashboard",ServerTimeClockManager.loadPayrollDashboard(c)));}finally{ServerTimeClockManager.clearRequest();}}}
    private ApiResult payrollBonus(RequestContext x)throws Exception{return timeClockCoreMutation(x,"payroll.bonus.v1",(c,d,s,u)->{requireAnyPermission(c,s.userId(),"PAYROLL_DASHBOARD");ServerTimeClockManager.PayrollSummary[] requested=GSON.fromJson(x.body().get("summaries"),ServerTimeClockManager.PayrollSummary[].class);if(requested==null||requested.length==0)throw new ApiException(400,"VALIDATION_ERROR","Select at least one payroll row.",false);java.math.BigDecimal amount=x.body().has("amount")?x.body().get("amount").getAsBigDecimal():null;String reason=optional(x.body(),"reason",2000);bindTimeClock(s,u);try{ServerTimeClockManager.PayrollDashboard dashboard=ServerTimeClockManager.loadPayrollDashboard(c);List<ServerTimeClockManager.PayrollSummary> trusted=new ArrayList<>();for(ServerTimeClockManager.PayrollSummary wanted:requested){ServerTimeClockManager.PayrollSummary found=findPayroll(dashboard,wanted);if(found==null)throw new ApiException(409,"PAYROLL_CHANGED","Payroll changed; refresh and try again.",true);trusted.add(found);}ServerTimeClockManager.addPayrollBonuses(c,trusted,amount,reason);return Map.of("created",trusted.size());}finally{ServerTimeClockManager.clearRequest();}});}
    private ApiResult payrollPay(RequestContext x)throws Exception{return timeClockCoreMutation(x,"payroll.pay.v1",(c,d,s,u)->{requireAnyPermission(c,s.userId(),"PAYROLL_DASHBOARD");ServerTimeClockManager.PayrollSummary wanted=GSON.fromJson(x.body().get("summary"),ServerTimeClockManager.PayrollSummary.class);if(wanted==null)throw new ApiException(400,"VALIDATION_ERROR","Payroll row is required.",false);if(!x.body().has("amountPaid")||x.body().get("amountPaid").isJsonNull())throw new ApiException(400,"VALIDATION_ERROR","Amount paid is required.",false);java.math.BigDecimal amountPaid=x.body().get("amountPaid").getAsBigDecimal();String method=required(x.body(),"paymentMethod",20),reference=optional(x.body(),"paymentReference",500);bindTimeClock(s,u);try{ManualTimeClockService.lockEmployee(c,wanted.userId());ServerTimeClockManager.PayrollSummary trusted=findPayroll(ServerTimeClockManager.loadPayrollDashboard(c),wanted);if(trusted==null)throw new ApiException(409,"PAYROLL_CHANGED","Payroll changed; refresh and try again.",true);ServerTimeClockManager.markPayrollPaid(c,trusted,amountPaid,method,reference);return Map.of("paid",true,"amountPaid",utils.CurrencyFormatter.normalize(amountPaid));}finally{ServerTimeClockManager.clearRequest();}});}
    private ApiResult timeClockCoreMutation(RequestContext x,String operation,TimeClockCoreMutation action)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this time-clock or payroll change."),hash=overrideRequestHash(x.body(),s);try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
            RemoteOverrideUse override = null;
            if (x.body().has("remoteOverrideId")) {
                override = switch (operation) {
                    case "time-clock.punch.v1" -> openDraftOverride(c,d,s,x.body(),"TIME_CLOCK");
                    default -> throw new ApiException(400,"VALIDATION_ERROR","This action does not use a remote override.",false);
                };
                bindOverride(override);
            }
            AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());
            Map<String,Object>result=action.run(c,d,s,u);
            closeOverride(c,override,operation);
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(ApiException e){c.rollback();throw e;}catch(SQLException e){c.rollback();throw new ApiException(409,"TIME_CLOCK_CHANGE_REJECTED","The change could not be completed.",false);}catch(Exception e){c.rollback();throw e;}finally{ServerTimeClockManager.clearRequest();c.setAutoCommit(true);}}}
    private static ServerTimeClockManager.PayrollSummary findPayroll(ServerTimeClockManager.PayrollDashboard d,ServerTimeClockManager.PayrollSummary w){if(d==null||d.summaries()==null||w==null)return null;for(ServerTimeClockManager.PayrollSummary p:d.summaries())if(p.userId()==w.userId()&&java.util.Objects.equals(p.payPeriodStart(),w.payPeriodStart())&&java.util.Objects.equals(p.payPeriodEnd(),w.payPeriodEnd()))return p;return null;}
    private ApiResult shiftGreetings(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        int location = session.locationId();
        if (requiredLong(x.body(), "locationId") != location)
            throw new ApiException(409, "STORE_CHANGED", "Reopen Time Clock at the active store.", false);
        String action = required(x.body(), "action", 24);
        ShiftGreetingStore store = ShiftGreetingStore.current();
        try (Connection c = DB.getConnection()) {
            if ("CURRENT".equals(action)) {
                requireAnyPermission(c, session.userId(), "TIME_CLOCK");
                AuthenticatedUser user = loadUser(c, session.userId(), location);
                var today = ShiftGreetings.storeDate(java.time.Instant.now(), user.locationTimezone());
                var punch = ShiftGreetings.Punch.valueOf(required(x.body(), "punch", 12));
                var card = store.currentCard(c, location, session.userId(), today, punch);
                return ApiResult.ok(card.isEmpty() ? Map.of() : Map.of("card", card.get()));
            }
            requireAnyPermission(c, session.userId(), "TIME_CLOCK_MANAGEMENT");
            if ("LIST".equals(action)) return ApiResult.ok(Map.of("schedule", store.read(location)));
            if (!"SAVE".equals(action)) throw new IllegalArgumentException("Unknown greeting action.");
            var schedule = GSON.fromJson(x.body().get("schedule"), ShiftGreetings.Schedule.class);
            return ApiResult.ok(Map.of("schedule", store.save(location, schedule)));
        } catch (ShiftGreetingStore.Conflict ex) {
            throw new ApiException(409, "GREETINGS_CHANGED", ex.getMessage(), false);
        } catch (IllegalArgumentException | java.time.DateTimeException | com.google.gson.JsonParseException ex) {
            throw new ApiException(400, "INVALID_GREETING", ex.getMessage(), false);
        }
    }

    private static void bindTimeClock(SessionPrincipal s,AuthenticatedUser u){ServerTimeClockManager.bindRequest(s.userId(),s.locationId(),u.locationName(),u.locationTimezone(),displayName(u));}
    private ApiResult employeeBadgeData(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);int userId=requiredInt(x.body(),"userId");try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");try{return ApiResult.ok(Map.of("employee",BadgePrintService.loadEmployeeBadgeData(c,userId,s.locationId())));}catch(IllegalArgumentException e){throw new ApiException(404,"EMPLOYEE_NOT_FOUND",e.getMessage(),false);}}}
    private ApiResult employeeBadgePrinted(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required to record badge printing."),operation="employees.badge-printed.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));int userId=requiredInt(x.body(),"userId");try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}BadgePrintService.incrementBadgePrintCount(c,userId,s.locationId());Map<String,Object>result=Map.of("recorded",true);completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(IllegalArgumentException e){c.rollback();throw new ApiException(404,"EMPLOYEE_NOT_FOUND",e.getMessage(),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult employeeWallet(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String action=required(x.body(),"action",20);int userId=requiredInt(x.body(),"userId");
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");Map<String,Object> out=new LinkedHashMap<>();switch(action){
            case "STATUS"->{var status=AppleWalletBadgeService.status(c,userId,s.locationId());out.put("status",status.status());out.put("issuedAt",status.issuedAt());out.put("lastUsedAt",status.lastUsedAt());}
            case "ENROLL","REPLACE"->{if("REPLACE".equals(action))AppleWalletBadgeService.revoke(c,userId,s.locationId(),s.userId());var enrollment=AppleWalletBadgeService.createEnrollment(c,userId,s.locationId(),s.userId());out.put("url",enrollment.url());out.put("expiresAt",enrollment.expiresAt());auditSecurity(c,"APPLE_WALLET_ENROLLMENT_CREATED",d.deviceId(),s.userId(),"employee_user_id="+userId+"; action="+action);}
            case "REVOKE"->{AppleWalletBadgeService.revoke(c,userId,s.locationId(),s.userId());out.put("revoked",true);auditSecurity(c,"APPLE_WALLET_BADGE_REVOKED",d.deviceId(),s.userId(),"employee_user_id="+userId);}
            default->throw new ApiException(400,"VALIDATION_ERROR","The Wallet badge action is invalid.",false);}
            c.commit();return ApiResult.ok(out);
        }catch(IllegalArgumentException e){c.rollback();throw new ApiException(404,"EMPLOYEE_NOT_FOUND",e.getMessage(),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult employeeAdminState(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);Integer userId=x.body().has("userId")&&!x.body().get("userId").isJsonNull()?x.body().get("userId").getAsInt():null;try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());return ApiResult.ok(Map.of("state",LanEmployeeAdminService.state(c,userId,LocalDate.now(java.time.ZoneId.of(u.locationTimezone())))));}}
    private ApiResult employeeAdminMutation(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String action=required(x.body(),"action",30),key=requireIdempotencyKey(x,"A valid idempotency key is required for this employee change."),operation="employees.admin."+action.toLowerCase(java.util.Locale.ROOT)+".v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result=employeeChange(c,s.userId(),s.locationId(),d.deviceId(),action,x.body());completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    static Map<String,Object> employeeChange(Connection c,int actorId,int store,UUID device,String action,JsonObject body)throws Exception {
        AuthenticatedUser actor=loadUser(c,actorId,store);
        Map<String,Object>result=new LinkedHashMap<>();
        if(body.has("userId")){
            try(PreparedStatement pending=c.prepareStatement("SELECT 1 FROM employee_registrations WHERE employee_id=? AND status<>'APPROVED'")){
                pending.setInt(1,requiredInt(body,"userId"));
                try(ResultSet pr=pending.executeQuery()){
                    if(pr.next())throw new ApiException(409,"REGISTRATION_PENDING","Use Applications to finish this approval.",false);
                }
            }
        }
        switch(action){
            case "ROTATE_BADGE" -> result.put("badgeId",LanEmployeeAdminService.rotateBadge(c,requiredInt(body,"userId"),actorId,displayName(actor)));
            case"CLEAR_LOGIN_ATTEMPTS" -> {
                int id=requiredInt(body,"userId");
                int cleared=LanEmployeeAdminService.clearLoginFailures(c,id);
                auditSecurity(c,"LOGIN_FAILURES_CLEARED",device,actorId,"Cleared failed login attempts for employee user ID "+id);
                result.put("cleared",cleared);
            }
            case "SAVE_STORES" -> {
                Integer[] ids=GSON.fromJson(body.get("locationIds"),Integer[].class);
                LanEmployeeAdminService.saveStores(c,requiredInt(body,"userId"),ids==null?List.of():List.of(ids));
                result.put("saved",true);
            }
            case "CREATE" -> {
                var request=GSON.fromJson(body.get("employee"),LanEmployeeAdminService.SaveRequest.class);
                LanEmployeeAdminService.validateNewEmployeeContact(request==null?null:request.email(),request==null?null:request.phone());
                request=request.withEmail(employeeAuthEmail(request.email(),request.username(),actor.email()));
                String authId=employeeAuthCreate(request);
                try {
                    result.put("userId",LanEmployeeAdminService.create(c,request,authId,actorId,displayName(actor)));
                } catch(Exception e) {
                    try{employeeAuthDelete(authId,null);}catch(Exception ignored){}
                    throw e;
                }
            }
            case "UPDATE" -> {
                int id=requiredInt(body,"userId");
                var request=GSON.fromJson(body.get("employee"),LanEmployeeAdminService.SaveRequest.class);
                String existingEmail=LanEmployeeAdminService.email(c,id);
                String requestedEmail=request.email()==null||request.email().isBlank()?existingEmail:request.email();
                request=request.withEmail(employeeAuthEmail(requestedEmail,request.username(),actor.email()));
                String authId=LanEmployeeAdminService.authUserId(c,id);
                boolean passwordChanged=request.password()!=null&&!request.password().isBlank();
                if(authId==null||authId.isBlank()){
                    if(!passwordChanged)throw new ApiException(400,"PASSWORD_REQUIRED","Enter a password to create the missing employee Auth account.",false);
                    authId=employeeAuthCreate(request);
                }else employeeAuthUpdate(authId,request);
                LanEmployeeAdminService.update(c,id,request,authId,passwordChanged,actorId,displayName(actor),
                        LocalDate.now(java.time.ZoneId.of(actor.locationTimezone())));
                result.put("userId",id);
            }
            case "DEACTIVATE" -> {
                int id=requiredInt(body,"userId");
                String authId=LanEmployeeAdminService.authUserId(c,id);
                if(authId!=null&&!authId.isBlank())employeeAuthDeactivate(authId);
                LanEmployeeAdminService.deactivate(c,id,actorId,displayName(actor));
                result.put("deactivated",true);
            }
            default -> throw new ApiException(400,"VALIDATION_ERROR","The employee administration action is invalid.",false);
        }
        return result;
    }
    private ApiResult employeeRegistrations(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");
        if(!"/v1/employees/registrations".equals(x.exchange().getRequestURI().getPath()))
            throw new ApiException(404,"NOT_FOUND","Not found.",false);
        DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String action=required(x.body(),"action",30);
        try(Connection c=DB.getConnection()) {
            if(action.startsWith("EMAIL_")) requireAnyPermission(c,s.userId(),"COMPANY_PREFERENCES","COMPANY_CUSTOMIZATION");
            else requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");
            try {
                switch(action) {
                    case "EMAIL_STATUS": {
                        Map<String,Object> result=new LinkedHashMap<>(SupabaseAuthEmailHook.status());
                        result.put("sender",SupabaseAuthEmailHook.senderStatus());
                        return ApiResult.ok(result);
                    }
                    case "EMAIL_CONFIGURE": {
                        if(!EmployeeRegistrationWebServer.lanAddress(x.exchange().getRemoteAddress().getAddress()))
                            throw new ApiException(403,"LAN_ONLY","Configure authentication email from the store network.",false);
                        SupabaseAuthEmailHook.configure(required(x.body(),"reason",256));
                        auditSecurity(c,"AUTH_EMAIL_HOOK_CONFIGURED",d.deviceId(),s.userId(),"Authentication email signing secret saved.");
                        return ApiResult.ok(SupabaseAuthEmailHook.status());
                    }
                    case "LIST": return ApiResult.ok(Map.of("registrations",EmployeeRegistrationService.list(c,x.body().has("includeRejected")&&x.body().get("includeRejected").getAsBoolean())));
                    case "STATUS": return ApiResult.ok(registrationWebStatus());
                    case "DETAILS": return ApiResult.ok(Map.of("application",EmploymentApplicationService.read(c,UUID.fromString(required(x.body(),"registrationId",36)),null,true)));
                    case "DOCUMENT": {
                        var doc=EmploymentApplicationService.download(c,UUID.fromString(required(x.body(),"registrationId",36)),null,UUID.fromString(required(x.body(),"attachmentId",36)),true,new EmploymentPortalCloud());
                        return ApiResult.ok(Map.of("base64",Base64.getEncoder().encodeToString(doc.bytes()),"contentType",doc.type()));
                    }
                    case "REVIEW": {
                        EmploymentApplicationService.transition(c,UUID.fromString(required(x.body(),"registrationId",36)),null,required(x.body(),"status",40),optional(x.body(),"message",2000),optional(x.body(),"note",4000),s.userId());
                        return ApiResult.ok(Map.of("saved",true));
                    }
                    case "START", "STOP": {
                        // Never make a remote gateway a proxy for this store-only form.
                        if(!EmployeeRegistrationWebServer.lanAddress(x.exchange().getRemoteAddress().getAddress()))
                            throw new ApiException(403,"LAN_ONLY","Manage registration access from the store network.",false);
                        boolean enabled="START".equals(action);
                        synchronized(this) {
                            if(enabled && employeeRegistrationWebServer==null)employeeRegistrationWebServer=EmployeeRegistrationWebServer.start(tlsIdentity,registrationCloud());
                            try(PreparedStatement p=c.prepareStatement("UPDATE employee_registration_runtime SET enabled=?,changed_by=?,changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1")) {
                                p.setBoolean(1,enabled);p.setInt(2,s.userId());p.executeUpdate();
                            }catch(Exception e){if(enabled)stopEmployeeRegistrationWeb();throw e;}
                            if(!enabled)stopEmployeeRegistrationWeb();
                        }
                        auditSecurity(c,"EMPLOYEE_REGISTRATION_"+action,d.deviceId(),s.userId(),"Employee registration gateway "+action.toLowerCase(java.util.Locale.ROOT));
                        return ApiResult.ok(registrationWebStatus());
                    }
                    case "APPROVE": {
                        UUID id=UUID.fromString(required(x.body(),"registrationId",36));
                        AuthenticatedUser actor=loadUser(c,s.userId(),s.locationId());
                        var request=GSON.fromJson(x.body().get("employee"),LanEmployeeAdminService.SaveRequest.class);
                        return ApiResult.ok(Map.of("userId",EmployeeRegistrationService.approve(c,id,request,s.userId(),displayName(actor),registrationCloud())));
                    }
                    case "REJECT", "REOPEN": {
                        UUID id=UUID.fromString(required(x.body(),"registrationId",36));
                        EmploymentApplicationService.transition(c,id,null,"REJECT".equals(action)?"REJECTED":"INFORMATION_REQUESTED",optional(x.body(),"reason",2000),"",s.userId());
                        return ApiResult.ok(Map.of("saved",true));
                    }
                    default: throw new IllegalArgumentException("Unknown registration action.");
                }
            }catch(IllegalArgumentException e){throw new ApiException(400,"REGISTRATION_INVALID",e.getMessage(),false);}
        }
    }
    private Map<String,Object> registrationWebStatus() {
        EmployeeRegistrationWebServer web=employeeRegistrationWebServer;
        return Map.of("running",web!=null,"url",web==null?"":web.url());
    }
    private synchronized void stopEmployeeRegistrationWeb(){
        if(employeeRegistrationWebServer!=null){employeeRegistrationWebServer.close();employeeRegistrationWebServer=null;}
    }
    private void restoreEmployeeRegistrationWeb(){
        try(Connection c=DB.getConnection();PreparedStatement p=c.prepareStatement("SELECT enabled FROM employee_registration_runtime WHERE runtime_id=1");ResultSet r=p.executeQuery()){
            if(r.next()&&r.getBoolean(1))employeeRegistrationWebServer=EmployeeRegistrationWebServer.start(tlsIdentity,registrationCloud());
        }catch(Exception e){WebStatusService.failed("registration",e);System.err.println("Employee registration gateway could not be restored. Check migration and listener configuration.");}
    }
    static EmployeeRegistrationService.Cloud registrationCloud(){
        return new EmployeeRegistrationService.Cloud(){
            public String createBlocked(UUID id,String email,String password,String name)throws Exception {
                // Reconcile a previous successful Auth request whose response/DB update was lost.
                String owned=findRegistrationAuth(id,email);
                if(owned!=null)return owned;
                JsonObject body=new JsonObject();body.addProperty("email",email);body.addProperty("password",password);
                body.addProperty("email_confirm",true);body.addProperty("ban_duration","876000h");
                JsonObject metadata=new JsonObject();metadata.addProperty("employee_registration_id",id.toString());
                body.add("app_metadata",metadata);JsonObject profile=new JsonObject();profile.addProperty("full_name",name);body.add("user_metadata",profile);
                try {
                    JsonObject result=employeeAuthAdminCall("POST","/auth/v1/admin/users",body);
                    if(!result.has("id"))throw new java.io.IOException("Missing Auth identity.");
                    return result.get("id").getAsString();
                } finally {body.remove("password");}
            }
            public String uploadId(UUID id,String type,byte[] bytes)throws Exception {
                String path="ID cards/registrations/"+id+switch(type){case "application/pdf"->".pdf";case "image/png"->".png";default->".jpg";};
                String encoded=java.util.Arrays.stream(path.split("/")).map(LanApiServer::cloudEncode).collect(java.util.stream.Collectors.joining("/"));
                String storage=SupabaseSessionManager.getSupabaseUrl()+"/storage/v1/object/";
                cloudRequest(HttpRequest.newBuilder().uri(URI.create(storage+cloudEncode("employee files")+"/"+encoded))
                    .timeout(Duration.ofSeconds(60)).header("Content-Type",type).header("x-upsert","true").POST(HttpRequest.BodyPublishers.ofByteArray(bytes)));
                return storage+"authenticated/"+cloudEncode("employee files")+"/"+encoded;
            }
            public void activate(String auth)throws Exception {
                JsonObject body=new JsonObject();body.addProperty("ban_duration","none");employeeAuthAdminCall("PUT","/auth/v1/admin/users/"+urlPath(auth),body);
            }
        };
    }
    private static String findRegistrationAuth(UUID id,String email)throws Exception {
        for(int page=1;;page++){
            HttpRequest.Builder request=HttpRequest.newBuilder().uri(URI.create(SupabaseSessionManager.getSupabaseUrl()+"/auth/v1/admin/users?page="+page+"&per_page=1000"))
                .timeout(Duration.ofSeconds(20)).GET();
            HttpResponse<String> response=CLOUD_HTTP.send(ServerSupabaseCredentials.applyTo(request).build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if(response.statusCode()!=200)throw new java.io.IOException("Auth registration reconciliation unavailable.");
            com.google.gson.JsonArray users=JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("users");
            if(users==null)throw new java.io.IOException("Invalid Auth reconciliation response.");
            for(var item:users){JsonObject user=item.getAsJsonObject();
                if(user.has("email")&&!user.get("email").isJsonNull()&&email.equalsIgnoreCase(user.get("email").getAsString())){
                    JsonObject metadata=user.has("app_metadata")?user.getAsJsonObject("app_metadata"):null;
                    if(metadata!=null&&metadata.has("employee_registration_id")&&id.toString().equals(metadata.get("employee_registration_id").getAsString()))return user.get("id").getAsString();
                    throw new IllegalArgumentException("This email cannot be registered. Ask an employee manager to review it.");
                }
            }
            if(users.size()<1000)return null;
        }
    }

    private static String employeeAuthCreate(LanEmployeeAdminService.SaveRequest r)throws Exception{
        if(r==null)throw new ApiException(400,"VALIDATION_ERROR","Employee details are required.",false);
        JsonObject b=new JsonObject();b.addProperty("email",r.email());b.addProperty("password",r.password());
        b.addProperty("email_confirm",true);b.addProperty("ban_duration",r.active()?"none":"876000h");
        JsonObject metadata=new JsonObject();metadata.addProperty("full_name",r.fullName());b.add("user_metadata",metadata);
        JsonObject result=employeeAuthAdminCall("POST","/auth/v1/admin/users",b);
        if(result.has("id")&&!result.get("id").isJsonNull())return result.get("id").getAsString();
        throw new ApiException(502,"AUTH_SYNC_FAILED","Supabase created the employee but returned no Auth user ID.",true);
    }
    private static void employeeAuthUpdate(String id,LanEmployeeAdminService.SaveRequest r)throws Exception{
        JsonObject b=new JsonObject();b.addProperty("email",r.email());
        b.addProperty("ban_duration",r.active()?"none":"876000h");
        JsonObject metadata=new JsonObject();metadata.addProperty("full_name",r.fullName());b.add("user_metadata",metadata);
        if(r.password()!=null&&!r.password().isBlank())b.addProperty("password",r.password());
        employeeAuthAdminCall("PUT","/auth/v1/admin/users/"+urlPath(id),b);
    }
    private static void employeeAuthDeactivate(String id)throws Exception{
        JsonObject body=new JsonObject();body.addProperty("ban_duration","876000h");
        try{employeeAuthAdminCall("PUT","/auth/v1/admin/users/"+urlPath(id),body);}
        catch(ApiException ex){if(ex.status!=404)throw ex;}
    }
    private static void employeeAuthDelete(String id,String ignoredToken)throws Exception{
        employeeAuthAdminCall("DELETE","/auth/v1/admin/users/"+urlPath(id),null);
    }
    private static JsonObject employeeAuthAdminCall(String method,String path,JsonObject body)throws Exception{
        HttpRequest.Builder request=HttpRequest.newBuilder()
                .uri(URI.create(SupabaseSessionManager.getSupabaseUrl()+path))
                .timeout(Duration.ofSeconds(20)).header("Content-Type","application/json");
        switch(method){case"POST"->request.POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body),StandardCharsets.UTF_8));case"PUT"->request.PUT(HttpRequest.BodyPublishers.ofString(GSON.toJson(body),StandardCharsets.UTF_8));case"DELETE"->request.DELETE();default->throw new IllegalArgumentException("Unsupported employee Auth method.");}
        ServerSupabaseCredentials.applyTo(request);
        HttpResponse<String>response=CLOUD_HTTP.send(request.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if(response.statusCode()<200||response.statusCode()>=300){String message=employeeAuthError(response.body());if(response.statusCode()==404)throw new ApiException(404,"EMPLOYEE_AUTH_MISSING",message,false);if(response.statusCode()==409||isEmployeeAuthConflict(message))throw new ApiException(409,"EMPLOYEE_AUTH_CONFLICT",message,false);if(response.statusCode()==400||response.statusCode()==422)throw new ApiException(400,"EMPLOYEE_AUTH_REJECTED",message,false);throw new ApiException(502,"AUTH_SYNC_FAILED",message,response.statusCode()>=500);}
        if(response.body()==null||response.body().isBlank())return new JsonObject();
        try{return JsonParser.parseString(response.body()).getAsJsonObject();}catch(Exception e){return new JsonObject();}
    }
    static String employeeAuthError(String body){String message="Employee Auth synchronization failed.";try{JsonObject e=JsonParser.parseString(body).getAsJsonObject();for(String k:List.of("message","msg","error_description","error"))if(e.has(k)&&!e.get(k).isJsonNull()){message=e.get(k).getAsString();break;}}catch(Exception ignored){}return message;}
    static boolean isEmployeeAuthConflict(String message){String normalized=message==null?"":message.toLowerCase(java.util.Locale.ROOT);return normalized.contains("already")||normalized.contains("registered")||normalized.contains("duplicate")||normalized.contains("exists");}
    static String employeeAuthEmail(String requested,String username,String sharedMailbox)throws ApiException{
        if(requested!=null&&!requested.isBlank())return requested.trim().toLowerCase(java.util.Locale.ROOT);
        String mailbox=sharedMailbox==null?"":sharedMailbox.trim().toLowerCase(java.util.Locale.ROOT);int at=mailbox.lastIndexOf('@');
        if(at<1||at==mailbox.length()-1)throw new ApiException(400,"EMPLOYEE_EMAIL_FALLBACK_UNAVAILABLE","Enter an employee email because the manager account has no valid shared mailbox for an automatic alias.",false);
        String local=mailbox.substring(0,at),domain=mailbox.substring(at+1);int plus=local.indexOf('+');if(plus>0)local=local.substring(0,plus);local=local.replaceAll("[^a-z0-9.!#$%&'*+/=?^_`{|}~-]","");if(local.isBlank())throw new ApiException(400,"EMPLOYEE_EMAIL_FALLBACK_UNAVAILABLE","Enter an employee email because the manager mailbox cannot be used for aliases.",false);
        if(local.length()>20)local=local.substring(0,20);String identity=java.util.Objects.requireNonNullElse(username,"employee").toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]","");if(identity.isBlank())identity="employee";if(identity.length()>20)identity=identity.substring(0,20);String hash=LanSecurity.sha256(java.util.Objects.requireNonNullElse(username,"employee")).substring(0,8);
        return local+"+smartstock-"+identity+"-"+hash+"@"+domain;
    }
    private static String urlPath(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8).replace("+","%20");}
    private ServerQuotationInvoiceService.DraftPreview previewDraftQuotation(Connection connection, JsonObject body) throws Exception {
        int customerId = requiredInt(body, "customerId");
        if (!body.has("lines") || !body.get("lines").isJsonArray()
                || body.getAsJsonArray("lines").size() > 500)
            throw new ApiException(400, "VALIDATION_ERROR", "Preview supports up to 500 lines.", false);
        var supplied = GSON.fromJson(body.get("lines"), ServerQuotationInvoiceService.QuotationLineInput[].class);
        if (java.util.Arrays.stream(supplied).anyMatch(java.util.Objects::isNull))
            throw new ApiException(400, "VALIDATION_ERROR", "Preview lines cannot be empty.", false);
        BigDecimal rate = customerDocumentDiscount(connection, customerId, "invoice", applyCustomerDiscount(body));
        // A preview never consumes manager approvals. Save performs all authoritative validation.
        return ServerQuotationInvoiceService.previewDraftQuotation(connection, customerId,
                optionalDate(body, "validUntil"), optionalDate(body, "productionDueDate"),
                applyCustomerDiscount(java.util.Arrays.asList(supplied), rate),
                body.has("compact") && body.get("compact").getAsBoolean(), quotationUsdExchangeRate(body));
    }
    private static BigDecimal quotationUsdExchangeRate(JsonObject body) throws ApiException {
        String currency = optional(body, "currency", 3);
        if (currency == null || "GYD".equals(currency)) return null;
        if (!"USD".equals(currency)) {
            throw new ApiException(400, "VALIDATION_ERROR", "Select GYD or USD for the quotation.", false);
        }
        try {
            return utils.SalesDocumentCurrency.validateRate(body.get("usdExchangeRate").getAsBigDecimal());
        } catch (RuntimeException invalid) {
            throw new ApiException(400, "VALIDATION_ERROR",
                    "Enter a positive GYD-per-USD rate with up to six decimal places.", false);
        }
    }

    private ApiResult quotationRead(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "QUOTATIONS_ORDERS", "CREATE_QUOTATION");
            AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
            bindServerIdentity(connection, device, session, user);
            try {
                String action = required(x.body(), "action", 40);
                Map<String, Object> result = new LinkedHashMap<>();
                switch (action) {
                    case "PREVIEW_DRAFT" -> result.put("preview", previewDraftQuotation(connection, x.body()));
                    case "LIST_QUOTES" -> result.put("rows", ServerQuotationInvoiceViewService.listQuotations());
                    case "LIST_INVOICES" -> result.put("rows", ServerQuotationInvoiceViewService.listInvoices());
                    case "LIST_DELIVERIES" -> result.put("rows", ServerQuotationInvoiceViewService.listDeliveries());
                    case "LIST_PAYMENTS" -> result.put("rows", ServerQuotationInvoiceViewService.listPayments());
                    case "LIST_AUDIT" -> result.put("rows", ServerQuotationInvoiceViewService.listAudit());
                    case "QUOTE_WORKSPACE" -> {
                        long id = requiredLong(x.body(), "quotationId");
                        connection.setAutoCommit(false);
                        try (var statement = connection.createStatement()) {
                            statement.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY");
                        }
                        var workspace = ServerQuotationInvoiceViewService.loadQuotationWorkspace(connection, id);
                        connection.commit();
                        if (workspace == null) {
                            throw new ApiException(404, "QUOTATION_NOT_FOUND", "Quotation was not found.", false);
                        }
                        result.put("workspace", workspace);
                    }
                    case "SEARCH_CUSTOMERS" -> result.put("rows",
                            ServerQuotationInvoiceViewService.searchCustomers(optional(x.body(), "search", 500)));
                    case "QUOTE_EDIT" -> result.put("quotation",
                            ServerQuotationInvoiceViewService.loadQuotationForEdit(requiredLong(x.body(), "quotationId")));
                    case "SEARCH_PRODUCTS" -> result.put("rows",
                            ServerQuotationInvoiceViewService.searchProducts(optional(x.body(), "search", 500)));
                    case "DELIVERABLE_LINES" -> result.put("rows",
                            ServerQuotationInvoiceViewService.listDeliverableLines(requiredLong(x.body(), "invoiceId")));
                    case "INVOICE_PAYMENTS" -> result.put("rows",
                            ServerQuotationInvoiceViewService.listInvoicePayments(requiredLong(x.body(), "invoiceId")));
                    case "INVOICE_FINANCIALS" -> result.put("financials",
                            ServerQuotationInvoiceViewService.loadInvoiceFinancials(requiredLong(x.body(), "invoiceId")));
                    default -> throw new ApiException(400, "VALIDATION_ERROR", "The quotation query is invalid.", false);
                }
                return ApiResult.ok(result);
            } finally {
                ServerRequestIdentity.clear();
            }
        }
    }
    private ApiResult quotationMutation(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String a=required(x.body(),"action",40),key=requireIdempotencyKey(x,"A valid idempotency key is required for this quotation or invoice change."),op="quotations."+a.toLowerCase(java.util.Locale.ROOT)+".v1",hash=overrideRequestHash(x.body(),s);
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            requireAnyPermission(c,s.userId(),"QUOTATIONS_ORDERS","CREATE_QUOTATION");String cancellationPermission=InvoiceCancellationService.permissionForAction(a);if(cancellationPermission!=null)requireAnyPermission(c,s.userId(),cancellationPermission);Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,op,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
            RemoteOverrideUse override = null;
            if (x.body().has("remoteOverrideId")) {
                override = switch (a) {
                    case "CREATE","CREATE_AND_ISSUE" -> openDraftOverride(c,d,s,x.body(),"QUOTATION");
                    case "UPDATE","UPDATE_AND_ISSUE" ->
                            openOverride(c,d,s,x.body(),"QUOTATION",Long.toString(requiredLong(x.body(),"quotationId")));
                    case "PAYMENT","ACCOUNT" ->
                            openOverride(c,d,s,x.body(),"INVOICE",Long.toString(requiredLong(x.body(),"invoiceId")));
                    default -> throw new ApiException(400,"VALIDATION_ERROR","This action does not use a remote override.",false);
                };
                bindOverride(override);
            }
            AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());bindServerIdentity(c,d,s,u);Map<String,Object>r=new LinkedHashMap<>();
            try{switch(a){
                case "CREATE_CUSTOMER" -> r.put("customer", LanCustomerAccountService.createQuotationCustomer(
                        c, optional(x.body(),"name",200), optional(x.body(),"phone",100), d.deviceId(), s.userId()));
                case "CREATE", "CREATE_AND_ISSUE", "UPDATE", "UPDATE_AND_ISSUE" -> {
                    Long quotationId = a.startsWith("UPDATE") ? requiredLong(x.body(), "quotationId") : null;
                    int customerId = requiredInt(x.body(), "customerId");
                    var supplied = GSON.fromJson(x.body().get("lines"), ServerQuotationInvoiceService.QuotationLineInput[].class);
                    BigDecimal rate = customerDocumentDiscount(c, customerId, "invoice", applyCustomerDiscount(x.body()));
                    var lines = applyCustomerDiscount(trustedQuotationLines(c, d, s, u, quotationId, supplied), rate);
                    LocalDate validUntil = optionalDate(x.body(), "validUntil");
                    LocalDate due = optionalDate(x.body(), "productionDueDate");
                    String notes = optional(x.body(), "notes", 5000);
                    BigDecimal exchangeRate = quotationUsdExchangeRate(x.body());
                    var result = quotationId == null
                            ? ServerQuotationInvoiceService.createQuotation(c, customerId, validUntil, due, notes, lines, exchangeRate)
                            : ServerQuotationInvoiceService.updateDraftQuotation(c, quotationId, customerId, validUntil, due,
                                    notes, lines, x.body().has("currency"), exchangeRate);
                    snapshotQuotationDiscount(c, result.quotationId(), rate);
                    if (a.endsWith("_AND_ISSUE")) ServerQuotationInvoiceService.issueQuotation(c, result.quotationId());
                    r.put("quotation", result);
                }
                case"ISSUE"->{ServerQuotationInvoiceService.issueQuotation(c,requiredLong(x.body(),"quotationId"));r.put("updated",true);}
                case"CANCEL_INVOICE"->{InvoiceCancellationService.cancelInvoice(c,requiredLong(x.body(),"invoiceId"),required(x.body(),"reason",2000));r.put("updated",true);}
                case"CANCEL_DELIVERY"->{InvoiceCancellationService.cancelDelivery(c,requiredLong(x.body(),"deliveryEventId"),required(x.body(),"reason",2000));r.put("updated",true);}
                case"CANCEL_PAYMENT"->{InvoiceCancellationService.cancelPayment(c,requiredLong(x.body(),"transactionId"),required(x.body(),"reason",2000),optional(x.body(),"reference",500));r.put("updated",true);}
                case"CANCEL"->{ServerQuotationInvoiceService.cancelQuotation(c,requiredLong(x.body(),"quotationId"),optional(x.body(),"reason",2000));r.put("updated",true);}
                case"ACCEPT"->r.put("invoice",ServerQuotationInvoiceService.acceptQuotation(c,requiredLong(x.body(),"quotationId")));
                case"PAYMENT"->{String token=optional(x.body(),"approvalToken",512),approvalReason=optional(x.body(),"approvalReason",2000);boolean creditOverride=hasPermission(c,s.userId(),"SET_CREDIT_LIMIT");if(!creditOverride&&token!=null&&!token.isBlank()){consumeApproval(c,d,s,token,"SET_CREDIT_LIMIT","Customer Credit Limit Override",approvalReason);creditOverride=true;}String trustedReason=creditOverride?(approvalReason==null||approvalReason.isBlank()?"Credit limit override authorized by "+displayName(u):approvalReason):null;r.put("receipt",ServerQuotationInvoiceService.recordPayment(c,requiredLong(x.body(),"invoiceId"),x.body().get("amount").getAsBigDecimal(),required(x.body(),"method",30),optional(x.body(),"reference",500),creditOverride,trustedReason));}
                case"ACCOUNT"->{String token=optional(x.body(),"approvalToken",512),approvalReason=optional(x.body(),"approvalReason",2000);boolean creditOverride=hasPermission(c,s.userId(),"SET_CREDIT_LIMIT");if(!creditOverride&&token!=null&&!token.isBlank()){consumeApproval(c,d,s,token,"SET_CREDIT_LIMIT","Customer Credit Limit Override",approvalReason);creditOverride=true;}String trustedReason=creditOverride?(approvalReason==null||approvalReason.isBlank()?"Credit limit override authorized by "+displayName(u):approvalReason):null;long invoiceId=requiredLong(x.body(),"invoiceId");CustomerChargeAuthorizationService.Authorization authorization=x.body().has("authorization")&&!x.body().get("authorization").isJsonNull()?GSON.fromJson(x.body().get("authorization"),CustomerChargeAuthorizationService.Authorization.class):null;ServerQuotationInvoiceService.chargeInvoiceToAccount(c,invoiceId,optional(x.body(),"reason",2000),creditOverride,trustedReason,authorization,d.deviceId(),s.userId(),displayName(u));r.put("updated",true);}
                case"DELIVERY"->{ServerQuotationInvoiceService.DeliveryLineInput[]lines=GSON.fromJson(x.body().get("lines"),ServerQuotationInvoiceService.DeliveryLineInput[].class);r.put("delivery",ServerQuotationInvoiceService.postDelivery(c,requiredLong(x.body(),"invoiceId"),required(x.body(),"deliveryMethod",40),optional(x.body(),"receiverName",500),optional(x.body(),"notes",5000),lines==null?List.of():List.of(lines)));}
                default->throw new ApiException(400,"VALIDATION_ERROR","The quotation change is invalid.",false);
            }}finally{ServerRequestIdentity.clear();}
            closeOverride(c,override,"Quotation or invoice "+a);
            completeIdempotency(c,d.deviceId(),key,r);c.commit();return ApiResult.ok(r);
        }catch(LanCustomerAccountService.RuleViolation e){
            c.rollback();
            throw apiException(e);
        }catch(SQLException e){
            c.rollback();
            if ("CREATE_CUSTOMER".equals(a) && CustomerPhoneOwnership.isConflict(e)) {
                throw new ApiException(409,"CUSTOMER_PHONE_IN_USE",CustomerPhoneOwnership.MESSAGE,false);
            }
            throw quotationMutationFailure(e);
        }catch(Exception e){c.rollback();throw e;}finally{ServerRequestIdentity.clear();c.setAutoCommit(true);}}}

    private static ApiException quotationMutationFailure(SQLException error) {
        if (error instanceof CustomerCreditHold.Rejected hold) return creditHoldRejection(hold);
        String message = error.getMessage() == null ? "" : error.getMessage().trim();
        if ("22023".equals(error.getSQLState())) return new ApiException(409,"QUOTATION_CHANGE_REJECTED",message,false);
        if (message.startsWith("This device is not assigned to an active cash drawer")
                || message.startsWith("Customer account credit limit would be exceeded")
                || message.equals("Customer account is inactive.")
                || message.equals("Customer account was not found.")
                || message.equals("This invoice has no remaining balance to pay.")
                || message.equals("This invoice has no remaining balance to place on account.")
                || message.equals("Cancelled invoices cannot be paid.")
                || message.equals("This device is not allowed to create orders. Enable Allow Orders in Device Management.")
                || message.equals("Only draft or issued quotations can be edited.")
                || message.equals("Only draft quotations can be issued; only draft or issued quotations can be cancelled.")
                || message.startsWith("This quotation expired on ")
                || ("22023".equals(error.getSQLState())
                    && message.startsWith("Enter a seven-digit Guyana phone number, or a complete international number"))) {
            return new ApiException(409, "INVOICE_PAYMENT_REJECTED", message, false);
        }
        return new ApiException(409, "QUOTATION_CHANGE_REJECTED",
                "The quotation or invoice change could not be completed.", false);
    }
    private List<ServerQuotationInvoiceService.QuotationLineInput> trustedQuotationLines(
            Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser u,Long quotationId,
            ServerQuotationInvoiceService.QuotationLineInput[] supplied)throws Exception{
        if(supplied==null)return List.of();
        List<ServerQuotationInvoiceService.QuotationLineInput> trusted=new ArrayList<>();
        boolean canChangePrice=hasPermission(c,s.userId(),"CHANGE_SALE_ITEM_PRICE");
        boolean canOverrideCustomPrice=hasPermission(c,s.userId(),"CUSTOM_ORDER_PRICE_OVERRIDE")||hasPermission(c,s.userId(),"CUSTOM_ORDER_OVERRIDES");
        for(ServerQuotationInvoiceService.QuotationLineInput line:supplied){
            if(line==null)continue;
            var custom = line.custom();
            boolean manualCustomItem = custom != null && custom.customItemId() == null;
            if (manualCustomItem) {
                requireAnyPermission(c, s.userId(), "MANUAL_CUSTOM_ORDER_ENTRY");
                validateManualCustomQuotationLine(line);
            } else {
                validateCustomQuotationLine(c, custom);
            }
            BigDecimal original=line.unitPrice();
            String reason=null;
            Integer approvedBy=null;
            String approvedName=null;
            if(line.productId()!=null){
                try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE(price,0) FROM products WHERE product_id=?")){
                    ps.setInt(1,line.productId());
                    try(ResultSet rs=ps.executeQuery()){
                        if(!rs.next())throw new ApiException(400,"PRODUCT_NOT_FOUND","A quotation product no longer exists.",false);
                        original=rs.getBigDecimal(1).setScale(2,java.math.RoundingMode.HALF_UP);
                    }
                }
                BigDecimal entered=line.unitPrice().setScale(2,java.math.RoundingMode.HALF_UP);
                if(entered.compareTo(original)!=0&&!canChangePrice){
                    reason=line.priceOverrideReason()==null?"":line.priceOverrideReason().trim();
                    if(reason.isBlank())throw new ApiException(400,"VALIDATION_ERROR","A quotation price override reason is required.",false);
                    LanSalesService.Approval approval=existingQuotationPriceApproval(
                            c,quotationId,line.productId(),entered,original,reason);
                    if(approval==null){
                        approval=consumeApproval(c,d,s,line.priceOverrideApprovalToken(),
                                "CHANGE_SALE_ITEM_PRICE","Quotation Price Override",reason);
                    }
                    approvedBy=approval.approverUserId();
                    approvedName=approval.approverName();
                }
            }else if(custom!=null&&!manualCustomItem){
                original=configuredCustomQuotationPrice(c,custom);BigDecimal entered=line.unitPrice().setScale(2,java.math.RoundingMode.HALF_UP);
                if(entered.compareTo(original)!=0){reason=line.priceOverrideReason()==null?"":line.priceOverrideReason().trim();if(reason.isBlank())throw new ApiException(400,"VALIDATION_ERROR","A custom-item price override reason is required.",false);if(canOverrideCustomPrice){approvedBy=s.userId();approvedName=displayName(u);}else{LanSalesService.Approval approval=consumeApproval(c,d,s,line.priceOverrideApprovalToken(),"CUSTOM_ORDER_PRICE_OVERRIDE","Custom Order Price Override",reason);approvedBy=approval.approverUserId();approvedName=approval.approverName();}}
            }
            trusted.add(new ServerQuotationInvoiceService.QuotationLineInput(
                    line.productId(),line.itemName(),line.sku(),line.quantity(),line.unitPrice(),original,
                    line.discountPercent(),line.deliveryMethod(),line.notes(),reason,approvedBy,approvedName,null,custom));
        }
        return trusted;
    }
    private static boolean applyCustomerDiscount(JsonObject body){return !body.has("applyCustomerDiscount")||body.get("applyCustomerDiscount").getAsBoolean();}
    private static BigDecimal customerDocumentDiscount(Connection c,int customerId,String type,boolean apply)throws SQLException{if(!apply)return BigDecimal.ZERO;String prefix="custom_order".equals(type)?"custom_order":"invoice";try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE("+prefix+"_discount_enabled,FALSE),COALESCE("+prefix+"_discount_percent,0) FROM customer_accounts WHERE customer_id=? AND is_active=TRUE FOR SHARE")){ps.setInt(1,customerId);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new SQLException("The selected customer account is not active.");return rs.getBoolean(1)?rs.getBigDecimal(2):BigDecimal.ZERO;}}}
    private static List<ServerQuotationInvoiceService.QuotationLineInput> applyCustomerDiscount(List<ServerQuotationInvoiceService.QuotationLineInput> lines,BigDecimal rate){if(rate==null||rate.signum()<=0)return lines;return lines.stream().map(line->new ServerQuotationInvoiceService.QuotationLineInput(line.productId(),line.itemName(),line.sku(),line.quantity(),line.unitPrice(),line.originalUnitPrice(),rate.max(line.discountPercent()==null?BigDecimal.ZERO:line.discountPercent()),line.deliveryMethod(),line.notes(),line.priceOverrideReason(),line.priceOverrideByUserId(),line.priceOverrideByName(),line.priceOverrideApprovalToken(),line.custom())).toList();}
    private static void snapshotQuotationDiscount(Connection c,long id,BigDecimal rate)throws SQLException{boolean applied=rate!=null&&rate.signum()>0;try(PreparedStatement ps=c.prepareStatement("UPDATE quotations SET customer_discount_percent=?,customer_discount_applied=? WHERE quotation_id=?")){ps.setBigDecimal(1,rate);ps.setBoolean(2,applied);ps.setLong(3,id);ps.executeUpdate();}QuotationInvoiceAuditService.recordQuotationAudit(c,id,applied?"CUSTOMER_DISCOUNT_APPLIED":"CUSTOMER_DISCOUNT_DISABLED","customer_discount_percent",null,rate,applied?"Automatic customer invoice discount applied.":"Automatic customer invoice discount not applied.");}
    private BigDecimal configuredCustomQuotationPrice(Connection c,ServerQuotationInvoiceService.CustomLineInput custom)throws Exception{
        BigDecimal price;String pricing;try(PreparedStatement ps=c.prepareStatement("SELECT pricing_type,COALESCE(fixed_price,0),COALESCE(area_price,0) FROM custom_order_items WHERE custom_item_id=? AND is_archived=FALSE AND is_active=TRUE")){ps.setLong(1,custom.customItemId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new ApiException(400,"CUSTOM_ITEM_NOT_FOUND","A quotation custom item no longer exists.",false);pricing=rs.getString(1);price="AREA".equals(pricing)?rs.getBigDecimal(3):rs.getBigDecimal(2);}}
        if(custom.customVariantId()!=null)try(PreparedStatement ps=c.prepareStatement("SELECT fixed_price FROM custom_order_item_variants WHERE custom_variant_id=? AND custom_item_id=? AND is_active=TRUE")){ps.setLong(1,custom.customVariantId());ps.setLong(2,custom.customItemId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new ApiException(400,"CUSTOM_VARIANT_NOT_FOUND","The custom-item variant is invalid.",false);if(rs.getBigDecimal(1)!=null)price=rs.getBigDecimal(1);}}
        if("AREA".equals(pricing))price=price.multiply(customArea(custom));if(custom.printAddons()!=null)for(var addon:custom.printAddons())if(addon.charge()!=null)price=price.add(addon.charge());return price.setScale(2,java.math.RoundingMode.HALF_UP);
    }
    private static BigDecimal customArea(ServerQuotationInvoiceService.CustomLineInput c){BigDecimal w=c.widthValue(),l=c.lengthValue();String d=c.dimensionUnit()==null?"":c.dimensionUnit().trim().toUpperCase(java.util.Locale.ROOT),a=c.areaUnit()==null?"":c.areaUnit().trim().toUpperCase(java.util.Locale.ROOT);if(a.isBlank())return w.multiply(l);BigDecimal metres=switch(d){case"IN","INCH","INCHES"->new BigDecimal("0.0254");case"FT","FOOT","FEET"->new BigDecimal("0.3048");case"CM"->new BigDecimal("0.01");case"MM"->new BigDecimal("0.001");default->BigDecimal.ONE;};BigDecimal sqm=w.multiply(metres).multiply(l.multiply(metres));BigDecimal unit=switch(a){case"SQ_IN","SQUARE_INCH","SQUARE_INCHES"->new BigDecimal("0.00064516");case"SQ_FT","SQUARE_FOOT","SQUARE_FEET"->new BigDecimal("0.09290304");case"SQ_CM","SQUARE_CENTIMETRE","SQUARE_CENTIMETERS"->new BigDecimal("0.0001");case"SQ_MM"->new BigDecimal("0.000001");default->BigDecimal.ONE;};return sqm.divide(unit,6,java.math.RoundingMode.HALF_UP);}
    static void validateManualCustomQuotationLine(ServerQuotationInvoiceService.QuotationLineInput line) throws ApiException {
        var custom = line.custom();
        if (line.productId() != null || custom.customVariantId() != null || !"FIXED".equals(custom.pricingType())
                || line.itemName() == null || line.itemName().isBlank() || line.itemName().length() > 200
                || line.quantity() <= 0 || line.unitPrice() == null || line.unitPrice().signum() < 0
                || custom.areaPrice() == null || custom.areaPrice().signum() < 0) {
            throw new ApiException(400, "VALIDATION_ERROR", "Enter a valid manual item name, quantity, and non-negative fixed price.", false);
        }
        if (custom.printAddons() != null) {
            for (var addon : custom.printAddons()) {
                if (addon == null || addon.charge() == null || addon.charge().signum() < 0) {
                    throw new ApiException(400, "VALIDATION_ERROR", "Enter a valid non-negative print add-on charge.", false);
                }
            }
        }
    }

    private void validateCustomQuotationLine(Connection c,ServerQuotationInvoiceService.CustomLineInput custom)throws Exception{
        if(custom==null)return;
        try(PreparedStatement ps=c.prepareStatement("SELECT pricing_type,has_variants FROM custom_order_items WHERE custom_item_id=? AND is_archived=FALSE AND is_active=TRUE")){
            ps.setLong(1,custom.customItemId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new ApiException(400,"CUSTOM_ITEM_NOT_FOUND","A quotation custom item no longer exists.",false);
                if(rs.getBoolean(2)&&custom.customVariantId()==null)throw new ApiException(400,"VALIDATION_ERROR","Select a custom-item variant.",false);
                if("AREA".equals(rs.getString(1))&&(custom.widthValue()==null||custom.lengthValue()==null||custom.widthValue().signum()<=0||custom.lengthValue().signum()<=0))throw new ApiException(400,"VALIDATION_ERROR","Enter valid custom-item dimensions.",false);}}
        if(custom.customVariantId()!=null)try(PreparedStatement ps=c.prepareStatement("SELECT 1 FROM custom_order_item_variants WHERE custom_variant_id=? AND custom_item_id=? AND is_active=TRUE")){ps.setLong(1,custom.customVariantId());ps.setLong(2,custom.customItemId());try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new ApiException(400,"CUSTOM_VARIANT_NOT_FOUND","The custom-item variant is invalid.",false);}}
    }
    private LanSalesService.Approval existingQuotationPriceApproval(
            Connection c,Long quotationId,Integer productId,BigDecimal entered,BigDecimal original,
            String reason)throws SQLException{
        if(quotationId==null)return null;
        try(PreparedStatement ps=c.prepareStatement("""
                SELECT price_override_by_user_id,price_override_by_name
                FROM quotation_lines
                WHERE quotation_id=? AND product_id=? AND unit_price=? AND original_unit_price=?
                  AND COALESCE(price_override_reason,'')=?
                  AND price_override_by_user_id IS NOT NULL
                LIMIT 1
                """)){
            ps.setLong(1,quotationId);ps.setInt(2,productId);ps.setBigDecimal(3,entered);
            ps.setBigDecimal(4,original);ps.setString(5,reason);
            try(ResultSet rs=ps.executeQuery()){
                return rs.next()?new LanSalesService.Approval(rs.getInt(1),rs.getString(2),reason):null;
            }
        }
    }
    private void bindServerIdentity(Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser u)throws SQLException{ServerRequestIdentity.bind(s.userId(),s.locationId(),u.locationName(),displayName(u),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()));}
    private static LocalDate optionalDate(JsonObject b,String key)throws ApiException{String v=optional(b,key,40);if(v==null||v.isBlank())return null;try{return LocalDate.parse(v);}catch(Exception e){throw new ApiException(400,"VALIDATION_ERROR",key+" is invalid.",false);}}
    private ApiResult quotationDocument(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"QUOTATIONS_ORDERS","CREATE_QUOTATION");String type=required(x.body(),"type",30);long id=requiredLong(x.body(),"documentId");boolean compact=x.body().has("compact") && x.body().get("compact").getAsBoolean();String value=switch(type){case"QUOTATION"->Receipt.ServerQuotationInvoiceDocumentBuilder.buildQuotation(id,compact);case"INVOICE"->Receipt.ServerQuotationInvoiceDocumentBuilder.buildInvoice(id,compact);case"DELIVERY"->Receipt.ServerQuotationInvoiceDocumentBuilder.buildDelivery(id);default->throw new ApiException(400,"VALIDATION_ERROR","The document type is invalid.",false);};return ApiResult.ok(Map.of("text",value));}}
    private ApiResult notificationList(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){bindNotifications(c,d,s);try{return ApiResult.ok(Map.of("notifications",ServerNotificationService.loadNotifications(c)));}finally{ServerNotificationService.clearRequest();}}}
    private ApiResult notificationUpdate(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this notification change."),operation="notifications.update.v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));String action=required(x.body(),"action",20).toUpperCase(java.util.Locale.ROOT),notificationKey=required(x.body(),"notificationKey",500);try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}bindNotifications(c,d,s);try{switch(action){case "READ"->ServerNotificationService.markRead(c,notificationKey);case "SNOOZE"->ServerNotificationService.snooze(c,notificationKey,x.body().has("minutes")?x.body().get("minutes").getAsInt():60);case "CLEAR"->ServerNotificationService.clear(c,notificationKey);case "SEEN"->{models.AppNotification n=GSON.fromJson(x.body().get("notification"),models.AppNotification.class);if(n==null||!notificationKey.equals(n.notificationKey()))throw new ApiException(400,"VALIDATION_ERROR","Notification details are invalid.",false);ServerNotificationService.markSeen(c,n);}default->throw new ApiException(400,"VALIDATION_ERROR","The notification action is invalid.",false);}}finally{ServerNotificationService.clearRequest();}Map<String,Object>result=Map.of("updated",true);completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(Exception e){c.rollback();throw e;}finally{ServerNotificationService.clearRequest();c.setAutoCommit(true);}}}
    private void bindNotifications(Connection c,DevicePrincipal d,SessionPrincipal s)throws Exception{ServerNotificationService.bindRequest(s.userId(),s.locationId(),d.deviceId().toString(),Set.copyOf(loadPermissions(c,s.userId())));}
    private ApiResult scheduleLocations(RequestContext x)throws Exception{return scheduleRead(x,(c,d,s)->Map.of("locations",ServerEmployeeScheduleService.loadAccessibleLocations()));}
    private ApiResult scheduleEmployees(RequestContext x)throws Exception{return scheduleRead(x,(c,d,s)->Map.of("employees",ServerEmployeeScheduleService.loadActiveEmployees(requiredInt(x.body(),"locationId"))));}
    private ApiResult scheduleShifts(RequestContext x)throws Exception{return scheduleRead(x,(c,d,s)->Map.of("shifts",ServerEmployeeScheduleService.loadShifts(requiredInt(x.body(),"locationId"),x.body().has("includeInactive")&&x.body().get("includeInactive").getAsBoolean())));}
    private ApiResult scheduleRange(RequestContext x)throws Exception{return scheduleRead(x,(c,d,s)->{int location=requiredInt(x.body(),"locationId");java.time.LocalDate start=date(x.body(),"start"),end=date(x.body(),"end");Map<java.time.LocalDate,List<ServerEmployeeScheduleService.Assignment>>m=ServerEmployeeScheduleService.loadRange(location,start,end);List<Map<String,Object>>days=new ArrayList<>();for(var e:m.entrySet())days.add(Map.of("date",e.getKey(),"assignments",e.getValue()));return Map.of("days",days);});}
    private ApiResult scheduleHolidays(RequestContext x)throws Exception{return scheduleRead(x,(c,d,s)->{java.time.LocalDate start=date(x.body(),"start"),end=date(x.body(),"end");boolean clock=x.body().has("timeClock")&&x.body().get("timeClock").getAsBoolean();Map<java.time.LocalDate,ServerEmployeeScheduleService.Holiday>m=clock?ServerEmployeeScheduleService.loadCurrentStoreHolidaysForTimeClock(start,end):ServerEmployeeScheduleService.loadHolidays(start,end);return Map.of("holidays",m.values());});}
    private ApiResult scheduleSnapshot(RequestContext x)throws Exception{return scheduleRead(x,(c,d,s)->{int location=requiredInt(x.body(),"locationId");java.time.LocalDate start=date(x.body(),"start"),end=date(x.body(),"end");Map<java.time.LocalDate,List<ServerEmployeeScheduleService.Assignment>>assignments=ServerEmployeeScheduleService.loadRange(location,start,end);Map<java.time.LocalDate,ServerEmployeeScheduleService.Holiday>holidays=ServerEmployeeScheduleService.loadHolidays(start,end);List<Map<String,Object>>days=new ArrayList<>();for(var entry:assignments.entrySet())days.add(Map.of("date",entry.getKey(),"assignments",entry.getValue()));return Map.of("days",days,"holidays",holidays.values());});}
    private ApiResult scheduleRead(RequestContext x,ScheduleOperation action)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){bindSchedule(c,s);try{return ApiResult.ok(action.run(c,d,s));}finally{clearScheduleContext();}}}
    private ApiResult scheduleUpdate(RequestContext x)throws Exception {
        return scheduleMutation(x,"schedule.update.v1",(c,d,s)-> {
            String action=required(x.body(),"action",40).toUpperCase(java.util.Locale.ROOT);
            Map<String,Object>result=new LinkedHashMap<>();
            switch(action) {
                case "SAVE_HOLIDAY" -> ServerEmployeeScheduleService.saveHoliday(c,date(x.body(),"date"),optional(x.body(),"name",300));
                case "REMOVE_HOLIDAY" -> ServerEmployeeScheduleService.removeHoliday(c,date(x.body(),"date"));
                case "ADD_EMPLOYEES" -> {
                    int location=requiredInt(x.body(),"locationId");
                    ServerEmployeeScheduleService.Employee[] employees=GSON.fromJson(x.body().get("employees"),ServerEmployeeScheduleService.Employee[].class);
                    ServerEmployeeScheduleService.addEmployees(c,location,date(x.body(),"start"),employees==null?List.of():List.of(employees),uuid(x.body(),"shiftId",true),time(x.body(),"lunchStart"),ServerEmployeeScheduleService.requestedLunchDuration(x.body()));
                }
                case "UPDATE_ASSIGNMENT" -> ServerEmployeeScheduleService.updateAssignment(c,requiredInt(x.body(),"locationId"),requiredInt(x.body(),"userId"),date(x.body(),"date"),uuid(x.body(),"shiftId",true),time(x.body(),"lunchStart"),ServerEmployeeScheduleService.requestedLunchDuration(x.body()));
                case "SAVE_SHIFT" -> {
                    ServerEmployeeScheduleService.Shift shift=ServerEmployeeScheduleService.saveShift(c,
                            requiredInt(x.body(),"locationId"),uuid(x.body(),"shiftId",false),required(x.body(),"name",300),
                            time(x.body(),"startTime"),time(x.body(),"endTime"),
                            !x.body().has("active")||x.body().get("active").getAsBoolean(),
                            x.body().has("displayOrder")?x.body().get("displayOrder").getAsInt():0,
                            x.body().has("propagate")&&x.body().get("propagate").getAsBoolean());
                    result.put("shift",shift);
                }
                case "SHIFT_ORDER" -> {
                    UUID[] ids=GSON.fromJson(x.body().get("shiftIds"),UUID[].class);
                    ServerEmployeeScheduleService.updateShiftOrder(c,requiredInt(x.body(),"locationId"),ids==null?List.of():List.of(ids));
                }
                case "REMOVE_EMPLOYEE" -> ServerEmployeeScheduleService.removeEmployee(c,requiredInt(x.body(),"locationId"),requiredInt(x.body(),"userId"),date(x.body(),"date"));
                case "ASSIGN_TO_STORE" -> {
                    try {
                        ServerEmployeeScheduleService.assignToStore(c, requiredInt(x.body(), "locationId"),
                                requiredInt(x.body(), "destinationLocationId"), requiredInt(x.body(), "userId"),
                                date(x.body(), "date"));
                    } catch (ServerEmployeeScheduleService.StoreAssignmentConflict e) {
                        throw new ApiException(409, "STORE_ASSIGNMENT_CONFLICT", e.getMessage(), false);
                    }
                }
                case "CLEAR" -> result.put("removed",ServerEmployeeScheduleService.clearSchedule(c,requiredInt(x.body(),"locationId"),date(x.body(),"start"),date(x.body(),"end")));
                default -> throw new ApiException(400,"VALIDATION_ERROR","The schedule action is invalid.",false);
            }
            result.putIfAbsent("updated",true);
            return result;
        });
    }
    private ApiResult customCatalogAdminState(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");return ApiResult.ok(Map.of("state",LanCustomOrderCatalogAdminService.load(c,s.locationId())));}}
    private ApiResult customCatalogAdminMutation(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String action=required(x.body(),"action",40),key=requireIdempotencyKey(x,"A valid idempotency key is required for this custom catalog change."),op="custom-orders.admin."+action.toLowerCase(java.util.Locale.ROOT)+".v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,op,hash);if(old!=null){c.commit();return ApiResult.ok(old);}long id;try{id=LanCustomOrderCatalogAdminService.mutate(c,action,x.body(),s.locationId());}catch(IllegalArgumentException | CustomOrderQuickPicks.Unavailable validation){throw new ApiException(400,"VALIDATION_ERROR",validation.getMessage(),false);}Map<String,Object>result=Map.of("recordId",id);completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(CatalogBarcodeService.ConflictException e){c.rollback();throw new ApiException(409,"BARCODE_EXISTS",e.getMessage(),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}
    private ApiResult customOrderMediaRead(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            long orderId=requiredLong(x.body(),"orderId");String action=required(x.body(),"action",30);
            if("SPOILS".equals(action)||"SPOIL_PHOTO".equals(action)){
                requireAnyPermission(c,s.userId(),"RECORD_CUSTOM_ORDER_SPOILS","REVERSE_CUSTOM_ORDER_SPOILS","MANAGE_CUSTOM_ORDERS");
                return ApiResult.ok("SPOILS".equals(action)?CustomOrderSpoilService.state(c,s.locationId(),orderId):CustomOrderSpoilService.photo(c,s.locationId(),UUID.fromString(required(x.body(),"photoId",40))));
            }
            requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_LOOKUP","CUSTOM_ORDER_PRODUCTION_STEPS","CUSTOM_ORDER_OVERRIDES");
            try(PreparedStatement check=c.prepareStatement("SELECT 1 FROM custom_orders WHERE custom_order_id=? AND location_id=?")){check.setLong(1,orderId);check.setInt(2,s.locationId());try(ResultSet r=check.executeQuery()){if(!r.next())throw new ApiException(404,"ORDER_NOT_FOUND","Order not found.",false);}}
            if("LIST".equals(action)){
                Map<String,Object> data=new LinkedHashMap<>();java.util.List<Map<String,Object>> files=new java.util.ArrayList<>(),proofs=new java.util.ArrayList<>(),links=new java.util.ArrayList<>();
                try(PreparedStatement p=c.prepareStatement("SELECT file_id,custom_order_line_id,filename,content_type,byte_size,created_at FROM custom_order_files WHERE custom_order_id=? AND removed_at IS NULL AND deleted_at IS NULL ORDER BY created_at")){p.setLong(1,orderId);try(ResultSet r=p.executeQuery()){while(r.next())files.add(Map.of("id",r.getObject(1).toString(),"lineId",r.getLong(2),"filename",r.getString(3),"contentType",r.getString(4),"bytes",r.getLong(5),"createdAt",r.getTimestamp(6).toInstant().toString()));}}
                try(PreparedStatement p=c.prepareStatement("SELECT proof_id,custom_order_line_id,revision,filename,content_type,byte_size,status,created_at,feedback,deleted_at FROM custom_order_design_proofs WHERE custom_order_id=? ORDER BY custom_order_line_id,revision DESC")){p.setLong(1,orderId);try(ResultSet r=p.executeQuery()){while(r.next()){Map<String,Object> row=new LinkedHashMap<>();row.put("id",r.getObject(1).toString());row.put("lineId",r.getLong(2));row.put("revision",r.getInt(3));row.put("filename",r.getString(4));row.put("contentType",r.getString(5));row.put("bytes",r.getLong(6));row.put("status",r.getString(7));row.put("createdAt",r.getTimestamp(8).toInstant().toString());row.put("feedback",r.getString(9));row.put("fileAvailable",r.getTimestamp(10)==null);proofs.add(row);}}}
                try(PreparedStatement p=c.prepareStatement("SELECT link_id,created_at FROM custom_order_access_links WHERE custom_order_id=? AND revoked_at IS NULL ORDER BY created_at DESC")){p.setLong(1,orderId);try(ResultSet r=p.executeQuery()){while(r.next())links.add(Map.of("id",r.getObject(1).toString(),"createdAt",r.getTimestamp(2).toInstant().toString()));}}
                java.util.List<Map<String,Object>> lines=new java.util.ArrayList<>();
                try(PreparedStatement p=c.prepareStatement("SELECT custom_order_line_id,item_name,COALESCE(variant_name,'') FROM custom_order_lines WHERE custom_order_id=? ORDER BY sort_order,custom_order_line_id")){p.setLong(1,orderId);try(ResultSet r=p.executeQuery()){while(r.next())lines.add(Map.of("lineId",r.getLong(1),"item",r.getString(2),"variant",r.getString(3)));}}
                data.put("lines",lines);data.put("files",files);data.put("proofs",proofs);data.put("links",links);data.put("limitBytes",CustomOrderMediaService.limit(c,s.locationId()));try(PreparedStatement p=c.prepareStatement("SELECT status FROM custom_orders WHERE custom_order_id=?")){p.setLong(1,orderId);try(ResultSet r=p.executeQuery()){r.next();data.put("orderStatus",r.getString(1));}}return ApiResult.ok(data);
            }
            if("APPROVED".equals(action)){var m=CustomOrderMediaService.approvedPreview(c,orderId,requiredLong(x.body(),"lineId"),s.locationId());return ApiResult.ok(Map.of("id",m.id().toString(),"filename",m.filename(),"contentType",m.contentType(),"bytes",m.bytes()));}
            if("CHUNK".equals(action)){
                boolean proof=x.body().has("proof")&&x.body().get("proof").getAsBoolean();UUID id=UUID.fromString(required(x.body(),"fileId",40));long offset=requiredNonNegativeLong(x.body(),"offset");int length=x.body().has("length")?x.body().get("length").getAsInt():524288;if(length<1||length>524288||offset<0)throw new ApiException(400,"VALIDATION_ERROR","Invalid file range.",false);
                try{return ApiResult.ok(CustomOrderFileRead.chunk(c,orderId,id,proof,offset,length));}
                catch(CustomOrderFileRead.Failure e){throw new ApiException(e.status,e.status==404?"FILE_NOT_FOUND":"VALIDATION_ERROR",e.getMessage(),false);}
            }
            throw new ApiException(400,"VALIDATION_ERROR","Unknown media read action.",false);
        }
    }

    private ApiResult customOrderMediaMutation(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String action=required(x.body(),"action",30);long orderId=requiredLong(x.body(),"orderId");
        String key=requireIdempotencyKey(x,"An idempotency key is required for a file change."),op="custom-orders.media."+action.toLowerCase(java.util.Locale.ROOT)+".v1",hash=overrideRequestHash(x.body(),s);
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            if("REVERSE_SPOIL".equals(action))requireAnyPermission(c,s.userId(),"REVERSE_CUSTOM_ORDER_SPOILS");
            else requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_PRODUCTION_STEPS","CUSTOM_ORDER_OVERRIDES");
            Map<String,Object> old=loadIdempotentResult(c,d.deviceId(),key,op,hash);if(old!=null){c.commit();return ApiResult.ok(old);}
            if ("BEGIN".equals(action)) {
                bindOverride(openOverride(c,d,s,x.body(),"CUSTOM_ORDER",Long.toString(orderId)));
            }
            Map<String,Object> result=new LinkedHashMap<>();
            switch(action){
                case "REVERSE_SPOIL" -> result.putAll(CustomOrderSpoilService.reverse(c,s.locationId(),s.userId(),displayName(loadUser(c,s.userId(),s.locationId())),UUID.fromString(required(x.body(),"reportId",40)),required(x.body(),"reason",2000)));

                case "BEGIN"->{String kind=required(x.body(),"kind",20);long size=requiredLong(x.body(),"size");Integer overrideBy=null;String reason=optional(x.body(),"overrideReason",2000);if(size>CustomOrderMediaService.limit(c,s.locationId())){if(reason==null||reason.isBlank())throw new ApiException(400,"VALIDATION_ERROR","A size override reason is required.",false);if(hasPermission(c,s.userId(),"CUSTOM_ORDER_FILE_SIZE_OVERRIDE"))overrideBy=s.userId();else{var approval=consumeApproval(c,d,s,optional(x.body(),"approvalToken",512),"CUSTOM_ORDER_FILE_SIZE_OVERRIDE","Custom Order File Size Override",reason);overrideBy=approval.approverUserId();}}var started=CustomOrderMediaService.begin(c,orderId,requiredLong(x.body(),"lineId"),s.locationId(),kind,required(x.body(),"filename",180),size,required(x.body(),"sha256",64),s.userId(),null,overrideBy,reason);result.put("uploadId",started.uploadId().toString());result.put("limitBytes",started.limitBytes());}
                case "CHUNK"->{UUID id=UUID.fromString(required(x.body(),"uploadId",40));byte[] bytes=Base64.getDecoder().decode(required(x.body(),"bytesBase64",1400000));long received=CustomOrderMediaService.chunk(c,id,requiredNonNegativeLong(x.body(),"offset"),bytes,s.userId(),null);result.put("receivedBytes",received);}
                case "FINISH"->{UUID uploadId=UUID.fromString(required(x.body(),"uploadId",40));StorefrontConfig config=null;try(PreparedStatement p=c.prepareStatement("SELECT kind FROM custom_order_file_uploads WHERE upload_id=?")){p.setObject(1,uploadId);try(ResultSet r=p.executeQuery()){if(r.next()&&"PROOF".equals(r.getString(1))){config=StorefrontConfig.load();if(config==null)throw new ApiException(503,"STOREFRONT_UNAVAILABLE","Configure the customer website before sending a design preview.",false);}}}var done=CustomOrderMediaService.finish(c,uploadId,s.locationId(),s.userId(),null);result.put("fileId",done.fileId().toString());if(done.proofToken()!=null){result.put("revision",done.revision());String url=config.origin()+"/shop/custom-order-proof?storeId="+s.locationId()+"#token="+done.proofToken();result.put("approvalUrl",url);try(PreparedStatement p=c.prepareStatement("SELECT o.order_number,COALESCE(a.email,'') FROM custom_orders o LEFT JOIN customer_accounts a ON a.customer_id=o.customer_id WHERE o.custom_order_id=? AND o.location_id=?")){p.setLong(1,orderId);p.setInt(2,s.locationId());try(ResultSet r=p.executeQuery()){if(r.next()&&!r.getString(2).isBlank())ServerEmailOutboxService.queueCustomOrderDesignProof(c,s.locationId(),r.getString(2),r.getString(1),done.revision(),url);}}}}
                case "ISSUE_LINK"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");StorefrontConfig config=StorefrontConfig.load();if(config==null)throw new ApiException(503,"STOREFRONT_UNAVAILABLE","Configure the customer website before issuing a link.",false);var link=CustomOrderMediaService.issueAccessLink(c,orderId,s.locationId(),s.userId());CustomOrderMediaService.audit(c,orderId,"ORDER_FILE_LINK_ISSUED",link.id().toString(),null,s.userId(),"Staff");result.put("linkId",link.id().toString());result.put("url",config.origin()+"/shop/custom-order-files?storeId="+s.locationId()+"#token="+link.token());}
                case "REVOKE_LINK"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");UUID linkId=UUID.fromString(required(x.body(),"linkId",40));CustomOrderMediaService.revokeAccessLink(c,linkId,orderId,s.locationId());CustomOrderMediaService.audit(c,orderId,"ORDER_FILE_LINK_REVOKED",linkId.toString(),null,s.userId(),"Staff");result.put("revoked",true);}
                case "REMOVE"->{requireAnyPermission(c,s.userId(),"REMOVE_CUSTOM_ORDER_FILES");UUID fileId=UUID.fromString(required(x.body(),"fileId",40));try(PreparedStatement referenced=c.prepareStatement("SELECT 1 FROM custom_order_design_documents WHERE custom_order_id=? AND document_json->'objects' @> jsonb_build_array(jsonb_build_object('fileId',?)) LIMIT 1")){referenced.setLong(1,orderId);referenced.setString(2,fileId.toString());try(ResultSet row=referenced.executeQuery()){if(row.next())throw new ApiException(409,"FILE_IN_DESIGN","Remove this image from the design and save before deleting the attachment.",false);}}try(PreparedStatement p=c.prepareStatement("UPDATE custom_order_files f SET removed_at=now(),removed_by_user_id=? WHERE f.file_id=? AND f.custom_order_id=? AND f.removed_at IS NULL AND EXISTS(SELECT 1 FROM custom_orders o WHERE o.custom_order_id=f.custom_order_id AND o.location_id=? AND o.status<>'DELIVERED')")){p.setInt(1,s.userId());p.setObject(2,fileId);p.setLong(3,orderId);p.setInt(4,s.locationId());if(p.executeUpdate()!=1)throw new ApiException(404,"FILE_NOT_FOUND","File cannot be removed.",false);}CustomOrderMediaService.audit(c,orderId,"ORDER_FILE_REMOVED",fileId.toString(),null,s.userId(),"Staff");result.put("removed",true);}
                case "REVOKE_PROOF"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");UUID proofId=UUID.fromString(required(x.body(),"proofId",40));try(PreparedStatement p=c.prepareStatement("UPDATE custom_order_design_proofs p SET revoked_at=now() WHERE p.proof_id=? AND p.custom_order_id=? AND p.revoked_at IS NULL AND EXISTS(SELECT 1 FROM custom_orders o WHERE o.custom_order_id=p.custom_order_id AND o.location_id=?)")){p.setObject(1,proofId);p.setLong(2,orderId);p.setInt(3,s.locationId());if(p.executeUpdate()!=1)throw new ApiException(404,"PROOF_NOT_FOUND","Preview link not found.",false);}CustomOrderMediaService.audit(c,orderId,"ORDER_PROOF_LINK_REVOKED",proofId.toString(),null,s.userId(),"Staff");result.put("revoked",true);}
                default->throw new ApiException(400,"VALIDATION_ERROR","Unknown media action.",false);
            }
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }

    private LanSalesService.Approval approvePricingDeferral(Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser user,String reason,String token)throws Exception {
        if(reason==null||reason.isBlank()||reason.length()>2000)throw new ApiException(400,"VALIDATION_ERROR","Enter a pricing deferral reason (up to 2000 characters).",false);
        if(hasPermission(c,s.userId(),"CUSTOM_ORDER_DEFER_PRICING"))return new LanSalesService.Approval(s.userId(),displayName(user),reason.trim());
        return consumeApproval(c,d,s,token,"CUSTOM_ORDER_DEFER_PRICING","Defer Custom Order Pricing",reason);
    }
    private boolean approveUnpricedDelivery(Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser user,long orderId,JsonObject body)throws Exception {
        if(!CustomOrderPricingService.pending(c,orderId,s.locationId()))return false;
        LanCustomOrderWorkflowService.requirePricingBeforeHeldDelivery(c,orderId,s.locationId());
        String reason=required(body,"unpricedDeliveryReason",2000);
        // Delivery while unpriced always needs a manager approval, including for privileged operators.
        var approval=consumeApproval(c,d,s,optional(body,"unpricedDeliveryApprovalToken",512),"CUSTOM_ORDER_UNPRICED_DELIVERY_OVERRIDE","Deliver Custom Order Before Pricing",reason);
        CustomOrderPricingService.audit(c,orderId,"UNPRICED_DELIVERY_APPROVED","pricing_state","PENDING","PENDING",reason+"; approved by: "+approval.approverName(),s.userId(),displayName(user),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()));
        return true;
    }
    private void requireCustomOrderRefundApproval(Connection c,DevicePrincipal d,SessionPrincipal s,JsonObject body)throws Exception {
        requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_RETURNS","CUSTOM_ORDER_REFUNDS","CUSTOM_ORDER_OVERRIDES");
        BigDecimal amount=body.get("amount").getAsBigDecimal(),limit=BigDecimal.ZERO;
        try(var p=c.prepareStatement("SELECT COALESCE(custom_order_refund_approval_limit,0) FROM company_customization WHERE location_id=?")){p.setInt(1,s.locationId());try(var r=p.executeQuery()){if(r.next())limit=r.getBigDecimal(1);}}
        if(limit.signum()>0&&amount.compareTo(limit)>0&&!hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_REFUND_APPROVAL","CUSTOM_ORDER_OVERRIDES"))consumeApproval(c,d,s,optional(body,"approvalToken",512),"CUSTOM_ORDER_REFUND_APPROVAL","Custom Order Refund Approval",optional(body,"approvalReason",2000));
    }
    private void finalizeCustomOrderPrice(Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser user,long orderId,JsonObject body)throws Exception {
        requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS");
        var details=CustomOrderPricingService.details(c,orderId,s.locationId());
        CustomOrderPricingService.PricingLine[] submitted=GSON.fromJson(body.get("lines"),CustomOrderPricingService.PricingLine[].class);
        var additionArray=GSON.fromJson(body.get("addedLines"),CustomOrderPricingService.AddedLine[].class);
        List<CustomOrderPricingService.AddedLine> additions=additionArray==null?List.of():java.util.Arrays.asList(additionArray);
        if(!additions.isEmpty())requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS");
        if(additions.stream().anyMatch(a->a!=null&&a.itemId()==null&&a.productId()==null))requireAnyPermission(c,s.userId(),"MANUAL_CUSTOM_ORDER_ENTRY");
        if(submitted==null||submitted.length!=details.lines().size()+additions.size())throw new ApiException(409,"ORDER_CHANGED","Price every saved and new order line. Reload the order.",false);
        String notes=body.has("orderNotes")&&!body.get("orderNotes").isJsonNull()?body.get("orderNotes").getAsString():"";
        if(body.has("orderNotes")&&!java.util.Objects.equals(java.util.Objects.toString(details.orderNotes(),""),body.has("originalOrderNotes")&&!body.get("originalOrderNotes").isJsonNull()?body.get("originalOrderNotes").getAsString():""))throw new ApiException(409,"ORDER_CHANGED","Order notes changed. Reload before finalizing.",false);
        var mapped=CustomOrderPricingService.appendPendingLines(c,orderId,s.locationId(),additions,s.userId(),displayName(user),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()));
        if(!mapped.isEmpty()){
            details=CustomOrderPricingService.details(c,orderId,s.locationId());
            for(int i=0;i<submitted.length;i++){
                var line=submitted[i];if(line==null)throw new ApiException(400,"VALIDATION_ERROR","Invalid pricing line.",false);
                if(line.lineId()<0){Long real=mapped.get(line.lineId());if(real==null)throw new ApiException(400,"VALIDATION_ERROR","Invalid new pricing line.",false);submitted[i]=new CustomOrderPricingService.PricingLine(real,line.width(),line.length(),line.rate(),line.addons(),line.discountPercent(),line.discountReason(),line.discountApprovalToken(),line.priceOverrideReason(),line.priceOverrideApprovalToken());}
            }
        }
        if(body.has("orderNotes"))CustomOrderPricingService.updatePendingNotes(c,orderId,s.locationId(),details.orderNotes(),notes,s.userId(),displayName(user),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()));
        Map<Long,CustomOrderPricingService.Snapshot> remaining=new LinkedHashMap<>();for(var line:details.lines())remaining.put(line.lineId(),line);
        List<CustomOrderPricingService.AuthorizedLine> work=new ArrayList<>();Map<String,LanSalesService.Approval> approvals=new LinkedHashMap<>();
        for(var line:submitted) {
            var saved=line==null?null:remaining.remove(line.lineId());
            if(saved==null)throw new ApiException(400,"VALIDATION_ERROR","Invalid or duplicate order line.",false);
            List<CustomOrderDataService.PrintAddonRequest> addons=line.addons()==null?List.of():line.addons();
            if(addons.size()>100)throw new ApiException(400,"VALIDATION_ERROR","Too many print add-ons.",false);
            // Names and material/preset identities are server-owned. New manual charges retain the manual-entry permission.
            List<CustomOrderDataService.PrintAddonRequest> trustedAddons=new ArrayList<>();
            if (saved.quickPick()) trustedAddons.addAll(saved.addons());
            for(var addon:saved.quickPick()?List.<CustomOrderDataService.PrintAddonRequest>of():addons) {
                if(addon==null)throw new ApiException(400,"VALIDATION_ERROR","Invalid print add-on.",false);
                if(addon.printMaterialId()==null) {
                    boolean existing=saved.addons().stream().anyMatch(a->a.printMaterialId()==null&&java.util.Objects.equals(a.materialName(),addon.materialName()));
                    if(!existing)requireAnyPermission(c,s.userId(),"MANUAL_CUSTOM_ORDER_ENTRY");
                    if(addon.materialName()==null||addon.materialName().isBlank()||addon.materialName().length()>200||addon.printSizePresetId()!=null||!"FIXED_PRESET".equals(addon.pricingMode())||addon.printLineCount()!=1)throw new ApiException(400,"VALIDATION_ERROR","Invalid manual add-on.",false);
                    trustedAddons.add(addon);
                } else {
                    try(var p=c.prepareStatement("SELECT m.material_name,p.preset_name,p.pricing_mode FROM custom_order_print_materials m LEFT JOIN custom_order_print_size_presets p ON p.print_material_id=m.print_material_id AND p.print_size_preset_id=? WHERE m.print_material_id=?")) {
                        p.setObject(1,addon.printSizePresetId());p.setLong(2,addon.printMaterialId());try(var r=p.executeQuery()) {
                            if(!r.next()||(addon.printSizePresetId()!=null&&r.getString(2)==null))throw new ApiException(400,"VALIDATION_ERROR","Invalid print material or preset.",false);
                            String mode=addon.printSizePresetId()==null?"FIXED_PRESET":r.getString(3);
                            trustedAddons.add(new CustomOrderDataService.PrintAddonRequest(addon.printMaterialId(),r.getString(1),addon.printSizePresetId(),r.getString(2),mode,addon.printDescription(),"PER_LINE".equals(mode)?addon.printLineCount():1,addon.printCharge()));
                        }
                    }
                }
            }
            var trusted=new CustomOrderPricingService.PricingLine(line.lineId(),line.width(),line.length(),line.rate(),trustedAddons,line.discountPercent(),line.discountReason(),line.discountApprovalToken(),line.priceOverrideReason(),line.priceOverrideApprovalToken());
            CustomOrderPricingService.Calculated price;
            try{price=CustomOrderPricingService.calculate(saved,trusted,details.customerDiscountPercent(),details.roundToNearestTwenty());}catch(IllegalArgumentException ex){throw new ApiException(400,"VALIDATION_ERROR",ex.getMessage(),false);}
            boolean override=saved.configuredRate()!=null&&line.rate().compareTo(saved.configuredRate())!=0;
            Integer priceBy=null,discountBy=null;String priceName=null,discountName=null;
            if(override) {
                if(line.priceOverrideReason()==null||line.priceOverrideReason().isBlank()||line.priceOverrideReason().length()>2000)throw new ApiException(400,"VALIDATION_ERROR","A price override reason is required.",false);
                if(hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_PRICE_OVERRIDE","CUSTOM_ORDER_OVERRIDES")){priceBy=s.userId();priceName=displayName(user);}else {
                    String cacheKey="PRICE|"+line.priceOverrideApprovalToken()+"|"+line.priceOverrideReason();var approval=approvals.get(cacheKey);
                    if(approval==null){approval=consumeApproval(c,d,s,line.priceOverrideApprovalToken(),"CUSTOM_ORDER_PRICE_OVERRIDE","Custom Order Price Override",line.priceOverrideReason());approvals.put(cacheKey,approval);}priceBy=approval.approverUserId();priceName=approval.approverName();
                }
            }
            if(line.discountPercent()!=null&&line.discountPercent().signum()>0) {
                if(line.discountReason()==null||line.discountReason().isBlank()||line.discountReason().length()>2000)throw new ApiException(400,"VALIDATION_ERROR","A discount reason is required.",false);
                if(hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_DISCOUNT","CUSTOM_ORDER_OVERRIDES")){discountBy=s.userId();discountName=displayName(user);}else {
                    String cacheKey="DISCOUNT|"+line.discountApprovalToken()+"|"+line.discountReason();var approval=approvals.get(cacheKey);
                    if(approval==null){approval=consumeApproval(c,d,s,line.discountApprovalToken(),"CUSTOM_ORDER_LINE_DISCOUNT","Custom Order Line Discount Override",line.discountReason());approvals.put(cacheKey,approval);}discountBy=approval.approverUserId();discountName=approval.approverName();
                }
            }
            work.add(new CustomOrderPricingService.AuthorizedLine(saved,trusted,price,discountBy,discountName,priceBy,priceName));
        }
        try{CustomOrderPricingService.finalizePrice(c,orderId,s.locationId(),details,work,GSON.fromJson(body.get("authorization"),CustomerChargeAuthorizationService.Authorization.class),s.userId(),displayName(user),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()),message -> approveCustomOrderCredit(c,d,s,body,message));}catch(IllegalArgumentException ex){throw new ApiException(409,"CUSTOM_ORDER_PRICING_REJECTED",ex.getMessage(),false);}
    }
    private ApiResult crossStoreOrders(RequestContext context) throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        if(!java.util.Objects.equals(DatabaseConfig.load().locationId(),session.locationId()))
            throw new ApiException(403,"STORE_ACCESS_DENIED","Your session is assigned to a different store.",false);
        JsonObject request=context.body();
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                requireAnyPermission(c,session.userId(),"CUSTOM_ORDER_LOOKUP","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
                String action=required(request,"operation",35);
                int store=session.locationId();
                Object result=switch(action) {
                    case "LIST" -> Map.of("orders",CrossStoreOrderViews.rows(c,store,null),"localStoreId",store);
                    case "OPTIONS" -> {
                        requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
                        int origin=request.has("originStoreId")?Math.toIntExact(requiredLong(request,"originStoreId")):store;
                        yield CrossStoreOrders.stockOptions(c,store,origin,requiredLong(request,"orderId"));
                    }
                    case "DETAILS" -> CrossStoreOrderViews.details(c,store,
                            Math.toIntExact(requiredLong(request,"originStoreId")),requiredLong(request,"orderId"));
                    case "FILE" -> CrossStoreOrders.file(c,store,
                            Math.toIntExact(requiredLong(request,"originStoreId")),request);
                    case "ASSIGN" -> {
                        requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
                        int origin=request.has("originStoreId")?Math.toIntExact(requiredLong(request,"originStoreId")):store;
                        yield CrossStoreOrders.assignStock(c,store,origin,Math.toIntExact(requiredLong(request,"assignedStoreId")),
                                requiredLong(request,"orderId"),session.userId(),displayName(loadUser(c,session.userId(),store)),
                                device.deviceId(),loadDeviceDisplayName(c,device.deviceId()),request.has("stockSources")
                                        ?request.getAsJsonObject("stockSources"):new JsonObject());
                    }
                    case "DELIVER" -> {
                        requireAnyPermission(c,session.userId(),"CUSTOM_ORDER_LINE_DELIVERY","CUSTOM_ORDER_OVERRIDES");
                        CrossStoreOrders.deliver(c,store,Math.toIntExact(requiredLong(request,"originStoreId")),request,
                                session.userId(),displayName(loadUser(c,session.userId(),store)),device.deviceId(),
                                loadDeviceDisplayName(c,device.deviceId()));
                        yield Map.of("saved",true);
                    }
                    case "PRODUCTION" -> {
                        requireAnyPermission(c,session.userId(),"CUSTOM_ORDER_PRODUCTION_STEPS","CUSTOM_ORDER_OVERRIDES");
                        CrossStoreOrders.production(c,store,Math.toIntExact(requiredLong(request,"originStoreId")),request,
                                session.userId(),displayName(loadUser(c,session.userId(),store)),device.deviceId(),
                                loadDeviceDisplayName(c,device.deviceId()));
                        yield Map.of("saved",true);
                    }
                    case "TILL" -> crossStoreTill(c,context,session,device);
                    case "PRICING" -> {
                        requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS");
                        yield CrossStoreOrders.pricing(c,store,Math.toIntExact(requiredLong(request,"originStoreId")),
                                requiredLong(request,"orderId"));
                    }
                    case "AMENDMENT" -> {
                        requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
                        yield CrossStoreOrders.amendment(c,store,Math.toIntExact(requiredLong(request,"originStoreId")),
                                requiredLong(request,"orderId"));
                    }
                    default -> throw new ApiException(400,"VALIDATION_ERROR","Unknown store order action.",false);
                };
                c.commit();
                return ApiResult.ok(result);
            } catch(EmployeeWebServer.WebError failure) {
                c.rollback();
                throw new ApiException(failure.status,failure.code,failure.getMessage(),failure.status==503);
            } catch(SecurityException denied) {
                c.rollback();
                throw new ApiException(403,"STORE_ACCESS_DENIED",denied.getMessage(),false);
            } catch(Exception failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    private JsonObject crossStoreTill(Connection c,RequestContext context,SessionPrincipal session,
                                     DevicePrincipal device)throws Exception {
        if(device.remoteAdmin()||device.studio())
            throw new ApiException(403,"STORE_REGISTER_REQUIRED","Use an enrolled store register.",false);
        JsonObject body=context.body();
        int origin=Math.toIntExact(requiredLong(body,"originStoreId"));
        long order=requiredLong(body,"orderId");
        int local=session.locationId();
        if(origin==local)throw new ApiException(400,"LOCAL_ORDER","Use the local order workflow.",false);
        if(!CrossStoreOrderViews.contains(c,local,origin,order))
            throw new ApiException(404,"ORDER_NOT_FOUND","This shared order is not available at this store.",false);
        UUID id=UUID.fromString(required(body,"operationId",40));
        boolean hasOverride = body.has("remoteOverrideId");
        String retryKey = "override-order-till-" + id;
        if (hasOverride) {
            var previous = loadIdempotentResult(c,device.deviceId(),retryKey,"overrides.order-till.v1",
                    overrideRequestHash(body,session));
            if (previous != null) {
                c.commit();
                return processQueuedOrderTill(c,local,id,GSON.toJsonTree(previous).getAsJsonObject());
            }
        }
        bindOverride(openOverride(c,device,session,body,"CUSTOM_ORDER",origin+":"+order));
        switch(required(body,"action",40)){
            case "PAYMENT" -> requireAnyPermission(c,session.userId(),"CREATE_CUSTOM_ORDER",
                    "MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_PAYMENTS","CUSTOM_ORDER_OVERRIDES");
            case "REVERSE_PAYMENT" -> requireAnyPermission(c,session.userId(),"REVERSE_CUSTOM_ORDER_PAYMENTS");
            case "OVERPAYMENT_REFUND","DEPOSIT_REFUND" -> {
                requireAnyPermission(c,session.userId(),"CUSTOM_ORDER_LINE_RETURNS","CUSTOM_ORDER_REFUNDS","CUSTOM_ORDER_OVERRIDES");
                requireCustomOrderRefundApproval(c,device,session,body);
            }
            case "CANCEL_ORDER" -> requireAnyPermission(c,session.userId(),"CUSTOM_ORDER_OVERRIDES");
            case "SET_DUE_DATE" -> requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
            case "EDIT_DETAILS","EDIT_ITEMS" -> requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
            case "FINALIZE_PRICE" -> {
                requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDERS");
                body.addProperty("allowPriceOverride",hasAnyPermission(c,session.userId(),"CUSTOM_ORDER_PRICE_OVERRIDE","CUSTOM_ORDER_OVERRIDES"));
                body.addProperty("allowDiscount",hasAnyPermission(c,session.userId(),"CUSTOM_ORDER_LINE_DISCOUNT","CUSTOM_ORDER_OVERRIDES"));
            }
            case "LINE_RETURN" -> {
                requireAnyPermission(c,session.userId(),"CUSTOM_ORDER_LINE_RETURNS","CUSTOM_ORDER_REFUNDS","CUSTOM_ORDER_OVERRIDES");
                var returns=GSON.fromJson(body.get("returns"),LanCustomOrderWorkflowService.ReturnRequest[].class);
                if(returns==null||returns.length==0)throw new ApiException(400,"VALIDATION_ERROR","Select items to return.",false);
                BigDecimal total=BigDecimal.ZERO;
                for(var line:returns)if(line!=null&&line.amount()!=null)total=total.add(line.amount());
                var approval=body.deepCopy();
                approval.addProperty("amount",total);
                requireCustomOrderRefundApproval(c,device,session,approval);
            }
            default -> throw new ApiException(400,"VALIDATION_ERROR","This operation is unavailable.",false);
        }
        body.remove("remoteOverrideId");
        body.remove("overrideDraftId");
        var queued=CrossStoreOrderTill.queue(c,local,origin,session.userId(),
                displayName(loadUser(c,session.userId(),local)),device.deviceId(),id,body);
        if (hasOverride) {
            Map<String,Object> queuedResult = GSON.fromJson(queued,
                    new com.google.gson.reflect.TypeToken<Map<String,Object>>() { }.getType());
            completeIdempotency(c,device.deviceId(),retryKey,queuedResult);
        }
        c.commit();
        return processQueuedOrderTill(c,local,id,queued);
    }

    private JsonObject processQueuedOrderTill(Connection c,int local,UUID id,JsonObject queued) throws Exception {
        try{
            return CrossStoreOrderTill.process(c,local,id);
        }catch(EmployeeWebServer.WebError pending){
            c.rollback();
            queued.addProperty("message",CrossStoreOrderTill.PENDING);
            return queued;
        }
    }

    private ApiException customOrderWorkflowSqlException(SQLException failure) {
        if ("42501".equals(failure.getSQLState()) && "Only an administrator can discount the remaining balance.".equals(failure.getMessage()))
            return new ApiException(403,"FORBIDDEN",failure.getMessage(),false);
        if ("22023".equals(failure.getSQLState()) && String.valueOf(failure.getMessage()).startsWith("Balance discount"))
            return new ApiException(409,"CUSTOM_ORDER_REJECTED",failure.getMessage(),false);
        if (failure instanceof CustomerCreditHold.Rejected hold) return creditHoldRejection(hold);
        if (failure instanceof CustomOrderCredit.DepositRequired deposit)
            return new ApiException(409,"CUSTOM_ORDER_DEPOSIT_REQUIRED",deposit.getMessage(),false);
        if (isCustomerCreditUnavailable(failure)) return new ApiException(409, "CUSTOM_ORDER_REJECTED", failure.getMessage(), false);
        String message=failure.getMessage()==null?"":failure.getMessage();
        boolean safe=List.of("Only open custom orders","The order changed","A selected line changed","The edit contains","Keep at least one item","Process the outstanding","Refund cannot exceed the overpayment","Insufficient inventory","This device is not allowed to create orders","This production order is billed", "Store expense orders", "Return the full remaining line", "Only a finalized order", "Select a linked business account", "Representative authorization is required", "Choose a received payment method", "Order was not found","This order already has a final price","This order cannot be repriced","The price was already finalized","Manager approval is required to deliver","Refund the pending-order deposit","Use the regular refund workflow","Choose a refund payment method","Enter a positive whole-dollar refund amount","A deposit refund reason","A refund reference","Refund cannot exceed deposits","Select a payment method for the deposit","This order still has a balance due","Cancelled orders cannot be changed","This register needs an active assigned cash drawer","Payment cannot be more than the balance due").stream().anyMatch(message::startsWith);
        return new ApiException(409,"CUSTOM_ORDER_REJECTED",safe?message:"The custom order change was rejected. Reload the order and review the details.",false);
    }
    private ApiResult customOrderWorkflowRead(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){String action=required(x.body(),"action",40);requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_LOOKUP","CUSTOM_ORDER_OVERRIDES");Map<String,Object>r=new LinkedHashMap<>();switch(action){case"CURRENT_MINE"->r.put("orders",LanCustomOrderWorkflowService.currentAssignedOrders(c,s.locationId(),s.userId()));case"ALL"->r.put("orders",LanCustomOrderWorkflowService.allOrders(c,s.locationId(),optional(x.body(),"search",500)));case"MINE"->r.put("orders",LanCustomOrderWorkflowService.orders(c,s.locationId(),s.userId(),"",500));case"LOOKUP"->r.put("orders",LanCustomOrderWorkflowService.lookupOrders(c,s.locationId(),optional(x.body(),"search",500),100));case"CANCELLATION_LINES"->{requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_OVERRIDES");r.put("lines",LanCustomOrderWorkflowService.cancellationLines(c,requiredLong(x.body(),"orderId"),s.locationId()));}case"RETURNS"->r.put("lines",LanCustomOrderWorkflowService.returnLines(c,requiredLong(x.body(),"orderId"),s.locationId()));case"DELIVERIES"->r.put("lines",LanCustomOrderWorkflowService.deliveryLines(c,requiredLong(x.body(),"orderId"),s.locationId()));case"PRODUCTION"->r.put("lines",LanCustomOrderWorkflowService.productionLines(c,requiredLong(x.body(),"orderId"),s.locationId()));case"PRICING"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS");try{r.put("pricing",CustomOrderPricingService.details(c,requiredLong(x.body(),"orderId"),s.locationId()));}catch(SQLException ex){throw customOrderWorkflowSqlException(ex);}}case"EDIT_DRAFT"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");try{r.put("draft",CustomOrderAmendmentService.read(c,requiredLong(x.body(),"orderId"),s.locationId(),false));}catch(SQLException ex){throw customOrderWorkflowSqlException(ex);}}case"DETAILS_V2"->r.put("orderDetails",CustomOrderDetailsService.read(c,requiredLong(x.body(),"orderId"),s.locationId()));case"DETAILS"->r.put("details",LanCustomOrderWorkflowService.details(c,requiredLong(x.body(),"orderId"),s.locationId()));default->throw new ApiException(400,"VALIDATION_ERROR","The custom order lookup is invalid.",false);}return ApiResult.ok(r);}}
    private ApiResult customOrderWorkflowMutation(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String action=required(x.body(),"action",40),key=requireIdempotencyKey(x,"A valid idempotency key is required for this custom order change."),op="custom-orders.workflow."+action.toLowerCase(java.util.Locale.ROOT)+".v1",hash=overrideRequestHash(x.body(),s);try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{if("REVERSE_PAYMENT".equals(action))requireAnyPermission(c,s.userId(),"REVERSE_CUSTOM_ORDER_PAYMENTS");if("SET_DUE_DATE".equals(action))requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");if("CANCEL_ORDER".equals(action))requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_OVERRIDES");if("FINALIZE_PRICE".equals(action))requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS");if("DEPOSIT_REFUND".equals(action))requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_RETURNS","CUSTOM_ORDER_REFUNDS","CUSTOM_ORDER_OVERRIDES");if("EDIT_LINES".equals(action))requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
        if("DISCOUNT_BALANCE".equals(action))LanCustomOrderWorkflowService.requireDiscountAdmin(c,s.userId());
        if("OVERPAYMENT_REFUND".equals(action))requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_RETURNS","CUSTOM_ORDER_REFUNDS","CUSTOM_ORDER_OVERRIDES");
        Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,op,hash);if(old!=null){c.commit();return ApiResult.ok(old);}AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());String deviceName=loadDeviceDisplayName(c,d.deviceId());long orderId=requiredLong(x.body(),"orderId");
        var override = openOverride(c,d,s,x.body(),"CUSTOM_ORDER",Long.toString(orderId));
        bindOverride(override);requireCustomProductionOrder(c,orderId,s.locationId());
        if("EDIT_LINES".equals(action)) {
            bindServerIdentity(c,d,s,u);
            var result=editCustomOrderLines(c,d,s,u,orderId,deviceName,x.body());
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }
        switch(action){
            case "OVERPAYMENT_REFUND" -> {
                if (d.remoteAdmin() || d.studio()) throw new ApiException(403,"STORE_REGISTER_REQUIRED","Process refunds from an enrolled store register.",false);
                requireCustomOrderRefundApproval(c,d,s,x.body());
                LanCustomOrderWorkflowService.refundOverpayment(c,orderId,x.body().get("amount").getAsBigDecimal(),
                        required(x.body(),"method",30),optional(x.body(),"reference",500),required(x.body(),"reason",2000),
                        s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);
            }
            case "DISCOUNT_BALANCE" -> {
                BigDecimal balance,total;
                try {
                    balance=new BigDecimal(required(x.body(),"expectedBalance",32));
                    total=new BigDecimal(required(x.body(),"expectedTotal",32));
                } catch (NumberFormatException invalid) {
                    throw new ApiException(400,"VALIDATION_ERROR","Reload the order to confirm the balance.",false);
                }
                LanCustomOrderWorkflowService.discountBalance(c,orderId,s.locationId(),balance,total,
                        required(x.body(),"reason",500),s.userId(),displayName(u),d.deviceId().toString(),deviceName);
            }
            case "CHARGE_BALANCE" -> {
                requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");
                LanCustomOrderWorkflowService.chargeBalance(c,orderId,s.locationId(),s.userId(),displayName(u),
                        d.deviceId().toString(),deviceName,message -> approveCustomOrderCredit(c,d,s,x.body(),message));
            }
            case"REVERSE_PAYMENT"->{LanCustomOrderWorkflowService.reversePayment(c,orderId,requiredLong(x.body(),"paymentId"),optional(x.body(),"reference",500),required(x.body(),"reason",2000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"SET_DUE_DATE"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");LanCustomOrderWorkflowService.setMissingDueDate(c,orderId,required(x.body(),"dueDate",10),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"FINALIZE_PRICE"->{requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS");finalizeCustomOrderPrice(c,d,s,u,orderId,x.body());}case"DEPOSIT_REFUND"->{requireCustomOrderRefundApproval(c,d,s,x.body());LanCustomOrderWorkflowService.refundPendingDeposit(c,orderId,x.body().get("amount").getAsBigDecimal(),required(x.body(),"method",30),optional(x.body(),"reference",500),required(x.body(),"reason",2000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"CANCEL_ORDER"->{LanCustomOrderWorkflowService.ReturnRequest[] returns=GSON.fromJson(x.body().get("returns"),LanCustomOrderWorkflowService.ReturnRequest[].class);LanCustomOrderWorkflowService.returnAndCancel(c,orderId,returns==null?List.of():List.of(returns),required(x.body(),"method",30),optional(x.body(),"reference",500),required(x.body(),"reason",3000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"PAYMENT"->{requireAnyPermission(c,s.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_PAYMENTS","CUSTOM_ORDER_OVERRIDES");LanCustomOrderWorkflowService.payment(c,orderId,x.body().get("amount").getAsBigDecimal(),required(x.body(),"method",30),optional(x.body(),"reference",500),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"PRODUCTION"->{requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_PRODUCTION_STEPS","CUSTOM_ORDER_OVERRIDES");Long[]ids=GSON.fromJson(x.body().get("lineIds"),Long[].class);LanCustomOrderWorkflowService.production(c,orderId,ids==null?List.of():List.of(ids),required(x.body(),"status",40),optional(x.body(),"notes",3000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"CALL_LINES"->{requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_DELIVERY","CUSTOM_ORDER_OVERRIDES");Long[]ids=GSON.fromJson(x.body().get("lineIds"),Long[].class);LanCustomOrderWorkflowService.recordLineCall(c,orderId,ids==null?List.of():List.of(ids),required(x.body(),"status",40),optional(x.body(),"notes",3000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}case"DELIVER_LINES"->{requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_DELIVERY","CUSTOM_ORDER_OVERRIDES");Long[]ids=GSON.fromJson(x.body().get("lineIds"),Long[].class);LanCustomOrderWorkflowService.deliver(c,orderId,ids==null?List.of():List.of(ids),optional(x.body(),"notes",3000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName,approveUnpricedDelivery(c,d,s,u,orderId,x.body()),message -> approveCustomOrderCredit(c,d,s,x.body(),message));}case"DELIVER_ORDER"->{requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_DELIVERY","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_OVERRIDES");LanCustomOrderWorkflowService.markOrderDelivered(c,orderId,s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName,approveUnpricedDelivery(c,d,s,u,orderId,x.body()),message -> approveCustomOrderCredit(c,d,s,x.body(),message));}case"LINE_RETURN"->{requireAnyPermission(c,s.userId(),"CUSTOM_ORDER_LINE_RETURNS","CUSTOM_ORDER_REFUNDS","CUSTOM_ORDER_OVERRIDES");LanCustomOrderWorkflowService.ReturnRequest[]requests=GSON.fromJson(x.body().get("returns"),LanCustomOrderWorkflowService.ReturnRequest[].class);BigDecimal total=BigDecimal.ZERO;if(requests!=null)for(var r:requests)if(r.amount()!=null)total=total.add(r.amount());BigDecimal limit=BigDecimal.ZERO;try(PreparedStatement ps=c.prepareStatement("SELECT COALESCE(custom_order_refund_approval_limit,0) FROM company_customization WHERE location_id=?")){ps.setInt(1,s.locationId());try(ResultSet rs=ps.executeQuery()){if(rs.next())limit=rs.getBigDecimal(1);}}if(limit!=null&&limit.signum()>0&&total.compareTo(limit)>0&&!hasAnyPermission(c,s.userId(),"CUSTOM_ORDER_REFUND_APPROVAL","CUSTOM_ORDER_OVERRIDES")){String reason=required(x.body(),"approvalReason",2000);consumeApproval(c,d,s,optional(x.body(),"approvalToken",512),"CUSTOM_ORDER_REFUND_APPROVAL","Custom Order Refund Approval",reason);}LanCustomOrderWorkflowService.lineReturn(c,orderId,requests==null?List.of():List.of(requests),required(x.body(),"method",30),optional(x.body(),"reference",500),required(x.body(),"reason",3000),s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),deviceName);}default->throw new ApiException(400,"VALIDATION_ERROR","The custom order change is invalid.",false);}Map<String,Object>result=Map.of("updated",true);
            if ("CANCEL_ORDER".equals(action)) closeOverride(c,override,"Cancelled custom order "+orderId);
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(SQLException e){c.rollback();throw customOrderWorkflowSqlException(e);}catch(Exception e){c.rollback();throw e;}finally{ServerRequestIdentity.clear();c.setAutoCommit(true);}}}

    private Map<String,Object> editCustomOrderLines(Connection c,DevicePrincipal d,SessionPrincipal s,
            AuthenticatedUser u,long orderId,String deviceName,JsonObject body) throws Exception {
        DeviceContextService.requireOrdersAllowed(c);
        var draft=CustomOrderAmendmentService.read(c,orderId,s.locationId(),true);
        var selected=GSON.fromJson(body.get("selected"),CustomOrderAmendmentService.Selection[].class);
        var proposed=GSON.fromJson(body.get("lines"),CustomOrderAmendmentService.Change[].class);
        if(selected==null || proposed==null || java.util.Arrays.stream(selected).anyMatch(java.util.Objects::isNull)
                || java.util.Arrays.stream(proposed).anyMatch(java.util.Objects::isNull))
            throw new ApiException(400,"VALIDATION_ERROR","Choose the lines to edit.",false);
        var scope=CustomOrderAmendmentService.validate(draft,required(body,"version",40),List.of(selected),List.of(proposed));
        CustomOrderAmendmentService.OrderDetails details=null;
        if (body.has("details") && body.get("details").isJsonObject()) {
            JsonObject values=body.getAsJsonObject("details");
            String date=optional(values,"dueDate",10),notes=optional(values,"notes",10000);
            try {
                details=new CustomOrderAmendmentService.OrderDetails(
                        date==null || date.isBlank()?null:LocalDate.parse(date),notes==null?"":notes);
            } catch (java.time.format.DateTimeParseException e) {
                throw new ApiException(400,"VALIDATION_ERROR","Enter a valid due date.",false);
            }
        }
        if (scope.isEmpty() && proposed.length==0 && details==null)
            throw new ApiException(400,"VALIDATION_ERROR","Enter an order change.",false);
        try {
            for (var line:proposed) CustomOrderAmendmentService.validatePrice(c,line.request(),draft.pending());
        } catch (IllegalArgumentException validation) {
            throw new ApiException(400,"VALIDATION_ERROR",validation.getMessage(),false);
        }
        var prepared=prepareCustomOrderLines(c,d,s,u,java.util.Arrays.stream(proposed)
                .map(CustomOrderAmendmentService.Change::request).filter(java.util.Objects::nonNull).toList(),draft.pending(),draft.discountRate());
        var validated=prepared.lines().iterator();
        var changes=new ArrayList<CustomOrderAmendmentService.Change>();
        BigDecimal subtotal=prepared.total();
        for(var line:proposed) {
            changes.add(new CustomOrderAmendmentService.Change(line.id(),line.request()==null?null:validated.next()));
            if(line.request()==null) subtotal=subtotal.add(utils.CurrencyFormatter.normalize(scope.get(line.id()).request().unitPrice()));
        }
        return CustomOrderAmendmentService.save(c,orderId,s.locationId(),draft,scope,changes,subtotal,
                required(body,"reason",2000),details,GSON.fromJson(body.get("authorization"),CustomerChargeAuthorizationService.Authorization.class),
                s.userId(),displayName(u),d.deviceId().toString(),deviceName,message -> approveCustomOrderCredit(c,d,s,body,message));
    }

    private ApiResult customOrderExchange(RequestContext x, boolean save) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        if(d.remoteAdmin() || d.studio())throw new ApiException(403,"STORE_REGISTER_REQUIRED","Exchange items from an enrolled store register.",false);
        String key=save?requireIdempotencyKey(x,"An exchange idempotency key is required."):null;
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                CustomOrderExchangeService.requireAdmin(c,s.userId());
                if(save) {
                    Map<String,Object> prior=loadIdempotentResult(c,d.deviceId(),key,"custom-orders.exchange.v1",LanSecurity.sha256(GSON.toJson(x.body())));
                    if(prior!=null){c.commit();return ApiResult.ok(prior);}
                }
                Long variant=x.body().has("variantId")&&!x.body().get("variantId").isJsonNull()?requiredLong(x.body(),"variantId"):null;
                if(save && (!x.body().has("restock") || !x.body().get("restock").isJsonPrimitive() || !x.body().getAsJsonPrimitive("restock").isBoolean()))
                    throw new ApiException(400,"VALIDATION_ERROR","Choose whether to return the original item to inventory.",false);
                var request=new CustomOrderExchangeService.Request(requiredLong(x.body(),"orderId"),requiredLong(x.body(),"lineId"),requiredLong(x.body(),"itemId"),variant,
                        save&&x.body().get("restock").getAsBoolean(),optional(x.body(),"fingerprint",128),optional(x.body(),"reason",2000),optional(x.body(),"refundMethod",30),optional(x.body(),"refundReference",500),GSON.fromJson(x.body().get("authorization"),CustomOrderExchangeService.Authorization.class));
                Map<String,Object> result;
                if(save) {
                    AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());
                    bindServerIdentity(c,d,s,u);
                    result=CustomOrderExchangeService.exchange(c,s.locationId(),s.userId(),displayName(u),d.deviceId().toString(),loadDeviceDisplayName(c,d.deviceId()),request);
                    completeIdempotency(c,d.deviceId(),key,result);
                } else result=CustomOrderExchangeService.preview(c,s.locationId(),s.userId(),request);
                c.commit();return ApiResult.ok(result);
            } catch(SQLException e) {
                c.rollback();
                if("42501".equals(e.getSQLState()))throw new ApiException(403,"ADMIN_REQUIRED",e.getMessage(),false);
                if("22023".equals(e.getSQLState()))throw new ApiException(409,"EXCHANGE_REJECTED",e.getMessage(),false);
                throw e;
            } catch(IllegalArgumentException e){c.rollback();throw new ApiException(400,"VALIDATION_ERROR",e.getMessage(),false);}
            catch(Exception e){c.rollback();throw e;}
            finally{ServerRequestIdentity.clear();}
        }
    }

    private ApiResult companyCustomizationRead(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        String action = required(x.body(), "action", 40);
        int locationId = x.body().has("locationId") ? requiredInt(x.body(), "locationId") : session.locationId();
        if (locationId != session.locationId()) {
            throw new ApiException(403, "STORE_SCOPE_DENIED", "Configuration can only be read for the selected store.", false);
        }
        try (Connection connection = DB.getConnection()) {
            AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
            bindServerIdentity(connection, device, session, user);
            ServerRequestIdentity.bindSupabaseAccessToken(optional(x.body(), "supabaseAccessToken", 16384));
            try {
                Object settings = switch (action) {
                    case "ALL_SETTINGS" -> {
                        Map<String, Object> all = new LinkedHashMap<>();
                        all.put("receipt", ServerCompanyCustomizationRepository.loadReceiptSettings());
                        all.put("saleSafety", ServerCompanyCustomizationRepository.loadSaleSafetySettings());
                        all.put("customOrder", ServerCompanyCustomizationRepository.loadCustomOrderSettings());
                        all.put("customOrderSlip", ServerCompanyCustomizationRepository.loadCustomOrderSlipSettings());
                        all.put("quotationInvoice", ServerCompanyCustomizationRepository.loadQuotationInvoicePrintSettings());
                        all.put("badgeTemplate", ServerCompanyCustomizationRepository.loadBadgeTemplateSettings());
                        all.put("badgeSecurity", ServerCompanyCustomizationRepository.loadBadgeSecuritySettings());
                        all.put("schedulerLinkEmail", ServerCompanyCustomizationRepository.loadSchedulerLinkEmailSettings());
                        all.put("priceTags", ServerCompanyCustomizationRepository.loadPriceTagTemplateSettings());
                        yield all;
                    }
                    case "RECEIPT" -> {
                        var receipt = ServerCompanyCustomizationRepository.loadReceiptSettings(connection, locationId);
                        if (receipt == null) throw new ApiException(409, "RECEIPT_SETTINGS_MISSING",
                                "Company information is missing. Configure the company before printing receipts.", false);
                        yield receipt;
                    }
                    case "CUSTOM_ORDER" -> ServerCompanyCustomizationRepository.loadCustomOrderSettings();
                    case "SALE_SAFETY" -> ServerCompanyCustomizationRepository.loadSaleSafetySettings();
                    case "CUSTOM_ORDER_SLIP" -> ServerCompanyCustomizationRepository.loadCustomOrderSlipSettings();
                    case "QUOTATION_INVOICE" -> ServerCompanyCustomizationRepository.loadQuotationInvoicePrintSettings();
                    case "BADGE_TEMPLATE" -> ServerCompanyCustomizationRepository.loadBadgeTemplateSettings();
                    case "WALLET_TEMPLATE" -> WalletTemplateRepository.load(connection, locationId).json();
                    case "CUSTOMER_CARD_TEMPLATES" -> {
                        try(PreparedStatement ps=connection.prepareStatement("SELECT COALESCE(customer_card_template_layout_data,'') FROM company_customization WHERE BTRIM(COALESCE(customer_card_template_layout_data,''))<>'' ORDER BY updated_at DESC NULLS LAST,location_id LIMIT 1")){try(ResultSet rs=ps.executeQuery()){yield rs.next()?rs.getString(1):"";}}
                    }
                    case "BADGE_SECURITY" -> ServerCompanyCustomizationRepository.loadBadgeSecuritySettings();
                    case "SCHEDULER_LINK_EMAIL" -> ServerCompanyCustomizationRepository.loadSchedulerLinkEmailSettings();
                    case "DISPLAY_SCHEDULE" -> {
                        requireAnyPermission(connection, session.userId(), "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
                        yield ServerCompanyCustomizationRepository.loadDisplayPowerSchedule(connection, locationId);
                    }
                    case "PRICE_TAGS" -> ServerCompanyCustomizationRepository.loadPriceTagTemplateSettings();
                    case "ITEM_TYPE_QUICK_PICK" -> {
                        List<Integer> selected = new ArrayList<>();
                        List<Integer> separateBySize = new ArrayList<>();
                        List<Integer> showPhotos = new ArrayList<>();
                        try (PreparedStatement ps = connection.prepareStatement("SELECT COALESCE(sale_quick_pick_item_type_ids, '[]'::jsonb)::text,COALESCE(sale_quick_pick_size_item_type_ids, '[]'::jsonb)::text,COALESCE(sale_quick_pick_photo_item_type_ids, '[]'::jsonb)::text FROM company_customization WHERE location_id=?")) {
                            ps.setInt(1, locationId);
                            try (ResultSet rs = ps.executeQuery()) {
                                if (rs.next()) {
                                    Integer[] ids = GSON.fromJson(rs.getString(1), Integer[].class);
                                    if (ids != null) for (Integer id : ids) if (id != null && id > 0) selected.add(id);
                                    Integer[] sizeIds = GSON.fromJson(rs.getString(2), Integer[].class);
                                    if (sizeIds != null) for (Integer id : sizeIds) if (id != null && id > 0) separateBySize.add(id);
                                    Integer[] photoIds = GSON.fromJson(rs.getString(3), Integer[].class);
                                    if (photoIds != null) for (Integer id : photoIds) if (id != null && id > 0) showPhotos.add(id);
                                }
                            }
                        }
                        List<Map<String,Object>> available = new ArrayList<>();
                        try (PreparedStatement ps = connection.prepareStatement("SELECT it.item_type_id,it.name,c.name AS category_name FROM item_types it JOIN categories c ON c.category_id=it.category_id ORDER BY c.name,it.name,it.item_type_id"); ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) available.add(Map.of("itemTypeId",rs.getInt(1),"name",rs.getString(2),"departmentName",rs.getString(3)));
                        }
                        yield Map.of("selectedItemTypeIds", selected, "separateBySizeItemTypeIds", separateBySize,
                                "showPhotosItemTypeIds", showPhotos, "availableItemTypes", available);
                    }
                    case "ACCOUNT_SIGNATURE_RETENTION" -> {try(PreparedStatement p=connection.prepareStatement("SELECT COALESCE(account_signature_retention_years,3) FROM company_customization WHERE location_id=?")){p.setInt(1,locationId);try(ResultSet r=p.executeQuery()){yield r.next()?r.getInt(1):3;}}}
                    case "CHANGE_BASKET_TARGET" -> ServerCompanyCustomizationRepository.loadChangeBasketTargetAmount(locationId);
                    case "UPLOADED_IMAGES" -> ServerCompanyCustomizationRepository.listUploadedCompanyLogos();
                    default -> throw new ApiException(400, "VALIDATION_ERROR", "The configuration query is invalid.", false);
                };
                return ApiResult.ok(Map.of("settings", settings));
            } finally {
                ServerRequestIdentity.clear();
            }
        }
    }

    private ApiResult companyCustomizationMutation(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        String action = required(x.body(), "action", 40);
        String key = requireIdempotencyKey(x, "A valid idempotency key is required for this configuration change.");
        String operation = "configuration." + action.toLowerCase(java.util.Locale.ROOT) + ".v1";
        String hash = LanSecurity.sha256(GSON.toJson(x.body()));
        int locationId = x.body().has("locationId") ? requiredInt(x.body(), "locationId") : session.locationId();
        if (locationId != session.locationId()) {
            throw new ApiException(403, "STORE_SCOPE_DENIED", "Configuration can only be changed for the selected store.", false);
        }
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                requireAnyPermission(connection, session.userId(), "COMPANY_PREFERENCES", "COMPANY_CUSTOMIZATION");
                Map<String,Object> prior = loadIdempotentResult(connection, device.deviceId(), key, operation, hash);
                if (prior != null) {
                    connection.commit();
                    return ApiResult.ok(prior);
                }
                AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
                bindServerIdentity(connection, device, session, user);
                ServerRequestIdentity.bindSupabaseAccessToken(optional(x.body(), "supabaseAccessToken", 16384));
                Map<String,Object> result = new LinkedHashMap<>();
                try {
                    if (!x.body().has("settings") || x.body().get("settings").isJsonNull()) {
                        throw new ApiException(400, "VALIDATION_ERROR", "Configuration settings are required.", false);
                    }
                    switch (action) {
                        case "DISPLAY_SCHEDULE" -> {
                            if (!x.body().get("settings").isJsonObject()) {
                                throw new ApiException(400, "VALIDATION_ERROR", "Choose two different valid display times.", false);
                            }
                            DisplayPowerSchedule schedule;
                            try {
                                JsonObject settings = x.body().getAsJsonObject("settings");
                                schedule = new DisplayPowerSchedule(
                                        Math.toIntExact(requiredNonNegativeLong(settings, "onMinute")),
                                        Math.toIntExact(requiredNonNegativeLong(settings, "offMinute")));
                            } catch (IllegalArgumentException | ArithmeticException ex) {
                                throw new ApiException(400, "VALIDATION_ERROR", "Choose two different valid display times.", false);
                            }
                            ServerCompanyCustomizationRepository.saveDisplayPowerSchedule(connection, locationId, schedule);
                        }
                        case "WALLET_TEMPLATE" -> {
                            try { WalletTemplateRepository.save(connection, locationId, x.body().get("settings").getAsString()); }
                            catch (RuntimeException ex) { throw new ApiException(400, "VALIDATION_ERROR", "Invalid Wallet template. Check field limits, colors and images.", false); }
                            auditSecurity(connection, "APPLE_WALLET_TEMPLATE_UPDATED", device.deviceId(), session.userId(), "location_id=" + locationId);
                        }
                        case "RECEIPT" -> ServerCompanyCustomizationRepository.saveReceiptSettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.ReceiptSettings.class));
                        case "CUSTOM_ORDER" -> ServerCompanyCustomizationRepository.saveCustomOrderSettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.CustomOrderSettings.class));
                        case "SALE_SAFETY" -> ServerCompanyCustomizationRepository.saveSaleSafetySettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.SaleSafetySettings.class));
                        case "CUSTOM_ORDER_SLIP" -> ServerCompanyCustomizationRepository.saveCustomOrderSlipSettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.CustomOrderSlipSettings.class));
                        case "QUOTATION_INVOICE" -> ServerCompanyCustomizationRepository.saveQuotationInvoicePrintSettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.QuotationInvoicePrintSettings.class));
                        case "BADGE_TEMPLATE" -> ServerCompanyCustomizationRepository.saveBadgeTemplateSettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.BadgeTemplateSettings.class));
                        case "CUSTOMER_CARD_TEMPLATES" -> {
                            String value=x.body().get("settings").getAsString();
                            try(PreparedStatement ps=connection.prepareStatement("INSERT INTO company_customization(location_id,customer_card_template_layout_data,updated_at) VALUES (?,?,NOW()) ON CONFLICT(location_id) DO UPDATE SET customer_card_template_layout_data=EXCLUDED.customer_card_template_layout_data,updated_at=NOW()")){ps.setInt(1,locationId);ps.setString(2,value);ps.executeUpdate();}
                            try(PreparedStatement ps=connection.prepareStatement("UPDATE company_customization SET customer_card_template_layout_data=?,updated_at=NOW() WHERE location_id<>?")){ps.setString(1,value);ps.setInt(2,locationId);ps.executeUpdate();}
                        }
                        case "BADGE_SECURITY" -> ServerCompanyCustomizationRepository.saveBadgeSecuritySettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.BadgeSecuritySettings.class));
                        case "SCHEDULER_LINK_EMAIL" -> ServerCompanyCustomizationRepository.saveSchedulerLinkEmailSettings(
                                GSON.fromJson(x.body().get("settings"), ServerCompanyCustomizationRepository.SchedulerLinkEmailSettings.class));
                        case "PRICE_TAGS" -> {
                            ServerCompanyCustomizationRepository.PriceTagTemplateSettings[] values = GSON.fromJson(
                                    x.body().get("settings"), ServerCompanyCustomizationRepository.PriceTagTemplateSettings[].class);
                            ServerCompanyCustomizationRepository.savePriceTagTemplateSettings(values == null ? List.of() : List.of(values));
                        }
                        case "ITEM_TYPE_QUICK_PICK" -> {
                            JsonElement settingsJson=x.body().get("settings");
                            if(settingsJson==null||!settingsJson.isJsonObject())throw new ApiException(400,"VALIDATION_ERROR","Quick-pick settings are required.",false);
                            JsonObject settingsObject=settingsJson.getAsJsonObject();
                            Integer[] requested = GSON.fromJson(settingsObject.get("selectedItemTypeIds"), Integer[].class);
                            Integer[] requestedSizes = GSON.fromJson(settingsObject.get("separateBySizeItemTypeIds"), Integer[].class);
                            Integer[] requestedPhotos = GSON.fromJson(settingsObject.get("showPhotosItemTypeIds"), Integer[].class);
                            List<Integer> ids = requested == null ? List.of() : java.util.Arrays.asList(requested);
                            List<Integer> sizeIds = requestedSizes == null ? List.of() : java.util.Arrays.asList(requestedSizes);
                            List<Integer> photoIds = requestedPhotos == null ? List.of() : java.util.Arrays.asList(requestedPhotos);
                            if (ids.stream().anyMatch(id -> id == null || id <= 0)) throw new ApiException(400,"VALIDATION_ERROR","Quick-pick item-type IDs must be positive numbers.",false);
                            if (ids.size() != new java.util.LinkedHashSet<>(ids).size()) throw new ApiException(400,"VALIDATION_ERROR","Quick-pick item types cannot contain duplicates.",false);
                            if (sizeIds.stream().anyMatch(id -> id == null || !ids.contains(id)) || sizeIds.size()!=new java.util.LinkedHashSet<>(sizeIds).size())
                                throw new ApiException(400,"VALIDATION_ERROR","Size groups must refer to selected quick-pick item types without duplicates.",false);
                            if (photoIds.stream().anyMatch(id -> id == null || !ids.contains(id)) || photoIds.size()!=new java.util.LinkedHashSet<>(photoIds).size())
                                throw new ApiException(400,"VALIDATION_ERROR","Photo layouts must refer to selected quick-pick item types without duplicates.",false);
                            if (!ids.isEmpty()) {
                                try (PreparedStatement ps=connection.prepareStatement("SELECT COUNT(*) FROM item_types WHERE item_type_id = ANY (?)")) {
                                    ps.setArray(1, connection.createArrayOf("integer", ids.toArray()));
                                    try(ResultSet rs=ps.executeQuery()){rs.next();if(rs.getInt(1)!=ids.size())throw new ApiException(400,"VALIDATION_ERROR","One or more quick-pick item types no longer exist.",false);}
                                }
                            }
                            try(PreparedStatement ps=connection.prepareStatement("INSERT INTO company_customization(location_id,sale_quick_pick_item_type_ids,sale_quick_pick_size_item_type_ids,sale_quick_pick_photo_item_type_ids,updated_at) VALUES(?,?::jsonb,?::jsonb,?::jsonb,NOW()) ON CONFLICT(location_id) DO UPDATE SET sale_quick_pick_item_type_ids=EXCLUDED.sale_quick_pick_item_type_ids,sale_quick_pick_size_item_type_ids=EXCLUDED.sale_quick_pick_size_item_type_ids,sale_quick_pick_photo_item_type_ids=EXCLUDED.sale_quick_pick_photo_item_type_ids,updated_at=NOW()")) {
                                ps.setInt(1,locationId);ps.setString(2,GSON.toJson(ids));ps.setString(3,GSON.toJson(sizeIds));ps.setString(4,GSON.toJson(photoIds));ps.executeUpdate();
                            }
                        }
                        case "ACCOUNT_SIGNATURE_RETENTION" -> {int years=x.body().get("settings").getAsInt();if(years<1||years>25)throw new ApiException(400,"VALIDATION_ERROR","Signature retention must be between 1 and 25 years.",false);try(PreparedStatement p=connection.prepareStatement("INSERT INTO company_customization(location_id,account_signature_retention_years,updated_at) VALUES(?,?,NOW()) ON CONFLICT(location_id) DO UPDATE SET account_signature_retention_years=EXCLUDED.account_signature_retention_years,updated_at=NOW()")){p.setInt(1,locationId);p.setInt(2,years);p.executeUpdate();}}
                        case "CHANGE_BASKET_TARGET" -> ServerCompanyCustomizationRepository.saveChangeBasketTargetAmount(
                                locationId, x.body().get("settings").getAsBigDecimal());
                        case "COMPANY_LOGO", "BADGE_TEMPLATE_IMAGE" -> result.put("path", saveCustomizationImage(action, x.body().getAsJsonObject("settings")));
                        default -> throw new ApiException(400, "VALIDATION_ERROR", "The configuration change is invalid.", false);
                    }
                    result.putIfAbsent("saved", true);
                } finally {
                    ServerRequestIdentity.clear();
                }
                completeIdempotency(connection, device.deviceId(), key, result);
                connection.commit();
                return ApiResult.ok(result);
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            } finally {
                ServerRequestIdentity.clear();
                connection.setAutoCommit(true);
            }
        }
    }

    private String saveCustomizationImage(String action, JsonObject settings) throws Exception {
        String fileName = required(settings, "fileName", 255);
        String encoded = required(settings, "contentBase64", MAX_IMAGE_BODY_BYTES);
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(400, "VALIDATION_ERROR", "The uploaded image is invalid.", false);
        }
        String suffix = ".bin";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String candidate = fileName.substring(dot).toLowerCase(java.util.Locale.ROOT);
            if (candidate.matches("\\.[a-z0-9]{1,8}")) suffix = candidate;
        }
        Path temporary = Files.createTempFile("smartstock-company-image-", suffix);
        try {
            Files.write(temporary, bytes);
            return "COMPANY_LOGO".equals(action)
                    ? ServerCompanyCustomizationRepository.uploadCompanyLogo(temporary)
                    : ServerCompanyCustomizationRepository.uploadBadgeTemplateImage(temporary);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private ApiResult balanceSheetWorkspace(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal device=authenticateDevice(x.exchange());SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        try(Connection c=DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                AuthenticatedUser user=loadUser(c,session.userId(),session.locationId());bindServerIdentity(c,device,session,user);
                Object result=BalanceSheetWorkspaceService.execute(c,required(x.body(),"workspaceAction",40),x.body());c.commit();return ApiResult.ok(result);
            } catch (Exception ex) {
                c.rollback();
                if (ex instanceof BalanceSheetWorkspaceService.Conflict)
                    throw new ApiException(409, "BALANCE_SHEET_CONFLICT", ex.getMessage(), false);
                if (ex instanceof BalanceSheetWorkspaceService.Validation)
                    throw new ApiException(400, "VALIDATION_ERROR", ex.getMessage(), false);
                throw ex;
            }
            finally{ServerRequestIdentity.clear();}
        }
    }

    private ApiResult balanceSheetRead(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        String action=required(x.body(),"action",40);
        try(Connection connection=DB.getConnection()) {
            requireAnyPermission(connection,session.userId(),"BALANCE_SHEET");
            AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
            bindServerIdentity(connection,device,session,user);
            try {
                Map<String,Object> result=new LinkedHashMap<>();
                LocalDate from=x.body().has("from")?date(x.body(),"from"):null;
                LocalDate to=x.body().has("to")?date(x.body(),"to"):null;
                switch(action) {
                    case "LOAD" -> result.put("sheet",ServerBalanceSheetService.loadBalanceSheet(from,to,
                            required(x.body(),"storeZoneId",100),longList(x.body(),"cashDrawerSessionIds")));
                    case "SUBMISSIONS" -> result.put("rows",ServerBalanceSheetService.listSubmissions());
                    case "SUBMISSION" -> result.put("sheet",ServerBalanceSheetService.loadSubmission(requiredLong(x.body(),"submissionId")));
                    case "EDIT_CONTEXT" -> {
                        requireAnyPermission(connection,session.userId(),"EDIT_BALANCE_SHEET");
                        result.put("editContext",ServerBalanceSheetService.loadEditContext(connection,requiredLong(x.body(),"submissionId")));
                    }
                    case "REVISION_HISTORY" -> {requireAnyPermission(connection,session.userId(),"VIEW_BALANCE_SHEET_HISTORY");result.put("rows",ServerBalanceSheetService.loadRevisionHistory(connection,requiredLong(x.body(),"submissionId")));}
                    case "DRAW_RANGES" -> result.put("rows",ServerBalanceSheetService.findDrawSessionRanges(
                            required(x.body(),"storeZoneId",100),from,to));
                    case "DRAWER_HISTORY_OPTIONS" -> {
                        requireAnyPermission(connection,session.userId(),"VIEW_DRAWER_HISTORY");
                        result.put("rows",ServerBalanceSheetService.drawerHistoryOptions(connection,x.body().has("submissionId")&&!x.body().get("submissionId").isJsonNull()?requiredLong(x.body(),"submissionId"):null,required(x.body(),"label",500),from,to,required(x.body(),"storeZoneId",100)));
                    }
                    case "DELETABLE_EXPENSES" -> result.put("rows",ServerBalanceSheetService.listDeletableExpenses(from,to,optional(x.body(),"status",40)));
                    case "DELETABLE_OTHER_INCOME" -> result.put("rows",ServerBalanceSheetService.listDeletableOtherIncome(from,to));
                    case "PENDING_CHEQUES" -> result.put("rows",ServerBalanceSheetService.listPendingChequeDeposits());
                    case "UNPAID_PAYABLES" -> result.put("rows",ServerBalanceSheetService.listUnpaidPayables(from,to));
                    default -> throw new ApiException(400,"VALIDATION_ERROR","The balance-sheet query is invalid.",false);
                }
                return ApiResult.ok(result);
            } finally { ServerRequestIdentity.clear(); }
        }
    }

    private ApiResult balanceSheetMutation(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        String action=required(x.body(),"action",40),key=requireIdempotencyKey(x,"A valid idempotency key is required for this accounting change."),
                operation="accounting.balance-sheet."+action.toLowerCase(java.util.Locale.ROOT)+".v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection connection=DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                requireAnyPermission(connection,session.userId(),"BALANCE_SHEET");
                Map<String,Object> prior=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(prior!=null){connection.commit();return ApiResult.ok(prior);}
                AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
                bindServerIdentity(connection,device,session,user);
                Map<String,Object> result=new LinkedHashMap<>();
                try {
                    JsonObject journal=BalanceSheetWorkspaceService.beforeRegisterChange(connection,x.body());
                    switch(action) {
                        case "OVERSEAS_WITHDRAW" -> OverseasCashService.withdraw(connection,x.body().get("amount").getAsBigDecimal(),required(x.body(),"reason",2000));
                        case "ADD_EXPENSE" -> result.put("expenseId",ServerBalanceSheetService.addManualExpense(connection,GSON.fromJson(x.body().get("expense"),ServerBalanceSheetService.ExpenseEntry.class)));
                        case "ADD_OTHER_INCOME" -> result.put("otherIncomeId",ServerBalanceSheetService.addOtherIncome(connection,GSON.fromJson(x.body().get("income"),ServerBalanceSheetService.OtherIncomeEntry.class)));
                        case "DELETE_OTHER_INCOME" -> ServerBalanceSheetService.deleteOtherIncome(connection,requiredLong(x.body(),"otherIncomeId"),date(x.body(),"from"),date(x.body(),"to"));
                        case "DELETE_EXPENSE" -> ServerBalanceSheetService.deleteManualExpense(connection,requiredLong(x.body(),"expenseId"),date(x.body(),"from"),date(x.body(),"to"),optional(x.body(),"status",40));
                        case "DEPOSIT_CHEQUE" -> ServerBalanceSheetService.markChequeDeposited(connection,GSON.fromJson(x.body().get("cheque"),ServerBalanceSheetService.ChequeDepositOption.class),optional(x.body(),"notes",3000));
                        case "PAY_PAYABLE" -> ServerBalanceSheetService.recordPayablePayment(connection,requiredLong(x.body(),"expenseId"),date(x.body(),"paymentDate"),
                                x.body().get("paymentAmount").getAsBigDecimal(),required(x.body(),"paymentMethod",40),optional(x.body(),"paymentReference",500));
                        case "SUBMIT" -> result.put("submissionId",ServerBalanceSheetService.submitBalanceSheet(connection,date(x.body(),"from"),date(x.body(),"to"),
                                required(x.body(),"storeZoneId",100),optional(x.body(),"notes",5000),longList(x.body(),"cashDrawerSessionIds"),x.body().has("overseasCashCheck")&&!x.body().get("overseasCashCheck").isJsonNull()?x.body().getAsJsonObject("overseasCashCheck"):null));
                        case "REVISE" -> {
                            requireAnyPermission(connection,session.userId(),"EDIT_BALANCE_SHEET");
                            ServerBalanceSheetService.EditResult revised=ServerBalanceSheetService.reviseSubmission(connection,
                                    GSON.fromJson(x.body().get("edit"),ServerBalanceSheetService.EditRequest.class));
                            result.put("revisionNo",revised.revisionNo());
                            result.put("sheet",revised.sheet());
                        }
                        case "SET_BALANCE_BF" -> {
                            if (!"ADMIN".equalsIgnoreCase(user.role())) {
                                throw new ApiException(403,"ADMIN_REQUIRED","Only an administrator can set or edit Balance B/F.",false);
                            }
                            BigDecimal amount;
                            try {
                                amount=x.body().get("amount").getAsBigDecimal();
                            } catch(Exception ex) {
                                throw new ApiException(400,"VALIDATION_ERROR","A valid Balance B/F amount is required.",false);
                            }
                            ServerBalanceSheetService.setBalanceBf(connection,date(x.body(),"periodStart"),amount);
                        }
                        case "RECOVER_LEGACY_CASH" -> {
                            requireAnyPermission(connection,session.userId(),"BALANCE_DRAWER");
                            if(!"ADMIN".equalsIgnoreCase(user.role()))throw new ApiException(403,"ADMIN_REQUIRED","Only an administrator can recover legacy cash rows.",false);
                            result.put("recovery",ServerBalanceSheetService.recoverLegacyCash(connection,
                                    required(x.body(),"sourceType",60),requiredLong(x.body(),"sourceId"),required(x.body(),"reason",1000)));
                        }
                        default -> throw new ApiException(400,"VALIDATION_ERROR","The balance-sheet change is invalid.",false);
                    }
                    result.putIfAbsent("updated",true);
                    BalanceSheetWorkspaceService.afterRegisterChange(connection,journal,action,x.body(),result);
                } finally { ServerRequestIdentity.clear(); }
                completeIdempotency(connection,device.deviceId(),key,result);
                connection.commit();
                return ApiResult.ok(result);
            } catch(Exception ex){connection.rollback();throw ex;}
            finally{ServerRequestIdentity.clear();connection.setAutoCommit(true);}
        }
    }

    private ApiResult queueEmail(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        String action=required(x.body(),"action",50),key=requireIdempotencyKey(x,"A valid idempotency key is required to queue email."),
                operation="email.queue."+action.toLowerCase(java.util.Locale.ROOT)+".v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection connection=DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                requireEmailPermission(connection,session.userId(),action);
                Map<String,Object> prior=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(prior!=null){connection.commit();return ApiResult.ok(prior);}
                AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
                bindServerIdentity(connection,device,session,user);
                String emailAccessToken=optional(x.body(),"supabaseAccessToken",16384);
                ServerRequestIdentity.bindSupabaseAccessToken(emailAccessToken);
                ServerEmailOutboxService.bindRequestConnection(connection);
                ServerEmailOutboxService.QueueResult queued;
                try {
                    String recipient=optional(x.body(),"recipient",500);
                    boolean requireEnabled=x.body().has("requireEnabled")&&x.body().get("requireEnabled").getAsBoolean();
                    queued=switch(action) {
                        case "SALE_RECEIPT" -> ServerEmailOutboxService.queueSaleReceipt(requiredInt(x.body(),"saleId"),recipient,requireEnabled);
                        case "CUSTOM_ORDER_CONFIRMATION" -> ServerEmailOutboxService.queueCustomOrderConfirmation(required(x.body(),"orderNumber",100),requireEnabled);
                        case "ACCOUNT_PAYMENT_RECEIPT" -> ServerEmailOutboxService.queueAccountPaymentReceipt(
                                GSON.fromJson(x.body().get("receipt"),Receipt.AccountPaymentReceiptData.class),recipient,requireEnabled);
                        case "QUOTATION" -> ServerEmailOutboxService.queueQuotation(requiredLong(x.body(),"documentId"),recipient,requireEnabled);
                        case "INVOICE" -> ServerEmailOutboxService.queueInvoice(requiredLong(x.body(),"documentId"),recipient,requireEnabled);
                        case "DELIVERY_BILL" -> ServerEmailOutboxService.queueDeliveryBill(requiredLong(x.body(),"documentId"),recipient,requireEnabled);
                        case "BALANCE_SHEET" -> ServerEmailOutboxService.queueBalanceSheetSubmission(requiredLong(x.body(),"submissionId"),
                                x.body().has("revisionNo")?x.body().get("revisionNo").getAsInt():0);
                        default -> throw new ApiException(400,"VALIDATION_ERROR","The email document type is invalid.",false);
                    };
                } finally { ServerEmailOutboxService.clearRequestConnection(); ServerRequestIdentity.clear(); }
                Map<String,Object> result=Map.of("result",queued);
                completeIdempotency(connection,device.deviceId(),key,result);
                connection.commit();
                if(queued.queued())ServerEmailOutboxService.processOneAsync(queued.outboxId(),emailAccessToken);
                return ApiResult.ok(result);
            } catch(Exception ex){connection.rollback();throw ex;}
            finally{ServerEmailOutboxService.clearRequestConnection();ServerRequestIdentity.clear();connection.setAutoCommit(true);}
        }
    }

    private void requireEmailPermission(Connection connection,int userId,String action)throws Exception{
        switch(action){
            case "SALE_RECEIPT" -> requireAnyPermission(connection,userId,"MAKE_SALE","VIEW_SALES","PROCESS_RETURNS");
            case "CUSTOM_ORDER_CONFIRMATION" -> requireAnyPermission(connection,userId,"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS");
            case "ACCOUNT_PAYMENT_RECEIPT" -> requireAnyPermission(connection,userId,"CUSTOMER_ACCOUNTS");
            case "QUOTATION","INVOICE","DELIVERY_BILL" -> requireAnyPermission(connection,userId,"QUOTATIONS_ORDERS","CREATE_QUOTATION");
            case "BALANCE_SHEET" -> requireAnyPermission(connection,userId,"BALANCE_SHEET");
            default -> throw new ApiException(400,"VALIDATION_ERROR","The email document type is invalid.",false);
        }
    }

    private ApiResult sendWhatsApp(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal device=authenticateDevice(x.exchange());SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        String type=required(x.body(),"documentType",50),key=requireIdempotencyKey(x,"A valid idempotency key is required to send WhatsApp."),operation="whatsapp.send."+type.toLowerCase(java.util.Locale.ROOT)+".v1",hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireEmailPermission(c,session.userId(),type);Map<String,Object>prior=loadIdempotentResult(c,device.deviceId(),key,operation,hash);if(prior!=null){c.commit();return ApiResult.ok(prior);}WhatsAppService.SendResult sent;
            try{sent=ServerWhatsAppService.send(c,type,requiredLong(x.body(),"documentId"),session.userId(),session.locationId());}catch(ServerWhatsAppService.Rule rule){throw new ApiException(rule.status,rule.code,rule.getMessage(),false);}Map<String,Object>result=Map.of("result",sent);completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(Exception ex){c.rollback();throw ex;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult whatsAppConfiguration(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){requireAnyPermission(c,s.userId(),"LOCATION_MANAGEMENT");return ApiResult.ok(ServerWhatsAppService.loadConfiguration(c,requiredInt(x.body(),"locationId")));}}
    private ApiResult saveWhatsAppConfiguration(RequestContext x)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required to save WhatsApp settings."),hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{requireAnyPermission(c,s.userId(),"LOCATION_MANAGEMENT");Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,"whatsapp.configuration.save.v1",hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result;try{result=ServerWhatsAppService.saveConfiguration(c,requiredInt(x.body(),"locationId"),x.body());}catch(ServerWhatsAppService.Rule r){throw new ApiException(r.status,r.code,r.getMessage(),false);}completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}

    private static List<Long> longList(JsonObject body,String key){
        if(!body.has(key)||body.get(key).isJsonNull())return List.of();Long[]values=GSON.fromJson(body.get(key),Long[].class);return values==null?List.of():List.of(values);
    }
    private ApiResult autoScheduleGenerate(RequestContext x) throws Exception {
        return scheduleRead(x, (c, d, s) -> {
            JsonObject body = x.body();
            Integer[] ids = GSON.fromJson(body.get("employeeIds"), Integer[].class);
            var selected = ids == null ? null : new java.util.LinkedHashSet<>(List.of(ids));
            var proposal = ServerEmployeeAutoScheduleService.generateRangeWithLunchSettings(
                    requiredInt(body, "locationId"), date(body, "start"), date(body, "end"), selected,
                    ServerEmployeeAutoScheduleService.parseFirstLunchStarts(body.get("firstLunchStarts")),
                    ServerEmployeeAutoScheduleService.parseMinimumWorkingByDate(body.get("minimumWorkingByDate")));
            return Map.of("proposal", LanAutoScheduleProposalService.store(c, d.deviceId(), s.userId(), s.locationId(), proposal));
        });
    }
    private ApiResult autoScheduleApply(RequestContext x)throws Exception{return scheduleMutation(x,"schedule.auto-apply.v1",(c,d,s)->{ServerEmployeeAutoScheduleService.AutoScheduleProposal requested=GSON.fromJson(x.body().get("proposal"),ServerEmployeeAutoScheduleService.AutoScheduleProposal.class);if(requested==null||requested.proposalId()==null)throw new ApiException(400,"VALIDATION_ERROR","An automatic schedule proposal is required.",false);ServerEmployeeAutoScheduleService.AutoScheduleProposal trusted;try{trusted=LanAutoScheduleProposalService.consume(c,d.deviceId(),s.userId(),s.locationId(),requested.proposalId());}catch(IllegalStateException e){throw new ApiException(409,"SCHEDULE_PROPOSAL_INVALID",e.getMessage(),false);}return Map.of("applied",ServerEmployeeAutoScheduleService.apply(c,trusted));});}
    private ApiResult scheduleMutation(RequestContext x,String operation,ScheduleOperation action)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this schedule change."),hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}bindSchedule(c,s);Map<String,Object>result;try{result=action.run(c,d,s);}finally{clearScheduleContext();}completeIdempotency(c,d.deviceId(),key,result);c.commit();c.setAutoCommit(true);SyncWorker.runOnceNow();return ApiResult.ok(result);}catch(ServerEmployeeAutoScheduleService.LunchReplanConflict e){c.rollback();throw new ApiException(409,"LUNCH_COVERAGE_REQUIRED",e.getMessage(),false);}catch(SQLException e){c.rollback();throw new ApiException(409,"SCHEDULE_CHANGE_REJECTED","The schedule change could not be completed.",false);}catch(Exception e){c.rollback();throw e;}finally{clearScheduleContext();c.setAutoCommit(true);}}}
    private void bindSchedule(Connection c,SessionPrincipal s)throws Exception{Set<String>p=Set.copyOf(loadPermissions(c,s.userId()));AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());String name=displayName(u);ServerEmployeeScheduleService.bindRequest(s.userId(),s.locationId(),name,p);ServerEmployeeAutoScheduleService.bindRequest(s.userId(),s.locationId(),name,p);}
    private static void clearScheduleContext(){ServerEmployeeAutoScheduleService.clearRequest();ServerEmployeeScheduleService.clearRequest();}
    private static java.time.LocalDate date(JsonObject b,String k)throws ApiException{try{return java.time.LocalDate.parse(required(b,k,40));}catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(400,"VALIDATION_ERROR",k+" is invalid.",false);}}
    private static java.time.LocalTime time(JsonObject b,String k)throws ApiException{try{return java.time.LocalTime.parse(required(b,k,40));}catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(400,"VALIDATION_ERROR",k+" is invalid.",false);}}
    private static UUID uuid(JsonObject b,String k,boolean required)throws ApiException{String v=required?required(b,k,80):optional(b,k,80);if(v==null)return null;try{return UUID.fromString(v);}catch(Exception e){throw new ApiException(400,"VALIDATION_ERROR",k+" is invalid.",false);}}
    private ApiResult roleAdminState(RequestContext x)throws Exception{return roleAdminRead(x,(c,s)->LanRoleAdminService.state(c,s.userId()));}
    private ApiResult roleAdminSelected(RequestContext x)throws Exception{return roleAdminRead(x,(c,s)->LanRoleAdminService.selected(c,x.body(),s.userId()));}
    private ApiResult roleAdminSave(RequestContext x)throws Exception{return roleAdminMutation(x,"security.roles.save.v1",false);}
    private ApiResult roleAdminAdd(RequestContext x)throws Exception{return roleAdminMutation(x,"security.roles.add.v1",true);}
    private ApiResult roleAdminRead(RequestContext x,RoleAdminOperation op)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);try(Connection c=DB.getConnection()){SchemaContractService.requireLocalReady(c);try{return ApiResult.ok(op.run(c,s));}catch(LanRoleAdminService.RuleViolation e){throw new ApiException(e.status,e.code,e.getMessage(),false);}}}
    private ApiResult roleAdminMutation(RequestContext x,String operation,boolean add)throws Exception{requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);String key=requireIdempotencyKey(x,"A valid idempotency key is required for this role change."),hash=LanSecurity.sha256(GSON.toJson(x.body()));try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{Map<String,Object>old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(old!=null){c.commit();return ApiResult.ok(old);}Map<String,Object>result=add?LanRoleAdminService.add(c,x.body(),s.userId(),s.locationId(),d.deviceId()):LanRoleAdminService.save(c,x.body(),s.userId(),s.locationId(),d.deviceId());completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);}catch(LanRoleAdminService.RuleViolation e){c.rollback();throw new ApiException(e.status,e.code,e.getMessage(),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}}

    private ApiResult phoneMinutesHistory(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(Map.of("sales",PhoneMinutesService.history(c,x.body(),s.userId(),s.locationId())));}catch(LanCustomerAccountService.RuleViolation e){throw apiException(e);}catch(SQLException e){if("22023".equals(e.getSQLState()))throw new ApiException(400,"VALIDATION_ERROR",e.getMessage(),false);throw e;}}
    }
    private ApiResult phoneMinutesMutation(RequestContext x,boolean reverse)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"An idempotency key is required for minutes sales."),hash=LanSecurity.sha256(GSON.toJson(x.body())),operation=reverse?"phone-minutes.reverse.v1":"phone-minutes.create.v1";
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try {
            requireAnyPermission(c,s.userId(),"CUSTOMER_ACCOUNTS");if(reverse)requireAnyPermission(c,s.userId(),"REVERSE_PHONE_MINUTES");
            Map<String,Object> previous=loadIdempotentResult(c,d.deviceId(),key,operation,hash);if(previous!=null){c.commit();return ApiResult.ok(previous);}
            AuthenticatedUser u=loadUser(c,s.userId(),s.locationId());
            var result=reverse?PhoneMinutesService.reverse(c,x.body(),d.deviceId(),s.userId(),displayName(u),s.locationId()):PhoneMinutesService.create(c,x.body(),d.deviceId(),s.userId(),displayName(u),s.locationId());
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(LanCustomerAccountService.RuleViolation e){c.rollback();throw apiException(e);}catch(SQLException e){c.rollback();if("22023".equals(e.getSQLState()))throw new ApiException(409,"MINUTES_REJECTED",e.getMessage(),false);throw e;}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult customerAccountList(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(Map.of("accounts",LanCustomerAccountService.list(c,session.userId(),session.locationId())));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerFiles(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        var device=authenticateDevice(context.exchange());
        var session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){
            c.setAutoCommit(false);
            try {
                var result=CustomerFiles.handle(c,session.userId(),session.locationId(),context.body());
                c.commit();
                return ApiResult.ok(result);
            } catch(Exception e){
                c.rollback();
                if(e instanceof LanCustomerAccountService.RuleViolation r)throw apiException(r);
                if(e instanceof IllegalArgumentException)throw new ApiException(400,"CUSTOMER_FILE",e.getMessage(),false);
                throw e;
            } finally {c.setAutoCommit(true);}
        }
    }
    private ApiResult customerAccountDetails(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);int id=requiredInt(context.body(),"customerId");
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanCustomerAccountService.details(c,id,session.userId(),session.locationId()));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerAccountTransactions(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);int id=requiredInt(context.body(),"customerId");
        try(Connection c=DB.getConnection()){try{LanCustomerAccountService.requireVisible(c,id,session.locationId());return ApiResult.ok(LanCustomerAccountService.transactions(c,id,session.userId(),session.locationId()));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerAccountPayments(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);int id=requiredInt(context.body(),"customerId");
        try(Connection c=DB.getConnection()){try{LanCustomerAccountService.requireVisible(c,id,session.locationId());return ApiResult.ok(LanCustomerAccountService.payments(c,id,session.userId()));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerAccountOpenBalances(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);int id=requiredInt(context.body(),"customerId");
        boolean includeItems=context.body().has("includeItems")&&context.body().get("includeItems").getAsBoolean();
        try(Connection c=DB.getConnection()){try{LanCustomerAccountService.requireVisible(c,id,session.locationId());return ApiResult.ok(Map.of("balances",LanCustomerAccountService.openBalances(c,id,session.userId(),includeItems)));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerAccountPaymentReceipt(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);int customerId=requiredInt(context.body(),"customerId");
        long transactionId=requiredLong(context.body(),"transactionId");
        try(Connection c=DB.getConnection()){try{LanCustomerAccountService.requireVisible(c,customerId,session.locationId());return ApiResult.ok(LanCustomerAccountService.receipt(c,customerId,transactionId,session.userId()));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerAccountCardAudit(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){try{return ApiResult.ok(LanCustomerAccountService.auditCardOutput(c,context.body(),device.deviceId(),session.userId()));}
            catch(LanCustomerAccountService.RuleViolation ex){throw apiException(ex);}}
    }
    private ApiResult customerAccountCardIssue(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            Map<String,Object> result=LanCustomerAccountService.issueCard(c,context.body(),device.deviceId(),session.userId());
            c.commit();return ApiResult.ok(result);
        }catch(LanCustomerAccountService.RuleViolation ex){c.rollback();throw apiException(ex);}catch(Exception ex){c.rollback();throw ex;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult mergeCustomerAccounts(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String action=required(context.body(),"action",20);
        try(Connection c=DB.getConnection()) {c.setAutoCommit(false);try {
            CustomerAccountMergeService.requireAdmin(c,session.userId());
            if("PREVIEW".equals(action)) {
                var preview=CustomerAccountMergeService.preview(c,session.userId());c.commit();
                return ApiResult.ok(preview);
            }
            if(!"MERGE".equals(action))throw new ApiException(400,"VALIDATION_ERROR","Choose preview or merge.",false);
            String key=requireIdempotencyKey(context,"An idempotency key is required to merge customer accounts.");
            String hash=LanSecurity.sha256(GSON.toJson(context.body())),operation="customer-accounts.merge.v1";
            Map<String,Object> previous=loadIdempotentResult(c,device.deviceId(),key,operation,hash);
            if(previous!=null){c.commit();return ApiResult.ok(previous);}
            var merged=CustomerAccountMergeService.merge(c,session.userId(),required(context.body(),"fingerprint",64));
            Map<String,Object> result=Map.of("groupsMerged",merged.groupsMerged(),"accountsRetired",merged.accountsRetired());
            completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(SQLException ex) {
            c.rollback();
            String message="A customer reference conflicts with this merge. No accounts were merged. Review website links and account references before retrying.";
            if("42501".equals(ex.getSQLState())||"40001".equals(ex.getSQLState())||"55000".equals(ex.getSQLState()))message=ex.getMessage();
            throw new ApiException("42501".equals(ex.getSQLState())?403:409,"CUSTOMER_MERGE_REJECTED",message,false);
        }catch(Exception ex){c.rollback();throw ex;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult saveCustomerAccount(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to save a customer account.");
        String hash=LanSecurity.sha256(GSON.toJson(context.body())),operation="customer-accounts.save.v1";
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            Map<String,Object>previous=loadIdempotentResult(c,device.deviceId(),key,operation,hash);
            if(previous!=null){c.commit();return ApiResult.ok(previous);}
            Map<String,Object>result=LanCustomerAccountService.save(c,context.body(),device.deviceId(),session.userId());
            completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(LanCustomerAccountService.RuleViolation ex){c.rollback();throw apiException(ex);}catch(SQLException ex){c.rollback();if(CustomerPhoneOwnership.isConflict(ex))throw new ApiException(409,"CUSTOMER_PHONE_IN_USE",CustomerPhoneOwnership.MESSAGE,false);throw ex;}catch(Exception ex){c.rollback();throw ex;}
        finally{c.setAutoCommit(true);}}
    }

    private ApiResult setCustomerCreditHold(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        int customerId = requiredInt(context.body(), "customerId");
        var hold = context.body().get("creditOnHold");
        if (hold == null || !hold.isJsonPrimitive() || !hold.getAsJsonPrimitive().isBoolean()) {
            throw new ApiException(400, "VALIDATION_ERROR", "Choose whether credit is on hold.", false);
        }
        String key = requireIdempotencyKey(context, "A valid idempotency key is required to change the credit hold.");
        String hash = LanSecurity.sha256(GSON.toJson(context.body()));
        try (Connection c = DB.getConnection()) {
            c.setAutoCommit(false);
            try {
                LanCustomerAccountService.require(c, session.userId(), "CUSTOMER_ACCOUNTS");
                LanCustomerAccountService.require(c, session.userId(), "SET_CREDIT_LIMIT");
                Map<String,Object> previous = loadIdempotentResult(c, device.deviceId(), key,
                        "customer-accounts.credit-hold.v1", hash);
                if (previous != null) {
                    c.commit();
                    return ApiResult.ok(previous);
                }
                Map<String,Object> result = LanCustomerAccountService.setCreditHold(c, customerId,
                        hold.getAsBoolean(), device.deviceId(), session.userId(), session.locationId());
                completeIdempotency(c, device.deviceId(), key, result);
                c.commit();
                return ApiResult.ok(result);
            } catch (LanCustomerAccountService.RuleViolation ex) {
                c.rollback();
                throw apiException(ex);
            } catch (Exception ex) {
                c.rollback();
                throw ex;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private ApiResult adjustCustomerAccount(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to record an account adjustment.");
        String hash=LanSecurity.sha256(GSON.toJson(context.body())),operation="customer-accounts.adjust.v1";
        try(Connection c=DB.getConnection()){c.setAutoCommit(false);try{
            Map<String,Object>previous=loadIdempotentResult(c,device.deviceId(),key,operation,hash);
            if(previous!=null){c.commit();return ApiResult.ok(previous);}
            AuthenticatedUser user=loadUser(c,session.userId(),session.locationId());
            Map<String,Object>result=LanCustomerAccountService.adjust(c,context.body(),device.deviceId(),session.userId(),displayName(user),session.locationId());
            completeIdempotency(c,device.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(LanCustomerAccountService.RuleViolation ex){c.rollback();throw apiException(ex);}catch(Exception ex){c.rollback();throw ex;}
        finally{c.setAutoCommit(true);}}
    }

    private ApiResult workstationSettings(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            connection.setAutoCommit(false);
            try {
                Map<String,Object> result=LanWorkstationSettingsService.load(
                        connection,device.deviceId(),session.userId(),session.locationId());
                connection.commit();
                return ApiResult.ok(result);
            } catch(LanWorkstationSettingsService.RuleViolation ex) {
                connection.rollback();
                throw apiException(ex);
            } catch(Exception ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    private ApiResult updateWorkstationDeviceCode(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String code=required(context.body(),"deviceCode",40);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(LanWorkstationSettingsService.updateDeviceCode(connection,device.deviceId(),session.userId(),code));}
            catch(LanWorkstationSettingsService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult updateWorkstationTimezone(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String timezone=required(context.body(),"timezone",100);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(LanWorkstationSettingsService.updateTimezone(connection,session.userId(),session.locationId(),timezone));}
            catch(LanWorkstationSettingsService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult syncStatus(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            try { return ApiResult.ok(LanSyncAdminService.status(connection, session.userId())); }
            catch (LanSyncAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult mobileItemWebStatus(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){requireMobileQrAccess(c,s,d,context.exchange());return ApiResult.ok(mobileStatus(c,null,null));}
    }

    private ApiResult mobileItemWebStart(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireMobileControl(c,s,d,context.exchange());LanApiSchemaInstaller.ensureSchema(c);
            UUID generation=UUID.randomUUID();
            try(PreparedStatement p=c.prepareStatement("""
                UPDATE mobile_item_web_runtime SET enabled=TRUE,generation=?,changed_by_user_id=?,changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1
                """)){p.setObject(1,generation);p.setInt(2,s.userId());p.executeUpdate();}
            revokeMobileAccess(c);try{startMobileItemWeb();}catch(Exception ex){try(PreparedStatement p=c.prepareStatement("UPDATE mobile_item_web_runtime SET enabled=FALSE,generation=gen_random_uuid(),changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1")){p.executeUpdate();}throw ex;}auditSecurity(c,"MOBILE_ITEM_WEB_STARTED",d.deviceId(),s.userId(),"Mobile item UI and API started on the store LAN");return ApiResult.ok(mobileStatus(c,null,null));
        }
    }

    private ApiResult mobileItemWebStop(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireMobileControl(c,s,d,context.exchange());try(PreparedStatement p=c.prepareStatement("UPDATE mobile_item_web_runtime SET enabled=FALSE,generation=gen_random_uuid(),changed_by_user_id=?,changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1")){p.setInt(1,s.userId());p.executeUpdate();}
            revokeMobileAccess(c);stopMobileItemWeb();auditSecurity(c,"MOBILE_ITEM_WEB_STOPPED",d.deviceId(),s.userId(),"Mobile item UI and API stopped; browser access revoked");return ApiResult.ok(mobileStatus(c,null,null));
        }
    }

    private ApiResult employeeWebAdmin(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            requireMobileControl(c,s,d,context.exchange());
            if(ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY)
                throw new ApiException(409,"SERVER_ROLE_INACTIVE",ServerRoleGuard.safeMessage(),false);
            c.setAutoCommit(false);
            try {
                Map<String,Object> result=EmployeeWebAdminService.execute(c,s.userId(),context.body());
                c.commit();return ApiResult.ok(result);
            } catch(IllegalArgumentException e) {
                c.rollback();throw new ApiException(400,"VALIDATION_ERROR",e.getMessage(),false);
            } catch(Exception e) {c.rollback();throw e;} finally {c.setAutoCommit(true);}
        }
    }

    private ApiResult schedulerWebStatus(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){requireSchedulerQrAccess(c,s,d,context.exchange());return ApiResult.ok(schedulerWebStatus(c));}
    }

    private ApiResult schedulerWebStart(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireMobileControl(c,s,d,context.exchange());if(ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY)throw new ApiException(409,"SERVER_ROLE_INACTIVE",ServerRoleGuard.safeMessage(),false);LanApiSchemaInstaller.ensureSchema(c);
            c.setAutoCommit(false);try{
            try(PreparedStatement p=c.prepareStatement("UPDATE scheduler_web_runtime SET enabled=TRUE,generation=gen_random_uuid(),changed_by_user_id=?,changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1")){p.setInt(1,s.userId());p.executeUpdate();}
            revokeSchedulerWebSessions(c);auditSecurity(c,"SCHEDULER_WEB_STARTED",d.deviceId(),s.userId(),"Owner scheduler web app enabled from the active store server");
            Map<String,Object> status=schedulerWebStatus(c);c.commit();return ApiResult.ok(status);
            }catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}
        }
    }

    private ApiResult schedulerWebStop(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireMobileControl(c,s,d,context.exchange());
            c.setAutoCommit(false);try{
            try(PreparedStatement p=c.prepareStatement("UPDATE scheduler_web_runtime SET enabled=FALSE,generation=gen_random_uuid(),gateway_running=FALSE,changed_by_user_id=?,changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1")){p.setInt(1,s.userId());p.executeUpdate();}
            revokeSchedulerWebSessions(c);auditSecurity(c,"SCHEDULER_WEB_STOPPED",d.deviceId(),s.userId(),"Owner scheduler web app disabled; browser sessions revoked");
            Map<String,Object> status=schedulerWebStatus(c);c.commit();return ApiResult.ok(status);
            }catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}
        }
    }

    private Map<String,Object> schedulerWebStatus(Connection c)throws SQLException{
        try(PreparedStatement p=c.prepareStatement("SELECT enabled,gateway_running AND gateway_heartbeat_at>CURRENT_TIMESTAMP-INTERVAL '10 seconds',COALESCE(public_origin,''),changed_at FROM scheduler_web_runtime WHERE runtime_id=1");ResultSet r=p.executeQuery()){
            if(!r.next())return Map.of("enabled",false,"running",false,"url","","port",SchedulerWebServer.DEFAULT_PORT);
            Map<String,Object> out=new LinkedHashMap<>();out.put("enabled",r.getBoolean(1));out.put("running",r.getBoolean(2));out.put("url",r.getString(3));out.put("port",SchedulerWebServer.DEFAULT_PORT);out.put("changedAt",r.getTimestamp(4).toInstant().toString());return out;
        }
    }

    private static void revokeSchedulerWebSessions(Connection c)throws SQLException{
        try(Statement s=c.createStatement()){s.executeUpdate("UPDATE scheduler_web_sessions SET revoked_at=CURRENT_TIMESTAMP WHERE revoked_at IS NULL");}
    }

    private ApiResult mobileItemWebActivation(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());
        SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){requireMobileQrAccess(c,s,d,context.exchange());if(mobileItemWebServer==null)throw new ApiException(409,"MOBILE_WEB_STOPPED","Ask a device manager at the server to start the mobile item web app first.",false);return ApiResult.ok(createMobileActivation(c,s.userId()));}
    }

    private ApiResult mobileItemPhotoHandoff(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");
            MobileItemWebServer web=mobileItemWebServer;if(web==null)throw new ApiException(409,"MOBILE_WEB_STOPPED","Start the Mobile Item Web App before sending a photo request to a phone.",false);
            String targetType=required(context.body(),"targetType",20);long targetId=requiredLong(context.body(),"targetId");Map<String,Object> result=web.issuePhotoHandoff(targetType,targetId,s.userId());
            auditSecurity(c,"CUSTOM_ITEM_PHONE_PHOTO_QR_ISSUED",d.deviceId(),s.userId(),"Issued phone photo QR for "+targetType+" ID "+targetId);return ApiResult.ok(result);
        }
    }

    private ApiResult mobileItemPhotoHandoffStatus(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal d=authenticateDevice(context.exchange());SessionPrincipal s=authenticateSession(context.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireAnyPermission(c,s.userId(),"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");
            MobileItemWebServer web=mobileItemWebServer;if(web==null)throw new ApiException(409,"MOBILE_WEB_STOPPED","The Mobile Item Web App is not running.",false);
            UUID handoffId;try{handoffId=UUID.fromString(required(context.body(),"handoffId",80));}catch(IllegalArgumentException e){throw new ApiException(400,"VALIDATION_ERROR","A valid photo request ID is required.",false);}
            return ApiResult.ok(web.photoHandoffStatus(handoffId,s.userId()));
        }
    }

    private void requireMobileQrAccess(Connection c,SessionPrincipal s,DevicePrincipal d,HttpExchange exchange)throws Exception{
        if(hasPermission(c,s.userId(),"NEW_ITEM"))return;
        if(!d.remoteAdmin()&&hasPermission(c,s.userId(),"RECEIVING_INVENTORY"))return;
        if(!d.remoteAdmin()&&(hasPermission(c,s.userId(),"ORDERS_MANAGER_DASHBOARD")||hasPermission(c,s.userId(),"MANAGE_CUSTOM_ORDERS")||hasPermission(c,s.userId(),"RECORD_CUSTOM_ORDER_SPOILS")||hasPermission(c,s.userId(),"REVERSE_CUSTOM_ORDER_SPOILS")))return;
        requireMobileControl(c,s,d,exchange);
    }

    private void requireSchedulerQrAccess(Connection c,SessionPrincipal s,DevicePrincipal d,HttpExchange exchange)throws Exception{
        if(!d.remoteAdmin()&&hasPermission(c,s.userId(),"ACCESS_SCHEDULER_WEB")
                &&hasPermission(c,s.userId(),"VIEW_EMPLOYEE_SCHEDULE"))return;
        requireMobileControl(c,s,d,exchange);
    }

    private void requireMobileControl(Connection c,SessionPrincipal s,DevicePrincipal d,HttpExchange exchange)throws Exception{
        requireAnyPermission(c,s.userId(),"DEVICE_MANAGEMENT");
        if(DatabaseConfig.load().mode()!=DatabaseMode.SERVER||d.remoteAdmin()||!isLocalAddress(exchange.getRemoteAddress().getAddress()))throw new ApiException(403,"SERVER_CONSOLE_REQUIRED","The mobile item web app can be controlled only from the active store server.",false);
        if(ServerRoleGuard.state()==ServerRoleGuard.State.RETIRED||ServerRoleGuard.state()==ServerRoleGuard.State.FENCED||ServerRoleGuard.state()==ServerRoleGuard.State.STANDBY)throw new ApiException(409,"SERVER_ROLE_INACTIVE",ServerRoleGuard.safeMessage(),false);
    }
    private static boolean isLocalAddress(java.net.InetAddress address)throws java.net.SocketException{
        if(address==null||address.isLoopbackAddress())return true;
        java.util.Enumeration<java.net.NetworkInterface> interfaces=java.net.NetworkInterface.getNetworkInterfaces();
        while(interfaces.hasMoreElements()){java.util.Enumeration<java.net.InetAddress> addresses=interfaces.nextElement().getInetAddresses();while(addresses.hasMoreElements())if(address.equals(addresses.nextElement()))return true;}
        return false;
    }

    private synchronized void startMobileItemWeb()throws Exception{if(mobileItemWebServer==null){mobileItemWebServer=MobileItemWebServer.start(tlsIdentity,this);mobileWebRevision=LanTlsIdentity.mobileWebRevision();}}
    /** Reload only browser listeners; retain register TLS, LAN API and device approvals. */
    public synchronized void refreshMobileWebIdentity()throws Exception{
        if(mobileItemWebServer==null||java.util.Objects.equals(mobileWebRevision,LanTlsIdentity.mobileWebRevision()))return;
        LanTlsIdentity.mobileWebSslContext(tlsIdentity); // Validate the replacement before stopping a working listener.
        stopMobileItemWeb();startMobileItemWeb();
    }
    public synchronized void refreshManagedStorefront()throws Exception{
        if(!storefrontStopped&&ServerRoleGuard.state()==ServerRoleGuard.State.PRIMARY&&!StorefrontConfig.hasExplicitSettings())
            storefrontRuntime=StorefrontRuntime.refreshManaged();
    }
    private synchronized void controlStorefront(String action)throws Exception{
        storefrontStopped=action.equals("STOP");
        if(!action.equals("START")&&storefrontRuntime!=null){storefrontRuntime.close();storefrontRuntime=null;}
        if(!storefrontStopped&&storefrontRuntime==null){
            storefrontRuntime=StorefrontRuntime.startIfConfigured();
            if(storefrontRuntime==null)throw new ApiException(409,"WEBSITE_SETUP_REQUIRED","The website has not completed setup. Check storefront provisioning.",false);
        }
    }
    private synchronized void stopMobileItemWeb(){if(mobileItemWebServer!=null){mobileItemWebServer.close();mobileItemWebServer=null;}}
    private void restoreMobileItemWebIfEnabled(){try(Connection c=DB.getConnection()){LanApiSchemaInstaller.ensureSchema(c);try(PreparedStatement p=c.prepareStatement("SELECT enabled FROM mobile_item_web_runtime WHERE runtime_id=1");ResultSet r=p.executeQuery()){if(r.next()&&r.getBoolean(1))startMobileItemWeb();}}catch(Exception e){WebStatusService.failed("mobile",e);System.err.println("Mobile item web app could not be restored: "+e.getMessage());}}
    private Map<String,Object> createMobileActivation(Connection c,int userId)throws Exception {
        throw new ApiException(409,"MOBILE_MANAGEMENT_REQUIRED","Open Device Management → Mobile Management to choose apps and pair a phone.",false);
    }
    private Map<String,Object> mobileStatus(Connection c,String activation,Instant expires)throws Exception{
        boolean enabled=false;try(PreparedStatement p=c.prepareStatement("SELECT enabled FROM mobile_item_web_runtime WHERE runtime_id=1");ResultSet r=p.executeQuery()){enabled=r.next()&&r.getBoolean(1);}
        Map<String,Object> out=new LinkedHashMap<>();out.put("enabled",enabled);out.put("running",mobileItemWebServer!=null);out.put("uiRunning",mobileItemWebServer!=null);out.put("apiRunning",mobileItemWebServer!=null);out.put("uiPort",MobileItemWebServer.UI_PORT);out.put("apiPort",MobileItemWebServer.API_PORT);out.put("url",mobileItemWebServer==null?"":mobileItemWebServer.url());if(activation!=null){out.put("activationUrl",activation);out.put("activationExpiresAt",expires.toString());}return out;
    }
    private static void revokeMobileAccess(Connection c)throws SQLException{try(Statement s=c.createStatement()){s.executeUpdate("UPDATE mobile_item_web_activations SET revoked_at=CURRENT_TIMESTAMP WHERE revoked_at IS NULL");s.executeUpdate("UPDATE mobile_item_web_sessions SET revoked_at=CURRENT_TIMESTAMP WHERE revoked_at IS NULL");}}

    private ApiResult runSync(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection connection = DB.getConnection()) {
            try { return ApiResult.ok(LanSyncAdminService.runNow(connection, session.userId())); }
            catch (LanSyncAdminService.RuleViolation ex) { throw apiException(ex); }
        }
    }

    private ApiResult resolveSyncConflict(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        long conflictId = requiredLong(context.body(), "conflictId");
        String key = requireIdempotencyKey(context, "A valid idempotency key is required to resolve a sync conflict.");
        String operation = "sync.resolve.v1";
        String hash = LanSecurity.sha256(GSON.toJson(context.body()));
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String,Object> previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
                if(previous!=null){connection.commit();return ApiResult.ok(previous);}
                Map<String,Object> result = LanSyncAdminService.resolve(connection, conflictId, session.userId());
                completeIdempotency(connection,device.deviceId(),key,result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanSyncAdminService.RuleViolation ex) { connection.rollback(); throw apiException(ex); }
            catch (Exception ex) { connection.rollback(); throw ex; }
            finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult variantSetupItems(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");DevicePrincipal d=authenticateDevice(x.exchange());SessionPrincipal session=authenticateSession(x.exchange(),d,true);
        Integer[] ids=GSON.fromJson(x.body().get("productIds"),Integer[].class);
        if(ids==null)throw new ApiException(400,"VALIDATION_ERROR","Select items.",false);
        try(Connection c=DB.getConnection()){
            try{return ApiResult.ok(Map.of("products",LanProductAdminService.variantSetupItems(c,java.util.Arrays.asList(ids),session.userId(),session.locationId())));}
            catch(LanProductAdminService.RuleViolation e){throw apiException(e);}
        }
    }
    private ApiResult productGroups(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST"); DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            try { return ApiResult.ok(ProductVariantService.list(c,session.userId(),session.locationId())); }
            catch(LanProductAdminService.RuleViolation e) { throw apiException(e); }
        }
    }
    private ApiResult itemCustomerAccess(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST");
        var device=authenticateDevice(x.exchange());
        var session=authenticateSession(x.exchange(),device,true);
        var body=x.body();
        try(var c=DB.getConnection()) {
            if(body.has("kind")) {
                String kind=required(body,"kind",16);
                long id=body.get("id").getAsLong();
                if("product".equals(kind)) requireAnyPermission(c,session.userId(),id==0?"NEW_ITEM":"EDIT_ITEM");
                else requireAnyPermission(c,session.userId(),"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");
                return ApiResult.ok(Map.of("editor",ItemCustomerAccess.editor(c,kind,id)));
            }
            Integer customer=body.has("customerId")?body.get("customerId").getAsInt():null;
            return ApiResult.ok(Map.of("filter",ItemCustomerAccess.filter(c,customer)));
        }
    }

    private ApiResult saveProductGroup(RequestContext x) throws Exception {
        requireMethod(x.exchange(),"POST"); DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A valid idempotency key is required to save variants.");
        String hash=LanSecurity.sha256(GSON.toJson(x.body()));
        try(Connection c=DB.getConnection()) { c.setAutoCommit(false);
            try {
                Map<String,Object> previous=loadIdempotentResult(c,d.deviceId(),key,"products.groups.save.v1",hash);
                if(previous!=null) { c.commit(); return ApiResult.ok(previous); }
                Map<String,Object> result=ProductVariantService.save(c,x.body(),d.deviceId(),session.userId(),
                        displayName(loadUser(c,session.userId(),session.locationId())),session.locationId());
                completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
            } catch(LanProductAdminService.RuleViolation e) {c.rollback();throw apiException(e);}
            catch(CatalogBarcodeService.ConflictException e) {c.rollback();throw new ApiException(409,"BARCODE_EXISTS",e.getMessage(),false);}
            catch(Exception e) {c.rollback();throw e;} finally {c.setAutoCommit(true);}
        }
    }

    private ApiResult createProduct(RequestContext context) throws Exception {
        return mutateProduct(context, true);
    }

    private ApiResult updateProduct(RequestContext context) throws Exception {
        return mutateProduct(context, false);
    }

    private ApiResult mutateProductLifecycle(RequestContext context,boolean archive)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required for this product change.");
        String operation=archive?"products.archive.v1":"products.restore.v1",hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){connection.setAutoCommit(false);try{
            Map<String,Object>previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
            if(previous!=null){connection.commit();return ApiResult.ok(previous);}
            Map<String,Object>result=LanProductAdminService.setArchived(connection,context.body(),device.deviceId(),session.userId(),session.locationId(),archive);
            completeIdempotency(connection,device.deviceId(),key,result);connection.commit();return ApiResult.ok(result);
        }catch(LanProductAdminService.RuleViolation ex){connection.rollback();throw apiException(ex);}
        catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}}
    }

    private ApiResult inlineUpdateProduct(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to edit inventory.");
        String operation="products.inline-update.v1",hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){connection.setAutoCommit(false);try{
            Map<String,Object> previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
            if(previous!=null){connection.commit();return ApiResult.ok(previous);}
            AuthenticatedUser user=loadUser(connection,session.userId(),session.locationId());
            Map<String,Object> result=LanProductAdminService.inlineUpdate(connection,context.body(),device.deviceId(),
                    session.userId(),displayName(user),session.locationId());
            completeIdempotency(connection,device.deviceId(),key,result);connection.commit();return ApiResult.ok(result);
        }catch(LanProductAdminService.RuleViolation ex){connection.rollback();throw apiException(ex);}
        catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}}
    }

    private ApiResult bulkArchiveProducts(RequestContext context)throws Exception{
        return bulkProductMutation(context,"products.bulk-archive.v1",true);
    }

    private ApiResult clearProductBarcodes(RequestContext context)throws Exception{
        return bulkProductMutation(context,"products.clear-barcodes.v1",false);
    }

    private ApiResult bulkProductMutation(RequestContext context,String operation,boolean archive)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required for this product change.");
        String hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){connection.setAutoCommit(false);try{
            Map<String,Object> previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
            if(previous!=null){connection.commit();return ApiResult.ok(previous);}
            Map<String,Object> result=archive
                    ?LanProductAdminService.bulkArchive(connection,context.body(),device.deviceId(),session.userId(),session.locationId())
                    :LanProductAdminService.clearBarcodes(connection,context.body(),device.deviceId(),session.userId(),session.locationId());
            completeIdempotency(connection,device.deviceId(),key,result);connection.commit();return ApiResult.ok(result);
        }catch(LanProductAdminService.RuleViolation ex){connection.rollback();throw apiException(ex);}
        catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}}
    }

    private ApiResult nonRoundedProductPrices(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("items",LanProductAdminService.nonRoundedPrices(connection,session.userId())));}
            catch(LanProductAdminService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult roundProductPrices(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String key=requireIdempotencyKey(context,"A valid idempotency key is required to update item prices.");
        String operation="products.round-prices.v1",hash=LanSecurity.sha256(GSON.toJson(context.body()));
        try(Connection connection=DB.getConnection()){connection.setAutoCommit(false);try{
            Map<String,Object> previous=loadIdempotentResult(connection,device.deviceId(),key,operation,hash);
            if(previous!=null){connection.commit();return ApiResult.ok(previous);}
            Map<String,Object> result=LanProductAdminService.updateRoundedPrices(connection,context.body(),device.deviceId(),session.userId(),session.locationId());
            completeIdempotency(connection,device.deviceId(),key,result);connection.commit();return ApiResult.ok(result);
        }catch(LanProductAdminService.RuleViolation ex){connection.rollback();throw apiException(ex);}
        catch(Exception ex){connection.rollback();throw ex;}finally{connection.setAutoCommit(true);}}
    }

    private ApiResult mutateProduct(RequestContext context, boolean create) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String key = requireIdempotencyKey(context, "A valid idempotency key is required to save an item.");
        String operation = create ? "products.create.v1" : "products.update.v1";
        String hash = LanSecurity.sha256(GSON.toJson(context.body()));
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(), key, operation, hash);
                if (previous != null) { connection.commit(); return ApiResult.ok(previous); }
                AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
                Map<String, Object> result = create
                        ? LanProductAdminService.create(connection, context.body(), device.deviceId(),
                            session.userId(), displayName(user), session.locationId())
                        : LanProductAdminService.update(connection, context.body(), device.deviceId(),
                            session.userId(), displayName(user), session.locationId());
                completeIdempotency(connection, device.deviceId(), key, result);
                connection.commit(); return ApiResult.ok(result);
            } catch (LanProductAdminService.RuleViolation ex) { connection.rollback(); throw apiException(ex); }
            catch (CatalogBarcodeService.ConflictException ex) { connection.rollback(); throw new ApiException(409,"BARCODE_EXISTS",ex.getMessage(),false); }
            catch (Exception ex) { connection.rollback(); throw ex; }
            finally { connection.setAutoCommit(true); }
        }
    }

    private ApiResult storefrontStatus(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection c=DB.getConnection()){
            StorefrontAdminService.require(c,session.userId(),"VIEW_SALES");
            return ApiResult.ok(StorefrontAdminService.websiteStatus(c,session.locationId()));
        }
    }

    private ApiResult imageCoverage(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            List<Map<String,Object>> rows = new ArrayList<>();
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT product_id,image_kind,image_reference,pixel_width,pixel_height FROM product_image_coverage ORDER BY product_id,image_kind")) {
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) rows.add(Map.of("productId", r.getLong(1),
                            "kind", r.getString(2), "reference", r.getString(3),
                            "width", r.getInt(4), "height", r.getInt(5)));
                }
            }
            List<Map<String,Object>> products = new ArrayList<>();
            try (PreparedStatement p = c.prepareStatement("""
                    SELECT product_id,name,image_url,additional_image_urls::text
                    FROM products WHERE is_active=TRUE AND sku<>'SMARTSTOCK-MISC' ORDER BY product_id
                    """)) {
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        Map<String,Object> product = new LinkedHashMap<>();
                        product.put("productId", r.getLong(1));
                        product.put("name", r.getString(2));
                        product.put("imageUrl", r.getString(3));
                        product.put("additionalImageUrls", CatalogPhotoGalleryService.parse(r.getString(4)));
                        products.add(product);
                    }
                }
            }
            List<Map<String,Object>> drafts=new ArrayList<>();
            try(var p=c.prepareStatement("SELECT product_id,image_kind,decision FROM product_ad_drafts");var r=p.executeQuery()) {
                while(r.next())drafts.add(Map.of("productId",r.getLong(1),"kind",r.getString(2),"decision",r.getString(3)));
            }
            return ApiResult.ok(Map.of("images", rows, "products", products,"drafts",drafts));
        }
    }

    private static ProductAdDraftStore.Reviewer adReviewer(JsonObject body,SessionPrincipal session) throws ApiException {
        try {
            return new ProductAdDraftStore.Reviewer(session.sessionId(),UUID.fromString(required(body,"reviewClaim",36)));
        } catch(IllegalArgumentException invalid) {
            throw new ApiException(400,"INVALID_CLAIM","Refresh the ad review.",false);
        }
    }

    private ApiResult adDraft(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        String action=required(context.body(),"action",16);
        try(Connection c=DB.getConnection()) {
            requireAnyPermission(c,session.userId(),"EDIT_ITEM");
            if("batch".equals(action)||"releaseBatch".equals(action)) {
                var owner=adReviewer(context.body(),session);
                c.setAutoCommit(false);
                try {
                    ProductAdDraftStore.Batch result;
                    if("releaseBatch".equals(action)) {
                        ProductAdDraftStore.releaseBatch(c,owner);
                        result=new ProductAdDraftStore.Batch(List.of(),false);
                    } else result=ProductAdDraftStore.batch(c,owner);
                    c.commit();
                    return ApiResult.ok(Map.of("drafts",result.drafts(),"waiting",result.waiting()));
                } catch(Exception error) {c.rollback();throw error;}
                finally {c.setAutoCommit(true);}
            }
            if("list".equals(action)) {
                String decision=required(context.body(),"decision",16);
                if(!Set.of("pending","approved","rejected").contains(decision))throw new ApiException(400,"INVALID_DRAFT","Choose a review status.",false);
                return ApiResult.ok(Map.of("drafts",ProductAdDraftStore.queue(c,decision)));
            }
            long id=requiredStudioId(context.body());
            String kind=required(context.body(),"kind",32);
            c.setAutoCommit(false);
            try {
                ProductAdDraftStore.lockProduct(c,id);
                if("release".equals(action)) {
                    ProductAdDraftStore.release(c,id,kind,adReviewer(context.body(),session));
                    c.commit();
                    return ApiResult.ok(Map.of("released",true));
                }
                boolean claim="claim".equals(action);
                boolean save="save".equals(action);
                var reviewer="load".equals(action)?null:adReviewer(context.body(),session);
                if("reject".equals(action))ProductAdDraftStore.requireClaim(c,id,kind,reviewer);
                if(save) {
                    ProductAdDraftStore.checkProductOwner(c,id,reviewer);
                    byte[] png=ProductAdDraftStore.canonical(kind,Base64.getDecoder().decode(required(context.body(),"bytesBase64",MAX_CLOUD_FILE_BODY_BYTES)));
                    ProductAdDraftStore.save(c,id,kind,requiredNonNegativeLong(context.body(),"revision"),session.userId(),png);
                } else if("reject".equals(action)) {
                    ProductAdDraftStore.decide(c,id,kind,requiredNonNegativeLong(context.body(),"revision"),session.userId(),"rejected",required(context.body(),"rejectionReason",2000));
                } else if(!claim && !"load".equals(action)) throw new IllegalArgumentException("Unknown draft action.");
                var draft=ProductAdDraftStore.load(c,id,kind);
                long expected=claim?requiredNonNegativeLong(context.body(),"revision"):0;
                if(expected>0) {
                    ProductAdDraftStore.check(draft,expected,true);
                    ProductAdDraftStore.requireClaim(c,id,kind,reviewer);
                } else if(draft!=null && "pending".equals(draft.decision())) {
                    if(!claim && !save)
                        throw new ApiException(409,"AD_RESERVED","Open this pending ad with an updated review window.",false);
                    if(!ProductAdDraftStore.claim(c,id,kind,draft.revision(),reviewer))
                        throw new ApiException(409,"AD_RESERVED","Another reviewer has this ad.",false);
                }
                c.commit();
                return ApiResult.ok(draft==null?Map.of("decision","missing","revision",0,"bytesBase64",""):
                        Map.of("decision",draft.decision(),"revision",draft.revision(),"bytesBase64",Base64.getEncoder().encodeToString(draft.png()),"rejectionReason",draft.rejectionReason()==null?"":draft.rejectionReason()));
            } catch(IllegalStateException e) {c.rollback();throw new ApiException(409,"DRAFT_CHANGED",e.getMessage(),false);}
            catch(IllegalArgumentException e) {c.rollback();throw new ApiException(400,"INVALID_DRAFT",e.getMessage(),false);}
            catch(Exception e) {c.rollback();throw e;}
            finally {c.setAutoCommit(true);}
        }
    }

    private ApiResult assignImageCoverage(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        long productId = requiredStudioId(context.body());
        if (productId <= 0) throw new ApiException(400, "VALIDATION_ERROR", "A regular product is required.", false);
        String kind = required(context.body(), "kind", 32);
        if (!Set.of("ad_square", "ad_portrait", "ad_story", "ad_landscape").contains(kind))
            throw new ApiException(400, "VALIDATION_ERROR", "The ad format is invalid.", false);
        boolean sharedDraft=context.body().has("draftRevision");
        String reference = sharedDraft || context.body().has("bytesBase64") ? null : required(context.body(), "reference", 4000);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            c.setAutoCommit(false);
            try {
            String main;
            List<String> gallery;
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT image_url,additional_image_urls::text FROM products WHERE product_id=? AND is_active=TRUE FOR UPDATE")) {
                p.setLong(1, productId);
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next()) throw new ApiException(404, "PRODUCT_NOT_FOUND", "The product is unavailable.", false);
                    main = r.getString(1);
                    gallery = CatalogPhotoGalleryService.parse(r.getString(2));
                }
            }
            java.awt.image.BufferedImage image = null;
            if (reference == null) {
                byte[] uploaded;
                if(sharedDraft) {
                    var stored=ProductAdDraftStore.load(c,productId,kind);
                    try {
                        ProductAdDraftStore.check(stored,context.body().get("draftRevision").getAsLong(),true);
                        ProductAdDraftStore.requireClaim(c,productId,kind,adReviewer(context.body(),session));
                    }
                    catch(IllegalStateException e){throw new ApiException(409,"DRAFT_CHANGED",e.getMessage(),false);}
                    uploaded=stored.png();
                } else uploaded = ProductAdDraftStore.canonical(kind,Base64.getDecoder().decode(required(context.body(), "bytesBase64", MAX_CLOUD_FILE_BODY_BYTES)));
                var draft = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(uploaded));
                try { AdDraftRenderer.validate(kind, draft); }
                catch (IllegalArgumentException error) {
                    throw new ApiException(400, "AD_SIZE_MISMATCH", error.getMessage(), false);
                }
                image = draft;
                var output = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(draft, "png", output);
                uploaded = output.toByteArray();
                String filename = kind + "-" + LanSecurity.sha256(Base64.getEncoder().encodeToString(uploaded)) + ".png";
                reference = ServerImageAssetService.storeUpload(c, "PRODUCT", "Product Images",
                        "ads/" + productId + "/" + filename, "image/png", filename, "PUBLIC", uploaded);
                gallery = new ArrayList<>(gallery);
                if (!reference.equals(main) && !gallery.contains(reference)) gallery.add(reference);
                if (gallery.size() > 20)
                    throw new ApiException(409, "PHOTO_LIMIT", "This product already has 20 additional photos. Remove an unused photo before approving this ad.", false);
                CatalogPhotoGalleryService.save(c, "products", "product_id", productId, main, gallery);
                try (PreparedStatement p = c.prepareStatement("UPDATE products SET updated_at=CURRENT_TIMESTAMP WHERE product_id=?")) {
                    p.setLong(1, productId); p.executeUpdate();
                }
            }
            if (!reference.equals(main) && !gallery.contains(reference))
                throw new ApiException(409, "PHOTO_NOT_IN_GALLERY", "Add the approved ad image to this product first.", false);
            if (image == null) {
                byte[] imageBytes = ServerImageAssetService.load(reference).bytes();
                image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(imageBytes));
            }
            if (image == null) throw new ApiException(400, "IMAGE_INVALID", "The ad file is not an image.", false);
            double ratio = (double) image.getWidth() / image.getHeight();
            double expected = switch (kind) {
                case "ad_square" -> 1.0;
                case "ad_portrait" -> 4.0 / 5.0;
                case "ad_story" -> 9.0 / 16.0;
                default -> 16.0 / 9.0;
            };
            if (Math.abs(ratio - expected) > 0.03)
                throw new ApiException(400, "AD_SIZE_MISMATCH", "The ad image does not match the selected frame.", false);
            try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO product_image_coverage(product_id,image_kind,image_reference,pixel_width,pixel_height,approved_by_user_id)
                    VALUES (?,?,?,?,?,?)
                    ON CONFLICT(product_id,image_kind) DO UPDATE SET
                      image_reference=EXCLUDED.image_reference,
                      pixel_width=EXCLUDED.pixel_width,
                      pixel_height=EXCLUDED.pixel_height,
                      approved_by_user_id=EXCLUDED.approved_by_user_id,
                      approved_at=now()
                    """)) {
                p.setLong(1, productId); p.setString(2, kind); p.setString(3, reference);
                p.setInt(4, image.getWidth()); p.setInt(5, image.getHeight());
                p.setInt(6, session.userId()); p.executeUpdate();
            }
            if(sharedDraft) ProductAdDraftStore.decide(c,productId,kind,context.body().get("draftRevision").getAsLong(),session.userId(),"approved");
            ProductMediaSync.announce(c,productId,kind,reference,image.getWidth(),image.getHeight(),
                    session.locationId(),device.deviceId(),session.userId());
            c.commit();
            return ApiResult.ok(Map.of("reference", reference, "kind", kind));
            } catch (Exception error) { c.rollback(); throw error; }
            finally { c.setAutoCommit(true); }
        }
    }

    private ApiResult studioReviews(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            List<Map<String,Object>> rows = new ArrayList<>();
            try (PreparedStatement p = c.prepareStatement("SELECT product_id,name,source_image_url,source_sha256,decision,reference,error,generator,generated_for_review,revision FROM catalog_studio_reviews ORDER BY product_id")) {
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        Map<String,Object> row = new LinkedHashMap<>();
                        row.put("productId", r.getLong(1));row.put("name", r.getString(2));
                        row.put("imageUrl", r.getString(3));row.put("sha256", r.getString(4));
                        row.put("decision", r.getString(5));row.put("reference", r.getString(6));
                        row.put("error", r.getString(7));row.put("generator", r.getString(8));
                        row.put("generatedForReview", r.getBoolean(9));row.put("revision", r.getLong(10));
                        rows.add(row);
                    }
                }
            }
            return ApiResult.ok(Map.of("reviews", rows));
        }
    }

    private ApiResult studioReviewPhoto(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        long id = requiredStudioId(context.body());
        String kind = required(context.body(), "kind", 10);
        if (!"original".equals(kind) && !"preview".equals(kind))
            throw new ApiException(400, "VALIDATION_ERROR", "Choose an original or preview photo.", false);
        byte[] photo;
        String sourceReference;
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            try (PreparedStatement p = c.prepareStatement("SELECT source_image_url," + ("original".equals(kind) ? "original_bytes" : "preview_jpeg") + " FROM catalog_studio_reviews WHERE product_id=?")) {
                p.setLong(1, id);
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next())
                        throw new ApiException(404, "PHOTO_NOT_FOUND", "The review photo is unavailable.", false);
                    sourceReference=r.getString(1);photo=r.getBytes(2);
                }
            }
        }
        if(photo==null&&"original".equals(kind)&&sourceReference!=null&&!sourceReference.isBlank())
            photo=ServerImageAssetService.load(sourceReference).bytes();
        if(photo==null)throw new ApiException(404,"PHOTO_NOT_FOUND","The review photo is unavailable.",false);
        return ApiResult.ok(Map.of("bytesBase64",Base64.getEncoder().encodeToString(photo)));
    }

    private ApiResult studioReviewUpload(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        JsonObject body = context.body();
        long id = requiredStudioId(body);
        String name = required(body, "name", 500);
        String decision = required(body, "decision", 20);
        if (!Set.of("review", "rejected", "imported", "failed", "approved", "import_failed").contains(decision))
            throw new ApiException(400, "VALIDATION_ERROR", "The review status is invalid.", false);
        byte[] original, preview;
        try {
            String originalBase64=optional(body, "originalBase64", 12 * 1024 * 1024);
            String previewBase64=optional(body, "previewBase64", 4 * 1024 * 1024);
            original = originalBase64==null?new byte[0]:Base64.getDecoder().decode(originalBase64);
            preview = previewBase64==null?new byte[0]:Base64.getDecoder().decode(previewBase64);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(400, "IMAGE_INVALID", "The review image is invalid.", false);
        }
        if (original.length > 8 * 1024 * 1024 || preview.length > 2 * 1024 * 1024)
            throw new ApiException(413, "IMAGE_TOO_LARGE", "A review image is too large.", false);
        if (preview.length > 0 && (preview.length < 4 || (preview[0] & 255) != 0xff || (preview[1] & 255) != 0xd8))
            throw new ApiException(400, "IMAGE_INVALID", "The preview must be a JPEG.", false);
        if (preview.length > 0 && !StudioReviewImageLimits.accepts(preview))
            throw new ApiException(400, "IMAGE_INVALID", "Choose a valid JPEG preview no larger than 4096 pixels per side.", false);
        if (Set.of("review", "approved", "import_failed").contains(decision) && preview.length == 0)
            throw new ApiException(400, "IMAGE_MISSING", "A preview is required for review.", false);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            if ("imported".equals(decision)) {
                String reference=optional(body,"reference",4000);
                CatalogStudioTarget target=CatalogStudioTarget.from(id);
                try (PreparedStatement current=c.prepareStatement(target.photoSql(false))) {
                    current.setLong(1,target.id());
                    try (ResultSet r=current.executeQuery()) {
                        if (reference==null||!r.next()||!reference.equals(r.getString(1)))
                            throw new ApiException(409,"REVIEW_CHANGED","The imported photo no longer matches the product's main photo.",false);
                    }
                }
            }
            try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO catalog_studio_reviews(product_id,name,source_image_url,source_sha256,decision,reference,error,generator,generated_for_review,original_bytes,preview_jpeg)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(product_id) DO UPDATE SET
                        original_bytes=EXCLUDED.original_bytes,preview_jpeg=EXCLUDED.preview_jpeg,
                        decision='review',error=NULL,revision=catalog_studio_reviews.revision+1,updated_at=now()
                    WHERE catalog_studio_reviews.decision='failed' AND EXCLUDED.decision='review'
                      AND catalog_studio_reviews.source_image_url=EXCLUDED.source_image_url
                    """)) {
                p.setLong(1,id);p.setString(2,name);p.setString(3,optional(body,"imageUrl",4000));
                p.setString(4,optional(body,"sha256",64));p.setString(5,decision);
                p.setString(6,optional(body,"reference",4000));p.setString(7,optional(body,"error",2000));
                p.setString(8,optional(body,"generator",200));
                p.setBoolean(9,body.has("generatedForReview") && body.get("generatedForReview").getAsBoolean());
                p.setBytes(10,original.length==0?null:original);p.setBytes(11,preview.length==0?null:preview);
                return ApiResult.ok(Map.of("created",p.executeUpdate()==1));
            }
        }
    }

    private ApiResult studioReviewReplace(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        JsonObject body = context.body();
        long id = requiredStudioId(body);
        long revision = requiredLong(body, "revision");
        String sourceSha256 = required(body, "sourceSha256", 64);
        byte[] preview;
        try { preview = Base64.getDecoder().decode(required(body, "previewBase64", 4 * 1024 * 1024)); }
        catch (IllegalArgumentException error) { throw new ApiException(400,"IMAGE_INVALID","The preview is invalid.",false); }
        if (preview.length == 0 || preview.length > 2 * 1024 * 1024
                || preview.length < 4 || (preview[0] & 255) != 0xff || (preview[1] & 255) != 0xd8)
            throw new ApiException(400,"IMAGE_INVALID","Choose a JPEG preview smaller than 2 MB.",false);
        if (!StudioReviewImageLimits.accepts(preview))
            throw new ApiException(400,"IMAGE_INVALID","Choose a valid JPEG preview no larger than 4096 pixels per side.",false);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            try (PreparedStatement p = c.prepareStatement("""
                    UPDATE catalog_studio_reviews
                    SET preview_jpeg=?,decision='review',error=NULL,revision=revision+1,updated_at=now()
                    WHERE product_id=? AND revision=? AND decision='rejected' AND source_sha256=?
                    RETURNING revision
                    """)) {
                p.setBytes(1,preview);p.setLong(2,id);p.setLong(3,revision);p.setString(4,sourceSha256);
                try (ResultSet r=p.executeQuery()) {
                    if (!r.next()) throw new ApiException(409,"REVIEW_CHANGED",
                            "The rejected photo or its source changed. Refresh before replacing it.",true);
                    return ApiResult.ok(Map.of("revision",r.getLong(1)));
                }
            }
        }
    }

    private ApiResult studioReviewDecision(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        long id = requiredStudioId(context.body());
        long revision = requiredLong(context.body(), "revision");
        String decision = required(context.body(), "decision", 20);
        if (!Set.of("review", "rejected", "approved", "import_failed").contains(decision))
            throw new ApiException(400,"VALIDATION_ERROR","The review decision is invalid.",false);
        String reviewReason = "rejected".equals(decision)
                ? required(context.body(),"error",2000).trim() : optional(context.body(),"error",2000);
        if ("rejected".equals(decision) && reviewReason.isEmpty())
            throw new ApiException(400,"VALIDATION_ERROR","Enter a rejection reason so the photo can be corrected.",false);
        try (Connection c = DB.getConnection()) {
            requireAnyPermission(c, session.userId(), "EDIT_ITEM");
            try (PreparedStatement p = c.prepareStatement("""
                    UPDATE catalog_studio_reviews SET decision=?,error=?,revision=revision+1,updated_at=now()
                    WHERE product_id=? AND revision=? AND decision<>'imported'
                    RETURNING revision
                    """)) {
                p.setString(1,decision);p.setString(2,reviewReason);
                p.setLong(3,id);p.setLong(4,revision);
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next()) throw new ApiException(409,"REVIEW_CHANGED","This photo was reviewed on another computer. Refresh and try again.",true);
                    return ApiResult.ok(Map.of("revision",r.getLong(1)));
                }
            }
        }
    }

    private ApiResult syncBillingPeriod(RequestContext context)throws Exception {
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        if(!context.body().has("startEpochMillis") || !context.body().get("startEpochMillis").isJsonPrimitive()
                || !context.body().get("startEpochMillis").getAsJsonPrimitive().isNumber())
            throw new ApiException(400,"VALIDATION_ERROR","Enter a valid billing period start.",false);
        try(Connection c=DB.getConnection()){
            try{return ApiResult.ok(LanSyncAdminService.setBillingPeriod(c,session.userId(),
                    context.body().get("startEpochMillis").getAsLong()));}
            catch(LanSyncAdminService.RuleViolation ex){throw apiException(ex);}
        }
    }

    private ApiResult webStatus(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");var d=authenticateDevice(x.exchange());var s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()){
            requireAnyPermission(c,s.userId(),"DEVICE_MANAGEMENT");
            boolean control=DatabaseConfig.load().mode()==DatabaseMode.SERVER&&!d.remoteAdmin()
                    &&isLocalAddress(x.exchange().getRemoteAddress().getAddress())&&ServerRoleGuard.state()==ServerRoleGuard.State.PRIMARY;
            return ApiResult.ok(webStatusSnapshot(c,control,s.userId()));
        }
    }
    // Reuse only read-only snapshots after each caller's device, role and store checks.
    // Concurrent phones should not each launch a separate set of Windows process queries.
    private final Object mobileStatusLock=new Object();
    private Map<String,Object> lastMobileStatus;
    Map<String,Object> mobileWebStatus(Connection c,int user,int store)throws Exception {
        synchronized(mobileStatusLock){
            if(lastMobileStatus!=null&&Integer.valueOf(store).equals(lastMobileStatus.get("store"))){
                long age=System.currentTimeMillis()-(Long)lastMobileStatus.get("checkedAt");
                if(age>=0&&age<5000)return lastMobileStatus;
            }
            lastMobileStatus=webStatusSnapshot(c,false,user,store);
            return lastMobileStatus;
        }
    }
    private Map<String,Object> webStatusSnapshot(Connection c,boolean control,int user)throws Exception {
        return webStatusSnapshot(c,control,user,null);
    }
    private Map<String,Object> webStatusSnapshot(Connection c,boolean control,int user,Integer workspaceStore)throws Exception {
        var services=new ArrayList<Map<String,Object>>();var website=StorefrontRuntime.status();
        services.addAll(WebPublicHealth.status());
        var websiteRow=WebStatusService.service("website","Storefront","Customer website and PICS upload listener",
            Boolean.TRUE.equals(website.get("running")),website.get("origin").toString(),control,
            "Last successful sync: "+(website.get("lastSuccess").equals(0L)?"Never":Instant.ofEpochMilli((Long)website.get("lastSuccess"))));
        String syncError=websiteRow.getOrDefault("error",website.get("lastError")).toString();
        if(syncError.isBlank()&&Boolean.TRUE.equals(website.get("running"))&&System.currentTimeMillis()-(Long)website.get("lastSuccess")>=60000)
            syncError="Waiting for a successful storefront sync.";
        websiteRow.put("error",syncError);
        websiteRow.put("healthy",syncError.isBlank());
        services.add(websiteRow);
        services.add(WebStatusService.picsUploads(Boolean.TRUE.equals(website.get("running"))));
        for(String id:WebTunnelControl.IDS){
            if(WebTunnelControl.configured(id))services.add(WebTunnelControl.row(id,control));
        }
        services.add(WebStatusService.gateway("employee","Employee workspace","Deckers staff apps, time clock and mobile access",
            EmployeeWebAdminService.status(c),control));
        services.add(WebStatusService.gateway("scheduler","Scheduler web app","Owner schedules and browser sessions",schedulerWebStatus(c),control));
        var registration=employeeRegistrationWebServer;
        var mobile=mobileItemWebServer;
        services.add(WebStatusService.service("registration","Employee applications","Application forms and document uploads",
            registration!=null,registration==null?"":registration.url(),control&&hasPermission(c,user,"EMPLOYEE_MANAGEMENT"),"Employee Management permission is also required. Stopping signs applicants out."));
        services.add(WebStatusService.service("mobile","Mobile web tools","Item photos, receiving, orders and local browser tools",
            mobile!=null,mobile==null?"":mobile.url(),control,"Stopping revokes browser access. Desktop SmartStudio uses the register API."));
        services.add(WebStatusService.service("lan","Register & SmartStudio API","Authenticated HTTPS store API",true,"HTTPS "+server.getAddress().getPort(),false,
            "Managed by the installed server service. Monitoring only to keep registers connected."));
        services.sort(java.util.Comparator.comparing((Map<String,Object> row) -> WebStatusGroup.forService((String)row.get("id")))
            .thenComparingInt(row -> WebStatusGroup.position((String)row.get("id"))));
        if(workspaceStore!=null)return Map.of("store",workspaceStore,"services",services,"usage",WebStatusService.resourceUsage(),
            "role",ServerRoleGuard.state().name(),"checkedAt",System.currentTimeMillis());
        Map<String,Object> details=Map.of();
        try{details=StorefrontAdminService.websiteStatus(c,DatabaseConfig.load().locationId());}
        catch(SQLException unavailable){
            websiteRow.put("error",(syncError+" Storefront details unavailable. Check the storefront schema.").trim());
            websiteRow.put("healthy",false);
        }
        return Map.of("services",services,"usage",WebStatusService.resourceUsage(),"website",details,
            "canControl",control,"role",ServerRoleGuard.state().name(),"checkedAt",System.currentTimeMillis());
    }
    private synchronized ApiResult webControl(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");var d=authenticateDevice(x.exchange());var s=authenticateSession(x.exchange(),d,true);
        String id=required(x.body(),"service",40),action=required(x.body(),"action",12);
        try{WebStatusService.validateControl(id,action);}catch(IllegalArgumentException ex){throw new ApiException(400,"WEB_ACTION_INVALID",ex.getMessage(),false);}
        String key=x.exchange().getRequestHeaders().getFirst("Idempotency-Key");
        if(key==null||!key.matches("[a-fA-F0-9-]{36}"))throw new ApiException(400,"IDEMPOTENCY_REQUIRED","A valid command key is required.",false);
        try(Connection c=DB.getConnection()){
            requireMobileControl(c,s,d,x.exchange());
            if(ServerRoleGuard.state()!=ServerRoleGuard.State.PRIMARY)throw new ApiException(409,"SERVER_ROLE_INACTIVE","Use the active store server.",false);
            String command=s.userId()+":"+key,fingerprint=id+":"+action;
            if(webCommands.containsKey(command)){
                if(!fingerprint.equals(webCommands.get(command)))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","This command key was already used.",false);
                return ApiResult.ok(webStatusSnapshot(c,true,s.userId()));
            }
            auditSecurity(c,"WEB_CONTROL_REQUESTED",d.deviceId(),s.userId(),fingerprint);
            try{
                if(id.endsWith("Tunnel"))WebTunnelControl.control(id,action);
                else if(id.equals("website"))controlStorefront(action);
                else if(id.equals("employee")){
                    // START rotates the generation, so a restart needs only one transaction.
                    JsonObject request=new JsonObject();
                    request.addProperty("action",action.equals("STOP")?"STOP":"START");
                    c.setAutoCommit(false);
                    try{EmployeeWebAdminService.execute(c,s.userId(),request);c.commit();}
                    catch(Exception ex){c.rollback();throw ex;}
                    finally{c.setAutoCommit(true);}
                }
                else if(id.equals("mobile")){
                    if(!action.equals("START"))mobileItemWebStop(x);
                    if(!action.equals("STOP"))mobileItemWebStart(x);
                }else if(id.equals("scheduler")){
                    if(!action.equals("START"))schedulerWebStop(x);
                    if(!action.equals("STOP"))schedulerWebStart(x);
                }else{
                    requireAnyPermission(c,s.userId(),"EMPLOYEE_MANAGEMENT");
                    if(!action.equals("START"))stopEmployeeRegistrationWeb();
                    if(!action.equals("STOP")&&employeeRegistrationWebServer==null)employeeRegistrationWebServer=EmployeeRegistrationWebServer.start(tlsIdentity,registrationCloud());
                    try(var p=c.prepareStatement("UPDATE employee_registration_runtime SET enabled=?,changed_by=?,changed_at=CURRENT_TIMESTAMP WHERE runtime_id=1")){
                        p.setBoolean(1,!action.equals("STOP"));p.setInt(2,s.userId());p.executeUpdate();
                    }
                }
                WebStatusService.recovered(id);
                webCommands.put(command,fingerprint);if(webCommands.size()>256)webCommands.remove(webCommands.keySet().iterator().next());
                auditSecurity(c,"WEB_CONTROL_COMPLETED",d.deviceId(),s.userId(),fingerprint);
            }catch(Exception ex){auditSecurity(c,"WEB_CONTROL_FAILED",d.deviceId(),s.userId(),fingerprint);
                if(ex instanceof ApiException api)throw api;
                throw new ApiException(409,"WEB_CONTROL_FAILED",WebStatusService.failureMessage(ex),false);
            }
            return ApiResult.ok(webStatusSnapshot(c,true,s.userId()));
        }
    }

    private ApiResult storefrontAdmin(RequestContext x) throws Exception {
        return timeClockCoreMutation(x,"storefront.admin.v1",(c,d,s,u)->StorefrontAdminService.run(c,x.body(),s.userId(),s.locationId(),displayName(u),d.deviceId(),
            (token,permission,action,reason)->consumeApproval(c,d,s,token,permission,action,reason)));
    }
    private ApiResult storefrontQuoteFile(RequestContext x)throws Exception{
        requireMethod(x.exchange(),"POST");DevicePrincipal device=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        try(Connection c=DB.getConnection()){
            StorefrontAdminService.require(c,session.userId(),"MANAGE_CUSTOM_ORDERS");
            return ApiResult.ok(Map.of("file",StorefrontQuoteRequests.staffFile(c,session.locationId(),
                UUID.fromString(required(x.body(),"fileId",36)))));
        }
    }

    private static String loyaltyErrorMessage(SQLException e){return java.util.Set.of("22023","42501","40001").contains(e.getSQLState()==null?"":e.getSQLState())?e.getMessage():"The loyalty request could not be completed. Refresh and retry, or check the authority server.";}
    private ApiResult loyaltyRead(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");var d=authenticateDevice(x.exchange());var session=authenticateSession(x.exchange(),d,true);
        try(var c=DB.getConnection()){c.setAutoCommit(false);try {
            String action=required(x.body(),"action",40);Object result;
            if("SETTINGS".equals(action)) { requireAnyPermission(c,session.userId(),"COMPANY_PREFERENCES","COMPANY_CUSTOMIZATION","MAKE_SALE","CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS");result=Map.of("settings",LoyaltyService.settings(c)); }
            else if("ELIGIBILITY".equals(action)) {
                CustomerAccountMergeService.requireAdmin(c,session.userId());var items=new com.google.gson.JsonArray();
                try(var p=c.prepareStatement("SELECT 'PRODUCT',product_id,name,loyalty_eligible FROM products WHERE name ILIKE ? UNION ALL SELECT 'CUSTOM_ITEM',custom_item_id,item_name,loyalty_eligible FROM custom_order_items WHERE item_name ILIKE ? ORDER BY 3,1,2 LIMIT 200")){String q="%"+optional(x.body(),"search",200)+"%";p.setString(1,q);p.setString(2,q);try(var r=p.executeQuery()){while(r.next()){var item=new JsonObject();item.addProperty("kind",r.getString(1));item.addProperty("id",r.getLong(2));item.addProperty("name",r.getString(3));item.addProperty("eligible",r.getBoolean(4));items.add(item);}}}result=Map.of("items",items);
            }
            else if("SALE_PREVIEW".equals(action)) {
                requireAnyPermission(c,session.userId(),"MAKE_SALE");JsonObject body=x.body().getAsJsonObject("checkout");
                var override = openDraftOverride(c,d,session,body,"SALE");
                result=LanSalesService.preview(c,body,d.deviceId(),session.userId(),displayName(loadUser(c,session.userId(),session.locationId())),session.locationId(),(t,p,a,r)->consumeTransactionApproval(c,d,session,override,t,p,a,r));
                c.rollback();return ApiResult.ok(result);
            } else {
                requireAnyPermission(c,session.userId(),"MAKE_SALE","CUSTOMER_ACCOUNTS","MANAGE_CUSTOMER_ACCOUNTS","CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS");
                int customer=requiredInt(x.body(),"customerId");
                if("BALANCE".equals(action))result=LoyaltyService.balance(c,customer,session.locationId());
                else if("PREVIEW_ORDER".equals(action)){
                    long order=requiredLong(x.body(),"orderId");
                    try(var p=c.prepareStatement("SELECT 1 FROM custom_orders WHERE custom_order_id=? AND location_id=? AND customer_id=? AND amount_paid=0 AND pricing_state='FINAL' AND NOT invoice_billed AND status<>'CANCELLED' FOR UPDATE")){p.setLong(1,order);p.setInt(2,session.locationId());p.setInt(3,customer);try(var r=p.executeQuery()){if(!r.next())throw new SQLException("Redeem points after pricing and before the first payment.");}}
                    BigDecimal eligible=LoyaltyWorker.lines(c,"CUSTOM_ORDER",order).stream().map(LoyaltyWorker.Line::eligible).reduce(BigDecimal.ZERO,BigDecimal::add);
                    result=Map.of("redemption",LoyaltyService.reserve(c,UUID.randomUUID(),LoyaltyService.customerUuid(c,customer),requiredLong(x.body(),"points"),eligible,session.locationId(),true));
                }
                else if("PREVIEW".equals(action))result=Map.of("redemption",LoyaltyService.reserve(c,UUID.randomUUID(),LoyaltyService.customerUuid(c,customer),requiredLong(x.body(),"points"),x.body().get("eligible").getAsBigDecimal(),session.locationId(),true));
                else throw new ApiException(400,"VALIDATION_ERROR","Unknown loyalty lookup.",false);
            }
            c.commit();return ApiResult.ok(result);
        }catch(SQLException e){c.rollback();throw new ApiException("42501".equals(e.getSQLState())?403:409,"LOYALTY_REJECTED",loyaltyErrorMessage(e),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult loyaltyUpdate(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");var d=authenticateDevice(x.exchange());var session=authenticateSession(x.exchange(),d,true);
        String key=requireIdempotencyKey(x,"A loyalty idempotency key is required."),action=required(x.body(),"action",40),hash=LanSecurity.sha256(x.body().toString());
        try(var c=DB.getConnection()){c.setAutoCommit(false);try {
            var previous=loadIdempotentResult(c,d.deviceId(),key,"loyalty."+action,hash);if(previous!=null){c.commit();return ApiResult.ok(previous);}
            Map<String,Object> result;
            if("SETTINGS".equals(action))result=Map.of("settings",LoyaltyService.saveSettings(c,GSON.fromJson(x.body().get("settings"),LoyaltyPolicy.Settings.class),session.userId(),session.locationId()));
            else if("ELIGIBILITY".equals(action)){
                CustomerAccountMergeService.requireAdmin(c,session.userId());var items=x.body().getAsJsonArray("items");if(items==null||items.size()>200)throw new ApiException(400,"VALIDATION_ERROR","Choose up to 200 catalogue entries.",false);
                for(var e:items){var row=e.getAsJsonObject();String kind=required(row,"kind",20);String table,keyColumn;if("PRODUCT".equals(kind)){table="products";keyColumn="product_id";}else if("CUSTOM_ITEM".equals(kind)){table="custom_order_items";keyColumn="custom_item_id";}else throw new ApiException(400,"VALIDATION_ERROR","Unknown loyalty catalogue type.",false);
                    try(var p=c.prepareStatement("UPDATE "+table+" SET loyalty_eligible=?,updated_at=now() WHERE "+keyColumn+"=?")){p.setBoolean(1,row.get("eligible").getAsBoolean());p.setLong(2,requiredLong(row,"id"));if(p.executeUpdate()!=1)throw new SQLException("A catalogue entry no longer exists. Refresh and retry.");}
                }LoyaltyService.audit(c,session.userId(),"LOYALTY_ELIGIBILITY_CHANGED",items.toString());result=Map.of("updated",true);
            }
            else if("ADJUST".equals(action)){LoyaltyService.adjust(c,requiredInt(x.body(),"customerId"),requiredLong(x.body(),"points"),required(x.body(),"reason",2000),UUID.nameUUIDFromBytes(("loyalty.adjust:"+d.deviceId()+":"+key).getBytes(StandardCharsets.UTF_8)),session.userId(),session.locationId());result=Map.of("updated",true);}
            else if("CUSTOM_ORDER_REDEEM".equals(action)){
                requireAnyPermission(c,session.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS");LoyaltyCheckout.customOrder(c,requiredLong(x.body(),"orderId"),requiredLong(x.body(),"points"),session.locationId());
                auditSecurity(c,"CUSTOM_ORDER_LOYALTY_REDEEMED",d.deviceId(),session.userId(),"order="+requiredLong(x.body(),"orderId"));result=Map.of("updated",true);
            }else throw new ApiException(400,"VALIDATION_ERROR","Unknown loyalty change.",false);
            completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
        }catch(SQLException e){c.rollback();throw new ApiException("42501".equals(e.getSQLState())?403:409,"LOYALTY_REJECTED",loyaltyErrorMessage(e),false);}catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }
    private ApiResult loyaltyPeer(RequestContext x,boolean managed)throws Exception {
        requireMethod(x.exchange(),"POST");var headers=x.exchange().getRequestHeaders();int origin;
        if(!LoyaltyPeer.PATH.equals(x.exchange().getRequestURI().getPath()))throw new ApiException(404,"NOT_FOUND","Unknown loyalty peer route.",false);
        try{origin=Integer.parseInt(headers.getFirst("X-Loyalty-Origin"));}catch(Exception e){throw new ApiException(403,"ACCESS_DENIED","Loyalty peer authentication is required.",false);}
        var time=headers.getFirst("X-Loyalty-Time");var signature=headers.getFirst("X-Loyalty-Signature");var content=x.body().toString();
        boolean verified=managed?LoyaltyPeer.verifyManaged(origin,time,signature,content):LoyaltyPeer.verify(origin,time,signature,content);
        if(!verified)throw new ApiException(403,"ACCESS_DENIED","Loyalty peer authentication failed.",false);
        Integer local=DatabaseConfig.load().locationId();int authority=requiredInt(x.body(),"authorityLocationId");
        if(local==null||local!=authority)throw new ApiException(403,"ACCESS_DENIED","This server is not the requested loyalty authority.",false);
        try(var c=DB.getConnection()){c.setAutoCommit(false);try{
            var policy=LoyaltyService.settings(c);if(!java.util.Objects.equals(policy.authorityLocationId(),local))throw new ApiException(409,"LOYALTY_AUTHORITY_REQUIRED","Configure this store as the loyalty authority first.",false);
            String action=required(x.body(),"action",40);JsonObject body=x.body().getAsJsonObject("body");Object result=switch(action){
                case "SETTINGS"->Map.of("settings",policy);
                case "BALANCE"->LoyaltyService.authorityBalance(c,UUID.fromString(required(body,"customerUuid",36)));
                case "RESERVE"->Map.of("redemption",LoyaltyService.authorityReserve(c,body,origin));
                case "APPLY"->{LoyaltyService.apply(c,body,origin);yield Map.of("applied",true);}
                case "MERGE"->{LoyaltyService.merge(c,UUID.fromString(required(body,"sourceUuid",36)),UUID.fromString(required(body,"targetUuid",36)));yield Map.of("merged",true);}
                case "RELEASE"->{LoyaltyService.release(c,UUID.fromString(required(body,"documentUuid",36)),origin);yield Map.of("released",true);}
                default->throw new ApiException(400,"VALIDATION_ERROR","Unknown loyalty peer operation.",false);
            };c.commit();return ApiResult.ok(result);
        }catch(Exception e){c.rollback();throw e;}finally{c.setAutoCommit(true);}}
    }

    private ApiResult displayImage(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(x.exchange());
        if(device.studio() || device.locationId()==null)throw new ApiException(403,"DISPLAY_STORE_REQUIRED","Approve this display for a store.",false);
        String reference=required(x.body(),"reference",100);
        try(Connection c=DB.getConnection()) {
            var queue=OrdersWorkQueueService.load(c,device.locationId(),0,Set.of("MANAGE_CUSTOM_ORDERS","VIEW_SALES_TASKS"),java.time.ZoneId.of("America/Guyana"));
            if(queue.rows().stream().noneMatch(row->reference.equals(row.imageReference())))
                throw new ApiException(403,"DISPLAY_IMAGE_DENIED","Only images on this store's active work board are available.",false);
        }
        var asset=ServerImageAssetService.load(reference);
        return ApiResult.ok(Map.of("bytesBase64",Base64.getEncoder().encodeToString(asset.bytes())));
    }

    private ApiResult displayWorkQueue(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(x.exchange());
        if(device.studio() || device.locationId()==null)
            throw new ApiException(403,"DISPLAY_STORE_REQUIRED","Approve this display for a store.",false);
        try(Connection c=DB.getConnection()) {
            String timezone="America/Guyana";
            try(var p=c.prepareStatement("SELECT timezone FROM locations WHERE location_id=?")) {
                p.setInt(1,device.locationId());
                try(var rs=p.executeQuery()){if(rs.next() && rs.getString(1)!=null && !rs.getString(1).isBlank())timezone=rs.getString(1);}
            }
            return ApiResult.ok(Map.of("queue",OrdersWorkQueueService.load(c,device.locationId(),0,
                    Set.of("MANAGE_CUSTOM_ORDERS","VIEW_SALES_TASKS"),java.time.ZoneId.of(timezone)),
                    "displaySchedule",ServerCompanyCustomizationRepository.loadDisplayPowerSchedule(c,device.locationId())));
        }
    }

    private ApiResult ordersWorkQueue(RequestContext x)throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(x.exchange());
        SessionPrincipal session=authenticateSession(x.exchange(),device,true);
        try(Connection c=DB.getConnection()) {
            SchemaContractService.requireLocalReady(c);
            requireAnyPermission(c,session.userId(),"CREATE_CUSTOM_ORDER","MANAGE_CUSTOM_ORDERS","CUSTOM_ORDER_LOOKUP",
                "CUSTOM_ORDER_OVERRIDES","ORDERS_MANAGER_DASHBOARD","VIEW_ASSIGNED_CUSTOM_ORDERS","VIEW_SALES_TASKS");
            AuthenticatedUser user=loadUser(c,session.userId(),session.locationId());
            return ApiResult.ok(Map.of("queue",OrdersWorkQueueService.load(c,session.locationId(),session.userId(),
                Set.copyOf(loadPermissions(c,session.userId())),java.time.ZoneId.of(user.locationTimezone()==null||user.locationTimezone().isBlank()?"America/Guyana":user.locationTimezone()))));
        }
    }

    private ApiResult salesTasks(RequestContext x,boolean mutation)throws Exception {
        requireMethod(x.exchange(),"POST");
        DevicePrincipal d=authenticateDevice(x.exchange());
        SessionPrincipal s=authenticateSession(x.exchange(),d,true);
        try(Connection c=DB.getConnection()) {
            // Readiness upgrades must finish before opening the business transaction;
            // drawer helpers also consult readiness and must never commit intake/pickup.
            SchemaContractService.requireLocalReady(c);
            requireAnyPermission(c,s.userId(),"VIEW_SALES_TASKS");
            AuthenticatedUser user=loadUser(c,s.userId(),s.locationId());
            SalesTaskService.Actor actor=new SalesTaskService.Actor(s.locationId(),s.userId(),displayName(user),d.deviceId(),loadDeviceDisplayName(c,d.deviceId()),Set.copyOf(loadPermissions(c,s.userId())));
            if(!mutation)return ApiResult.ok(SalesTaskService.read(c,x.body(),actor));
            String key=requireIdempotencyKey(x,"A valid idempotency key is required for a sales task change.");
            String operation="sales-tasks.update.v1",hash=overrideRequestHash(x.body(),s);
            c.setAutoCommit(false);
            try {
                Map<String,Object> old=loadIdempotentResult(c,d.deviceId(),key,operation,hash);
                if(old!=null){c.commit();return ApiResult.ok(old);}
                RemoteOverrideUse override = null;
                if (x.body().has("remoteOverrideId")
                        && Set.of("FINALIZE","COLLECT").contains(required(x.body(),"action",30))) {
                    override = x.body().has("taskId")
                            ? openOverride(c,d,s,x.body(),"SALES_TASK",Long.toString(requiredLong(x.body(),"taskId")))
                            : openDraftOverride(c,d,s,x.body(),"SALES_TASK");
                    bindOverride(override);
                }
                Map<String,Object> result=SalesTaskService.mutate(c,x.body(),actor,(token,permission,action,reason)->consumeApproval(c,d,s,token,permission,action,reason));
                closeOverride(c,override,"Sales task "+result.get("taskId"));
                completeIdempotency(c,d.deviceId(),key,result);c.commit();return ApiResult.ok(result);
            }catch(LanSalesService.RuleViolation e){c.rollback();throw new ApiException(e.status(),e.code(),e.safeMessage(),e.retryable());}
            catch(CustomerCreditHold.Rejected e){c.rollback();throw creditHoldRejection(e);}
            catch(SQLException|IllegalArgumentException e){c.rollback();throw new ApiException(409,"SALES_TASK_RULE",e.getMessage(),false);}
            catch(Exception e){c.rollback();throw e;}
            finally{c.setAutoCommit(true);}
        }
    }

    private ApiResult checkout(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String idempotencyKey = context.exchange().getRequestHeaders().getFirst("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 160) {
            throw new ApiException(400, "IDEMPOTENCY_KEY_REQUIRED",
                    "A valid idempotency key is required for checkout.", false);
        }
        String operationKey = "sales.checkout.v1";
        String requestHash = overrideRequestHash(context.body(), session);
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(),
                        idempotencyKey.trim(), operationKey, requestHash);
                if (previous != null) {
                    connection.commit();
                    return ApiResult.ok(previous);
                }
                AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
                RemoteOverrideUse override = openDraftOverride(connection, device, session, context.body(), "SALE");
                context.body().addProperty("loyaltyDocumentUuid", UUID.nameUUIDFromBytes((device.deviceId()+":"+idempotencyKey.trim()).getBytes(StandardCharsets.UTF_8)).toString());
                Map<String, Object> result;
                try {
                    result = LanSalesService.checkout(connection, context.body(), device.deviceId(),
                            session.userId(), user.fullName() == null || user.fullName().isBlank()
                                    ? user.username() : user.fullName(), session.locationId(),
                            (token, permission, action, reason) -> consumeTransactionApproval(connection, device,
                                    session, override, token, permission, action, reason));
                } catch (LanSalesService.RuleViolation ex) {
                    throw new ApiException(ex.status(), ex.code(), ex.safeMessage(), ex.retryable());
                }
                closeOverride(connection, override, "Sale " + result.get("saleId"));
                completeIdempotency(connection, device.deviceId(), idempotencyKey.trim(), result);
                connection.commit();
                return ApiResult.ok(result);
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    private ApiResult overrideCode(RequestContext context, boolean attach) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        RemoteOverrideCodes.Register register = overrideRegister(device, session);
        try (Connection c = DB.getConnection()) {
            loadUser(c, session.userId(), session.locationId());
            c.setAutoCommit(false);
            try {
                if (!attach) {
                    RemoteOverrideCodes.close(c, register, RemoteOverrideCodes.uuid(context.body(), "id"),
                            "Ended", "Ended at the register");
                    c.commit();
                    return ApiResult.ok(Map.of("ended", true));
                }
                String workflow = required(context.body(), "workflow", 32);
                String target = required(context.body(), "target", 100);
                switch (workflow) {
                    case "SALE" -> requireAnyPermission(c, session.userId(), "MAKE_SALE");
                    case "RETURN" -> requireAnyPermission(c, session.userId(), "PROCESS_RETURNS");
                    case "CUSTOM_ORDER" -> requireAnyPermission(c, session.userId(), "CREATE_CUSTOM_ORDER",
                            "MANAGE_CUSTOM_ORDERS", "CUSTOM_ORDER_OVERRIDES", "CUSTOM_ORDER_LOOKUP");
                    case "QUOTATION", "INVOICE" -> requireAnyPermission(c, session.userId(), "QUOTATIONS_ORDERS", "CREATE_QUOTATION");
                    case "RECEIVING" -> requireAnyPermission(c, session.userId(), "RECEIVING_INVENTORY");
                    case "SALES_TASK" -> requireAnyPermission(c, session.userId(), "MANAGE_SALES_TASKS", "SALES_TASK_COLLECT");
                    case "TIME_CLOCK" -> { }
                    default -> throw new ApiException(400, "VALIDATION_ERROR", "Select a supported transaction.", false);
                }
                if (!RemoteOverrideCodes.allowAttempt(c, device.deviceId())) {
                    c.commit();
                    throw new ApiException(429, "OVERRIDE_RATE_LIMIT", "Wait a minute before entering another code.", true);
                }
                var grant = RemoteOverrideCodes.claim(c, register, new RemoteOverrideCodes.Scope(workflow, target),
                        required(context.body(), "code", 40),
                        RemoteOverrideCodes.string(context.body(), "permission"));
                c.commit();
                if (grant == null) throw new ApiException(403, "OVERRIDE_CODE_INVALID",
                        "The code is invalid, expired, already attached, or unavailable for this transaction.", false);
                return ApiResult.ok(grant.display());
            } catch (Exception failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    private RemoteOverrideCodes.Register overrideRegister(DevicePrincipal device, SessionPrincipal session)
            throws ApiException {
        if (device.remoteAdmin() || device.studio() || !java.util.Objects.equals(device.locationId(), session.locationId())
                || !java.util.Objects.equals(DatabaseConfig.load().locationId(), session.locationId())) {
            throw new ApiException(403, "STORE_REGISTER_REQUIRED", "Enter the code on a register at the selected store.", false);
        }
        return new RemoteOverrideCodes.Register(session.locationId(), session.userId(), device.deviceId(), session.sessionId());
    }

    private record RemoteOverrideUse(Connection connection, RemoteOverrideCodes.Register register,
                                     RemoteOverrideCodes.Grant grant) { }

    private static String overrideRequestHash(JsonObject body, SessionPrincipal session) {
        String json = GSON.toJson(body);
        return LanSecurity.sha256(body.has("remoteOverrideId")
                ? session.sessionId() + "|" + session.userId() + "|" + session.locationId() + "|" + json : json);
    }

    private RemoteOverrideUse openDraftOverride(Connection c, DevicePrincipal d, SessionPrincipal s,
            JsonObject body, String workflow) throws Exception {
        if (!body.has("remoteOverrideId")) return null;
        return openOverride(c, d, s, body, workflow, RemoteOverrideCodes.uuid(body, "overrideDraftId").toString());
    }

    private RemoteOverrideUse openOverride(Connection c, DevicePrincipal d, SessionPrincipal s, JsonObject body,
                                            String workflow, String target) throws Exception {
        if (!body.has("remoteOverrideId")) return null;
        var register = overrideRegister(d, s);
        loadUser(c,s.userId(),s.locationId());
        var grant = RemoteOverrideCodes.require(c, register, new RemoteOverrideCodes.Scope(workflow, target),
                RemoteOverrideCodes.uuid(body, "remoteOverrideId"));
        return new RemoteOverrideUse(c, register, grant);
    }

    private void bindOverride(RemoteOverrideUse use) {
        if (use != null) remoteOverride.set(use);
    }

    private RemoteOverrideUse requestOverride(Connection c, String token) {
        RemoteOverrideUse use = remoteOverride.get();
        return use != null && use.connection() == c && "REMOTE_OVERRIDE".equals(token) ? use : null;
    }

    private LanSalesService.Approval consumeTransactionApproval(Connection c, DevicePrincipal d, SessionPrincipal s,
            RemoteOverrideUse override, String token, String permission, String action, String reason) throws Exception {
        if (override != null && "REMOTE_OVERRIDE".equals(token)) {
            return RemoteOverrideCodes.approve(c, override.register(), override.grant(), permission, action, reason);
        }
        return consumeApproval(c, d, s, token, permission, action, reason);
    }

    private static void closeOverride(Connection c, RemoteOverrideUse override, String detail) throws SQLException {
        if (override != null) {
            RemoteOverrideCodes.close(c, override.register(), override.grant().id(), "Completed", detail);
        }
    }

    private ApiResult saleReceipt(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        int saleId = requiredInt(context.body(), "saleId");
        try (Connection connection = DB.getConnection()) {
            requireAnyPermission(connection, session.userId(), "MAKE_SALE", "VIEW_SALES", "PROCESS_RETURNS");
            Map<String, Object> receipt = new LinkedHashMap<>();
            try (PreparedStatement ps = connection.prepareStatement("""
                    SELECT s.sale_id,COALESCE(s.receipt_number,''),s.created_at,
                           COALESCE(l.name,'Unknown Store'),
                           COALESCE(s.user_name,u.full_name,u.username,'Unknown'),
                           COALESCE(ca.name,''),COALESCE(ca.account_number,''),
                           COALESCE(s.payment_method,''),COALESCE(s.payment_status,'PAID'),
                           COALESCE(s.receipt_device_id,''),COALESCE(s.subtotal_amount,s.total_amount,0),
                           COALESCE(s.discount_percent,0),COALESCE(s.discount_amount,0),
                           COALESCE(s.vat_amount,0),COALESCE(s.vat_rate_percent,0),COALESCE(s.vat_mode,''),
                           COALESCE(s.total_amount,0),COALESCE(s.amount_paid,0),COALESCE(s.returned_amount,0),
                           COALESCE((SELECT representative_name FROM customer_charge_authorizations a WHERE a.document_type='SALE' AND a.document_id=s.sale_id),''),
                           CASE WHEN s.payment_method='ACCOUNT' THEN COALESCE(ca.current_balance,0) ELSE NULL END
                    FROM sales s LEFT JOIN users u ON u.user_id=s.user_id
                    LEFT JOIN locations l ON l.location_id=s.location_id
                    LEFT JOIN customer_accounts ca ON ca.customer_id=s.customer_id
                    WHERE s.sale_id=? AND s.location_id=?
                    """)) {
                ps.setInt(1,saleId); ps.setInt(2,session.locationId());
                try (ResultSet rs=ps.executeQuery()) {
                    if(!rs.next()) throw new ApiException(404,"SALE_NOT_FOUND","Sale was not found for this store.",false);
                    receipt.put("saleId",rs.getInt(1)); receipt.put("receiptNumber",rs.getString(2));
                    receipt.put("saleTimeEpochMillis",rs.getTimestamp(3).getTime()); receipt.put("storeName",rs.getString(4));
                    receipt.put("cashierName",rs.getString(5)); receipt.put("customerName",rs.getString(6));
                    receipt.put("accountNumber",rs.getString(7)); receipt.put("paymentMethod",rs.getString(8));
                    receipt.put("paymentStatus",rs.getString(9)); receipt.put("deviceId",rs.getString(10));
                    receipt.put("subtotalAmount",rs.getBigDecimal(11)); receipt.put("discountPercent",rs.getBigDecimal(12));
                    receipt.put("discountAmount",rs.getBigDecimal(13)); receipt.put("vatAmount",rs.getBigDecimal(14));
                    receipt.put("vatRatePercent",rs.getBigDecimal(15)); receipt.put("vatMode",rs.getString(16));
                    receipt.put("totalAmount",rs.getBigDecimal(17)); receipt.put("amountPaid",rs.getBigDecimal(18));
                    receipt.put("returnedAmount",rs.getBigDecimal(19));
                    receipt.put("representativeName",rs.getString(20));
                    receipt.put("accountBalance",rs.getBigDecimal(21));
                }
            }
            List<Map<String,Object>> items=new ArrayList<>();
            try(PreparedStatement ps=connection.prepareStatement("""
                    SELECT CASE WHEN si.is_misc_item THEN COALESCE(si.item_name,'Misc Item') ELSE COALESCE(p.name,'Deleted Item') || CASE WHEN COALESCE(p.size,'')='' THEN '' ELSE ' ('||p.size||')' END END,
                           COALESCE(p.sku,''),COALESCE(si.quantity,0),COALESCE(si.original_unit_price,si.unit_price,0),
                           COALESCE(si.unit_price,0),COALESCE(si.discount_percent,0),
                           COALESCE(si.loyalty_net_amount,COALESCE(si.quantity,0)*COALESCE(si.unit_price,0))
                    FROM sale_items si LEFT JOIN products p ON p.product_id=si.product_id
                    WHERE si.sale_id=? ORDER BY si.sale_item_id
                    """)) {
                ps.setInt(1,saleId); try(ResultSet rs=ps.executeQuery()){while(rs.next()){
                    Map<String,Object> item=new LinkedHashMap<>(); item.put("name",rs.getString(1)); item.put("sku",rs.getString(2));
                    item.put("quantity",rs.getInt(3)); item.put("originalUnitPrice",rs.getBigDecimal(4));
                    item.put("finalUnitPrice",rs.getBigDecimal(5)); item.put("discountPercent",rs.getBigDecimal(6));
                    item.put("lineTotal",rs.getBigDecimal(7)); items.add(item);
                }}
            }
            receipt.put("items",items);
            receipt.put("loyaltySummary",LoyaltyReceipt.summary(connection,"SALE",saleId));
            receipt.put("taskPaymentSummary",SalesTaskService.salePaymentSummary(connection,saleId));
            return ApiResult.ok(receipt);
        }
    }

    private ApiResult searchSales(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String query = optional(context.body(), "query", 300);
        Integer source=context.body().has("sourceLocationId")&&!context.body().get("sourceLocationId").isJsonNull()
                ?context.body().get("sourceLocationId").getAsInt():session.locationId();
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(Map.of("sales",source==session.locationId()
                        ?LanRefundService.search(connection,query,session.userId(),session.locationId())
                        :CrossStoreSalesService.searchForReturn(connection,session.userId(),session.locationId(),query,source)));
            } catch (LanRefundService.RuleViolation ex) {
                throw apiException(ex);
            } catch(CrossStoreSalesService.RuleViolation ex){throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);
            }
        }
    }

    private ApiResult advancedReturnSearch(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String saleDate = required(context.body(), "saleDate", 10);
        String itemQuery = required(context.body(), "itemQuery", 300);
        Integer source = context.body().has("sourceLocationId")
                && !context.body().get("sourceLocationId").isJsonNull()
                ? context.body().get("sourceLocationId").getAsInt() : session.locationId();
        try (Connection connection = DB.getConnection()) {
            try {
                List<Map<String, Object>> sales = source == session.locationId()
                        ? LanRefundService.advancedSearch(connection, saleDate, itemQuery,
                                session.userId(), session.locationId())
                        : CrossStoreSalesService.advancedSearchForReturn(connection, session.userId(),
                                session.locationId(), saleDate, itemQuery, source);
                return ApiResult.ok(Map.of("sales", sales));
            } catch (LanRefundService.RuleViolation ex) {
                throw apiException(ex);
            } catch (CrossStoreSalesService.RuleViolation ex) {
                throw new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
            }
        }
    }

    private ApiResult returnStores(RequestContext context)throws Exception{
        requireMethod(context.exchange(),"POST");
        DevicePrincipal device=authenticateDevice(context.exchange());
        SessionPrincipal session=authenticateSession(context.exchange(),device,true);
        try(Connection connection=DB.getConnection()){
            try{return ApiResult.ok(Map.of("stores",CrossStoreSalesService.returnStoreOptions(connection,session.userId(),session.locationId())));}
            catch(CrossStoreSalesService.RuleViolation ex){throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
        }
    }

    private ApiResult returnDetails(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        int saleId = requiredInt(context.body(), "saleId");
        Integer source=context.body().has("sourceLocationId")&&!context.body().get("sourceLocationId").isJsonNull()
                ?context.body().get("sourceLocationId").getAsInt():session.locationId();
        try (Connection connection = DB.getConnection()) {
            try {
                return ApiResult.ok(source==session.locationId()
                        ?LanRefundService.details(connection,saleId,session.userId(),session.locationId())
                        :CrossStoreSalesService.returnDetails(connection,session.userId(),session.locationId(),source,saleId));
            } catch (LanRefundService.RuleViolation ex) {
                throw apiException(ex);
            } catch(CrossStoreSalesService.RuleViolation ex){throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);
            }
        }
    }

    private ApiResult refund(RequestContext context) throws Exception {
        requireMethod(context.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(context.exchange());
        SessionPrincipal session = authenticateSession(context.exchange(), device, true);
        String idempotencyKey = context.exchange().getRequestHeaders().getFirst("Idempotency-Key");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 160) {
            throw new ApiException(400, "IDEMPOTENCY_KEY_REQUIRED",
                    "A valid idempotency key is required for this return.", false);
        }
        String operationKey = "sales.refund.v1";
        String requestHash = overrideRequestHash(context.body(), session);
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Map<String, Object> previous = loadIdempotentResult(connection, device.deviceId(),
                        idempotencyKey.trim(), operationKey, requestHash);
                if (previous != null) {
                    connection.commit();
                    return ApiResult.ok(previous);
                }
                AuthenticatedUser user = loadUser(connection, session.userId(), session.locationId());
                Map<String, Object> result;
                try {
                    boolean cross=context.body().has("sourceLocationId")&&!context.body().get("sourceLocationId").isJsonNull()
                            &&context.body().get("sourceLocationId").getAsInt()!=session.locationId();
                    int source = cross ? requiredInt(context.body(), "sourceLocationId") : session.locationId();
                    bindOverride(openOverride(connection, device, session, context.body(), "RETURN",
                            source + ":" + requiredInt(context.body(), "saleId")));
                    result = cross?CrossStoreRefundService.refund(connection,context.body(),device.deviceId(),
                            session.userId(),user.fullName()==null||user.fullName().isBlank()?user.username():user.fullName(),
                            session.locationId(),(token,permission,action,reason,resourceIdentity)->consumeResourceApproval(
                                    connection,device,session,token,permission,action,reason,resourceIdentity))
                            :LanRefundService.refund(connection, context.body(), device.deviceId(),
                            session.userId(), user.fullName() == null || user.fullName().isBlank()
                                    ? user.username() : user.fullName(), session.locationId(),
                            (token, permission, action, reason, resourceIdentity) ->
                                    consumeResourceApproval(connection, device, session, token,
                                            permission, action, reason, resourceIdentity));
                } catch (LanRefundService.RuleViolation ex) {
                    throw apiException(ex);
                } catch(CrossStoreRefundService.RuleViolation ex){
                    throw new ApiException(ex.status(),ex.code(),ex.safeMessage(),ex.retryable());
                }
                closeOverride(connection, remoteOverride.get(), "Return " + result.get("returnReceiptNumber"));
                completeIdempotency(connection, device.deviceId(), idempotencyKey.trim(), result);
                connection.commit();
                return ApiResult.ok(result);
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> loadIdempotentResult(Connection connection, UUID deviceId,
                                                     String key, String operation, String requestHash) throws Exception {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO lan_api_idempotency (device_id,idempotency_key,operation_key,request_hash)
                VALUES (?,?,?,?) ON CONFLICT (device_id,idempotency_key) DO NOTHING
                """)) {
            insert.setObject(1, deviceId); insert.setString(2, key); insert.setString(3, operation);
            insert.setString(4, requestHash);
            if (insert.executeUpdate() == 1) return null;
        }
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT operation_key,request_hash,response_body,completed_at
                FROM lan_api_idempotency WHERE device_id=? AND idempotency_key=? FOR UPDATE
                """)) {
            select.setObject(1, deviceId); select.setString(2, key);
            try (ResultSet rs = select.executeQuery()) {
                if (!rs.next()) throw new ApiException(409,"IDEMPOTENCY_CONFLICT","Retry state was not found.",true);
                if (!operation.equals(rs.getString(1)) || !LanSecurity.constantTimeEquals(requestHash, rs.getString(2))) {
                    throw new ApiException(409,"IDEMPOTENCY_CONFLICT",
                            "That retry key was already used for a different request.",false);
                }
                if (rs.getTimestamp(4) == null || rs.getString(3) == null) {
                    throw new ApiException(409,"IDEMPOTENCY_IN_PROGRESS","That request is still being processed.",true);
                }
                return GSON.fromJson(rs.getString(3), Map.class);
            }
        }
    }

    static Map<String,Object> loadWorkspaceIdempotentResult(Connection connection, UUID deviceId,
            String key, String operation, String requestHash) throws Exception {
        try {return loadIdempotentResult(connection,deviceId,key,operation,requestHash);}
        catch(ApiException e) {throw new MobileDeviceService.Denied(e.status,e.code,e.getMessage());}
    }

    static void completeIdempotency(Connection connection, UUID deviceId, String key,
                                    Map<String, Object> result) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                UPDATE lan_api_idempotency SET response_status=200,response_body=?,completed_at=CURRENT_TIMESTAMP
                WHERE device_id=? AND idempotency_key=?
                """)) {
            ps.setString(1, GSON.toJson(result)); ps.setObject(2, deviceId); ps.setString(3, key);
            if (ps.executeUpdate() != 1) throw new SQLException("Idempotency result could not be saved.");
        }
    }

    private LanRefundService.Approval consumeResourceApproval(Connection connection,
                                                               DevicePrincipal device,
                                                               SessionPrincipal session,
                                                               String token, String permission,
                                                               String action, String reason,
                                                               String resourceIdentity) throws Exception {
        RemoteOverrideUse use = requestOverride(connection, token);
        if (use != null) {
            var approved = RemoteOverrideCodes.approve(connection, use.register(), use.grant(), permission, action, reason);
            return new LanRefundService.Approval(approved.approverUserId(), approved.approverName(), approved.reason());
        }
        if (token == null || token.isBlank() || reason == null || reason.isBlank()) {
            throw new ApiException(403, "APPROVAL_REQUIRED",
                    "Manager approval is required for this return.", false);
        }
        String resourceHash = LanSecurity.sha256(
                RefundApprovalIdentity.withReason(resourceIdentity, reason));
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT a.approval_id,a.approver_user_id,
                       COALESCE(NULLIF(TRIM(u.full_name),''),u.username,'Manager') AS approver_name
                FROM lan_api_approvals a JOIN users u ON u.user_id=a.approver_user_id
                WHERE a.approval_hash=? AND a.device_id=? AND a.requester_user_id=? AND a.location_id=?
                  AND UPPER(a.permission_key)=? AND a.action_key=? AND a.resource_hash=?
                  AND a.consumed_at IS NULL AND a.expires_at>CURRENT_TIMESTAMP
                FOR UPDATE
                """)) {
            ps.setString(1, LanSecurity.sha256(token));
            ps.setObject(2, device.deviceId());
            ps.setInt(3, session.userId());
            ps.setInt(4, session.locationId());
            ps.setString(5, permission.toUpperCase());
            ps.setString(6, action);
            ps.setString(7, resourceHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new ApiException(403, "APPROVAL_INVALID",
                            "Manager approval is expired, already used, or does not match this return.", false);
                }
                UUID approvalId = (UUID) rs.getObject(1);
                int approver = rs.getInt(2);
                String name = rs.getString(3);
                try (PreparedStatement consume = connection.prepareStatement("""
                        UPDATE lan_api_approvals SET consumed_at=CURRENT_TIMESTAMP
                        WHERE approval_id=? AND consumed_at IS NULL
                        """)) {
                    consume.setObject(1, approvalId);
                    if (consume.executeUpdate() != 1) {
                        throw new ApiException(403, "APPROVAL_INVALID",
                                "Manager approval was already used.", false);
                    }
                }
                return new LanRefundService.Approval(approver, name, reason.trim());
            }
        }
    }

    private static ApiException apiException(LanRefundService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), ex.retryable());
    }

    private static ApiException apiException(LanHeldCartService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanSalesHistoryService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanInventoryService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanTransferService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanCatalogAdminService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanProductAdminService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanSyncAdminService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanWorkstationSettingsService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }

    private static ApiException apiException(LanCustomerAccountService.RuleViolation ex) {
        return new ApiException(ex.status(), ex.code(), ex.safeMessage(), false);
    }
    private static ApiException apiException(LanEmployeeSelfService.RuleViolation ex){
        return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);
    }
    private static ApiException apiException(LanCashOperationsService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
    private static ApiException apiException(LanCashDrawerService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
    private static ApiException apiException(LanDeviceAdminService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
    private static ApiException apiException(LanServerAdminService.RuleViolation ex){return new ApiException(ex.status,ex.code,ex.getMessage(),false);}
    private static ApiException apiException(CloudServerRegistryService.RegistryException ex){
        String code=switch(ex.code()){case "23505"->"PRIMARY_SERVER_EXISTS";case "40001"->"GENERATION_CONFLICT";case "55000"->"SERVER_READINESS_FAILED";case "P0002"->"SERVER_NOT_FOUND";default->"SERVER_REGISTRY_REJECTED";};
        return new ApiException(409,code,ex.getMessage(),false);
    }
    private static ApiException apiException(LanLocationService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
    private static ApiException apiException(LanGmailService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
    private static ApiException apiException(LanMaintenancePartsService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}
    private static ApiException apiException(LanDocumentDataService.RuleViolation ex){return new ApiException(ex.status(),ex.code(),ex.safeMessage(),false);}

    private static String displayName(AuthenticatedUser user) {
        return user.fullName() == null || user.fullName().isBlank() ? user.username() : user.fullName();
    }

    private static String requireIdempotencyKey(RequestContext context, String message) throws ApiException {
        String value = context.exchange().getRequestHeaders().getFirst("Idempotency-Key");
        if (value == null || value.isBlank() || value.length() > 160) {
            throw new ApiException(400, "IDEMPOTENCY_KEY_REQUIRED", message, false);
        }
        return value.trim();
    }

    private LanSalesService.Approval consumeApproval(Connection connection, DevicePrincipal device,
                                                       SessionPrincipal session, String token,
                                                       String permission, String action, String reason) throws Exception {
        RemoteOverrideUse use = requestOverride(connection, token);
        if (use != null) return RemoteOverrideCodes.approve(connection, use.register(), use.grant(), permission, action, reason);
        if (token == null || token.isBlank() || reason == null || reason.isBlank()) {
            throw new ApiException(403,"APPROVAL_REQUIRED","Manager approval is required for this action.",false);
        }
        String resourceHash = LanSecurity.sha256(action + "|" + reason.trim());
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT a.approval_id,a.approver_user_id,
                       COALESCE(NULLIF(TRIM(u.full_name),''),u.username,'Manager') AS approver_name
                FROM lan_api_approvals a JOIN users u ON u.user_id=a.approver_user_id
                WHERE a.approval_hash=? AND a.device_id=? AND a.requester_user_id=? AND a.location_id=?
                  AND UPPER(a.permission_key)=? AND a.action_key=? AND a.resource_hash=?
                  AND a.consumed_at IS NULL AND a.expires_at>CURRENT_TIMESTAMP
                FOR UPDATE
                """)) {
            ps.setString(1,LanSecurity.sha256(token)); ps.setObject(2,device.deviceId());
            ps.setInt(3,session.userId()); ps.setInt(4,session.locationId());
            ps.setString(5,permission.toUpperCase()); ps.setString(6,action); ps.setString(7,resourceHash);
            try (ResultSet rs=ps.executeQuery()) {
                if (!rs.next()) throw new ApiException(403,"APPROVAL_INVALID",
                        "Manager approval is expired, already used, or does not match this action.",false);
                UUID approvalId=(UUID)rs.getObject(1); int approver=rs.getInt(2); String name=rs.getString(3);
                try (PreparedStatement consume=connection.prepareStatement(
                        "UPDATE lan_api_approvals SET consumed_at=CURRENT_TIMESTAMP WHERE approval_id=?")) {
                    consume.setObject(1,approvalId); consume.executeUpdate();
                }
                return new LanSalesService.Approval(approver,name,reason.trim());
            }
        }
    }

    private ApiResult sharedLabelPrinter(RequestContext x) throws Exception {
        try { return sharedLabelPrinterOperation(x); }
        catch (IllegalArgumentException ex) { throw new ApiException(400, "INVALID_LABEL_REQUEST", ex.getMessage(), false); }
        catch (IllegalStateException ex) { throw new ApiException(409, "LABEL_PRINTER_UNAVAILABLE", ex.getMessage(), false); }
    }

    private ApiResult sharedLabelPrinterOperation(RequestContext x) throws Exception {
        requireMethod(x.exchange(), "POST");
        DevicePrincipal device = authenticateDevice(x.exchange());
        if (device.remoteAdmin() || device.studio() || device.locationId() == null)
            throw new ApiException(403, "STORE_DEVICE_REQUIRED", "Use an enrolled SmartStock store computer for shared labels.", false);
        String action = required(x.body(), "action", 20);
        SharedLabelQueue queue = SharedLabelQueue.current();
        int store = device.locationId(); String id = device.deviceId().toString();
        if ("POLL".equals(action)) return ApiResult.ok(queue.poll(store, id));
        if ("FINISH".equals(action)) return ApiResult.ok(queue.finish(store, id, required(x.body(), "id", 36),
                x.body().get("success").getAsBoolean(), optional(x.body(), "message", 300)));
        SessionPrincipal session = authenticateSession(x.exchange(), device, true);
        if (session.locationId() != store) throw new ApiException(403, "STORE_MISMATCH", "Select this computer's store.", false);
        try (Connection c = DB.getConnection()) {
            if ("CONFIGURE".equals(action)) {
                requireAnyPermission(c, session.userId(), "COMPANY_PREFERENCES");
                boolean enabled = x.body().get("enabled").getAsBoolean();
                JsonObject result = queue.configure(store, id, optional(x.body(), "name", 80), optional(x.body(), "queue", 250), enabled);
                auditSecurity(c, "SHARED_LABEL_PRINTER_CONFIGURED", device.deviceId(), session.userId(), enabled ? "USB label host configured" : "USB label sharing disabled");
                return ApiResult.ok(result);
            }
            JsonElement payload = x.body().get("payload");
            boolean receivingPriceTags = "SUBMIT".equals(action) && payload != null && payload.isJsonObject()
                    && "PRICE".equals(optional(payload.getAsJsonObject(), "action", 20))
                    && hasPermission(c, session.userId(), "RECEIVING_INVENTORY");
            if (!receivingPriceTags) {
                requireAnyPermission(c, session.userId(), "CREATE_CUSTOM_ORDER", "MANAGE_CUSTOM_ORDERS", "CUSTOM_ORDER_LOOKUP",
                        "VIEW_INVENTORY", "MANAGE_INVENTORY", "COMPANY_PREFERENCES", "MAKE_SALE");
            }
            if ("STATUS".equals(action)) return ApiResult.ok(queue.status(store));
            if ("SUBMIT".equals(action)) return ApiResult.ok(queue.enqueue(store, id, required(x.body(), "id", 36), x.body().getAsJsonObject("payload")));
            throw new IllegalArgumentException("Unknown shared label action.");
        }
    }

    private void requireAnyPermission(Connection connection, int userId, String... permissionKeys) throws Exception {
        for (String permissionKey : permissionKeys) {
            if (hasPermission(connection, userId, permissionKey)) return;
        }
        throw new ApiException(403, "PERMISSION_DENIED", "You do not have permission for this operation.", false);
    }

    private boolean hasAnyPermission(Connection connection,int userId,String...permissionKeys)throws SQLException{
        for(String permissionKey:permissionKeys)if(hasPermission(connection,userId,permissionKey))return true;
        return false;
    }

    private DevicePrincipal authenticateDevice(HttpExchange exchange) throws Exception {
        String token = bearer(exchange.getRequestHeaders(), "X-SmartStock-Device");
        if (token == null) throw new ApiException(401, "DEVICE_CREDENTIAL_REQUIRED", "This register is not paired.", false);
        String hash = LanSecurity.sha256(token);
        boolean gateway = remoteGateway(exchange);
        if (!gateway) {
            try (Connection c = DB.getConnection()) {
                var studio = StudioDeviceEnrollmentService.authenticate(c, hash, exchange.getRequestURI().getPath());
                if (studio != null) {
                    exchange.setAttribute("smartstock.deviceId", studio.deviceId());
                    exchange.setAttribute("smartstock.remoteAdmin", false);
                    return new DevicePrincipal(studio.deviceId(), studio.installationId(), studio.locationId(), false, true);
                }
            }
        }
        try (Connection connection = DB.getConnection();
             PreparedStatement ps = connection.prepareStatement("""
                     SELECT device_id, installation_id, last_store_id, COALESCE(access_mode, 'CLIENT') access_mode,
                            api_credential_hash, api_previous_credential_hash,
                            api_credential_expires_at, api_previous_expires_at
                     FROM devices
                     WHERE is_approved = TRUE AND is_blocked = FALSE
                       AND (api_credential_hash = ? OR api_previous_credential_hash = ?)
                     """)) {
            ps.setString(1, hash);
            ps.setString(2, hash);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new ApiException(401, "DEVICE_CREDENTIAL_INVALID", "This register credential is invalid or revoked.", false);
                String currentHash = rs.getString("api_credential_hash");
                Timestamp expiry = LanSecurity.constantTimeEquals(hash, currentHash)
                        ? rs.getTimestamp("api_credential_expires_at") : rs.getTimestamp("api_previous_expires_at");
                if (expiry == null || expiry.toInstant().isBefore(Instant.now())) {
                    throw new ApiException(401, "DEVICE_CREDENTIAL_EXPIRED", "This register credential needs administrator recovery.", false);
                }
                UUID deviceId = (UUID) rs.getObject("device_id");
                boolean display = "DISPLAY".equals(rs.getString("access_mode"));
                String path = exchange.getRequestURI().getPath();
                if (display && !DisplayDevicePolicy.allows(path))
                    throw new ApiException(403,"DISPLAY_READ_ONLY","Display devices can only view the work queue.",false);
                if (path.startsWith("/v1/display/") && !display)
                    throw new ApiException(403,"DISPLAY_DEVICE_REQUIRED","Pair this computer as a display device.",false);
                boolean remoteAdmin = "REMOTE_ADMIN".equals(rs.getString("access_mode"));
                if (gateway && !remoteAdmin) {
                    throw new ApiException(403, "REMOTE_ADMIN_REQUIRED", "This gateway requires an approved Remote Admin device.", false);
                }
                if (remoteAdmin && RemoteAdminPolicy.isPhysicalOperation(exchange.getRequestURI().getPath())) {
                    throw new ApiException(403, "PHYSICAL_STORE_ACCESS_REQUIRED",
                            "This action requires physical access to the selected store and is unavailable through Remote Admin.", false);
                }
                try (PreparedStatement touch = connection.prepareStatement("""
                        UPDATE devices SET last_seen = CURRENT_TIMESTAMP,
                            api_credential_last_used_at = CURRENT_TIMESTAMP
                        WHERE device_id = ?
                          AND (last_seen IS NULL OR last_seen < CURRENT_TIMESTAMP - INTERVAL '30 seconds')
                        """)) {
                    touch.setObject(1, deviceId);
                    touch.executeUpdate();
                }
                exchange.setAttribute("smartstock.deviceId", deviceId);
                exchange.setAttribute("smartstock.remoteAdmin", remoteAdmin);
                return new DevicePrincipal(deviceId, rs.getString("installation_id"),
                        (Integer) rs.getObject("last_store_id"), remoteAdmin);
            }
        }
    }

    static boolean sessionTimedOut(boolean studio,Instant expires,Instant absolute,Instant now){
        // Studio remains signed in until logout/revocation. The authenticated device
        // and client_application predicate below prevent register sessions using this policy.
        return !studio && (expires.isBefore(now)||absolute.isBefore(now));
    }

    static Instant nextSessionExpiry(boolean studio, DeviceSessionPolicy policy, Instant now, Instant absolute) {
        if (!studio && (!policy.autoLogoutEnabled() || policy.persistentLoginAllowed())) {
            return absolute;
        }
        Instant idleExpiry = now.plus(SESSION_IDLE_LIFETIME);
        return idleExpiry.isBefore(absolute) ? idleExpiry : absolute;
    }

    private SessionPrincipal authenticateSession(HttpExchange exchange, DevicePrincipal device, boolean refresh) throws Exception {
        String token = bearer(exchange.getRequestHeaders(), "Authorization");
        if (token == null) throw new ApiException(401, "SESSION_REQUIRED", "Employee login is required.", false);
        String hash = LanSecurity.sha256(token);
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement("""
                    SELECT s.session_id, s.user_id, s.location_id, s.expires_at, s.absolute_expires_at,
                           u.is_active, d.is_approved, d.is_blocked,
                           EXISTS (SELECT 1 FROM user_locations ul WHERE ul.user_id=s.user_id
                                   AND ul.location_id=s.location_id) AS store_access,
                           d.allow_persistent_login, d.auto_logout_enabled, d.auto_logout_minutes
                    FROM lan_api_sessions s
                    JOIN users u ON u.user_id = s.user_id
                    JOIN devices d ON d.device_id = s.device_id
                    WHERE s.session_hash = ? AND s.device_id = ? AND s.revoked_at IS NULL AND s.client_application = ?
                    FOR UPDATE OF s
                    """)) {
                ps.setString(1, hash);
                ps.setObject(2, device.deviceId());
                ps.setString(3,device.studio()?"smartstudio":"smartstock");
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new ApiException(401, "SESSION_INVALID", "The employee session is no longer valid.", false);
                    if (!rs.getBoolean("is_active") || (!device.studio() && !rs.getBoolean("is_approved")) || rs.getBoolean("is_blocked")) {
                        throw new ApiException(403, "SESSION_REVOKED", "Access has been revoked.", false);
                    }
                    if (device.remoteAdmin() && !rs.getBoolean("store_access")) {
                        throw new ApiException(403, "STORE_ACCESS_DENIED", "This employee no longer has store access.", false);
                    }
                    Instant now = Instant.now();
                    Instant expires = rs.getTimestamp("expires_at").toInstant();
                    Instant absolute = rs.getTimestamp("absolute_expires_at").toInstant();
                    if (sessionTimedOut(device.studio(),expires,absolute,now)) {
                        throw new ApiException(401, "SESSION_EXPIRED", "Please log in again.", false);
                    }
                    DeviceSessionPolicy policy = readDeviceSessionPolicy(rs);
                    UUID sessionId = (UUID) rs.getObject("session_id");
                    if (refresh && !device.studio()) {
                        Instant next = nextSessionExpiry(false, policy, now, absolute);
                        boolean expiryChanged = expires.isAfter(next) || (next.equals(absolute) && expires.isBefore(next));
                        try (PreparedStatement update = connection.prepareStatement("""
                                UPDATE lan_api_sessions SET expires_at = ?, last_seen_at = CURRENT_TIMESTAMP
                                WHERE session_id = ?
                                  AND (? OR last_seen_at < CURRENT_TIMESTAMP - INTERVAL '30 seconds'
                                       OR expires_at < CURRENT_TIMESTAMP + INTERVAL '5 minutes')
                                """)) {
                            update.setTimestamp(1, Timestamp.from(next));
                            update.setObject(2, sessionId);
                            update.setBoolean(3, expiryChanged);
                            if (update.executeUpdate() != 0) expires = next;
                        }
                    }
                    exchange.setAttribute("smartstock.userId", rs.getInt("user_id"));
                    exchange.setAttribute("smartstock.locationId", rs.getInt("location_id"));
                    enforceRemoteStoreAvailability(connection, exchange, rs.getInt("location_id"));
                    connection.commit();
                    return new SessionPrincipal(sessionId, rs.getInt("user_id"), rs.getInt("location_id"),
                            new SessionGrant(token, expires, policy));
                }
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    private void enforceRemoteStoreAvailability(Connection connection, HttpExchange exchange, int locationId) throws SQLException, ApiException {
        if (!Boolean.TRUE.equals(exchange.getAttribute("smartstock.remoteAdmin"))) return;
        String path = exchange.getRequestURI().getPath();
        if (!RemoteAdminPolicy.isMutation(path) || RemoteAdminPolicy.isOfflineSafeMutation(path)) return;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT last_seen_at >= CURRENT_TIMESTAMP - INTERVAL '3 minutes'
                FROM store_sync_status WHERE location_id=?
                """)) {
            ps.setInt(1, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean(1)) {
                    throw new ApiException(409, "STORE_OFFLINE_CURRENT_STATE_REQUIRED",
                            "The selected store is offline. This change requires current store state and has not been applied.", true);
                }
            }
        }
    }

    private AuthenticatedUser authenticateSupabase(Connection connection, String accessToken, int locationId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(SupabaseSessionManager.getSupabaseUrl() + "/auth/v1/user"))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", SupabaseSessionManager.getSupabasePublishableKey())
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json").GET().build();
        HttpResponse<String> response = CLOUD_HTTP.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new ApiException(401, "SUPABASE_SESSION_INVALID", "The online login session was not accepted.", false);
        }
        JsonObject user = JsonParser.parseString(response.body()).getAsJsonObject();
        String authUserId = required(user, "id", 100);
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT u.user_id, u.username, u.full_name, u.email, COALESCE(r.role_name, 'USER') role_name,
                       l.location_id, l.name location_name, COALESCE(l.timezone, '') location_timezone
                FROM users u
                LEFT JOIN roles r ON r.role_id = u.role_id
                JOIN user_locations ul ON ul.user_id = u.user_id
                JOIN locations l ON l.location_id = ul.location_id
                WHERE u.auth_user_id::text = ? AND u.is_active = TRUE AND l.location_id = ?
                """)) {
            ps.setString(1, authUserId);
            ps.setInt(2, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new ApiException(403, "STORE_ACCESS_DENIED", "This employee is not assigned to this store.", false);
                return userFrom(rs);
            }
        }
    }

    private static AuthenticatedUser loadUser(Connection connection, int userId, int locationId) throws Exception {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT u.user_id, u.username, u.full_name, u.email, COALESCE(r.role_name, 'USER') role_name,
                       l.location_id, l.name location_name, COALESCE(l.timezone, '') location_timezone
                FROM users u LEFT JOIN roles r ON r.role_id = u.role_id
                JOIN user_locations ul ON ul.user_id = u.user_id
                JOIN locations l ON l.location_id = ul.location_id
                WHERE u.user_id = ? AND u.is_active = TRUE AND l.location_id = ?
                """)) {
            ps.setInt(1, userId);
            ps.setInt(2, locationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new ApiException(403, "STORE_ACCESS_DENIED", "This employee no longer has store access.", false);
                return userFrom(rs);
            }
        }
    }

    private static SessionGrant issueSession(Connection connection, DevicePrincipal device,
                                             AuthenticatedUser user, String source) throws SQLException {
        String token = LanSecurity.randomToken();
        DeviceSessionPolicy policy = deviceSessionPolicy(connection, device.deviceId());
        Instant now = Instant.now();
        Instant absolute = now.plus(SESSION_ABSOLUTE_LIFETIME);
        Instant expires = nextSessionExpiry(device.studio(), policy, now, absolute);
        try (PreparedStatement revoke = connection.prepareStatement("""
                UPDATE lan_api_sessions SET revoked_at = CURRENT_TIMESTAMP
                WHERE device_id = ? AND user_id = ? AND revoked_at IS NULL AND client_application = ?
                """)) {
            revoke.setObject(1, device.deviceId());
            revoke.setInt(2, user.userId());
            revoke.setString(3,device.studio()?"smartstudio":"smartstock");
            revoke.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO lan_api_sessions (
                    session_hash, device_id, user_id, location_id, expires_at,
                    absolute_expires_at, auth_source, client_application
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, LanSecurity.sha256(token));
            ps.setObject(2, device.deviceId());
            ps.setInt(3, user.userId());
            ps.setInt(4, user.locationId());
            ps.setTimestamp(5, Timestamp.from(expires));
            ps.setTimestamp(6, Timestamp.from(absolute));
            ps.setString(7, source);
            ps.setString(8,device.studio()?"smartstudio":"smartstock");
            ps.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement("""
                UPDATE devices SET last_store_id = CASE WHEN access_mode='REMOTE_ADMIN' THEN last_store_id ELSE ? END,
                                   last_login_user_id = ?, last_seen = CURRENT_TIMESTAMP
                WHERE device_id = ?
                """)) {
            ps.setInt(1, user.locationId());
            ps.setInt(2, user.userId());
            ps.setObject(3, device.deviceId());
            ps.executeUpdate();
        }
        return new SessionGrant(token, expires, policy);
    }

    private List<String> loadPermissions(Connection connection, int userId) throws SQLException {
        List<String> permissions = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT DISTINCT UPPER(p.permission_key)
                FROM users u JOIN role_permissions rp ON rp.role_id = u.role_id
                JOIN permissions p ON p.permission_id = rp.permission_id
                WHERE u.user_id = ? ORDER BY 1
                """)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) permissions.add(rs.getString(1));
            }
        }
        return permissions;
    }

    private boolean hasPermission(Connection connection, int userId, String permissionKey) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT 1 FROM users u
                JOIN role_permissions rp ON rp.role_id = u.role_id
                JOIN permissions p ON p.permission_id = rp.permission_id
                WHERE u.user_id = ? AND UPPER(p.permission_key) = ? LIMIT 1
                """)) {
            ps.setInt(1, userId);
            ps.setString(2, permissionKey);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    static boolean verifyInstallerPassword(String email, String password) throws IOException {
        SupabasePasswordResult result = signInSupabasePassword(email, password);
        if (result.status() == SupabasePasswordStatus.UNAVAILABLE) throw new IOException("Password verification unavailable");
        return result.status() == SupabasePasswordStatus.SUCCESS;
    }

    private static SupabasePasswordResult signInSupabasePassword(String email, String password) {
        if (email == null || email.isBlank()) return new SupabasePasswordResult(SupabasePasswordStatus.REJECTED, null, null);
        JsonObject body = new JsonObject();
        body.addProperty("email", email);
        body.addProperty("password", password);
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(SupabaseSessionManager.getSupabaseUrl() + "/auth/v1/token?grant_type=password"))
                    .timeout(Duration.ofSeconds(20))
                    .header("apikey", SupabaseSessionManager.getSupabasePublishableKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8)).build();
            HttpResponse<String> response = CLOUD_HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                return new SupabasePasswordResult(SupabasePasswordStatus.SUCCESS,
                        optionalJsonString(json, "access_token"), optionalJsonString(json, "refresh_token"));
            }
            return new SupabasePasswordResult(SupabasePasswordStatus.REJECTED, null, null);
        } catch (Exception ex) {
            return new SupabasePasswordResult(SupabasePasswordStatus.UNAVAILABLE, null, null);
        }
    }

    private ResolvedLoginUser resolveLoginUser(Connection connection, String identifier, int locationId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT u.user_id, u.username, u.full_name, u.email, u.badge_id,
                       COALESCE(r.role_name, 'USER') AS role_name,
                       l.location_id, l.name AS location_name, COALESCE(l.timezone, '') AS location_timezone
                FROM users u
                LEFT JOIN roles r ON r.role_id = u.role_id
                JOIN user_locations ul ON ul.user_id = u.user_id AND ul.location_id = ?
                JOIN locations l ON l.location_id = ul.location_id
                WHERE COALESCE(u.is_active, TRUE) = TRUE
                  AND (LOWER(u.username) = LOWER(?) OR LOWER(u.email) = LOWER(?)
                       OR UPPER(REGEXP_REPLACE(COALESCE(u.badge_id, ''), '[^a-zA-Z0-9]', '', 'g')) = ?)
                LIMIT 1
                """)) {
            ps.setInt(1, locationId);
            ps.setString(2, identifier);
            ps.setString(3, identifier);
            ps.setString(4, BadgeCredentialService.normalizeBadge(identifier));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new ResolvedLoginUser(rs.getInt("user_id"), rs.getString("username"),
                        rs.getString("full_name"), rs.getString("email"), rs.getString("badge_id"),
                        rs.getString("role_name"), rs.getInt("location_id"), rs.getString("location_name"),
                        rs.getString("location_timezone"));
            }
        }
    }

    private Map<String, Object> sessionResponse(SessionGrant session, AuthenticatedUser user, List<String> permissions,
                                                UUID deviceId, SupabasePasswordResult supabaseTokens) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionToken", session.token());
        result.put("expiresAt", session.expiresAt().toString());
        result.put("user", user);
        result.put("permissions", permissions);
        result.put("deviceId", deviceId.toString());
        DeviceSessionPolicy policy = session.policy();
        result.put("persistentLoginAllowed", policy.persistentLoginAllowed());
        result.put("autoLogoutEnabled", policy.autoLogoutEnabled());
        result.put("autoLogoutMinutes", policy.autoLogoutMinutes());
        if (supabaseTokens != null && supabaseTokens.status() == SupabasePasswordStatus.SUCCESS) {
            result.put("supabaseAccessToken", supabaseTokens.accessToken());
            result.put("supabaseRefreshToken", supabaseTokens.refreshToken());
        }
        return result;
    }

    private static DeviceSessionPolicy deviceSessionPolicy(Connection connection, UUID deviceId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT allow_persistent_login, auto_logout_enabled, auto_logout_minutes
                FROM devices WHERE device_id = ?
                """)) {
            ps.setObject(1, deviceId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readDeviceSessionPolicy(rs) : new DeviceSessionPolicy(false, false, 15);
            }
        }
    }

    private static DeviceSessionPolicy readDeviceSessionPolicy(ResultSet rs) throws SQLException {
        int minutes = rs.getInt("auto_logout_minutes");
        if (rs.wasNull()) minutes = 15;
        return new DeviceSessionPolicy(rs.getBoolean("allow_persistent_login"),
                rs.getBoolean("auto_logout_enabled"), Math.max(1, Math.min(480, minutes)));
    }

    record DeviceSessionPolicy(boolean persistentLoginAllowed, boolean autoLogoutEnabled, int autoLogoutMinutes) { }

    private static String optionalJsonString(JsonObject json, String key) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : null;
    }

    private static ApiException creditHoldRejection(CustomerCreditHold.Rejected hold) {
        return new ApiException(409, CustomerCreditHold.CODE, hold.getMessage(), false);
    }

    private void handle(HttpExchange exchange, Operation operation) throws IOException {
        handle(exchange,operation,true);
    }

    private void handle(HttpExchange exchange, Operation operation, boolean auditUnauthenticated) throws IOException {
        long started = System.nanoTime();
        UUID requestId = UUID.randomUUID();
        exchange.getResponseHeaders().set("X-Request-Id", requestId.toString());
        int status = 500;
        int resultCount = -1;
        String outcome = "ERROR";
        ApiEnvelope envelope;
        try {
            if (ServerRoleGuard.blocks(exchange.getRequestURI().getPath())) {
                throw new ApiException(503, "SERVER_NOT_PRIMARY", ServerRoleGuard.safeMessage(), true);
            }
            requireDeviceHeaderBeforeBody(exchange);
            // OCR authorizes the workstation and employee before accepting large page images.
            boolean ocr = exchange.getRequestURI().getPath().startsWith(StudioPdfOcrService.PATH);
            JsonObject body = readsBody(exchange.getRequestMethod()) && !ocr ? readJson(exchange) : new JsonObject();
            ApiResult result = operation.run(new RequestContext(exchange, body, requestId));
            status = result.status();
            resultCount = PerformanceDiagnostics.resultCount(result.data());
            outcome = status < 400 ? "SUCCESS" : "DENIED";
            envelope = success(result.data());
            recordRemoteCommand(requestId, exchange);
        } catch (RemoteOverrideCodes.Rejected ex) {
            status = "VALIDATION_ERROR".equals(ex.code) ? 400 : 403;
            outcome = "DENIED";
            envelope = failure(ex.code, ex.getMessage(), false);
        } catch (CustomerCreditHold.Rejected ex) {
            status = 409;
            outcome = "DENIED";
            envelope = failure(CustomerCreditHold.CODE, ex.getMessage(), false);
        } catch (StudioDeviceEnrollmentService.Denied ex) {
            status=ex.status; outcome="DENIED"; envelope=failure(ex.code,ex.getMessage(),ex.status==409);
        } catch (ApiException ex) {
            status = ex.status;
            outcome = status == 401 || status == 403 ? "DENIED" : "ERROR";
            envelope = failure(ex.code, ex.getMessage(), ex.retryable);
        } catch (Exception ex) {
            ex.printStackTrace();
            envelope = failure("INTERNAL_ERROR", "SmartStock could not complete this request.", true);
        } finally {
            remoteOverride.remove();
        }
        PerformanceDiagnostics.record("server", exchange.getRequestURI().getPath(), started,
                status < 400, resultCount);
        if (auditUnauthenticated || Boolean.TRUE.equals(exchange.getAttribute("smartstock.storeKeyRelayVerified")))
            bestEffortRequestAudit(requestId, exchange, status, outcome);
        send(exchange, status, envelope);
        WebRuntimeMetrics.record("lan",exchange);
    }

    private void recordRemoteCommand(UUID requestId, HttpExchange exchange) {
        if (!Boolean.TRUE.equals(exchange.getAttribute("smartstock.remoteAdmin"))) return;
        String path = exchange.getRequestURI().getPath();
        if (!RemoteAdminPolicy.isMutation(path)) return;
        Object location = exchange.getAttribute("smartstock.locationId");
        if (!(location instanceof Integer locationId)) return;
        try (Connection connection = DB.getConnection(); PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO remote_admin_commands(command_id,location_id,device_id,user_id,operation,status,details)
                VALUES (?,?,?,?,?,CASE WHEN EXISTS (
                    SELECT 1 FROM store_sync_status WHERE location_id=?
                      AND last_seen_at >= CURRENT_TIMESTAMP - INTERVAL '3 minutes'
                ) THEN 'APPLIED_CLOUD' ELSE 'PENDING_STORE' END,?)
                ON CONFLICT(command_id) DO NOTHING
                """)) {
            ps.setObject(1, requestId); ps.setInt(2, locationId);
            ps.setObject(3, exchange.getAttribute("smartstock.deviceId"));
            Object user = exchange.getAttribute("smartstock.userId");
            if (user instanceof Integer userId) ps.setInt(4, userId); else ps.setNull(4, java.sql.Types.INTEGER);
            ps.setString(5, path); ps.setInt(6, locationId);
            ps.setString(7, RemoteAdminPolicy.isOfflineSafeMutation(path)
                    ? "Conflict-safe cloud change" : "Applied while store was online");
            ps.executeUpdate();
        } catch (Exception ex) {
            System.err.println("Remote Admin command audit could not be recorded: " + ex.getMessage());
        }
    }

    private void bestEffortRequestAudit(UUID requestId, HttpExchange exchange, int status, String outcome) {
        try (Connection connection = DB.getConnection();
             PreparedStatement ps = connection.prepareStatement("""
                     INSERT INTO lan_api_request_audit (
                         request_id, device_id, user_id, location_id, method, route,
                         operation_key, outcome, status_code, source_address
                     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::inet)
                     """)) {
            ps.setObject(1, requestId);
            ps.setObject(2, exchange.getAttribute("smartstock.deviceId"));
            Object userId = exchange.getAttribute("smartstock.userId");
            if (userId == null) ps.setNull(3, java.sql.Types.INTEGER); else ps.setInt(3, (Integer) userId);
            Object locationId = exchange.getAttribute("smartstock.locationId");
            if (locationId == null) ps.setNull(4, java.sql.Types.INTEGER); else ps.setInt(4, (Integer) locationId);
            ps.setString(5, exchange.getRequestMethod());
            ps.setString(6, exchange.getRequestURI().getPath());
            ps.setString(7, exchange.getRequestURI().getPath());
            ps.setString(8, outcome);
            ps.setInt(9, status);
            String address = exchange.getRemoteAddress() == null ? null
                    : exchange.getRemoteAddress().getAddress().getHostAddress();
            ps.setString(10, address);
            ps.executeUpdate();
        } catch (Exception ex) {
            System.err.println("LAN request audit failed for " + requestId + ": " + ex.getMessage());
        }
    }

    static void auditSecurity(Connection connection, String type, UUID deviceId, Integer actor, String details) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO security_audit_events (event_type, device_id, actor_user_id, details)
                VALUES (?, ?, ?, ?)
                """)) {
            ps.setString(1, type);
            ps.setObject(2, deviceId);
            if (actor == null) ps.setNull(3, java.sql.Types.INTEGER); else ps.setInt(3, actor);
            ps.setString(4, details);
            ps.executeUpdate();
        }
    }

    private void requirePairingPhrase(JsonObject body) throws ApiException {
        if (!tlsIdentity.acceptsPairingPhrase(optional(body, "pairingPhrase", 64))) {
            throw new ApiException(403, "PAIRING_PHRASE_INVALID", "The administrator pairing phrase is invalid or expired.", false);
        }
    }

    private static void requireDeviceHeaderBeforeBody(HttpExchange exchange) throws ApiException {
        if ("/v1/loyalty/peer".equals(exchange.getRequestURI().getPath()) && exchange.getRequestHeaders().getFirst("X-Loyalty-Signature")!=null) return;
        if (StoreKeyPeer.PATH.equals(exchange.getRequestURI().getPath())
                && exchange.getRequestHeaders().getFirst(StoreKeyPeer.SIGNATURE_HEADER) != null) return;
        if (DEVICE_HEADER_EXEMPT_ROUTES.contains(exchange.getRequestURI().getPath())) return;
        String credential = exchange.getRequestHeaders().getFirst("X-SmartStock-Device");
        if (credential == null || credential.isBlank()) {
            throw new ApiException(401, "DEVICE_CREDENTIAL_REQUIRED", "This register is not paired.", false);
        }
    }

    private static JsonObject readJson(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        int limit = StudioPdfOcrService.PATH.equals(path) ? StudioPdfOcrService.MAX_BASE64_CHARS + 1024
                : StudioImageGeneration.PATH.equals(path) ? StudioImageGeneration.MAX_BODY_BYTES
                : SocialMediaAccess.PATH.equals(path) ? 2048
                : StoreKeyPeer.PATH.equals(path) ? 8 * 1024
                : "/v1/studio/remove-background".equals(path) ? 8 * 1024 * 1024 + 1024
                : "/v1/products/ad-draft".equals(path) ? MAX_CLOUD_FILE_BODY_BYTES
                : "/v1/products/image-coverage-assign".equals(path) ? MAX_CLOUD_FILE_BODY_BYTES
                : "/v1/products/studio-import".equals(path) ? 4 * 1024 * 1024
                : "/v1/products/studio-review-upload".equals(path) ? 16 * 1024 * 1024
                : "/v1/cloud/storage/upload".equals(path) ? MAX_CLOUD_FILE_BODY_BYTES
                : "/v1/configuration/update".equals(path) || "/v1/studio/templates".equals(path) ? MAX_IMAGE_BODY_BYTES
                : "/v1/sales-tasks/update".equals(path) ? 8 * 1024 * 1024
                : "/v1/storefront/mutation".equals(path) ? MAX_STOREFRONT_PROOF_BODY_BYTES : "/v1/overseas-orders/workflow".equals(path) ? 3 * 1024 * 1024 : MAX_BODY_BYTES;
        int declared = parseContentLength(exchange.getRequestHeaders().getFirst("Content-Length"));
        if (declared > limit) throw new ApiException(413, "BODY_TOO_LARGE", "The request is too large.", false);
        byte[] bytes = exchange.getRequestBody().readNBytes(limit + 1);
        if (bytes.length > limit) throw new ApiException(413, "BODY_TOO_LARGE", "The request is too large.", false);
        if (bytes.length == 0) return new JsonObject();
        try {
            return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception ex) {
            throw new ApiException(400, "INVALID_JSON", "The request body is invalid.", false);
        }
    }

    private static int parseContentLength(String value) {
        try { return value == null ? -1 : Integer.parseInt(value); }
        catch (NumberFormatException ex) { return -1; }
    }

    private static boolean readsBody(String method) {
        return "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
    }

    private static String encryptForDevice(String publicKeyText, String secret) throws Exception {
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyText)));
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return Base64.getEncoder().encodeToString(cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
    }

    private static String bearer(Headers headers, String name) {
        String value = headers.getFirst(name);
        if (value == null || value.isBlank()) return null;
        if ("Authorization".equalsIgnoreCase(name)) {
            return value.regionMatches(true, 0, "Bearer ", 0, 7) ? value.substring(7).trim() : null;
        }
        return value.trim();
    }

    private static String required(JsonObject object, String key, int maxLength) throws ApiException {
        String value = optional(object, key, maxLength);
        if (value == null) throw new ApiException(400, "VALIDATION_ERROR", key + " is required.", false);
        return value;
    }

    private static int requiredInt(JsonObject object, String key) throws ApiException {
        try { return object.get(key).getAsInt(); }
        catch (Exception ex) { throw new ApiException(400, "VALIDATION_ERROR", key + " is required.", false); }
    }

    private static long requiredNonNegativeLong(JsonObject object, String key) throws ApiException {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            throw new ApiException(400, "VALIDATION_ERROR", "Missing required field: " + key, false);
        }
        try {
            long value = object.get(key).getAsBigDecimal().longValueExact();
            if (value < 0) throw new NumberFormatException();
            return value;
        } catch (Exception ex) {
            throw new ApiException(400, "VALIDATION_ERROR", "Invalid value for: " + key, false);
        }
    }

    private static long requiredStudioId(JsonObject body) throws ApiException {
        try {
            long id=body.get("productId").getAsBigDecimal().longValueExact();
            CatalogStudioTarget.from(id);
            return id;
        } catch (Exception error) {
            throw new ApiException(400,"VALIDATION_ERROR","Choose a valid catalog photo owner.",false);
        }
    }

    private static long requiredLong(JsonObject object, String key) throws ApiException {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            throw new ApiException(400, "VALIDATION_ERROR", "Missing required field: " + key, false);
        }
        try {
            long value = object.get(key).getAsLong();
            if (value <= 0) throw new NumberFormatException();
            return value;
        } catch (Exception ex) {
            throw new ApiException(400, "VALIDATION_ERROR", "Invalid value for: " + key, false);
        }
    }

    private static String optional(JsonObject object, String key, int maxLength) throws ApiException {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return null;
        String value = object.get(key).getAsString().trim();
        if (value.isEmpty()) return null;
        if (value.length() > maxLength) throw new ApiException(400, "VALIDATION_ERROR", key + " is too long.", false);
        return value;
    }

    private static void requireMethod(HttpExchange exchange, String method) throws ApiException {
        if (!method.equals(exchange.getRequestMethod())) {
            throw new ApiException(405, "METHOD_NOT_ALLOWED", "Use " + method + " for this endpoint.", false);
        }
    }

    private static AuthenticatedUser userFrom(ResultSet rs) throws SQLException {
        return new AuthenticatedUser(rs.getInt("user_id"), rs.getString("username"), rs.getString("full_name"),
                rs.getString("email"), rs.getString("role_name"), rs.getInt("location_id"),
                rs.getString("location_name"), rs.getString("location_timezone"));
    }

    private static ApiEnvelope success(Object data) {
        return new ApiEnvelope(true, data, null);
    }

    private static ApiEnvelope failure(String code, String message, boolean retryable) {
        return new ApiEnvelope(false, null, new ApiError(code, message, retryable, Map.of()));
    }

    private static void send(HttpExchange exchange, int status, ApiEnvelope envelope) throws IOException {
        byte[] bytes = GSON.toJson(envelope).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    @Override
    public void close() {
        if (remoteConnection != null) remoteConnection.close();
        documentService.close();
        customOrderMediaMaintenance.close();
        crossStoreOrderViews.close();
        quotationExpiry.close();
        studioImageGeneration.close();
        synchronized(this){
            storefrontStopped=true;
            if(storefrontRuntime!=null)storefrontRuntime.close();
        }
        stopEmployeeRegistrationWeb();
        stopMobileItemWeb();
        if (storeKeyRelayListener!=null) storeKeyRelayListener.stop(2);
        server.stop(2);
        if (discoveryService != null) discoveryService.close();
        DB.shutdown();
    }

    MobileLogin authenticateMobileLogin(String identifier,String secret,int locationId)throws Exception{
        if(locationId<=0)throw new ApiException(503,"STORE_NOT_CONFIGURED","This server has no configured store.",false);
        if(identifier==null||identifier.isBlank())throw new ApiException(400,"LOGIN_REQUIRED","Login credentials are required.",false);
        if(secret==null)secret="";
        try(Connection c=DB.getConnection()){
            LoginSecurityService.requireAllowed(c,identifier);ResolvedLoginUser resolved=resolveLoginUser(c,identifier,locationId);
            if(resolved==null){LoginSecurityService.recordFailure(c,null,identifier,"Unknown mobile item web login identifier");throw new ApiException(401,"LOGIN_FAILED","The login was not accepted.",false);}
            boolean badge=BadgeCredentialService.normalizeBadge(identifier).equals(BadgeCredentialService.normalizeBadge(resolved.badgeId()));String source;char[] entered=secret.toCharArray();
            try{
                if(badge){boolean pin=ServerCompanyCustomizationRepository.isBadgePinRequired(c,locationId);if(pin&&!LocalAuthCacheService.verifyEmployeePin(c,resolved.userId(),entered)){LoginSecurityService.recordFailure(c,null,identifier,"Mobile badge PIN failed");throw new ApiException(401,"LOGIN_FAILED","The login was not accepted.",false);}source=pin?"BADGE_PIN":"BADGE_ONLY";}
                else{SupabasePasswordResult online=signInSupabasePassword(resolved.email(),secret);if(online.status()==SupabasePasswordStatus.SUCCESS){LocalAuthCacheService.savePasswordVerifier(c,resolved.cachedUser(),entered);source="SUPABASE_PASSWORD";}else if(LocalAuthCacheService.verifyEmployeePin(c,resolved.userId(),entered))source="EMPLOYEE_PIN";else if(online.status()==SupabasePasswordStatus.UNAVAILABLE&&LocalAuthCacheService.verify(c,identifier,entered,locationId)!=null)source="LOCAL_PASSWORD_CACHE";else{LoginSecurityService.recordFailure(c,null,identifier,"Mobile password or PIN failed");throw new ApiException(401,"LOGIN_FAILED","The login was not accepted.",false);}}
            }finally{java.util.Arrays.fill(entered,'\0');}
            LoginSecurityService.recordSuccess(c,identifier);return new MobileLogin(resolved.userId(),resolved.username(),resolved.fullName(),resolved.roleName(),resolved.locationId(),resolved.locationName(),source);
        }
    }
    List<String> mobilePermissions(int userId)throws SQLException{try(Connection c=DB.getConnection()){return loadPermissions(c,userId);}}
    String mobileDisplayName(Connection c,int userId,int locationId)throws Exception{return displayName(loadUser(c,userId,locationId));}
    void requireMobileAny(int userId,String...keys)throws Exception{try(Connection c=DB.getConnection()){requireAnyPermission(c,userId,keys);}}
    void requireMobileCustomPermission(int userId)throws Exception{requireMobileAny(userId,"MANAGE_CUSTOM_ORDER_ITEMS","CUSTOM_ORDER_ITEMS","MANAGE_CUSTOM_ORDERS");}

    private interface Operation { ApiResult run(RequestContext context) throws Exception; }
    @FunctionalInterface private interface CashDrawerOperation { Map<String,Object> run(Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser u) throws Exception; }
    @FunctionalInterface private interface DeviceAdminOperation { Map<String,Object> run(Connection c,SessionPrincipal s) throws Exception; }
    @FunctionalInterface private interface RegisterTransferOperation { Map<String,Object> run(Connection c,DevicePrincipal d,SessionPrincipal s) throws Exception; }
    @FunctionalInterface private interface TimeClockAutoCloseMutation { Map<String,Object> run(Connection c,SessionPrincipal s,AuthenticatedUser u) throws Exception; }
    @FunctionalInterface private interface TimeClockCoreMutation { Map<String,Object> run(Connection c,DevicePrincipal d,SessionPrincipal s,AuthenticatedUser u) throws Exception; }
    @FunctionalInterface private interface ScheduleOperation { Map<String,Object> run(Connection c,DevicePrincipal d,SessionPrincipal s) throws Exception; }
    @FunctionalInterface private interface RoleAdminOperation { Map<String,Object> run(Connection c,SessionPrincipal s) throws Exception; }
    private record RequestContext(HttpExchange exchange, JsonObject body, UUID requestId) { }
    private record ApiResult(int status, Object data) { static ApiResult ok(Object data) { return new ApiResult(200, data); } }
    private record ApiEnvelope(boolean success, Object data, ApiError error) { }
    private record ApiError(String code, String message, boolean retryable, Map<String, String> fields) { }
    private record DevicePrincipal(UUID deviceId, String installationId, Integer locationId, boolean remoteAdmin, boolean studio) {
        DevicePrincipal(UUID id,String installation,Integer location,boolean remote) {this(id,installation,location,remote,false);}
    }
    private record SessionGrant(String token, Instant expiresAt, DeviceSessionPolicy policy) { }
    private record SessionPrincipal(UUID sessionId, int userId, int locationId, SessionGrant grant) { }
    private record AuthenticatedUser(int userId, String username, String fullName, String email, String role,
                                     int locationId, String locationName, String locationTimezone) { }
    record MobileLogin(int userId,String username,String fullName,String role,int locationId,String locationName,String source){}
    private enum SupabasePasswordStatus { SUCCESS, REJECTED, UNAVAILABLE }
    private record SupabasePasswordResult(SupabasePasswordStatus status, String accessToken,
                                          String refreshToken) { }
    private record ResolvedLoginUser(int userId, String username, String fullName, String email,
                                     String badgeId, String roleName, int locationId,
                                     String locationName, String locationTimezone) {
        private AuthenticatedUser authenticatedUser() {
            return new AuthenticatedUser(userId, username, fullName, email, roleName,
                    locationId, locationName, locationTimezone);
        }

        private LocalAuthCacheService.CachedUser cachedUser() {
            return new LocalAuthCacheService.CachedUser(userId, username, fullName, email, badgeId,
                    roleName, locationId, locationName, locationTimezone);
        }
    }

    static final class ApiException extends Exception {
        private final int status;
        private final String code;
        private final boolean retryable;
        private ApiException(int status, String code, String message, boolean retryable) {
            super(message); this.status = status; this.code = code; this.retryable = retryable;
        }
    }
}

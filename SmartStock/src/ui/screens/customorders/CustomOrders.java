package ui.screens.customorders;

import ui.helpers.ScanChoice;

import Receipt.CustomOrderLabelPrinter;
import Receipt.CustomOrderSlipBuilder;
import Receipt.CustomOrderSlipData;
import Receipt.CustomOrderSlipPrinter;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import managers.PermissionManager;
import managers.SessionManager;
import managers.CompanyCustomizationManager;
import services.CustomOrderDataService;
import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.CustomerOption;
import services.CustomOrderDataService.OrderLineRequest;
import services.CustomOrderDataService.OrderSaveRequest;
import services.CustomOrderDataService.PrintAddonRequest;
import services.CustomOrderDataService.PrintMaterialOption;
import services.CustomOrderDataService.PrintSizePresetOption;
import services.CustomOrderDataService.VariantOption;
import services.EmailOutboxService;
import services.LanApiClient;
import services.LanCustomOrderWorkflowService;
import services.LanJson;
import services.ManagerApprovalService;
import ui.components.AppMenuBar;
import ui.components.LoadingStatePanel;
import ui.helpers.CachedUiLoader;
import ui.helpers.SessionDataCache;
import ui.helpers.UiTaskRunner;
import ui.helpers.WindowHelper;
import ui.screens.CustomOrderSlipPreview;
import utils.CurrencyFormatter;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Register-side custom-order workflow. All persistence is performed by the store service. */
public class CustomOrders extends JFrame {
    private static final Gson GSON=LanJson.create();
    private final List<CartLine>lines=new ArrayList<>();
    private final DefaultTableModel myModel=model(CustomOrderListColumns.headings());private final JTable myTable=new JTable(myModel);private final JTextArea myDetails=details();private final JTextField mySearch=new JTextField();private final JComboBox<String>myStatus=new JComboBox<>(new String[]{"All","ASSIGNED","IN_PROGRESS","READY","COMPLETED","DELIVERED","CANCELLED"});private final TableRowSorter<DefaultTableModel>mySorter=new TableRowSorter<>(myModel);
    private CustomOrdersLookupTabPanel lookup, allOrders;
    private JTabbedPane orderTabs;
    private ui.screens.OrdersWorkQueuePanel workQueue;
    private Long requestedLookupOrder;
    private JsonObject amendment;
    private long amendmentOrderId;
    private List<Long> amendmentScope = List.of();
    private final Map<CartLine,Long> amendmentLineIds = new java.util.IdentityHashMap<>();
    private final java.util.Set<CartLine> originalAmendmentLines = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final JLabel amendmentBalance = new JLabel();
    private Consumer<Boolean> amendmentCompletion;
    private boolean editingAmendmentGroup;
    private boolean amendmentReady;
    private ManagerApprovalService.ApprovalResult amendmentCreditApproval;
    private JsonObject amendedDetails;
    private boolean tabsShowingAllOrders(){return orderTabs!=null&&orderTabs.getSelectedComponent()==allOrders;}
    private CustomOrdersNewOrderTabPanel guidedOrder;
    private String selectedPaymentMethod;
    private boolean loadingCatalog;
    private BigDecimal minimumDepositPercent=BigDecimal.ZERO;
    private long customOrderFileLimitBytes=104857600L;
    private boolean roundToNearestTwenty=true;
    private boolean alwaysPrintOrderSlip;
    private Map<Long,List<VariantOption>> variantsByItem=Map.of();
    private Map<Long,List<PrintSizePresetOption>> presetsByMaterial=Map.of();
    private Long pendingVariantSelectionId;
    private int editingLine = -1;
    private String editingSetId;
    private String buildingSetId;
    private boolean buildingSet;
    private TableRowSorter<DefaultTableModel> cartSorter;
    private final List<String> summarySetIds=new ArrayList<>();
    private final CustomOrderSubmission<SaveOutcome> orderSubmission = new CustomOrderSubmission<>();
    private ManagerApprovalService.ApprovalResult orderCreditApproval;
    private final List<Path> draftFiles = new ArrayList<>();
    private final LoadingStatePanel loadingState=new LoadingStatePanel();
    private final Map<JsonObject,String> mutationKeys=new java.util.IdentityHashMap<>();
    private ManagerApprovalService.OverrideContext draftOverride = new ManagerApprovalService.OverrideContext("CUSTOM_ORDER");
    private ManagerApprovalService.OverrideContext savedOrderOverride;
    private CrossStoreOrdersPanel sharedOrders;
    private Long overrideOrderId;

    private ManagerApprovalService.OverrideContext overrideFor(long orderId) {
        if (!java.util.Objects.equals(overrideOrderId, orderId)) {
            if (savedOrderOverride != null) savedOrderOverride.endInBackground();
            savedOrderOverride = new ManagerApprovalService.OverrideContext("CUSTOM_ORDER", Long.toString(orderId));
            overrideOrderId = orderId;
        }
        return savedOrderOverride;
    }

    private ManagerApprovalService.OverrideContext draftApproval() {
        return amendment == null ? draftOverride : overrideFor(amendmentOrderId);
    }

    private void endOrderOverrides() {
        ManagerApprovalService.OverrideContext context = savedOrderOverride != null && savedOrderOverride.id() != null
                ? savedOrderOverride : draftOverride;
        if (context.id() == null) {
            JOptionPane.showMessageDialog(this, "No override code is attached.");
            return;
        }
        try {
            ui.helpers.ResponsiveTask.await(this, "Ending override…", () -> {
                context.end();
                return Boolean.TRUE;
            });
        } catch (Exception failure) {
            error(failure);
        }
    }

    private JButton endOverrideButton() {
        JButton button = new JButton("End Override");
        button.addActionListener(event -> endOrderOverrides());
        return button;
    }

    @Override protected void processWindowEvent(java.awt.event.WindowEvent event) {
        if (event.getID() == java.awt.event.WindowEvent.WINDOW_CLOSED) {
            draftOverride.endInBackground();
            if (amendment == null && savedOrderOverride != null) savedOrderOverride.endInBackground();
            if (sharedOrders != null) sharedOrders.closeOverride();
        }
        super.processWindowEvent(event);
    }

    public CustomOrders(){this(false);}
    protected CustomOrders(boolean orderManagementMode){
        setTitle(orderManagementMode?"SmartStock – Custom Orders":"Custom Orders");
        setSize(1320,800);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setJMenuBar(AppMenuBar.create(this,orderManagementMode?"Orders":"CustomOrders"));

        if(orderManagementMode){getJMenuBar().setPreferredSize(new Dimension(0,39));}
        JTabbedPane tabs=new JTabbedPane();
        boolean customAccess=can("CREATE_CUSTOM_ORDER")||can("MANAGE_CUSTOM_ORDERS")||can("CUSTOM_ORDER_LOOKUP")||can("CUSTOM_ORDER_OVERRIDES")||can("VIEW_ASSIGNED_CUSTOM_ORDERS")||can("ORDERS_MANAGER_DASHBOARD");
        if(!orderManagementMode&&can("CREATE_CUSTOM_ORDER")){
            tabs.addTab("New Order",newOrderTab());
        }
        if(orderManagementMode&&customAccess){
            tabs.addTab("Order Lookup",lookupTab());
            if(can("CUSTOM_ORDER_LOOKUP")||can("MANAGE_CUSTOM_ORDERS")||can("CUSTOM_ORDER_OVERRIDES")){
                var shared=new CrossStoreOrdersPanel(can("CUSTOM_ORDER_LINE_DELIVERY")||can("CUSTOM_ORDER_OVERRIDES"),
                        can("CUSTOM_ORDER_PRODUCTION_STEPS")||can("CUSTOM_ORDER_OVERRIDES"),CustomOrders::can);
                sharedOrders = shared;
                tabs.addTab("Cross-store Orders",shared);
                tabs.addChangeListener(event->{if(tabs.getSelectedComponent()==shared)shared.refresh();});
            }
        }

        tabs.addChangeListener(e->{if(allOrders!=null&&tabs.getSelectedComponent()==allOrders)allOrders.load(handler());if(workQueue!=null&&tabs.getSelectedComponent()==workQueue)workQueue.refresh();});
        orderTabs=tabs;
        if(tabs.getTabCount()==0){
            add(new JLabel("You do not have permission to access this screen.",SwingConstants.CENTER));
        }else{
            if(orderManagementMode){JPanel root=new JPanel(new BorderLayout());root.add(OrdersDesign.header(SessionManager.getCurrentLocationName(),SessionManager.getCurrentUserDisplayName(),LocalDate.now(ui.helpers.StoreTimeZoneHelper.getStoreZone())),BorderLayout.NORTH);root.add(tabs.getTabCount()>1?tabs:lookup,BorderLayout.CENTER);add(root,BorderLayout.CENTER);setSize(1490,1056);setMinimumSize(new Dimension(1100,760));}
            else add(guidedOrder,BorderLayout.CENTER);
        }
        JPanel footer=new JPanel(new BorderLayout());footer.add(loadingState,BorderLayout.CENTER);
        if(!orderManagementMode&&(can("RECORD_CUSTOM_ORDER_SPOILS")||can("REVERSE_CUSTOM_ORDER_SPOILS")||can("MANAGE_CUSTOM_ORDERS"))){
            JButton phone=new JButton("Custom Order Spoils / Phone QR");
            phone.addActionListener(e->new ui.screens.MobileItemWebDialog(this,"spoils=1").setVisible(true));
            JPanel actions=new JPanel();actions.add(phone);
            JButton spoilHistory=new JButton("Internal Spoil History");
            spoilHistory.addActionListener(e->{Long id=tabs.getSelectedComponent()==allOrders&&allOrders!=null?selected(allOrders.table,allOrders.model):tabs.getSelectedComponent()==lookup&&lookup!=null?selected(lookup.table,lookup.model):selected(myTable,myModel);if(id==null){JOptionPane.showMessageDialog(this,"Select a saved order in Order Lookup or My Orders.");return;}CustomOrderSpoilDialog.show(this,id);});
            actions.add(spoilHistory);footer.add(actions,BorderLayout.EAST);
        }
        footer.add(endOverrideButton(),BorderLayout.WEST);
        add(footer,BorderLayout.SOUTH);
        WindowHelper.configurePosWindow(this);
        if(!orderManagementMode){
            loadCatalog();
        }else if(customAccess){
            loadOrders();
        }
    }

    private CustomOrders(CustomOrders owner,long orderId,JsonObject draft,List<Long> scope,Consumer<Boolean> completion) {
        amendment = draft;
        amendmentOrderId = orderId;
        amendmentScope = List.copyOf(scope);
        savedOrderOverride = owner.overrideFor(orderId);
        overrideOrderId = orderId;
        amendmentCompletion = completion;
        setTitle("Edit Custom Order "+draft.get("number").getAsString());
        setSize(1320,800);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        add(newOrderTab(),BorderLayout.CENTER);
        JPanel approvalFooter = new JPanel(new BorderLayout());
        approvalFooter.add(endOverrideButton(), BorderLayout.WEST);
        approvalFooter.add(loadingState, BorderLayout.CENTER);
        add(approvalFooter,BorderLayout.SOUTH);
        guidedOrder.configureAmendment(getTitle(),amendmentBalance,this::editAmendmentDetails,this::saveAmendment,this::closeAmendment);
        guidedOrder.pricePendingBox.setSelected(draft.get("pending").getAsBoolean());
        orderSubmission.completed();
        loadCatalog();
        setLocationRelativeTo(owner);
    }

    private void closeAmendment() {
        if (orderSubmission.unresolved()) {
            JOptionPane.showMessageDialog(this,"Confirm the pending edit by retrying Save Changes before closing.");
            return;
        }
        dispose();
    }

    private void restoreAmendmentLines() {
        if (amendmentReady) return;
        if(amendment.has("variants")) {
            for(var entry:amendment.getAsJsonObject("variants").entrySet())
                variantsByItem.put(Long.parseLong(entry.getKey()),GSON.fromJson(entry.getValue(),new TypeToken<List<VariantOption>>(){}.getType()));
        }
        for (var element : amendment.getAsJsonArray("lines")) {
            JsonObject stored = element.getAsJsonObject();
            long id = stored.get("id").getAsLong();
            if (!amendmentScope.contains(id)) continue;
            var request = GSON.fromJson(stored.get("request"),OrderLineRequest.class);
            CustomItemOption item = null;
            for (int i=0; i<guidedOrder.orderItemBox.getItemCount(); i++) {
                var candidate = guidedOrder.orderItemBox.getItemAt(i);
                if (request.customItemId()!=null && request.customItemId().equals(candidate.customItemId())) {
                    item=candidate;
                    break;
                }
            }
            if (item==null) {
                BigDecimal base = request.originalBasePrice()==null ? request.baseItemPrice() : request.originalBasePrice();
                item = new CustomItemOption(request.customItemId(),request.itemName(),request.itemSize(),request.itemColor(),
                        null,"SERVICE",request.pricingType(),base,request.customVariantId()!=null,
                        request.areaPrice(),request.areaUnit(),request.dimensionUnit(),null,null);
            }
            VariantOption variant = request.customVariantId()==null ? null : new VariantOption(request.customVariantId(),
                    request.variantName(),request.itemSize(),request.itemColor(),request.itemSize(),request.itemColor(),
                    null,request.originalBasePrice(),null);
            if(request.customVariantId()!=null) variant=variantsByItem.getOrDefault(request.customItemId(),List.of()).stream()
                    .filter(candidate->request.customVariantId().equals(candidate.variantId())).findFirst().orElse(variant);
            var cart = new CartLine(request,new ArrayList<>(),item,variant);
            lines.add(cart);
            amendmentLineIds.put(cart,id);
            originalAmendmentLines.add(cart);
        }
        amendmentReady = true;
        clearLine();
        updateTotal();
    }

    public void openQueueOrder(long id,String number) {
        if(lookup==null)return;
        requestedLookupOrder=id;lookup.searchField.setText(number);lookup.load(handler());
    }

    private void openWorkItem(services.OrdersWorkQueueService.Row row) {
        if("SALES_TASK".equals(row.kind())){managers.NavigationManager.openSalesTasks(this,row.id());return;}
        if(lookup==null){JOptionPane.showMessageDialog(this,row.instructions(),row.number(),JOptionPane.INFORMATION_MESSAGE);return;}
        requestedLookupOrder=row.id();orderTabs.setSelectedComponent(lookup);lookup.searchField.setText(row.number());lookup.load(handler());
    }

    private final ui.helpers.SaleItemAccess access=new ui.helpers.SaleItemAccess();
    private List<CustomItemOption> allOrderItems=List.of();

    static CustomOrders ownerOf(Component component) {
        Window w=component instanceof Window window?window:SwingUtilities.getWindowAncestor(component);
        while(w!=null && !(w instanceof CustomOrders)) w=w.getOwner();
        return (CustomOrders)w;
    }

    boolean allowsProduct(long product){return access.product(product);}
    boolean allowsOption(CustomOrderDataService.ItemSearchOption option){
        if(option.stock()!=null)return access.product(option.stock().productId());
        if(option.customVariantId()!=null)return allowsVariant(option.customVariantId());
        return availableOrderItems.stream().anyMatch(i->java.util.Objects.equals(i.customItemId(),option.customItemId()));
    }
    boolean allowsVariant(Long variant){
        var filter=access.current();
        return filter!=null && filter.custom(null,variant);
    }

    private void refreshAccess(boolean restore) {
        if(guidedOrder==null)return;
        var customer=guidedOrder.customerInfoPanel.getSelectedCustomer();
        Integer id=customer==null || storeExpenseSelected()?null:customer.customerId();
        access.load(this,id,restore,changed->{
            var filter=access.current();
            var removed=new java.util.LinkedHashSet<String>();
            if(changed && !orderSubmission.unresolved()){
                lines.removeIf(line->{
                    var r=line.request();
                    if(filter.line(r.inventoryProductId(),r.customItemId(),r.customVariantId(),r.quickPick()))return false;
                    removed.add(r.itemName());
                    return true;
                });
                if(!removed.isEmpty() && editingLine>=0)clearLine();
                if(!filter.quick(quickPick))clearQuickPick();
                if(inventoryProductId!=null && !filter.product(inventoryProductId))clearLine();
                if(!inventoryBatch.isEmpty()){
                    inventoryBatch=inventoryBatch.stream().filter(s->filter.product(s.product().productId())).toList();
                    if(inventoryBatch.isEmpty())clearLine();
                }
            }
            refreshVisibleCatalog();
            updateTotal();
            if(!removed.isEmpty())JOptionPane.showMessageDialog(this,"Removed for this customer: "+String.join(", ",removed));
        });
        if(access.current()==null){
            availableOrderItems=List.of();
            guidedOrder.resetItemSearch();
        }
    }

    private void refreshVisibleCatalog(){
        var filter=access.current();
        if(filter==null)return;
        availableOrderItems=allOrderItems.stream().filter(item->filter.visible(item.customItemId(),item.hasVariants())).toList();
        var selected=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();
        loadingCatalog=true;
        try {
            guidedOrder.orderItemBox.removeAllItems();
            availableOrderItems.forEach(guidedOrder.orderItemBox::addItem);
            if(quickPickItem!=null)guidedOrder.orderItemBox.addItem(quickPickItem);
            inventoryOptions.keySet().stream().filter(i->filter.product(inventoryOptions.get(i))).forEach(guidedOrder.orderItemBox::addItem);
            if(selected!=null)guidedOrder.orderItemBox.setSelectedItem(selected);
        } finally {loadingCatalog=false;}
        if(amendment==null && !hasItemBatch())loadVariants();
    }

    private volatile List<CustomItemOption> availableOrderItems=List.of();

    private void addScannedItem(OrderCartScan.Match match){
        if(orderSubmission.unresolved()||amendment!=null&&!amendmentReady||pendingHoldId!=null||pendingResumeId!=null)
            throw new IllegalArgumentException("Return to an editable order and scan again.");
        if(match.stock()!=null){
            var selected=List.of(new CustomOrderInventoryBatch.Selection(match.stock(),1));
            CustomOrderInventoryBatch.validate(selected,this::inventoryQuantityInCart);
            for(var unit:CustomOrderInventoryBatch.expand(selected,List.of(),List.of(),"",BigDecimal.ZERO,"",null))
                lines.add(new CartLine(unit.applied().request(),new ArrayList<>(),unit.item(),null));
        }else{
            var choice=match.choice();
            if("AREA".equals(choice.item().pricingType())||choice.price()==null){
                for(var sized:OrderCatalogPicker.scannedItem(this,choice,pricePending()))sized.append(lines);
                updateTotal();
                return;
            }
            if(choice.price().signum()<0)throw new IllegalArgumentException("Check the selling price for "+choice.item().name()+".");
            choice.append(lines);
        }
        updateTotal();
    }

    private boolean awaitingScan(){
        if(!guidedOrder.scanPending())return false;
        JOptionPane.showMessageDialog(this,"Wait for the scanned items to finish loading.");
        return true;
    }

    private void chooseCartItems(String source) {
        if(orderSubmission.unresolved() || amendment!=null&&!amendmentReady)return;
        var additions=new ArrayList<CartLine>();
        try {
            switch(source){
                case "Inventory" -> {
                    var selection=CustomOrderInventoryBatchPicker.show(this,List.of(),this::inventoryQuantityInCart);
                    if(selection==null)return;
                    CustomOrderInventoryBatch.validate(selection,this::inventoryQuantityInCart);
                    for(var unit:CustomOrderInventoryBatch.expand(selection,List.of(),List.of(),"",BigDecimal.ZERO,"",null))
                        additions.add(new CartLine(unit.applied().request(),new ArrayList<>(),unit.item(),null));
                }
                case "Customer" -> {
                    var selection=CustomOrderCustomerItems.show(this,List.of());
                    if(selection==null)return;
                    // The new cart collects printing after items. Require it before final pricing is submitted.
                    for(var unit:CustomOrderCustomerItems.expand(selection,List.of(),List.of(),"",BigDecimal.ZERO,"",null,true))
                        additions.add(new CartLine(unit.applied().request(),new ArrayList<>(),unit.item(),null));
                }
                case "Custom","Manual" -> {
                    boolean manual="Manual".equals(source);
                    if(manual&&!can("MANUAL_CUSTOM_ORDER_ENTRY"))throw new IllegalArgumentException("Manual entry permission is required.");
                    if(!manual&&availableOrderItems.isEmpty())throw new IllegalArgumentException("The custom catalogue is unavailable or empty.");
                    for(var choice:OrderItemPicker.show(this,availableOrderItems,manual,pricePending())){
                        choice.append(additions);
                    }
                }
                default -> throw new IllegalArgumentException("Unknown item source.");
            }
            if(!additions.isEmpty()){lines.addAll(additions);updateTotal();}
        }catch(Exception e){error(e);}
    }

    private void removeCartPieces(List<CartLine> removed) {
        if(removed.isEmpty()||orderSubmission.unresolved())return;
        if(JOptionPane.showConfirmDialog(this,"Remove "+removed.size()+" pieces, including any print instructions, names and attached files?",
                "Remove pieces",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        var ids=removed.stream().map(l->l.identity().id()).collect(java.util.stream.Collectors.toSet());
        lines.removeIf(l->ids.contains(l.identity().id()));
        updateTotal();
    }

    private void resizeCartPieces(List<CartLine> members,int count) {
        if(members.isEmpty() || orderSubmission.unresolved() || !lines.containsAll(members))return;
        if(count<members.size()){removeCartPieces(members.subList(count,members.size()));return;}
        int extra=count-members.size();
        if(extra==0)return;
        var first=members.get(0);
        try{
            if(extra>10000)throw new IllegalArgumentException("Add up to 10,000 pieces at a time.");
            checkAdditionalStock(first,extra);
            var added=new ArrayList<CartLine>();
            for(int i=0;i<extra;i++)added.add(OrderPieces.another(members));
            lines.addAll(lines.indexOf(members.get(members.size()-1))+1,added);
            updateTotal();
        }catch(Exception e){error(e);}
    }

    private void checkAdditionalStock(CartLine first,int extra) throws Exception {
        Integer inventoryId=first.request().inventoryProductId();
        if(inventoryId==null||extra<=0)return;
        var term=first.item()==null||OrderPieces.clean(first.item().sku()).isBlank()?first.request().itemName():first.item().sku();
        var product=ui.helpers.ResponsiveTask.await(this,"Checking stock…",()->LanApiClient.searchCatalog(term))
                .stream().filter(p->p.productId()==inventoryId).findFirst()
                .orElseThrow(()->new IllegalArgumentException("Reopen Inventory to check this product."));
        CustomOrderInventoryBatch.validate(List.of(new CustomOrderInventoryBatch.Selection(product,extra)),this::inventoryQuantityInCart);
    }

    private void replacePieces(List<CartLine> replacement){
        if(amendment!=null){
            var ids=new java.util.HashMap<String,Long>();
            for(var old:lines)ids.put(old.identity().id(),amendmentLineIds.get(old));
            amendmentLineIds.clear();
            for(var piece:replacement){
                var id=ids.get(piece.identity().id());
                if(id!=null)amendmentLineIds.put(piece,id);
            }
        }
        lines.clear();
        lines.addAll(replacement);
        updateTotal();
    }

    private void editCartSets(List<CartLine> selected){
        if(orderSubmission.unresolved()||awaitingScan())return;
        if(selected.isEmpty()){JOptionPane.showMessageDialog(this,"Highlight an item, set or piece first.");return;}
        var first=selected.get(0);
        if(first.request().quickPick()!=null){
            if(selected.size()==1)editQuickPick(first.request().quickPick(),first);
            else JOptionPane.showMessageDialog(this,"Expand the item and select one Quick Pick.");
            return;
        }
        try{
            if(first.item()==null)throw new IllegalArgumentException("Item details are unavailable.");
            var item=first.item();
            List<VariantOption> variants=List.of();
            if(item.customItemId()!=null && item.hasVariants()){
                variants=variantsByItem.get(item.customItemId());
                if(variants==null)variants=ui.helpers.ResponsiveTask.await(this,"Loading sizes…",
                        ()->CustomOrderDataService.listActiveVariants(item.customItemId()));
            }
            var edit=new OrderSetEdit(selected,variants);
            if(!new OrderCatalogPicker(edit,pricePending()).editSets(this))return;
            var replacement=edit.apply(lines,pricePending());
            var remaining=new java.util.HashSet<String>();
            for(var line:replacement)remaining.add(line.identity().id());
            long removed=selected.stream().filter(l->!remaining.contains(l.identity().id())).count();
            if(removed>0 && JOptionPane.showConfirmDialog(this,"Remove "+removed+" pieces, including their names, prints and files?",
                    "Remove pieces",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            var inventory=new java.util.HashMap<Integer,CartLine>();
            for(var line:selected)if(line.request().inventoryProductId()!=null)inventory.put(line.request().inventoryProductId(),line);
            for(var entry:inventory.entrySet()){
                int count=(int)replacement.stream().filter(l->entry.getKey().equals(l.request().inventoryProductId())).count();
                int previous=(int)lines.stream().filter(l->entry.getKey().equals(l.request().inventoryProductId())).count();
                checkAdditionalStock(entry.getValue(),count-previous);
            }
            replacePieces(replacement);
        }catch(Exception e){error(e);}
    }

    private void editPiecePricing(List<CartLine> selected){
        if(orderSubmission.unresolved())return;
        if(pricePending()){JOptionPane.showMessageDialog(this,"Pricing is pending for this order.");return;}
        if(selected.size()!=1){JOptionPane.showMessageDialog(this,"Expand the set and highlight one piece.");return;}
        var line=selected.get(0);
        var request=line.request();
        boolean area="AREA".equals(request.pricingType());
        var previous=area?request.areaPrice():request.baseItemPrice();
        var rate=new JTextField(decimalText(previous));
        var discount=new JTextField(decimalText(request.lineDiscountPercent()));
        var reason=new JTextField(request.lineDiscountReason());
        var override=new JTextField(request.priceOverrideReason());
        boolean fixed=request.quickPick()!=null||request.customerItem()!=null;
        var fields=new ArrayList<Object>();
        if(!fixed){
            fields.add(area?"Price per "+request.areaUnit():"Base price");
            fields.add(rate);
            fields.add("Price override reason");
            fields.add(override);
        }
        fields.add("Discount (%)");
        fields.add(discount);
        fields.add("Discount reason");
        fields.add(reason);
        if(JOptionPane.showConfirmDialog(this,fields.toArray(),request.itemName(),JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
        try{
            var percent=java.util.Objects.requireNonNullElse(decimal(discount,"discount",false),BigDecimal.ZERO);
            if(percent.signum()<0||percent.compareTo(BigDecimal.valueOf(100))>0)
                throw new IllegalArgumentException("Discount must be between 0 and 100%.");
            var entered=fixed?previous:decimal(rate,"price",true);
            var json=GSON.toJsonTree(request).getAsJsonObject();
            if(!fixed && (previous==null||entered.compareTo(previous)!=0)){
                if(entered.signum()<0)throw new IllegalArgumentException("Enter a non-negative price.");
                String why=override.getText().strip();
                if(why.isEmpty())throw new IllegalArgumentException("Enter a price override reason.");
                String token=null;
                if(!can("CUSTOM_ORDER_PRICE_OVERRIDE")&&!can("CUSTOM_ORDER_OVERRIDES")){
                    var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_PRICE_OVERRIDE",
                            "Custom Order Price Override","Reason for custom order price override:");
                    if(approval==null)return;
                    token=approval.lanApprovalToken();
                    why=approval.reason();
                }
                json.addProperty("priceOverrideApprovalToken",token);
                json.addProperty("priceOverrideReason",why);
                json.addProperty("priceOverridePrice",entered);
            }
            String why=reason.getText().strip();
            if(percent.signum()>0&&(!can("CUSTOM_ORDER_LINE_DISCOUNT")&&!can("CUSTOM_ORDER_OVERRIDES"))){
                var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_LINE_DISCOUNT",
                        "Custom Order Line Discount Override","Reason for custom order line discount override:");
                if(approval==null)return;
                json.addProperty("lineDiscountApprovalToken",approval.lanApprovalToken());
                why=approval.reason();
            }
            if(percent.signum()>0&&why.isEmpty())throw new IllegalArgumentException("Enter a discount reason.");
            json.addProperty("lineDiscountReason",percent.signum()==0?"":why);
            var updated=new ArrayList<>(lines);
            updated.set(lines.indexOf(line),reprice(line,json,entered,percent));
            replacePieces(updated);
        }catch(Exception e){error(e);}
    }

    static CartLine reprice(CartLine line,JsonObject payload,BigDecimal rate,BigDecimal percent){
        var request=line.request();
        payload.addProperty("lineDiscountPercent",percent);
        if(request.quickPick()!=null)request=quickPickRequest(payload,request.quickPick());
        else{
            var base="AREA".equals(request.pricingType())?request.areaValue().multiply(rate).setScale(2,RoundingMode.HALF_UP):rate;
            var total=base.add(java.util.Objects.requireNonNullElse(request.printCharge(),BigDecimal.ZERO));
            payload.addProperty("areaPrice",rate);
            payload.addProperty("baseItemPrice",base);
            payload.addProperty("originalLineTotal",total);
            payload.addProperty("lineDiscountAmount",CustomOrderCustomerItems.discount(total,percent));
            payload.addProperty("unitPrice",CustomOrderCustomerItems.unitPrice(total,percent));
            request=GSON.fromJson(payload,OrderLineRequest.class);
        }
        return new CartLine(request,line.pendingFiles(),line.item(),line.variant(),line.setId(),line.personalization(),line.identity());
    }

    private void editQuickPick(services.CustomOrderQuickPicks.Quote quote,CartLine existing){
        if(orderSubmission.unresolved()||amendment!=null&&!amendmentReady)return;
        var qty=new JSpinner(new SpinnerNumberModel(quote.quantity(),existing==null?1:0,Integer.MAX_VALUE,1));
        var notes=new JTextArea(existing==null?"":existing.request().orderInstructions(),4,32);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        if(JOptionPane.showConfirmDialog(this,new Object[]{quote.componentSummary(),existing==null?"Quantity":"Quantity (0 to remove)",
                qty,"Description / notes",new JScrollPane(notes)},quote.name(),JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
        try{
            qty.commitEdit();
            int count=(Integer)qty.getValue();
            if(count==0){removeCartPieces(List.of(existing));return;}
            var payload=existing==null?new JsonObject():GSON.toJsonTree(existing.request()).getAsJsonObject();
            payload.addProperty("orderInstructions",notes.getText().strip());
            if(existing==null||existing.request().lineDiscountPercent()==null)payload.addProperty("lineDiscountPercent",BigDecimal.ZERO);
            var line=new CartLine(quickPickRequest(payload,quote.withQuantity(count)),existing==null?new ArrayList<>():existing.pendingFiles(),
                    quickPickItem(quote),null);
            var updated=new ArrayList<>(lines);
            if(existing==null)updated.add(line);
            else updated.set(lines.indexOf(existing),OrderPieces.edited(existing,line));
            replacePieces(updated);
        }catch(Exception e){error(e);}
    }

    private JPanel newOrderTab(){
        guidedOrder=new CustomOrdersNewOrderTabPanel(new CustomOrdersNewOrderTabPanel.Handler(){
            public void chooseItems(String source){chooseCartItems(source);}
            public List<CustomItemOption> scanCatalog(){return availableOrderItems;}
            public OrderCartScan.Result lookupScan(String code)throws Exception{
                return OrderCartScan.lookup(code,availableOrderItems);
            }
            public void addScan(OrderCartScan.Match match){addScannedItem(match);}
            public void deletePieces(List<CartLine> removed){removeCartPieces(removed);}
            public void resize(List<CartLine> members,int count){resizeCartPieces(members,count);}
            public void replaceCart(List<CartLine> replacement){
                if(orderSubmission.unresolved())throw new IllegalArgumentException("Resolve the pending order first.");
                replacePieces(replacement);
            }
            public void editPiece(List<CartLine> selected){editCartSets(selected);}
            public void piecePricing(List<CartLine> selected){editPiecePricing(selected);}
            public void pieceFiles(List<CartLine> selected){
                if(selected.isEmpty()){JOptionPane.showMessageDialog(CustomOrders.this,"Highlight an item or piece first.");return;}
                var files=new ArrayList<>(selected.get(0).pendingFiles());
                if(selected.stream().anyMatch(l->!files.equals(l.pendingFiles()))){
                    JOptionPane.showMessageDialog(CustomOrders.this,"These pieces have different files. Select a single piece.");return;
                }
                editPendingFiles(files,"Files for "+selected.size()+" pieces");
                for(var line:selected){line.pendingFiles().clear();line.pendingFiles().addAll(files);}
                updateTotal();
            }
            public void quickPicks(){showQuickPicks();}
            public boolean fixedQuickPick(){return quickPick!=null;}
            public void inventoryItem(){selectInventoryItem();}
            public void customerItem(){editCustomerItem();}
            public void pendingPricingChanged() {
                if(!lines.isEmpty()){guidedOrder.pricePendingBox.setSelected(!guidedOrder.pricePendingBox.isSelected());JOptionPane.showMessageDialog(CustomOrders.this,"Choose pending or final pricing before adding items. Clear the order to change pricing mode.");}
                updateItemBatchSummary();
                updateTotal();
            }
            public void manualEntry(boolean addon){editManualEntry(addon);}
            public void orderLookup(){lookupOrderItem();}
            public void orderItemSelected(CustomOrderDataService.ItemSearchOption option){selectOrderItem(option.customItemId(),option.customVariantId());}
            public void orderItemChanged(){if(!loadingCatalog&&!hasItemBatch()){clearQuickPick();inventoryProductId=inventoryOptions.get(guidedOrder.orderItemBox.getSelectedItem());customerItem=null;refreshCustomerItem();loadVariants();applyPrice();}}
            public void variantChanged(){if(!loadingCatalog)applyPrice();}
            public void printMaterialChanged(){if(!loadingCatalog)loadPresets();}
            public void printPresetChanged(){applyPrintPresetPrice();}
            public Runnable printLineCountChanged(){return CustomOrders.this::applyPrintPresetPrice;}
            public void addPrintAddon(){CustomOrders.this.addPrintAddon();}
            public void editPrintAddon(){CustomOrders.this.editPrintAddon();}
            public void removePrintAddon(){CustomOrders.this.removePrintAddon();}
            public void editPrintAddonText(){CustomOrders.this.editPrintAddonText();}
            public Runnable areaChanged(){return CustomOrders.this::updateAreaPreview;}
            public void addPlacement(){CustomOrders.this.addPlacement();}
            public void addOrderLine(){applyCartLine();}
            public void editOrderLine(){editLine();}
            public void editOrderSet(){int row=selectedSetRow();if(row>=0)editLine(row);}
            public void removeOrderSet(){int row=selectedSetRow();if(row>=0)removeLine(row);}
            public boolean cartSetSelected(){return selectedSetRow()>=0;}
            public void cancelLineEdit(){cancelLineDraft();}
            public void selectLineFiles(){CustomOrders.this.selectLineFiles();}
            public void editLineFiles(){CustomOrders.this.editLineFiles();}
            public void removeOrderLine(){removeLine();}
            public void editLineDiscount(){editDiscount();}
            public void cartSelectionChanged(){}
            public void customerChanged(){
                if(guidedOrder==null)return;
                // restoreDraft clears and repopulates the form in one Swing event.
                SwingUtilities.invokeLater(()->refreshAccess(false));
                updateTotal();
            }
            public void fillPayment(boolean full){
                guidedOrder.upfrontPaymentField.setText((full?total():minimumDeposit()).toPlainString());
            }
            public void selectPaymentMethod(String method){
                selectedPaymentMethod=method;
                if ("ACCOUNT".equals(method)) guidedOrder.upfrontPaymentField.setText("0");
                updatePaymentPreview();
            }
            public Runnable upfrontChanged(){return CustomOrders.this::updatePaymentPreview;}
            public boolean canLeaveStep(int step){return validateStep(step);}
            public void enterStep(int step){refreshStep(step);}
            public void saveOrder(boolean printOrderSlip){CustomOrders.this.saveOrder(printOrderSlip);}
            public void clearOrder(){CustomOrders.this.clearOrder();}
            public void holdCart(){CustomOrders.this.holdCart();}
            public void resumeCart(){CustomOrders.this.resumeHeldCart();}
        });
        guidedOrder.storeExpenseBox.addActionListener(e -> {
            guidedOrder.setStoreExpenseSelected(storeExpenseSelected());
            refreshAccess(false);
            updateTotal();
        });
        guidedOrder.sizeSetEditor.onChanged(() -> {
            boolean set = !guidedOrder.sizeSetEditor.selections().isEmpty();
            guidedOrder.lineQuantityField.setEnabled(!hasItemBatch() && !set && (editingLine < 0 || amendment != null && editingSetId == null));
            guidedOrder.linePriceField.setEnabled(!hasItemBatch() && !set && customerItem == null);
            refreshItemPictures();
        });
        guidedOrder.lineDiscountPercentField.getDocument().addDocumentListener(listener(this::updateItemBatchSummary));
        cartSorter = new TableRowSorter<>(guidedOrder.orderLineModel);
        for (int col=0; col<guidedOrder.orderLineModel.getColumnCount(); col++) cartSorter.setSortable(col,false);
        guidedOrder.orderLineTable.setRowSorter(cartSorter);
        guidedOrder.orderLineTable.addMouseListener(new java.awt.event.MouseAdapter(){
            @Override public void mouseClicked(java.awt.event.MouseEvent e){
                if(e.getClickCount()!=2)return;
                int view=guidedOrder.orderLineTable.rowAtPoint(e.getPoint());if(view<0)return;
                guidedOrder.orderLineTable.setRowSelectionInterval(view,view);editLine();
            }
        });
        guidedOrder.quantitySummaryList.addMouseListener(new java.awt.event.MouseAdapter(){
            @Override public void mouseClicked(java.awt.event.MouseEvent e){
                if(e.getClickCount()!=2)return;
                var summary=guidedOrder.quantitySummaryList;
                int index=summary.locationToIndex(e.getPoint());
                if(index<0||!summary.getCellBounds(index,index).contains(e.getPoint()))return;
                int row=selectedSetRow();
                if(row>=0)editLine(row);
            }
        });
        return guidedOrder;
    }
    private JPanel lookupTab(){lookup=new CustomOrdersLookupTabPanel(handler());return lookup;}
    private JPanel myOrdersTab(){DefaultTableModel m=myModel;JTable t=myTable;JTextArea d=myDetails;JTextField s=mySearch;JComboBox<String>status=myStatus;TableRowSorter<DefaultTableModel>sorter=mySorter;CustomOrderListColumns.installDateRenderers(t);CustomOrderListColumns.installSorting(t,sorter);t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);t.setRowHeight(26);t.getSelectionModel().addListSelectionListener(e->{if(!e.getValueIsAdjusting()){Long id=selected(t,m);if(id!=null)loadDetails(id,d);}});Runnable filter=()->filter(sorter,s,status);s.getDocument().addDocumentListener(listener(filter));status.addActionListener(e->filter.run());JButton refresh=new JButton("Refresh");refresh.addActionListener(e->loadOrders());JPanel top=new JPanel(new BorderLayout(8,0));top.add(s);JPanel controls=new JPanel();controls.add(status);controls.add(refresh);if(can("COMPANY_PREFERENCES")){JButton portfolio=new JButton("Add to Made at Deckers");portfolio.addActionListener(e->addSelectedOrderToPortfolio());controls.add(portfolio);}top.add(controls,BorderLayout.EAST);JSplitPane split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,new JScrollPane(t),new JScrollPane(d));split.setResizeWeight(.7);JPanel p=new JPanel(new BorderLayout(8,8));p.setBorder(new EmptyBorder(12,12,12,12));p.add(top,BorderLayout.NORTH);p.add(split);return p;}
    private void addSelectedOrderToPortfolio(){
        Long id=selected(myTable,myModel);if(id==null){JOptionPane.showMessageDialog(this,"Select a completed order first.");return;}
        int row=myTable.convertRowIndexToModel(myTable.getSelectedRow());String state=String.valueOf(myModel.getValueAt(row,2));
        if(!"COMPLETED".equals(state)&&!"DELIVERED".equals(state)){JOptionPane.showMessageDialog(this,"Complete the custom order before creating a project draft.");return;}
        JsonObject request=new JsonObject();request.addProperty("action","PROJECT_DRAFT");request.addProperty("sourceOrderId",id);
        UiTaskRunner.submit(this,"custom-orders.project-draft",()->LanApiClient.storefrontAdmin(request,UUID.randomUUID().toString()),
            result->JOptionPane.showMessageDialog(this,"Private project draft created. Add approved details and photos in Company Preferences → Made at Deckers."),
            failure->JOptionPane.showMessageDialog(this,message(failure),"Made at Deckers",JOptionPane.ERROR_MESSAGE));
    }

    private services.CustomerSuppliedItem customerItem;
    private services.CustomOrderQuickPicks.Quote quickPick;
    private CustomItemOption quickPickItem;
    private Integer inventoryProductId;

    private void showQuickPicks() {
        if (editingLine >= 0) {
            JOptionPane.showMessageDialog(this,"Update or cancel the current line before choosing a Quick Pick.");
            return;
        }
        UiTaskRunner.submit(this,"custom-orders.quick-picks",LanApiClient::loadCustomOrderQuickPicks,options -> {
            var filter=access.current();
            if(filter==null)return;
            options=options.stream().filter(o->filter.quick(o.quote())).toList();
            if (options.isEmpty()) {
                JOptionPane.showMessageDialog(this,"No active Quick Picks. Add them in Custom Items.");
                return;
            }
            var dialog = new JDialog(this,"Custom Order Quick Picks",true);
            var grid = new JPanel(new GridLayout(0,3,8,8));
            grid.setBackground(ui.design.DeckersPalette.surface());
            grid.setBorder(new EmptyBorder(12,12,12,12));
            for (var option : options) {
                var quote = option.quote();
                var button = new JButton(option.name()+(quote==null?"":"  $"+money(quote.total())));
                ui.design.DeckersSwing.styleUtilityButton(button,ui.design.DeckersPalette.ORANGE);
                button.setPreferredSize(new Dimension(190,54));
                button.setToolTipText(quote==null?option.unavailable():quote.componentSummary());
                button.addActionListener(e -> {
                    if (quote==null) {
                        JOptionPane.showMessageDialog(dialog,option.unavailable(),option.name(),JOptionPane.WARNING_MESSAGE);
                        return;
                    }
                    dialog.dispose();
                    editQuickPick(quote,null);
                });
                grid.add(button);
            }
            var host = new JPanel(new BorderLayout());
            host.add(grid,BorderLayout.NORTH);
            dialog.add(new JScrollPane(host));
            dialog.setSize(660,Math.min(450,130+62*((options.size()+2)/3)));
            dialog.setLocationRelativeTo(this);
            dialog.setVisible(true);
        },failure -> JOptionPane.showMessageDialog(this,message(failure),"Quick Picks",JOptionPane.ERROR_MESSAGE));
    }

    private static CustomItemOption quickPickItem(services.CustomOrderQuickPicks.Quote quote) {
        return new CustomItemOption(null,quote.name(),null,null,null,"NON_INVENTORY","FIXED",quote.base(),
                false,null,null,null,null,null);
    }

    private void selectQuickPick(services.CustomOrderQuickPicks.Quote quote) {
        clearQuickPick();
        quickPick=quote;
        quickPickItem=quickPickItem(quote);
        boolean wasLoading=loadingCatalog;
        loadingCatalog=true;
        try {
            guidedOrder.orderItemBox.addItem(quickPickItem);
            guidedOrder.orderItemBox.setSelectedItem(quickPickItem);
            guidedOrder.variantBox.removeAllItems();
        } finally {
            loadingCatalog=wasLoading;
        }
        inventoryProductId=null;
        customerItem=null;
        guidedOrder.itemLookupField.setText("");
        guidedOrder.linePriceField.setText(decimalText(quote.base()));
        guidedOrder.widthField.setText("");
        guidedOrder.lengthField.setText("");
        guidedOrder.areaLineComponents.forEach(c->c.setVisible(false));
        guidedOrder.priceRateUnitLabel.setText("parts per set");
        guidedOrder.sizeSetEditor.reset();
        configureSizeSet();
        guidedOrder.lineQuantityField.setText(Integer.toString(quote.quantity()));
        guidedOrder.printAddonModel.setRowCount(0);
        for (var print : quote.withQuantity(1).addons()) {
            guidedOrder.printAddonModel.addRow(new Object[]{print.printMaterialId(),print.materialName(),
                    print.printSizePresetId(),print.printSizeName(),print.pricingMode(),"",1,decimalText(print.printCharge())});
        }
        refreshCustomerItem();
        updatePrintAddonSummary();
    }

    private void clearQuickPick() {
        if (quickPick==null) return;
        quickPick=null;
        boolean wasLoading=loadingCatalog;
        loadingCatalog=true;
        try {
            guidedOrder.orderItemBox.removeItem(quickPickItem);
        } finally {
            loadingCatalog=wasLoading;
        }
        quickPickItem=null;
        guidedOrder.printAddonModel.setRowCount(0);
        updatePrintAddonSummary();
    }

    private final java.util.Map<CustomItemOption,Integer> inventoryOptions = new java.util.HashMap<>();
    private List<CustomOrderInventoryBatch.Selection> inventoryBatch = List.of();
    private List<CustomOrderCustomerItems.Selection> customerBatch = List.of();

    private boolean hasItemBatch() {
        return !inventoryBatch.isEmpty() || !customerBatch.isEmpty();
    }

    private void selectInventoryItem() {
        if (amendment == null && editingLine < 0) {
            selectInventoryBatch();
            return;
        }
        CustomOrderInventorySearch.show(this,product->{
            clearQuickPick();
            customerItem=null;
            CustomItemOption item=new CustomItemOption(null,product.name(),product.size(),product.color(),product.sku(),product.productType(),"FIXED",product.price(),false,null,null,null,null,null);
            inventoryOptions.put(item,product.productId());
            loadingCatalog=true;
            try { guidedOrder.orderItemBox.addItem(item);guidedOrder.orderItemBox.setSelectedItem(item); }
            finally { loadingCatalog=false; }
            inventoryProductId=product.productId();
            guidedOrder.variantBox.removeAllItems();
            guidedOrder.itemLookupField.setText("");
            guidedOrder.priceOverrideReasonField.setText("");
            refreshCustomerItem();applyPrice();
        });
    }

    private void selectInventoryBatch() {
        var selected = CustomOrderInventoryBatchPicker.show(this, inventoryBatch, this::inventoryQuantityInCart);
        if (selected == null) return;

        if (inventoryBatch.isEmpty()) {
            boolean hasItem = inventoryProductId != null || customerItem != null || quickPick != null
                    || !guidedOrder.sizeSetEditor.selections().isEmpty()
                    || !guidedOrder.widthField.getText().isBlank() || !guidedOrder.lengthField.getText().isBlank()
                    || !guidedOrder.priceOverrideReasonField.getText().isBlank()
                    || shirtTextEntries().stream().anyMatch(entry -> !entry.isEmpty());
            if (hasItem && JOptionPane.showConfirmDialog(this, "Replace the item you are working on?",
                    "Add from Inventory", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            if (hasItem) clearLine();
            pendingVariantSelectionId = null;
            guidedOrder.itemLookupField.setText("");
            guidedOrder.areaLineComponents.forEach(component -> component.setVisible(false));
            guidedOrder.linePriceField.setText("");
            guidedOrder.priceRateUnitLabel.setText("by SKU");
            guidedOrder.itemPictures.showPictures(null, null, List.of(), false);
        } else {
            var removed = CustomOrderInventoryBatch.removedText(selected, shirtTextEntries());
            if (!removed.isEmpty()) {
                if (JOptionPane.showConfirmDialog(this, "Remove " + removed.size()
                        + " piece(s) with individual text from this selection?", "Edit Inventory Selection",
                        JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                for (int row = 0; row < guidedOrder.printAddonModel.getRowCount(); row++) {
                    var entries = new java.util.LinkedHashMap<>(CustomOrderShirtText.values(
                            guidedOrder.printAddonModel.getValueAt(row, 8)));
                    entries.keySet().removeAll(removed);
                    setIndividualText(row, entries);
                }
            }
        }
        inventoryBatch = selected;
        guidedOrder.setInventoryBatch(true);
        refreshCustomerItem();
    }

    private int inventoryQuantityInCart(int productId) {
        long quantity = 0;
        for (var line : lines) {
            var request = line.request();
            if (Integer.valueOf(productId).equals(request.inventoryProductId())) quantity++;
            if (request.quickPick() != null) {
                for (var part : request.quickPick().parts())
                    if (part.productId() == productId) quantity += (long) part.quantity() * request.quickPick().quantity();
            }
        }
        return (int) Math.min(quantity, Integer.MAX_VALUE);
    }

    private BigDecimal itemBatchDiscount() {
        BigDecimal percent = pricePending() ? null : decimal(guidedOrder.lineDiscountPercentField, "discount", false);
        if (percent == null) return BigDecimal.ZERO;
        if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0)
            throw new IllegalArgumentException("Discount must be between 0 and 100%.");
        return percent;
    }

    private void updateItemBatchSummary() {
        if (customerBatch.isEmpty()) {
            updateInventoryBatchSummary();
            return;
        }
        long quantity = customerBatch.stream().mapToLong(CustomOrderCustomerItems.Selection::quantity).sum();
        String price;
        try {
            BigDecimal charge = CustomOrderInventoryBatch.addOnCharge(printAddons());
            price = pricePending() ? "Price pending" : "Subtotal $" + money(CustomOrderCustomerItems
                    .unitPrice(charge, itemBatchDiscount()).multiply(BigDecimal.valueOf(quantity)));
        } catch (IllegalArgumentException e) {
            price = e.getMessage();
        }
        String summary = quantity + " piece(s) across " + customerBatch.size() + " customer item rows  |  " + price;
        guidedOrder.customerItemSummary.setText(summary);
        guidedOrder.customerItemSummary.setToolTipText(summary);
    }

    private void updateInventoryBatchSummary() {
        if (inventoryBatch.isEmpty()) return;
        long quantity = inventoryBatch.stream().mapToLong(CustomOrderInventoryBatch.Selection::quantity).sum();
        String price;
        try {
            price = pricePending() ? "Price pending" : "Subtotal $" + money(CustomOrderInventoryBatch.subtotal(
                    inventoryBatch, printAddons(), itemBatchDiscount()));
        } catch (IllegalArgumentException e) {
            price = e.getMessage();
        }
        String summary = quantity + " piece(s) across " + inventoryBatch.size() + " inventory item(s)  |  " + price;
        guidedOrder.customerItemSummary.setText(summary);
        guidedOrder.customerItemSummary.setToolTipText(summary);
    }

    private void addItemBatch() {
        try {
            if (!inventoryBatch.isEmpty()) CustomOrderInventoryBatch.validate(inventoryBatch, this::inventoryQuantityInCart);
            var addOns = printAddons();
            var entries = shirtTextEntries();
            CustomOrderShirtText.validate(shirtSlots(), entries);
            if (!customerBatch.isEmpty() && !pricePending() && addOns.isEmpty())
                throw new IllegalArgumentException("Add at least one print add-on to the customer items.");
            BigDecimal percent = itemBatchDiscount();
            String reason = guidedOrder.lineDiscountReasonField.getText().trim();
            String token = null;
            if (percent.signum() > 0 && !can("CUSTOM_ORDER_LINE_DISCOUNT") && !can("CUSTOM_ORDER_OVERRIDES")) {
                var approval = ManagerApprovalService.requestApproval(this,draftApproval(), "CUSTOM_ORDER_LINE_DISCOUNT",
                        "Custom Order Line Discount Override", "Reason for custom order line discount override:");
                if (approval == null) return;
                token = approval.lanApprovalToken();
                reason = approval.reason();
            }
            if (percent.signum() > 0 && reason.isBlank())
                throw new IllegalArgumentException("Enter a discount reason.");
            String notes = guidedOrder.lineNotesArea.getText();
            var ready = customerBatch.isEmpty()
                    ? CustomOrderInventoryBatch.expand(inventoryBatch, addOns, entries, notes, percent, reason, token)
                            .stream().map(unit -> batchCartLine(unit.item(), unit.applied())).toList()
                    : CustomOrderCustomerItems.expand(customerBatch, addOns, entries, notes, percent, reason, token, pricePending())
                            .stream().map(unit -> batchCartLine(unit.item(), unit.applied())).toList();
            lines.addAll(ready);
            clearLine();
            updateTotal();
        } catch (Exception e) {
            error(e);
        }
    }

    private CartLine batchCartLine(CustomItemOption item, CustomOrderShirtText.Applied applied) {
        return new CartLine(applied.request(), new ArrayList<>(draftFiles), item, null, null, applied.saved());
    }


    private void editCustomerItem() {
        if (amendment != null || editingLine >= 0) {
            editSingleCustomerItem();
            return;
        }
        var initial = customerBatch;
        if (initial.isEmpty() && customerItem != null) {
            int quantity = 1;
            try { quantity = integer(guidedOrder.lineQuantityField, "quantity", 1); }
            catch (IllegalArgumentException ignored) { }
            initial = List.of(new CustomOrderCustomerItems.Selection(UUID.randomUUID(), customerItem, quantity));
        }
        var selected = CustomOrderCustomerItems.show(this, initial);
        if (selected == null) return;
        if (customerBatch.isEmpty() && selected.size() == 1) {
            var row = selected.get(0);
            if (!guidedOrder.sizeSetEditor.selections().isEmpty() && !initial.isEmpty()
                    && row.quantity() != initial.get(0).quantity()) {
                if (JOptionPane.showConfirmDialog(this, "Replace the size breakdown with this quantity?",
                        "Customer Items", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                guidedOrder.sizeSetEditor.reset();
            }
            selectCustomerItem(row.item());
            if (guidedOrder.sizeSetEditor.selections().isEmpty())
                guidedOrder.lineQuantityField.setText(Integer.toString(row.quantity()));
            return;
        }

        // Keep text tied to its original piece when rows move or quantities change.
        var removed = shirtTextEntries().stream().flatMap(entry -> entry.keySet().stream())
                .collect(java.util.stream.Collectors.toSet());
        if (!removed.isEmpty()) {
            for (var slot : CustomOrderCustomerItems.slots(selected)) removed.remove(slot.key());
        }
        if ((!removed.isEmpty() || !guidedOrder.sizeSetEditor.selections().isEmpty())
                && JOptionPane.showConfirmDialog(this, "Replace the sizes or individual text for pieces outside this selection?",
                        "Customer Items", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        clearQuickPick();
        clearCustomerItemSelectors();
        inventoryProductId = null;
        customerItem = null;
        customerBatch = selected;
        guidedOrder.sizeSetEditor.reset();
        for (int row = 0; row < guidedOrder.printAddonModel.getRowCount(); row++) {
            var entries = new java.util.LinkedHashMap<>(CustomOrderShirtText.values(guidedOrder.printAddonModel.getValueAt(row, 8)));
            entries.keySet().removeAll(removed);
            setIndividualText(row, entries);
        }
        guidedOrder.itemLookupField.setText("");
        guidedOrder.areaLineComponents.forEach(component -> component.setVisible(false));
        guidedOrder.linePriceField.setText("0");
        guidedOrder.priceRateUnitLabel.setText("customer supplied");
        guidedOrder.itemPictures.showPictures(null, null, List.of(), true);
        guidedOrder.setItemBatch(false, true);
        refreshCustomerItem();
    }

    private void clearCustomerItemSelectors() {
        boolean wasLoading = loadingCatalog;
        loadingCatalog = true;
        try {
            guidedOrder.orderItemBox.setSelectedItem(null);
            guidedOrder.variantBox.removeAllItems();
        } finally {
            loadingCatalog = wasLoading;
        }
    }

    private void selectCustomerItem(services.CustomerSuppliedItem description) {
        clearCustomerItemSelectors();
        clearQuickPick();
        inventoryProductId = null;
        customerItem = description;
        refreshCustomerItem();
        applyPrice();
    }

    private void editSingleCustomerItem() {
        JTextField type = new JTextField(customerItem == null ? "" : customerItem.itemType(), 22);
        JTextField color = new JTextField(customerItem == null ? "" : customerItem.color(), 22);
        JTextField size = new JTextField(customerItem == null ? "" : customerItem.size(), 22);
        JTextField brand = new JTextField(customerItem == null ? "" : customerItem.brand(), 22);
        type.setToolTipText("For example: Shirt, Book, Cap");
        JPanel form = new JPanel(new java.awt.GridLayout(0, 2, 8, 8));
        form.setBorder(new EmptyBorder(12, 12, 12, 12));
        form.setBackground(ui.design.DeckersPalette.surface());
        String[] labels = {"Item Type * (Shirt, Book, etc.)", "Color (optional)", "Size (optional)", "Brand (optional)"};
        JTextField[] fields = {type, color, size, brand};
        for (int i = 0; i < fields.length; i++) {
            JLabel label = new JLabel(labels[i]);
            label.setForeground(ui.design.DeckersPalette.text());
            fields[i].setBackground(ui.design.DeckersPalette.fieldBackground());
            fields[i].setForeground(ui.design.DeckersPalette.text());
            form.add(label); form.add(fields[i]);
        }
        while (JOptionPane.showOptionDialog(this, form, "Customer Item", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"Continue", "Cancel"}, "Continue") == 0) {
            try {
                var description = new services.CustomerSuppliedItem(type.getText(), color.getText(), size.getText(), brand.getText());
                selectCustomerItem(description);
                return;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage());
                type.requestFocusInWindow();
            }
        }
    }

    private void editManualEntry(boolean addon) {
        if (addon && quickPick!=null) return;
        if (!can("MANUAL_CUSTOM_ORDER_ENTRY")) { error(new IllegalArgumentException("Manual custom order entry permission is required.")); return; }
        JTextField name = new JTextField(22), color = new JTextField(22), size = new JTextField(22), price = new JTextField("0",22);
        JPanel form = new JPanel(new GridLayout(0,2,8,8));
        form.setBackground(ui.design.DeckersPalette.surface());
        String[] labels = {"Name *", "Color", "Size", "Price *"};
        JTextField[] fields = {name,color,size,price};
        for (int i=0;i<fields.length;i++) {
            JLabel label = new JLabel(labels[i]); label.setForeground(ui.design.DeckersPalette.text());
            fields[i].setBackground(ui.design.DeckersPalette.fieldBackground()); fields[i].setForeground(ui.design.DeckersPalette.text());
            form.add(label); form.add(fields[i]);
        }
        while (JOptionPane.showConfirmDialog(this,form,addon?"Manual Print Material / Add-on":"Manual Custom Item",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION) {
            try {
                if (name.getText().isBlank() || name.getText().trim().length()>200) throw new IllegalArgumentException("Enter a name of up to 200 characters.");
                BigDecimal amount=wholeDollar(price,"price",true);
                if (amount.signum()<0) throw new IllegalArgumentException("Price cannot be negative.");
                String details="Manual entry | Color: "+color.getText().trim()+" | Size: "+size.getText().trim();
                if (addon) {
                    guidedOrder.printAddonModel.addRow(new Object[]{null,name.getText().trim(),null,size.getText().trim(),"FIXED_PRESET",details,1,money(amount)});
                    updatePrintAddonSummary();
                } else {
                    customerItem=null;
                    CustomItemOption item=new CustomItemOption(null,name.getText().trim(),size.getText().trim(),color.getText().trim(),null,"SERVICE","FIXED",null,false,null,null,null,null,null);
                    guidedOrder.orderItemBox.addItem(item); guidedOrder.orderItemBox.setSelectedItem(item);
                    guidedOrder.linePriceField.setText(amount.toPlainString()); guidedOrder.priceOverrideReasonField.setText("");
                }
                return;
            } catch (Exception ex) { error(ex); }
        }
    }

    private void refreshCustomerItem() {
        if (guidedOrder == null) return;
        if (hasItemBatch()) {
            updateItemBatchSummary();
            guidedOrder.editCustomerItemButton.setVisible(!customerBatch.isEmpty());
            guidedOrder.linePriceField.setEnabled(false);
            guidedOrder.priceOverrideReasonField.setText("");
            guidedOrder.priceOverrideReasonField.setEnabled(false);
            guidedOrder.variantBox.setEnabled(false);
            return;
        }
        boolean supplied = customerItem != null;
        guidedOrder.customerItemSummary.setText(quickPick!=null ? "Per set: "+quickPick.componentSummary()+" | $"+money(quickPick.total()) : supplied ? customerItem.details() : inventoryProductId!=null ? "From inventory  -  selling price plus print add-ons" : " ");
        guidedOrder.customerItemSummary.setToolTipText(guidedOrder.customerItemSummary.getText());
        guidedOrder.editCustomerItemButton.setVisible(supplied);
        guidedOrder.linePriceField.setEnabled(!supplied && quickPick==null);
        guidedOrder.priceOverrideReasonField.setEnabled(!supplied && quickPick==null);
        guidedOrder.variantBox.setEnabled(!supplied && quickPick==null);
        if (supplied) guidedOrder.priceOverrideReasonField.setText("");
    }

    private String websiteShirtRequestId;
    public void importShirtQuote(JsonObject quote,List<Path> files){
        if(guidedOrder==null){JOptionPane.showMessageDialog(this,"Create Custom Order permission is required.");return;}
        UiTaskRunner.submit(this,"custom-orders.import-shirt",()->{
            JsonObject context=quote.getAsJsonObject("projectContext"),design=context.getAsJsonObject("shirtDesign"),estimate=context.getAsJsonObject("shirtEstimate");
            long itemId=design.get("itemId").getAsLong();
            CustomItemOption item=CustomOrderDataService.listActiveItems().stream().filter(i->java.util.Objects.equals(i.customItemId(),itemId)).findFirst().orElseThrow(()->new IllegalArgumentException("The shirt item is no longer active."));
            List<VariantOption> variants=CustomOrderDataService.listActiveVariants(itemId);
            List<CustomerOption> customers=CustomOrderDataService.searchCustomers(quote.get("email").getAsString());
            CustomerOption customer=customers.stream().filter(c->quote.get("email").getAsString().equalsIgnoreCase(c.email())).findFirst().orElseThrow(()->new IllegalArgumentException("Link this website customer to a store customer account first."));
            List<PrintAddonRequest> addons=new ArrayList<>();
            for(var value:estimate.getAsJsonArray("charges")){var charge=value.getAsJsonObject();addons.add(new PrintAddonRequest(charge.get("materialId").getAsLong(),charge.get("material").getAsString(),charge.get("id").getAsLong(),charge.get("name").getAsString(),charge.has("pricingMode")?charge.get("pricingMode").getAsString():"FIXED_PRESET",charge.get("area").getAsString()+" / "+charge.get("mode").getAsString()+(charge.has("description")?" / "+charge.get("description").getAsString():""),1,charge.get("price").getAsBigDecimal()));}
            List<CartLine> imported=new ArrayList<>();
            for(var value:estimate.getAsJsonArray("lines")){var group=value.getAsJsonObject();long variantId=group.get("id").getAsLong();VariantOption variant=variantId==0?null:variants.stream().filter(v->v.variantId()==variantId).findFirst().orElseThrow(()->new IllegalArgumentException("A shirt variant is no longer active."));
                JsonObject r=new JsonObject();r.addProperty("customItemId",itemId);if(variant!=null)r.addProperty("customVariantId",variantId);r.addProperty("itemName",item.name());r.addProperty("variantName",variant==null?"":variant.name());r.addProperty("pricingType","FIXED");
                BigDecimal base=group.get("price").getAsBigDecimal(),prints=group.get("printPrice").getAsBigDecimal(),unit=base.add(prints);
                r.addProperty("unitPrice",group.has("unitTotal")?group.get("unitTotal").getAsBigDecimal():unit);r.addProperty("originalLineTotal",unit);for(String k:List.of("baseItemPrice","originalBasePrice"))r.addProperty(k,base);r.addProperty("printCharge",prints);r.addProperty("printLineCount",addons.size());r.add("printAddons",GSON.toJsonTree(addons));for(String k:List.of("lineDiscountPercent","lineDiscountAmount","minimumDepositPercent"))r.addProperty(k,0);
                r.addProperty("customizationDetails","Website shirt request "+quote.get("requestId").getAsString()+"; "+(estimate.has("shirtStyle")?estimate.get("shirtStyle").getAsString():"Shirt")+"; customer design retained with linked request; staff must confirm production method.");r.addProperty("orderInstructions",quote.get("description").getAsString());r.addProperty("itemSize",group.get("size").getAsString());r.addProperty("itemColor",group.get("color").getAsString());OrderLineRequest line=GSON.fromJson(r,OrderLineRequest.class);
                for(int n=0;n<group.get("quantity").getAsInt();n++)imported.add(new CartLine(line,new ArrayList<>(imported.isEmpty()?files:List.of()),item,variant));
            }
            return new ShirtImport(customer,imported,quote);
        },result->{
            if(!lines.isEmpty() || hasItemBatch()){JOptionPane.showMessageDialog(this,"Clear this order before importing the website request.");return;}
            websiteShirtRequestId=result.quote().get("requestId").getAsString();guidedOrder.storeExpenseBox.setSelected(false);guidedOrder.setStoreExpenseSelected(false);CustomerOption c=result.customer();guidedOrder.customerInfoPanel.restoreDraft(new CustomerInfoPanel.Draft(c,c.name(),result.quote().has("contactPhone")&&!result.quote().get("contactPhone").isJsonNull()&&!result.quote().get("contactPhone").getAsString().isBlank()?result.quote().get("contactPhone").getAsString():c.phone(),c.accountNumber(),c.email(),false));
            guidedOrder.orderNotesArea.setText("Website shirt request "+websiteShirtRequestId+" — estimated pricing; review before saving.\n"+result.quote().get("description").getAsString());
            if(result.quote().has("desiredDate")&&!result.quote().get("desiredDate").isJsonNull()){guidedOrder.dueDateEnabledBox.setSelected(true);guidedOrder.dueDateField.setEnabled(true);guidedOrder.dueDateField.setText(result.quote().get("desiredDate").getAsString());}
            lines.addAll(result.lines());guidedOrder.orderLineModel.setRowCount(0);lines.forEach(line->guidedOrder.orderLineModel.addRow(cartRow(line)));updateTotal();
            JOptionPane.showMessageDialog(this,"Shirt quantities, print add-ons, artwork, and previews imported. Confirm final prices, customer details, and deposit before saving. The saved order will be linked to the website request.");
        },failure->error(failure instanceof Exception ex?ex:new Exception(failure)));
    }
    private record ShirtImport(CustomerOption customer,List<CartLine> lines,JsonObject quote){}
    private void loadCatalog(){
        if(guidedOrder==null)return;
        refreshAccess(true);
        CachedUiLoader.load(this,"custom-orders:catalog",Catalog.class,SessionDataCache.REFERENCE_TTL,loadingState,CustomOrders::fetchCatalog,c->{loadingCatalog=true;try{allOrderItems=c.items();
            guidedOrder.cartCatalog(c.materials(),c.placements());
            minimumDepositPercent=c.minimumDepositPercent();customOrderFileLimitBytes=c.fileLimitBytes();roundToNearestTwenty=c.roundToNearestTwenty();alwaysPrintOrderSlip=c.alwaysPrintOrderSlip();variantsByItem=new ConcurrentHashMap<>();presetsByMaterial=new ConcurrentHashMap<>();guidedOrder.customerInfoPanel.preloadCustomers(c.initialCustomers());loadExpenseAccount(c.expenseAccount());guidedOrder.setAlwaysPrintOrderSlip(alwaysPrintOrderSlip);guidedOrder.orderItemBox.removeAllItems();refreshVisibleCatalog();loadingCatalog=true;guidedOrder.printMaterialBox.removeAllItems();guidedOrder.printMaterialBox.addItem(new PrintMaterialOption(null,"No Print"));c.materials().forEach(guidedOrder.printMaterialBox::addItem);guidedOrder.designPlacementBox.removeAllItems();c.placements().forEach(guidedOrder.designPlacementBox::addItem);if(guidedOrder.designPlacementBox.getItemCount()==0)for(String x:List.of("Front","Back","Left Chest","Right Chest","Left Sleeve","Right Sleeve"))guidedOrder.designPlacementBox.addItem(x);}finally{loadingCatalog=false;}if(amendment==null)loadVariants();loadPresets();prefetchFirstAddOn(c.materials());applyPrice();updateTotal();if(amendment!=null)restoreAmendmentLines();});
    }
    private void loadVariants(){if(guidedOrder==null||hasItemBatch())return;CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();guidedOrder.variantBox.removeAllItems();if(item==null||item.customItemId()==null)return;long itemId=item.customItemId();if(variantsByItem.containsKey(itemId)){renderVariants(itemId,variantsByItem.get(itemId));return;}CachedUiLoader.loadIfStale(this,"custom-orders.variants","custom-orders:variants:"+itemId,VariantSnapshot.class,SessionDataCache.REFERENCE_TTL,loadingState,()->new VariantSnapshot(itemId,CustomOrderDataService.listActiveVariants(itemId)),snapshot->{variantsByItem.put(snapshot.itemId(),snapshot.variants());renderVariants(snapshot.itemId(),snapshot.variants());});}
    private void renderVariants(long itemId,List<VariantOption>variants){if(hasItemBatch())return;CustomItemOption current=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();if(current==null||!java.util.Objects.equals(current.customItemId(),itemId))return;loadingCatalog=true;try{guidedOrder.variantBox.removeAllItems();variants.stream().filter(v->allowsVariant(v.variantId())).forEach(guidedOrder.variantBox::addItem);guidedOrder.variantBox.setEnabled(current.hasVariants());if(pendingVariantSelectionId!=null){selectVariant(guidedOrder.variantBox,pendingVariantSelectionId);pendingVariantSelectionId=null;}}finally{loadingCatalog=false;}applyPrice();}
    private void loadPresets(){if(guidedOrder==null)return;guidedOrder.printSizePresetBox.removeAllItems();guidedOrder.printSizePresetBox.addItem(new PrintSizePresetOption(null,null,"Custom Print Price","FIXED_PRESET",null));PrintMaterialOption m=(PrintMaterialOption)guidedOrder.printMaterialBox.getSelectedItem();boolean active=m!=null&&m.printMaterialId()!=null;guidedOrder.printSizePresetBox.setEnabled(active);guidedOrder.printChargeField.setEnabled(active);if(!active){guidedOrder.printChargeField.setText("0");return;}long materialId=m.printMaterialId();if(presetsByMaterial.containsKey(materialId)){renderPresets(materialId,presetsByMaterial.get(materialId));return;}CachedUiLoader.loadIfStale(this,"custom-orders.presets","custom-orders:presets:"+materialId,PresetSnapshot.class,SessionDataCache.REFERENCE_TTL,loadingState,()->new PresetSnapshot(materialId,CustomOrderDataService.listActivePrintSizePresets(materialId)),snapshot->{presetsByMaterial.put(snapshot.materialId(),snapshot.presets());renderPresets(snapshot.materialId(),snapshot.presets());});}
    private void renderPresets(long materialId,List<PrintSizePresetOption>presets){PrintMaterialOption current=(PrintMaterialOption)guidedOrder.printMaterialBox.getSelectedItem();if(current==null||!java.util.Objects.equals(current.printMaterialId(),materialId))return;loadingCatalog=true;try{guidedOrder.printSizePresetBox.removeAllItems();guidedOrder.printSizePresetBox.addItem(new PrintSizePresetOption(null,null,"Custom Print Price","FIXED_PRESET",null));presets.forEach(guidedOrder.printSizePresetBox::addItem);}finally{loadingCatalog=false;}applyPrintPresetPrice();}
    private void prefetchFirstAddOn(List<PrintMaterialOption>materials){if(materials==null||materials.isEmpty())return;long materialId=materials.get(0).printMaterialId();UiTaskRunner.submit(this,"custom-orders.prefetch-addon",()->new PresetSnapshot(materialId,CustomOrderDataService.listActivePrintSizePresets(materialId)),snapshot->{presetsByMaterial.put(snapshot.materialId(),snapshot.presets());SessionDataCache.put("custom-orders:presets:"+snapshot.materialId(),snapshot);},failure->{});}
    private void applyPrice(){if(guidedOrder==null||quickPick!=null||hasItemBatch())return;if(customerItem!=null){guidedOrder.linePriceField.setText("0");guidedOrder.areaLineComponents.forEach(c->c.setVisible(false));guidedOrder.priceRateUnitLabel.setText("customer supplied");configureSizeSet();return;}CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();VariantOption variant=(VariantOption)guidedOrder.variantBox.getSelectedItem();BigDecimal p=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():item==null?null:("AREA".equals(item.pricingType())?item.areaPrice():item.fixedPrice());if(p!=null)guidedOrder.linePriceField.setText(p.stripTrailingZeros().toPlainString());guidedOrder.priceRateUnitLabel.setText(item!=null&&"AREA".equals(item.pricingType())?"per "+item.areaPriceUnit():"per item");boolean area=item!=null&&"AREA".equals(item.pricingType());guidedOrder.areaLineComponents.forEach(c->c.setVisible(area));updateAreaPreview();configureSizeSet();}
    private void lookupOrderItem(){
        String search=guidedOrder.itemLookupField.getText().trim();
        UiTaskRunner.submit(this,"custom-orders.item-lookup",()->CustomOrderDataService.searchCustomItems(search),matches->{
            matches=matches.stream().filter(this::allowsOption).toList();
            if(!search.equals(guidedOrder.itemLookupField.getText().trim()))return;
            if(matches.isEmpty()){
                JOptionPane.showMessageDialog(this,"No custom item or variant matched that search.");
                return;
            }
            var result=ScanChoice.custom(this,search,matches);
            if(result!=null)selectOrderItem(result.customItemId(),result.customVariantId());
        },failure->JOptionPane.showMessageDialog(this,failure.getMessage()));
    }
    private void selectOrderItem(Long itemId,Long variantId){
        if(itemId==null||hasItemBatch()||!allowsVariant(variantId)||availableOrderItems.stream().noneMatch(i->itemId.equals(i.customItemId())))return;
        boolean available=false;
        for(int i=0;i<guidedOrder.orderItemBox.getItemCount();i++)
            if(java.util.Objects.equals(itemId,guidedOrder.orderItemBox.getItemAt(i).customItemId())){available=true;break;}
        if(!available){
            String selectedText=guidedOrder.itemLookupField.getText();
            UiTaskRunner.submit(this,"custom-orders.selected-item",CustomOrderDataService::listActiveItems,items->{
                if(!selectedText.equals(guidedOrder.itemLookupField.getText()))return;
                CustomItemOption item=items.stream().filter(x->java.util.Objects.equals(x.customItemId(),itemId)).findFirst().orElse(null);
                if(item==null){JOptionPane.showMessageDialog(this,"That custom item is no longer available. Search for another item.");return;}
                loadingCatalog=true;try{guidedOrder.orderItemBox.addItem(item);}finally{loadingCatalog=false;}
                selectOrderItem(itemId,variantId);
            },failure->{if(selectedText.equals(guidedOrder.itemLookupField.getText()))JOptionPane.showMessageDialog(this,"Unable to load the selected item: "+message(failure));});
            return;
        }
        pendingVariantSelectionId=variantId;
        loadingCatalog=true;
        try{selectItem(guidedOrder.orderItemBox,itemId);}finally{loadingCatalog=false;}
        clearQuickPick();inventoryProductId=null;customerItem=null;refreshCustomerItem();loadVariants();applyPrice();
    }
    private void applyPrintPresetPrice() {
        if (guidedOrder == null) return;
        var preset = (PrintSizePresetOption) guidedOrder.printSizePresetBox.getSelectedItem();
        boolean perLine = preset != null && "PER_LINE".equals(preset.pricingMode());
        int count = perLine ? CustomOrderPrintLines.count(guidedOrder.printLineCountField.getText()) : 1;
        guidedOrder.printLineCountField.setEnabled(perLine);
        guidedOrder.printLines.showFields(count);
        if (preset != null && preset.fixedPrice() != null && count > 0) {
            BigDecimal charge = preset.fixedPrice().multiply(BigDecimal.valueOf(count));
            guidedOrder.printChargeField.setText(charge.stripTrailingZeros().toPlainString());
        }
    }

    private void addPrintAddon() {
        try {
            var material = (PrintMaterialOption) guidedOrder.printMaterialBox.getSelectedItem();
            if (material == null || material.printMaterialId() == null) {
                throw new IllegalArgumentException("Select a print material.");
            }
            var preset = (PrintSizePresetOption) guidedOrder.printSizePresetBox.getSelectedItem();
            String mode = preset == null ? "FIXED_PRESET" : preset.pricingMode();
            int count = "PER_LINE".equals(mode) ? integer(guidedOrder.printLineCountField, "print line count", 1) : 1;
            if (count > CustomOrderPrintLines.MAX_COUNT) {
                throw new IllegalArgumentException("Enter no more than " + CustomOrderPrintLines.MAX_COUNT + " print lines.");
            }
            BigDecimal charge = decimal(guidedOrder.printChargeField, "print charge", !pricePending());
            if (charge == null) charge = BigDecimal.ZERO;
            if ((preset == null || preset.printSizePresetId() == null) && guidedOrder.printDescriptionField.getText().isBlank()) {
                throw new IllegalArgumentException("Enter a print description for a custom print price.");
            }
            guidedOrder.printAddonModel.addRow(new Object[]{material.printMaterialId(), material.materialName(),
                    preset == null ? null : preset.printSizePresetId(), preset == null ? "Custom" : preset.presetName(),
                    mode, guidedOrder.printAddonDescription(), count, money(charge)});
            int added = guidedOrder.printAddonModel.getRowCount() - 1;
            guidedOrder.printAddonTable.setRowSelectionInterval(added, added);
            if (guidedOrder.individualPrintTextBox.isSelected()) editPrintAddonText();
            guidedOrder.individualPrintTextBox.setSelected(false);
            guidedOrder.printMaterialBox.setSelectedIndex(0);
            guidedOrder.printDescriptionField.setText("");
            guidedOrder.printColorField.setText("");
            guidedOrder.printLineCountField.setText("1");
            guidedOrder.printLines.clear();
            guidedOrder.printChargeField.setText("0");
            updatePrintAddonSummary();
        } catch (Exception e) {
            error(e);
        }
    }
    private void editPrintAddon() {
        var table = guidedOrder.printAddonTable;
        int selected = table.getSelectedRow();
        if (selected < 0) return;
        int index = table.convertRowIndexToModel(selected);
        var model = guidedOrder.printAddonModel;
        var savedText = CustomOrderPrintLines.read((String) model.getValueAt(index, 5));
        var description = new JTextField(savedText.description(), 30);
        int previousCount = Integer.parseInt(model.getValueAt(index, 6).toString());
        var count = new JTextField(Integer.toString(previousCount), 8);
        var charge = new JTextField(model.getValueAt(index, 7).toString(), 8);
        var printLines = new CustomOrderPrintLines(guidedOrder::styleInput);
        printLines.restore(previousCount, savedText.lines());
        count.getDocument().addDocumentListener(listener(() -> SwingUtilities.invokeLater(() -> {
            printLines.showFields(CustomOrderPrintLines.count(count.getText()));
            if (SwingUtilities.getWindowAncestor(count) instanceof JDialog dialog) dialog.pack();
        })));
        guidedOrder.styleInput(description);
        guidedOrder.styleInput(count);
        guidedOrder.styleInput(charge);
        var fields = form();
        row(fields, 0, "Description / colour", description);
        row(fields, 1, "Print lines", count);
        row(fields, 2, "Price per item", charge);
        row(fields, 3, "", printLines);
        count.setEditable("PER_LINE".equals(model.getValueAt(index, 4)));
        String title = "Edit Add-on — " + model.getValueAt(index, 1);
        while (JOptionPane.showConfirmDialog(table, fields, title, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                int lines = integer(count, "print line count", 1);
                if (lines != previousCount && lines > CustomOrderPrintLines.MAX_COUNT) {
                    throw new IllegalArgumentException("Enter no more than " + CustomOrderPrintLines.MAX_COUNT + " print lines.");
                }
                BigDecimal price = decimal(charge, "print charge", true);
                if (price.signum() < 0) throw new IllegalArgumentException("Enter a non-negative print charge.");
                model.setValueAt(printLines.describe(description.getText().trim()), index, 5);
                model.setValueAt(lines, index, 6);
                model.setValueAt(money(price), index, 7);
                updatePrintAddonSummary();
                return;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(table, ex.getMessage(), title, JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void removePrintAddon(){int r=guidedOrder.printAddonTable.getSelectedRow();if(r>=0){guidedOrder.printAddonModel.removeRow(guidedOrder.printAddonTable.convertRowIndexToModel(r));updatePrintAddonSummary();}}
    private void addPlacement(){String text=guidedOrder.designPlacementField.getText().trim();if(text.isBlank()){JOptionPane.showMessageDialog(this,"Enter the design or text for this placement.");return;}String placement=String.valueOf(guidedOrder.designPlacementBox.getSelectedItem());if(!guidedOrder.lineNotesArea.getText().isBlank())guidedOrder.lineNotesArea.append("\n");guidedOrder.lineNotesArea.append(placement+": "+text);guidedOrder.designPlacementField.setText("");}
    private void editDiscount(){String v=JOptionPane.showInputDialog(this,"Discount percentage:",guidedOrder.lineDiscountPercentField.getText());if(v==null)return;guidedOrder.lineDiscountPercentField.setText(v.trim());String reason=JOptionPane.showInputDialog(this,"Discount reason:",guidedOrder.lineDiscountReasonField.getText());if(reason!=null)guidedOrder.lineDiscountReasonField.setText(reason.trim());}
    private void configureSizeSet(){
        if(guidedOrder==null||buildingSet)return;
        refreshItemPictures();
        CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();
        VariantOption selected=(VariantOption)guidedOrder.variantBox.getSelectedItem();
        if(customerItem!=null){guidedOrder.sizeSetEditor.configureCustomer(customerItem.color(),this::sizeUnitPrice);return;}
        guidedOrder.sizeSetEditor.configure(item,
            item==null||item.customItemId()==null?List.of():variantsByItem.getOrDefault(item.customItemId(),List.of()).stream().filter(v->allowsVariant(v.variantId())).toList(),selected,this::sizeUnitPrice);
    }
    private void refreshItemPictures(){
        if(guidedOrder==null||buildingSet)return;
        var item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();
        var variant=(VariantOption)guidedOrder.variantBox.getSelectedItem();
        guidedOrder.itemPictures.showPictures(customerItem==null?item:null,variant,
            guidedOrder.sizeSetEditor.selections(),customerItem!=null);
    }
    private BigDecimal sizeUnitPrice(VariantOption variant){
        if(pricePending())return null;
        CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();
        BigDecimal base=customerItem!=null?BigDecimal.ZERO:variant.fixedPrice()==null?item.fixedPrice():variant.fixedPrice();
        if(base==null)throw new IllegalArgumentException("This size has no catalogue price.");
        BigDecimal original=base.add(printAddons().stream().map(PrintAddonRequest::printCharge).reduce(BigDecimal.ZERO,BigDecimal::add));
        BigDecimal pct=decimal(guidedOrder.lineDiscountPercentField,"discount",false);if(pct==null)pct=BigDecimal.ZERO;
        return CustomOrderSizeSets.unitPrice(original,pct,roundToNearestTwenty);
    }
    private List<CustomOrderShirtText.Slot> shirtSlots(){
        if (!inventoryBatch.isEmpty()) return CustomOrderInventoryBatch.slots(inventoryBatch);
        if (!customerBatch.isEmpty()) return CustomOrderCustomerItems.slots(customerBatch);
        var variant=(VariantOption)guidedOrder.variantBox.getSelectedItem();
        var item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();
        String size=customerItem!=null?customerItem.size():variant!=null?variant.effectiveSize():item==null?null:item.size();
        return CustomOrderShirtText.slots(guidedOrder.sizeSetEditor.selections(),variant==null?null:variant.variantId(),size,
            editingLine>=0&&editingSetId==null&&amendment==null?1:integer(guidedOrder.lineQuantityField,"quantity",1));
    }
    private List<Map<String,String>> shirtTextEntries(){
        List<Map<String,String>> result=new ArrayList<>();
        for(int row=0;row<guidedOrder.printAddonModel.getRowCount();row++)result.add(CustomOrderShirtText.values(guidedOrder.printAddonModel.getValueAt(row,8)));
        return result;
    }
    private void editPrintAddonText(){
        int row=guidedOrder.printAddonTable.getSelectedRow();
        if(row<0){JOptionPane.showMessageDialog(this,"Select a print add-on first.");return;}
        row=guidedOrder.printAddonTable.convertRowIndexToModel(row);
        try{
            boolean batch = hasItemBatch();
            var editor=CustomOrderShirtText.editor(shirtSlots(),
                    CustomOrderShirtText.values(guidedOrder.printAddonModel.getValueAt(row,8)),batch ? "Piece" : "Shirt");
            JScrollPane scroll=new JScrollPane(editor.panel());scroll.setPreferredSize(new Dimension(560,340));
            JPanel panel=new JPanel(new BorderLayout(8,8));
            panel.add(new JLabel("Optional. Blank fields use the shared description. Set sizes and quantities first."),BorderLayout.NORTH);panel.add(scroll,BorderLayout.CENTER);
            String title = batch ? "Names / per-item text" : "Names / per-shirt text";
            if(JOptionPane.showConfirmDialog(guidedOrder.printAddonTable,panel,title+" — "+guidedOrder.printAddonModel.getValueAt(row,1),JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION){
                var values=editor.values();
                if(values.values().stream().anyMatch(text->text.length()>500))throw new IllegalArgumentException("Per-shirt text must be 500 characters or fewer.");
                setIndividualText(row, values);
            }
        }catch(Exception e){error(e);}
    }
    private void setIndividualText(int row, Map<String, String> values) {
        guidedOrder.printAddonModel.setValueAt(values, row, 8);
        guidedOrder.printAddonModel.setValueAt(values.isEmpty() ? "Shared" : values.size() + " entered", row, 9);
    }
    private void restoreShirtText(CartLine selected){
        if(selected.personalization()==null)return;
        var members=selected.setId()==null?List.of(selected):lines.stream().filter(line->selected.setId().equals(line.setId())).toList();
        Map<Long,Integer> numbers=new java.util.HashMap<>();
        for(var member:members){
            int number=numbers.merge(member.variant()==null?member.request().customVariantId():member.variant().variantId(),1,Integer::sum);
            var saved=member.personalization();if(saved==null)continue;
            for(int addon=0;addon<saved.texts().size()&&addon<guidedOrder.printAddonModel.getRowCount();addon++){
                String text=saved.texts().get(addon);if(text==null||text.isBlank())continue;
                var values=new java.util.LinkedHashMap<>(CustomOrderShirtText.values(guidedOrder.printAddonModel.getValueAt(addon,8)));
                values.put(CustomOrderShirtText.key(member.variant()==null?member.request().customVariantId():member.variant().variantId(),number),text);
                guidedOrder.printAddonModel.setValueAt(values,addon,8);guidedOrder.printAddonModel.setValueAt(values.size()+" entered",addon,9);
            }
        }
    }
    private void applyCartLine() {
        if (hasItemBatch()) {
            addItemBatch();
            return;
        }
        if (amendment==null) {
            addLine();
            return;
        }
        if (!amendmentReady || orderSubmission.unresolved()) return;
        boolean wholeGroup = editingAmendmentGroup;
        int oldIndex = editingLine;
        String oldSet = editingSetId;
        List<CartLine> before = List.copyOf(lines);
        // Build the requested pieces with the normal add path before replacing the selection.
        boolean replacePieces = wholeGroup || (oldIndex >= 0 && oldSet == null && quickPick == null);
        if (replacePieces) editingLine=-1;
        addLine();
        if (replacePieces) {
            if (lines.size() == before.size()) {
                editingLine=oldIndex;
                return;
            }
            var replacement = new ArrayList<>(lines.subList(before.size(),lines.size()));
            if (before.get(0).request().quickPick()!=null && replacement.size()==1 && replacement.get(0).request().quickPick()!=null) {
                CartLine updated = replacement.get(0);
                while (replacement.size()<before.size())
                    replacement.add(new CartLine(updated.request(),new ArrayList<>(updated.pendingFiles()),updated.item(),updated.variant()));
            }
            lines.clear();
            lines.addAll(replaceAmendmentPieces(before,replacement,oldIndex,wholeGroup,amendmentLineIds));
        } else if (oldSet!=null && editingLine<0) {
            var previousSet = before.stream().filter(line -> oldSet.equals(line.setId())).toList();
            var updatedSet = lines.stream().filter(line -> oldSet.equals(line.setId())).toList();
            for (int i=0; i<Math.min(previousSet.size(),updatedSet.size()); i++)
                amendmentLineIds.put(updatedSet.get(i),amendmentLineIds.get(previousSet.get(i)));
        } else if (oldIndex>=0 && oldIndex<lines.size() && before.get(oldIndex)!=lines.get(oldIndex)) {
            amendmentLineIds.put(lines.get(oldIndex),amendmentLineIds.get(before.get(oldIndex)));
        }
        updateTotal();
    }

    static List<CartLine> replaceAmendmentPieces(List<CartLine> before, List<CartLine> replacement,
            int index, boolean wholeGroup, Map<CartLine,Long> ids) {
        var selected = wholeGroup ? before : List.of(before.get(index));
        for (int i=0; i<Math.min(selected.size(),replacement.size()); i++) {
            Long id = ids.get(selected.get(i));
            if (id != null) ids.put(replacement.get(i),id);
        }
        return wholeGroup ? replacement : CustomOrderSetCart.replace(before,replacement,index,null,CartLine::setId);
    }

    private void addLine(){
        var sizes=guidedOrder.sizeSetEditor.selections();
        if(sizes.isEmpty()){if(editingSetId!=null){JOptionPane.showMessageDialog(this,"Choose sizes for the set, or cancel editing.");return;}addSingleLine();return;}
        List<CartLine> before=new ArrayList<>(lines);int oldEdit=editingLine;String oldSet=editingSetId;
        VariantOption oldVariant=(VariantOption)guidedOrder.variantBox.getSelectedItem();String oldPrice=guidedOrder.linePriceField.getText();
        String oldQuantity=guidedOrder.lineQuantityField.getText();boolean success=false;
        buildingSet=true;buildingSetId=oldSet==null?UUID.randomUUID().toString():oldSet;editingLine=-1;
        try{
            var slots=shirtSlots();var entries=shirtTextEntries();CustomOrderShirtText.validate(slots,entries);
            CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();
            var allowed=customerItem!=null?sizes.stream().map(CustomOrderSizeSetEditor.SizeQuantity::variant).toList():CustomOrderSizeSetEditor.eligible(item,variantsByItem.getOrDefault(item.customItemId(),List.of()),sizes.get(0).variant());
            if(sizes.stream().anyMatch(size->!allowed.contains(size.variant())))throw new IllegalArgumentException("A selected size is no longer available. Choose sizes again.");
            if(customerItem!=null)item=new CustomItemOption(null,customerItem.name(),customerItem.size(),customerItem.color(),null,"SERVICE","FIXED",BigDecimal.ZERO,false,null,null,null,null,null);
            var first=sizes.get(0).variant();guidedOrder.variantBox.setSelectedItem(customerItem==null?first:null);
            BigDecimal base=first.fixedPrice()==null?item.fixedPrice():first.fixedPrice();
            guidedOrder.linePriceField.setText(base==null?"":decimalText(base));guidedOrder.lineQuantityField.setText("1");
            if(!addSingleLine())return;
            var units=CustomOrderSizeSets.expand(item,lines.get(before.size()).request(),sizes,pricePending(),roundToNearestTwenty);
            List<CartLine> added=new ArrayList<>();
            for(int index=0;index<units.size();index++){
                var unit=units.get(index);var applied=CustomOrderShirtText.apply(unit.request(),slots.get(index),entries);
                added.add(new CartLine(applied.request(),new ArrayList<>(draftFiles),item,unit.variant(),buildingSetId,applied.saved()));
            }
            var updated=CustomOrderSetCart.replace(before,added,oldEdit,oldSet,CartLine::setId);
            lines.clear();lines.addAll(updated);success=true;
        }catch(Exception e){error(e);}
        finally{
            buildingSet=false;buildingSetId=null;
            if(success)clearLine();else{
                lines.clear();lines.addAll(before);editingLine=oldEdit;editingSetId=oldSet;
                loadingCatalog=true;try{guidedOrder.variantBox.setSelectedItem(oldVariant);}finally{loadingCatalog=false;}
                guidedOrder.linePriceField.setText(oldPrice);guidedOrder.lineQuantityField.setText(oldQuantity);
            }
            rebuildCartDisplay();updateTotal();
        }
    }
    private boolean addSingleLine(){if(quickPick!=null)return addQuickPickLine();try{CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();if(customerItem!=null)item=new CustomItemOption(null,customerItem.name(),customerItem.size(),customerItem.color(),null,"SERVICE","FIXED",BigDecimal.ZERO,false,null,null,null,null,null);if(item==null)throw new IllegalArgumentException("Select an item.");VariantOption variant=(VariantOption)guidedOrder.variantBox.getSelectedItem();if(item.hasVariants()&&variant==null)throw new IllegalArgumentException("Select a size or variant.");int qty=editingLine>=0?1:integer(guidedOrder.lineQuantityField,"quantity",1);BigDecimal entered=decimal(guidedOrder.linePriceField,"line price",!pricePending()),base=entered,area=null,w=nullable(guidedOrder.widthField),l=nullable(guidedOrder.lengthField);if(entered==null)entered=BigDecimal.ZERO;base=entered;if(!pricePending()&&"AREA".equals(item.pricingType())){if(w==null||l==null||w.signum()<=0||l.signum()<=0)throw new IllegalArgumentException("Enter width and length for area pricing.");if(guidedOrder.designOrientationBox.getSelectedIndex()==0)throw new IllegalArgumentException("Select portrait or landscape for the design.");area=billableArea(w,l,item.maxWidth(),item.dimensionUnit(),item.areaPriceUnit());base=area.multiply(entered).setScale(2,RoundingMode.HALF_UP);}BigDecimal configured=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():("AREA".equals(item.pricingType())?item.areaPrice():item.fixedPrice());String overrideReason=null,overrideToken=null;if(!pricePending()&&configured!=null&&entered.compareTo(configured)!=0){overrideReason=guidedOrder.priceOverrideReasonField.getText().trim();if(overrideReason.isBlank())throw new IllegalArgumentException("Enter a price override reason.");if(!can("CUSTOM_ORDER_PRICE_OVERRIDE")&&!can("CUSTOM_ORDER_OVERRIDES")){var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_PRICE_OVERRIDE","Custom Order Price Override","Reason for custom order price override:");if(approval==null)return false;overrideToken=approval.lanApprovalToken();overrideReason=approval.reason();}}
            List<PrintAddonRequest>addons=printAddons();if(!pricePending()&&customerItem!=null&&addons.isEmpty())throw new IllegalArgumentException("Add at least one add-on to the customer item.");BigDecimal addOn=addons.stream().map(PrintAddonRequest::printCharge).reduce(BigDecimal.ZERO,BigDecimal::add);BigDecimal original=base.add(addOn);BigDecimal pct=pricePending()?BigDecimal.ZERO:decimal(guidedOrder.lineDiscountPercentField,"discount",false);if(pct==null)pct=BigDecimal.ZERO;if(pct.signum()<0||pct.compareTo(BigDecimal.valueOf(100))>0)throw new IllegalArgumentException("Discount must be between 0 and 100%.");String reason=guidedOrder.lineDiscountReasonField.getText().trim(),approvalToken=null;if(pct.signum()>0&&!can("CUSTOM_ORDER_LINE_DISCOUNT")&&!can("CUSTOM_ORDER_OVERRIDES")){var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_LINE_DISCOUNT","Custom Order Line Discount Override","Reason for custom order line discount override:");if(approval==null)return false;approvalToken=approval.lanApprovalToken();reason=approval.reason();}if(pct.signum()>0&&reason.isBlank())throw new IllegalArgumentException("Enter a discount reason.");BigDecimal reduction=original.multiply(pct).divide(BigDecimal.valueOf(100),2,RoundingMode.HALF_UP),unrounded=CurrencyFormatter.normalize(original.subtract(reduction).max(BigDecimal.ZERO)),lineTotal=unrounded;String details=customerItem!=null?customerItem.details():inventoryProductId!=null?CustomOrderInventoryBatch.typeLabel(item.productType())+" | SKU: "+item.sku():item.customItemId()==null?"Manual entry | Color: "+item.color()+" | Size: "+item.size():area==null?"":"Orientation: "+guidedOrder.designOrientationBox.getSelectedItem()+" | Design: "+w+" x "+l+" "+item.dimensionUnit()+" | Charged area: "+billingWidth(w,item.maxWidth())+" x "+l+" "+item.dimensionUnit()+" = "+area+" "+item.areaPriceUnit();var textSlots=buildingSet?List.<CustomOrderShirtText.Slot>of():shirtSlots();var textEntries=shirtTextEntries();if(!buildingSet)CustomOrderShirtText.validate(textSlots,textEntries);String entrySetId=buildingSetId!=null?buildingSetId:qty>1&&CustomOrderSizeSetEditor.supportsSizes(item)&&variant!=null&&variant.effectiveSize()!=null&&!variant.effectiveSize().isBlank()?UUID.randomUUID().toString():null;for(int i=0;i<qty;i++){OrderLineRequest request=new OrderLineRequest(item.customItemId(),variant==null?null:variant.variantId(),item.name(),variant==null?null:variant.name(),item.pricingType(),lineTotal,details,guidedOrder.lineNotesArea.getText(),w,l,item.dimensionUnit(),area,item.areaPriceUnit(),entered,base,null,null,null,null,addOn,addons.stream().mapToInt(PrintAddonRequest::printLineCount).sum(),original,pct,reduction,null,null,reason,BigDecimal.ZERO,configured,overrideReason==null?null:entered,overrideReason,null,null,addons,approvalToken,overrideToken,customerItem==null?(variant==null?item.size():variant.effectiveSize()):customerItem.size(),customerItem==null?(variant==null?item.color():variant.effectiveColor()):customerItem.color(),customerItem,inventoryProductId);var applied=buildingSet?new CustomOrderShirtText.Applied(request,null):CustomOrderShirtText.apply(request,textSlots.get(i),textEntries);CartLine updated=new CartLine(applied.request(),new ArrayList<>(draftFiles),item,variant,entrySetId,applied.saved());if(editingLine>=0)lines.set(editingLine,OrderPieces.edited(lines.get(editingLine),updated));else lines.add(updated);Object[] rowValues=new Object[]{item.customItemId(),variant==null?null:variant.variantId(),item.name(),variant==null?"":variant.name(),item.pricingType(),pricePending()?"Price pending":money(lineTotal),details,guidedOrder.lineNotesArea.getText(),w,l,item.dimensionUnit(),area,item.areaPriceUnit(),entered,null,"",null,"",money(addOn),money(base),addons.stream().mapToInt(PrintAddonRequest::printLineCount).sum(),printSummary(addons),"",money(original),decimalText(pct),money(reduction),reason,"0",configured,overrideReason==null?null:entered,overrideReason,draftFiles.size()};if(editingLine>=0){for(int column=0;column<rowValues.length;column++)guidedOrder.orderLineModel.setValueAt(rowValues[column],editingLine,column);}else guidedOrder.orderLineModel.addRow(rowValues);}updateTotal();clearLine();return true;}catch(Exception e){error(e);return false;}}
    private boolean addQuickPickLine() {
        try {
            var selection=quickPick.withQuantity(integer(guidedOrder.lineQuantityField,"quantity",1));
            BigDecimal discount=pricePending()?BigDecimal.ZERO:decimal(guidedOrder.lineDiscountPercentField,"discount",false);
            if (discount==null) discount=BigDecimal.ZERO;
            if (discount.signum()<0 || discount.compareTo(BigDecimal.valueOf(100))>0)
                throw new IllegalArgumentException("Discount must be between 0 and 100%.");
            String reason=guidedOrder.lineDiscountReasonField.getText().trim();
            String token=null;
            if (discount.signum()>0 && !can("CUSTOM_ORDER_LINE_DISCOUNT") && !can("CUSTOM_ORDER_OVERRIDES")) {
                var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_LINE_DISCOUNT",
                        "Custom Order Line Discount Override","Reason for custom order line discount override:");
                if (approval==null) return false;
                token=approval.lanApprovalToken();
                reason=approval.reason();
            }
            if (discount.signum()>0 && reason.isBlank()) throw new IllegalArgumentException("Enter a discount reason.");
            var payload=new JsonObject();
            payload.addProperty("orderInstructions",guidedOrder.lineNotesArea.getText());
            payload.addProperty("lineDiscountPercent",discount);
            payload.addProperty("lineDiscountReason",reason);
            payload.addProperty("lineDiscountApprovalToken",token);
            var line=new CartLine(quickPickRequest(payload,selection),new ArrayList<>(draftFiles),quickPickItem(selection),null);
            if (editingLine>=0) lines.set(editingLine,line);
            else lines.add(line);
            updateTotal();
            clearLine();
            return true;
        } catch (Exception e) {
            error(e);
            return false;
        }
    }

    private static OrderLineRequest quickPickRequest(JsonObject payload,services.CustomOrderQuickPicks.Quote quote) {
        BigDecimal original=CurrencyFormatter.normalize(quote.lineBase().add(quote.linePrintCharge()));
        BigDecimal percent=payload.has("lineDiscountPercent")?payload.get("lineDiscountPercent").getAsBigDecimal():BigDecimal.ZERO;
        BigDecimal discount=CurrencyFormatter.normalize(original.multiply(percent).movePointLeft(2));
        payload.addProperty("itemName",quote.name());
        payload.addProperty("pricingType","FIXED");
        payload.addProperty("customizationDetails",quote.lineSummary());
        payload.addProperty("areaPrice",quote.lineBase());
        payload.addProperty("baseItemPrice",quote.lineBase());
        payload.addProperty("originalBasePrice",quote.lineBase());
        payload.addProperty("printCharge",quote.linePrintCharge());
        payload.addProperty("printLineCount",Math.multiplyExact(quote.prints().size(),quote.quantity()));
        payload.addProperty("originalLineTotal",original);
        payload.addProperty("lineDiscountAmount",discount);
        payload.addProperty("unitPrice",original.subtract(discount));
        payload.addProperty("minimumDepositPercent",BigDecimal.ZERO);
        payload.add("printAddons",GSON.toJsonTree(quote.addons()));
        payload.add("quickPick",GSON.toJsonTree(quote));
        return GSON.fromJson(payload,OrderLineRequest.class);
    }

    private List<PrintAddonRequest> printAddons() {
        var model = guidedOrder.printAddonModel;
        List<PrintAddonRequest> addons = new ArrayList<>();
        for (int row=0; row<model.getRowCount(); row++) {
            addons.add(new PrintAddonRequest(longValue(model.getValueAt(row,0)), (String)model.getValueAt(row,1),
                    longValue(model.getValueAt(row,2)), (String)model.getValueAt(row,3), (String)model.getValueAt(row,4),
                    (String)model.getValueAt(row,5), Integer.parseInt(model.getValueAt(row,6).toString()),
                    new BigDecimal(model.getValueAt(row,7).toString())));
        }
        return addons;
    }
    private int selectedCartLine(){
        int view=guidedOrder.orderLineTable.getSelectedRow();
        return view<0?-1:guidedOrder.orderLineTable.convertRowIndexToModel(view);
    }
    private int selectedSetRow(){
        if(guidedOrder==null)return -1;
        if(guidedOrder.cartExpansionButton.isSelected()){
            int row=selectedCartLine();
            return row>=0&&row<lines.size()&&lines.get(row).setId()!=null?row:-1;
        }
        int index=guidedOrder.quantitySummaryList.getSelectedIndex();
        if(index<0||index>=summarySetIds.size())return -1;
        String id=summarySetIds.get(index);
        if(id==null)return -1;
        for(int row=0;row<lines.size();row++)if(id.equals(lines.get(row).setId()))return row;
        return -1;
    }
    private void editLine(){
        int row=selectedCartLine();
        if(row<0){JOptionPane.showMessageDialog(this,"Select a cart line to edit.");return;}
        editLine(row);
    }
    private void editLine(int row){editLine(row,false);}
    private void editLine(int row,boolean singlePiece){
        if (hasItemBatch()) {
            JOptionPane.showMessageDialog(this, "Add or cancel the current items before editing another line.");
            return;
        }
        CartLine line=lines.get(row);OrderLineRequest r=line.request();
        clearLine();editingLine=row;editingSetId=singlePiece?null:line.setId();
        if(singlePiece)line=new CartLine(r,line.pendingFiles(),line.item(),line.variant(),null,line.personalization(),line.identity());
        else if (line.setId()!=null && amendment==null) {
            String id=line.setId();
            var templates=OrderPieces.templates(line);
            if(lines.stream().anyMatch(other->id.equals(other.setId())&&!templates.equals(OrderPieces.templates(other)))){
                editingLine=-1;editingSetId=null;
                JOptionPane.showMessageDialog(this,"This set has different prints. Edit individual pieces from Order items.");
                return;
            }
        }
        if(r.quickPick()!=null){editQuickPickLine(line);return;}
        loadingCatalog=true;
        try{
            if(line.item()!=null){
                if(r.inventoryProductId()!=null)inventoryOptions.put(line.item(),r.inventoryProductId());
                boolean found=false;for(int i=0;i<guidedOrder.orderItemBox.getItemCount();i++)if(guidedOrder.orderItemBox.getItemAt(i).equals(line.item())){found=true;break;}
                if(!found)guidedOrder.orderItemBox.addItem(line.item());
                guidedOrder.orderItemBox.setSelectedItem(line.item());
                guidedOrder.itemLookupField.setText(line.item().name());
            }
            guidedOrder.variantBox.removeAllItems();
            if(r.customItemId()!=null)for(VariantOption v:variantsByItem.getOrDefault(r.customItemId(),List.of()))guidedOrder.variantBox.addItem(v);
            if(line.variant()!=null){guidedOrder.variantBox.setSelectedItem(line.variant());if(guidedOrder.variantBox.getSelectedItem()!=line.variant()){guidedOrder.variantBox.addItem(line.variant());guidedOrder.variantBox.setSelectedItem(line.variant());}}
            inventoryProductId=r.inventoryProductId();customerItem=r.customerItem();refreshCustomerItem();applyPrice();
            guidedOrder.linePriceField.setText(decimalText(r.areaPrice()==null&&!"AREA".equals(r.pricingType())?r.baseItemPrice():r.areaPrice()));
            guidedOrder.widthField.setText(decimalText(r.widthValue()));guidedOrder.lengthField.setText(decimalText(r.lengthValue()));
            guidedOrder.designOrientationBox.setSelectedItem(designOrientation(r.customizationDetails()));
            guidedOrder.lineNotesArea.setText(r.orderInstructions());
            guidedOrder.lineDiscountPercentField.setText(decimalText(r.lineDiscountPercent()));
            guidedOrder.lineDiscountReasonField.setText(r.lineDiscountReason());guidedOrder.priceOverrideReasonField.setText(r.priceOverrideReason());
            guidedOrder.printAddonModel.setRowCount(0);
            if(r.printAddons()!=null)for(PrintAddonRequest a:line.personalization()==null?r.printAddons():line.personalization().sharedAddons())guidedOrder.printAddonModel.addRow(new Object[]{a.printMaterialId(),a.materialName(),a.printSizePresetId(),a.printSizeName(),a.pricingMode(),a.printDescription(),a.printLineCount(),money(a.printCharge())});
            draftFiles.addAll(line.pendingFiles());guidedOrder.fileSummaryLabel.setText(draftFiles.isEmpty()?"No files attached.":draftFiles.size()+" file(s) attached.");
            updatePrintAddonSummary();
            if(editingSetId==null)guidedOrder.setEditingLine(true);else guidedOrder.setEditingSet();
            updateAreaPreview();
            configureSizeSet();
            if(editingSetId!=null)guidedOrder.sizeSetEditor.restore(setSizes(editingSetId));restoreShirtText(line);
        }finally{loadingCatalog=false;}
    }
    private void removeLine(){int row=selectedCartLine();if(row>=0)removeLine(row);}
    private void removeLine(int row){
        if(amendment==null && JOptionPane.showConfirmDialog(this,"Remove this item or set and its print instructions?",
                "Remove item",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        var remaining=CustomOrderSetCart.remove(lines,row,CartLine::setId);lines.clear();lines.addAll(remaining);
        clearLine();updateTotal();}
    private void selectLineFiles(){
        editPendingFiles(draftFiles,"Files for New Line");
        guidedOrder.fileSummaryLabel.setText(draftFiles.isEmpty()?"No files attached.":draftFiles.size()+" file(s) attached.");
    }
    private void editLineFiles(){
        int row=guidedOrder.orderLineTable.getSelectedRow();
        if(row<0){JOptionPane.showMessageDialog(this,"Select a cart line to edit its files.");return;}
        row=guidedOrder.orderLineTable.convertRowIndexToModel(row);
        List<Path> files=lines.get(row).pendingFiles();editPendingFiles(files,"Cart Line Files");
        String id=lines.get(row).setId();if(id!=null)for(CartLine line:lines)if(id.equals(line.setId())&&line.pendingFiles()!=files){line.pendingFiles().clear();line.pendingFiles().addAll(files);}
        rebuildCartDisplay();refreshQuantitySummary();
    }
    private void editPendingFiles(List<Path> files,String title){
        DefaultListModel<Path> model=new DefaultListModel<>();files.forEach(model::addElement);
        JList<Path> list=new JList<>(model);list.setVisibleRowCount(8);
        JPanel panel=new JPanel(new BorderLayout(8,8));
        JLabel dropStatus = new JLabel("Drop files, paste photos or files (Ctrl+V), or click Add Files. Files upload when the order is saved.");
        panel.add(dropStatus,BorderLayout.NORTH);
        CustomOrderFileDropHandler dropHandler=new CustomOrderFileDropHandler(model,text->JOptionPane.showMessageDialog(panel,text));
        dropHandler.setStatus(dropStatus::setText);
        list.setTransferHandler(dropHandler);panel.setTransferHandler(dropHandler);
        JScrollPane fileScroll=new JScrollPane(list);fileScroll.setTransferHandler(dropHandler);fileScroll.getViewport().setTransferHandler(dropHandler);
        panel.add(fileScroll,BorderLayout.CENTER);
        JPanel actions=new JPanel();JButton add=new JButton("Add Files..."),remove=new JButton("Remove Selected");
        JButton paste=new JButton("Paste");paste.addActionListener(e->dropHandler.paste(panel));actions.add(add);actions.add(paste);actions.add(remove);
        JButton library=new JButton("Choose from Customer Files");
        actions.add(library);
        library.addActionListener(e->{
            var customer=guidedOrder.customerInfoPanel.getSelectedCustomer();
            if(customer==null||customer.customerId()==null||guidedOrder.storeExpenseBox.isSelected()){
                JOptionPane.showMessageDialog(panel,"Select a saved customer first.");return;
            }
            try{
                Path path=ui.screens.CustomerFileLibrary.choose(panel,customer.customerId());
                if(path!=null)dropHandler.addFiles(List.of(path));
            }catch(Exception ex){JOptionPane.showMessageDialog(panel,ex.getMessage());}
        });
        panel.add(actions,BorderLayout.SOUTH);
        add.addActionListener(e->{
            JFileChooser picker=new JFileChooser();picker.setMultiSelectionEnabled(true);
            CustomOrderFileDropHandler.installPicker(picker,text->JOptionPane.showMessageDialog(picker,text));
            if(picker.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
            List<Path> chosen=new ArrayList<>();
            for(var file:picker.getSelectedFiles())chosen.add(file.toPath());
            dropHandler.addFiles(chosen);
        });
        remove.addActionListener(e->{for(Path path:list.getSelectedValuesList())model.removeElement(path);});
        CustomOrderFileDropHandler.install(panel, dropHandler);
        CustomOrderFileDropHandler.installPaste(panel, dropHandler);
        CustomOrderFileDropHandler.installPaste(list, dropHandler);
        if(JOptionPane.showConfirmDialog(this,panel,title,JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION){
            files.clear();for(int i=0;i<model.size();i++)files.add(model.get(i));
        }
    }
    private void editQuickPickLine(CartLine line) {
        var request=line.request();
        guidedOrder.setEditingLine(true);
        selectQuickPick(request.quickPick());
        guidedOrder.lineQuantityField.setEnabled(true);
        guidedOrder.lineNotesArea.setText(request.orderInstructions());
        guidedOrder.lineDiscountPercentField.setText(decimalText(request.lineDiscountPercent()));
        guidedOrder.lineDiscountReasonField.setText(request.lineDiscountReason());
        draftFiles.addAll(line.pendingFiles());
        guidedOrder.fileSummaryLabel.setText(draftFiles.isEmpty()?"No files attached.":draftFiles.size()+" file(s) attached.");
        guidedOrder.lineNotesArea.requestFocusInWindow();
    }

    private void cancelLineDraft() {
        if (hasItemBatch() && shirtTextEntries().stream().anyMatch(entry -> !entry.isEmpty())
                && JOptionPane.showConfirmDialog(this, "Discard the current items and their individual text?",
                        "Cancel Items", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        clearLine();
    }

    private void clearLine(){if(buildingSet)return;
        guidedOrder.printLines.clear();
        if (hasItemBatch()) {
            inventoryBatch = List.of();
            customerBatch = List.of();
            guidedOrder.setInventoryBatch(false);
        }
        editingAmendmentGroup=false;
        clearQuickPick();
        inventoryProductId=null;
        loadingCatalog=true;
        try { for(var option:inventoryOptions.keySet())guidedOrder.orderItemBox.removeItem(option);inventoryOptions.clear(); }
        finally { loadingCatalog=false; }
        if (amendment != null) {
            clearCustomerItemSelectors();
            guidedOrder.itemLookupField.setText("");
            guidedOrder.linePriceField.setText("");
        }
editingSetId=null;guidedOrder.sizeSetEditor.reset();editingLine=-1;guidedOrder.setEditingLine(false);draftFiles.clear();guidedOrder.individualPrintTextBox.setSelected(false);guidedOrder.printColorField.setText("");guidedOrder.fileSummaryLabel.setText("No files attached.");customerItem=null;refreshCustomerItem();applyPrice();guidedOrder.lineQuantityField.setText("1");guidedOrder.lineNotesArea.setText("");guidedOrder.widthField.setText("");guidedOrder.lengthField.setText("");guidedOrder.designOrientationBox.setSelectedIndex(0);guidedOrder.lineDiscountPercentField.setText("0");guidedOrder.lineDiscountReasonField.setText("");guidedOrder.priceOverrideReasonField.setText("");guidedOrder.printAddonModel.setRowCount(0);updatePrintAddonSummary();}
    private Map<CartLine,Integer> cartQuantityGroups(){
        Map<CartLine,Integer> groups=new java.util.LinkedHashMap<>();
        for(CartLine line:lines)groups.merge(line.displayKey(),1,Integer::sum);
        return groups;
    }
    private void refreshQuantitySummary(){
        guidedOrder.quantitySummaryModel.clear();summarySetIds.clear();java.util.Set<String> seen=new java.util.HashSet<>();
        for(var entry:cartQuantityGroups().entrySet()){
            String id=entry.getKey().setId();
            if(id!=null){
                var request=entry.getKey().request();
                if(!seen.add(id))continue;
                var members=lines.stream().filter(line->id.equals(line.setId())).toList();
                BigDecimal sum=members.stream().map(line->line.request().unitPrice()).reduce(BigDecimal.ZERO,BigDecimal::add);
                String individual=members.stream().filter(line->line.personalization()!=null)
                    .map(line->String.join(", ",line.personalization().texts().stream().filter(text->!text.isBlank()).toList()))
                    .filter(text->!text.isBlank()).collect(java.util.stream.Collectors.joining("; "));
                var shared=entry.getKey().personalization()==null?request.printAddons():entry.getKey().personalization().sharedAddons();
                summarySetIds.add(id);
                guidedOrder.quantitySummaryModel.addElement(members.size()+" × "+request.itemName()+" set"
                    +(request.itemColor()==null||request.itemColor().isBlank()?"":" / "+request.itemColor())
                    +" / "+CustomOrderSizeSetEditor.breakdown(setSizes(id))
                    +(pricePending()?" — Price pending":" — $"+money(sum))
                    +(printSummary(shared).isBlank()?"":" | "+printSummary(shared))
                    +(individual.isBlank()?"":" | Names / text: "+individual)
                    +(request.orderInstructions()==null||request.orderInstructions().isBlank()?"":" | "+request.orderInstructions().replace("\n"," / ")));
                continue;
            }
            summarySetIds.add(null);
            OrderLineRequest r=entry.getKey().request();int quantity=entry.getValue();
            String dimensions=java.util.stream.Stream.of(r.variantName(),r.itemSize(),r.itemColor())
                    .filter(v->v!=null&&!v.isBlank()).collect(java.util.stream.Collectors.joining(" / "));
            guidedOrder.quantitySummaryModel.addElement(quickPickUnits(r,quantity)+" × "+r.itemName()
                    +(dimensions.isBlank()?"":" / "+dimensions)+(pricePending()?" — Price pending":" — $"+money(r.unitPrice().multiply(BigDecimal.valueOf(quantity))))
                    +(r.customizationDetails()==null||r.customizationDetails().isBlank()?"":" | "+r.customizationDetails())
                    +(printSummary(r.printAddons()).isBlank()?"":" | "+printSummary(r.printAddons()))
                    +(r.orderInstructions()==null||r.orderInstructions().isBlank()?"":" | "+r.orderInstructions().replace("\n"," / ")));
        }
    }
    private void updateTotal(){if(guidedOrder==null||buildingSet)return;rebuildCartDisplay();refreshQuantitySummary();BigDecimal t=total(),d=minimumDeposit();
        guidedOrder.cartContents(lines,pricePending(),t);
        guidedOrder.lineCountLabel.setText("<html><b>Items</b><br>"+lines.size()+"</html>");guidedOrder.orderTotalLabel.setText("<html><b>Order Total</b><br>"+(pricePending()?"Price pending":"$"+money(t))+"</html>");guidedOrder.minimumDepositLabel.setText("<html><b>Minimum Deposit</b><br>"+(pricePending()?"Optional deposit":"$"+money(d))+"</html>");updatePaymentPreview();if(amendment!=null)updateAmendmentBalance();}
    private static long quickPickUnits(OrderLineRequest request,int count) {
        return request.quickPick()==null ? count : (long) request.quickPick().quantity()*count;
    }
    private boolean pricePending(){return guidedOrder!=null&&guidedOrder.pricePendingBox.isSelected();}
    private BigDecimal total() {
        boolean storeExpense = storeExpenseSelected();
        CustomerOption customer = guidedOrder == null || storeExpense ? null : guidedOrder.customerInfoPanel.getSelectedCustomer();
        BigDecimal rate = customer != null && guidedOrder.customerInfoPanel.applyCustomerDiscount()
                && customer.customOrderDiscountEnabled() ? customer.customOrderDiscountPercent() : BigDecimal.ZERO;
        BigDecimal subtotal = BigDecimal.ZERO;
        for (CartLine cart : lines) {
            OrderLineRequest line = cart.request();
            BigDecimal manual = line.lineDiscountPercent() == null ? BigDecimal.ZERO : line.lineDiscountPercent();
            BigDecimal effective = rate == null ? manual : rate.max(manual);
            BigDecimal original = line.originalLineTotal() == null ? line.unitPrice() : line.originalLineTotal();
            if (storeExpense) original = CurrencyFormatter.normalize(original);
            BigDecimal discount = original.multiply(effective).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            if (storeExpense) discount = CurrencyFormatter.normalize(discount);
            subtotal = subtotal.add(CurrencyFormatter.normalize(original.subtract(discount).max(BigDecimal.ZERO)));
        }
        return CurrencyFormatter.customOrderTotal(subtotal, roundToNearestTwenty);
    }
    private void saveOrder(boolean printOrderSlip){
        if(pendingHoldId!=null||pendingResumeId!=null){JOptionPane.showMessageDialog(this,"Retry the pending hold or resume first.");return;}
        if(!orderSubmission.begin())return;
        if(orderSubmission.pending()!=null){submitOrder(printOrderSlip);return;}
        if (lines.stream().noneMatch(line -> line.request().quickPick()!=null)) {
            prepareOrderAfterQuickPickCheck(printOrderSlip);
            return;
        }
        refreshQuickPicksBeforeSave(printOrderSlip);
    }

    private void prepareOrderAfterQuickPickCheck(boolean printOrderSlip) {
        try {
            prepareOrder(printOrderSlip);
        } finally {
            if (orderSubmission.pending()==null) orderSubmission.failed();
        }
    }

    private void refreshQuickPicksBeforeSave(boolean printOrderSlip) {
        var checked=List.copyOf(lines);
        UiTaskRunner.submit(this,"custom-orders.check-quick-picks",LanApiClient::loadCustomOrderQuickPicks,options -> {
            if (!checked.equals(lines)) {
                orderSubmission.failed();
                JOptionPane.showMessageDialog(this,"The cart changed. Review the order and save again.");
                return;
            }
            var byId=new java.util.HashMap<Long,services.CustomOrderQuickPicks.Option>();
            options.forEach(option -> byId.put(option.id(),option));
            var refreshed=new ArrayList<CartLine>();
            var changes=new ArrayList<String>();
            try {
                for (CartLine line : checked) {
                    var old=line.request().quickPick();
                    var option=old==null?null:byId.get(old.id());
                    if (old==null) {
                        refreshed.add(line);
                    } else if (option==null || option.quote()==null) {
                        throw new IllegalArgumentException(old.name()+" is unavailable. Remove this line to continue."
                                +(option==null?"":" "+option.unavailable()));
                    } else if (old.version().equals(option.quote().version())) {
                        refreshed.add(line);
                    } else {
                        var latest=option.quote().withQuantity(old.quantity());
                        changes.add("Previous: "+describeQuickPick(old)+"\nUpdated: "+describeQuickPick(latest));
                        var json=GSON.toJsonTree(line.request()).getAsJsonObject();
                        refreshed.add(new CartLine(quickPickRequest(json,latest),line.pendingFiles(),quickPickItem(latest),null));
                    }
                }
            } catch (IllegalArgumentException unavailable) {
                orderSubmission.failed();
                error(unavailable);
                return;
            }
            if (changes.isEmpty()) {
                prepareOrderAfterQuickPickCheck(printOrderSlip);
                return;
            }
            var review=new JTextArea(String.join("\n\n",changes),8,65);
            review.setLineWrap(true);
            review.setWrapStyleWord(true);
            review.setEditable(false);
            int confirm=JOptionPane.showConfirmDialog(this,new Object[]{"Review changes before accepting payment.",new JScrollPane(review)},
                    "Quick Picks changed",JOptionPane.OK_CANCEL_OPTION,JOptionPane.WARNING_MESSAGE);
            if (confirm==JOptionPane.OK_OPTION) {
                lines.clear();
                lines.addAll(refreshed);
                guidedOrder.upfrontPaymentField.setText("0");
                guidedOrder.paymentReferenceField.setText("");
                guidedOrder.showLinesStep();
                updateTotal();
            }
            orderSubmission.failed();
        },failure -> {
            orderSubmission.failed();
            JOptionPane.showMessageDialog(this,message(failure),"Quick Picks",JOptionPane.ERROR_MESSAGE);
        });
    }

    private static String describeQuickPick(services.CustomOrderQuickPicks.Quote quote) {
        String parts=String.join(", ",quote.parts().stream().map(p -> p.label()+" at $"+decimalText(p.price())+" each").toList());
        String prints=String.join(", ",quote.prints().stream()
                .map(p -> p.materialName()+" / "+p.presetName()+" at $"+decimalText(p.price())).toList());
        return quote.name()+" ($"+decimalText(quote.total())+" per set) | "+parts+" | "+prints;

    }
    private List<OrderLineRequest> approvedCartRequests(){
        List<OrderLineRequest> requests=new ArrayList<>();Map<String,String> approvals=new java.util.HashMap<>(),approvedReasons=new java.util.HashMap<>();
        for(CartLine cart:lines){
            var line=cart.request();
            if(amendment!=null&&originalAmendmentLines.contains(cart)){ requests.add(line); continue; }JsonObject json=GSON.toJsonTree(line).getAsJsonObject();
            if(!pricePending()&&line.lineDiscountPercent()!=null&&line.lineDiscountPercent().signum()>0&&!can("CUSTOM_ORDER_LINE_DISCOUNT")&&!can("CUSTOM_ORDER_OVERRIDES")&&!draftApproval().accepts(line.lineDiscountApprovalToken())){
                String key="discount:"+line.lineDiscountReason(),token=approvals.get(key);
                if(token==null){var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_LINE_DISCOUNT","Custom Order Line Discount Override","Approve the resumed cart's discount: "+line.lineDiscountReason());if(approval==null)return null;token=approval.lanApprovalToken();approvals.put(key,token);approvedReasons.put(key,approval.reason());}
                json.addProperty("lineDiscountApprovalToken",token);json.addProperty("lineDiscountReason",approvedReasons.get(key));
            }
            if(!pricePending()&&(line.priceOverridePrice()!=null||(line.priceOverrideReason()!=null&&!line.priceOverrideReason().isBlank()))&&!can("CUSTOM_ORDER_PRICE_OVERRIDE")&&!can("CUSTOM_ORDER_OVERRIDES")&&!draftApproval().accepts(line.priceOverrideApprovalToken())){
                String key="price:"+line.priceOverrideReason(),token=approvals.get(key);
                if(token==null){var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_PRICE_OVERRIDE","Custom Order Price Override","Approve the resumed cart's price override: "+line.priceOverrideReason());if(approval==null)return null;token=approval.lanApprovalToken();approvals.put(key,token);approvedReasons.put(key,approval.reason());}
                json.addProperty("priceOverrideApprovalToken",token);json.addProperty("priceOverrideReason",approvedReasons.get(key));
            }
            requests.add(GSON.fromJson(json,OrderLineRequest.class));
        }return requests;
    }
    private LanApiClient.StoreExpenseAccount expenseAccount;

    private boolean storeExpenseSelected() {
        return guidedOrder != null && expenseAccount != null && guidedOrder.storeExpenseBox.isSelected();
    }

    private void loadExpenseAccount(LanApiClient.StoreExpenseAccount account) {
        expenseAccount = account;
        guidedOrder.storeExpenseBox.setVisible(account != null);
        if (account == null) guidedOrder.storeExpenseBox.setSelected(false);
        else guidedOrder.storeExpenseBox.setText("Charge to " + account.name());
        guidedOrder.setStoreExpenseSelected(storeExpenseSelected());
    }

    private BigDecimal amendmentMoney(String key) {
        return amendment.get(key).getAsBigDecimal();
    }

    private void editAmendmentDetails() {
        if (orderSubmission.unresolved()) return;
        var values = amendedDetails==null?amendment:amendedDetails;
        String previousDate = CustomOrderDetailsPanel.text(amendment,"dueDate");
        String previousNotes = CustomOrderDetailsPanel.text(amendment,"notes");
        DatePickerField dueDate = new DatePickerField();
        dueDate.setText(CustomOrderDetailsPanel.text(values,"dueDate"));
        JTextArea notes = new JTextArea(CustomOrderDetailsPanel.text(values,"notes"),5,34);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        JPanel fields = form();
        row(fields,0,"Due date (YYYY-MM-DD)",dueDate);
        row(fields,1,"Order notes",new JScrollPane(notes));
        if (JOptionPane.showConfirmDialog(this,fields,"Due Date & Notes",JOptionPane.OK_CANCEL_OPTION)
                !=JOptionPane.OK_OPTION) return;
        try {
            String date = dueDate.getText().trim();
            if (!date.isBlank()) date=LocalDate.parse(date).toString();
            String note = notes.getText();
            amendedDetails=null;
            if (!date.equals(previousDate) || !note.equals(previousNotes)) {
                amendedDetails=new JsonObject();
                amendedDetails.addProperty("dueDate",date);
                amendedDetails.addProperty("notes",note);
            }
        } catch (java.time.format.DateTimeParseException ex) {
            JOptionPane.showMessageDialog(this,"Enter a due date in YYYY-MM-DD format or leave it blank.");
        }
    }

    private BigDecimal amendedTotal() {
        if (pricePending()) return amendmentMoney("total");
        BigDecimal previous = BigDecimal.ZERO;
        for (var element : amendment.getAsJsonArray("lines")) {
            JsonObject stored = element.getAsJsonObject();
            if (amendmentScope.contains(stored.get("id").getAsLong()))
                previous=previous.add(stored.getAsJsonObject("request").get("unitPrice").getAsBigDecimal());
        }
        BigDecimal changed = BigDecimal.ZERO;
        for (CartLine cart : lines) {
            var line = cart.request();
            if (originalAmendmentLines.contains(cart)) {
                changed=changed.add(line.unitPrice());
                continue;
            }
            BigDecimal original = CurrencyFormatter.normalize(line.originalLineTotal());
            BigDecimal rate = BigDecimal.ZERO.max(amendmentMoney("discountRate"));
            if (line.lineDiscountPercent()!=null) rate=rate.max(line.lineDiscountPercent());
            BigDecimal reduction=CurrencyFormatter.normalize(original.multiply(rate).movePointLeft(2).setScale(2,RoundingMode.HALF_UP));
            changed=changed.add(original.subtract(reduction).max(BigDecimal.ZERO));
        }
        boolean round = amendment.get("roundTotal").getAsBoolean();
        return amendmentMoney("total")
                .subtract(CurrencyFormatter.customOrderTotal(amendmentMoney("subtotal"),round))
                .add(CurrencyFormatter.customOrderTotal(amendmentMoney("subtotal").subtract(previous).add(changed),round))
                .max(BigDecimal.ZERO);
    }

    private void updateAmendmentBalance() {
        if (!amendmentReady) return;
        BigDecimal total = amendedTotal();
        BigDecimal balance = amendmentMoney("balance").add(total.subtract(amendmentMoney("total")));
        guidedOrder.orderTotalLabel.setText("<html><b>Order Total</b><br>"+(pricePending()?"Price pending":CurrencyFormatter.format(total))+"</html>");
        amendmentBalance.setText(pricePending()?"Price pending":"Paid "+CurrencyFormatter.format(amendmentMoney("paid"))
                +"   Balance "+CurrencyFormatter.format(balance));
    }

    private void saveAmendment() {
        if (!amendmentReady || awaitingScan()) return;
        if (!orderSubmission.unresolved() && guidedOrder.hasUnappliedPrint()) {
            JOptionPane.showMessageDialog(this,"Apply the print instructions or clear the print fields first.");
            return;
        }
        if (!orderSubmission.begin()) return;
        if (orderSubmission.pending()!=null) {
            submitAmendment();
            return;
        }
        try {
            if (lines.isEmpty() && amendmentScope.size() == amendment.getAsJsonArray("lines").size()) {
                JOptionPane.showMessageDialog(this,"Select a replacement item before saving, or use Cancel Order.");
                return;
            }
            if (amendedDetails==null && lines.size()==amendmentScope.size() && lines.stream().allMatch(line ->
                    originalAmendmentLines.contains(line) && line.pendingFiles().isEmpty())) {
                JOptionPane.showMessageDialog(this,"Make a change before saving.");
                return;
            }
            String reason = JOptionPane.showInputDialog(this,"Reason for editing this order:");
            if (reason==null || reason.isBlank()) return;
            var requests = approvedCartRequests();
            if (requests==null) return;
            var uploads = approveOrderFiles(List.copyOf(lines));
            if (uploads==null) return;
            JsonObject body = mutation("EDIT_LINES",amendmentOrderId);
            body.addProperty("version",amendment.get("version").getAsString());
            body.addProperty("reason",reason.trim());
            if (amendedDetails!=null) body.add("details",amendedDetails.deepCopy());
            var selected = new com.google.gson.JsonArray();
            for (var element : amendment.getAsJsonArray("lines")) {
                JsonObject stored = element.getAsJsonObject();
                if (!amendmentScope.contains(stored.get("id").getAsLong())) continue;
                JsonObject selection = new JsonObject();
                selection.add("id",stored.get("id"));
                selection.add("version",stored.get("version"));
                selected.add(selection);
            }
            body.add("selected",selected);
            var items = new com.google.gson.JsonArray();
            for (int i=0;i<lines.size();i++) {
                JsonObject item = new JsonObject();
                Long id = amendmentLineIds.get(lines.get(i));
                if (id!=null) item.addProperty("id",id);
                if (!originalAmendmentLines.contains(lines.get(i))) item.add("request",GSON.toJsonTree(requests.get(i)));
                items.add(item);
            }
            body.add("lines",items);
            BigDecimal newBalance = amendmentMoney("balance").add(amendedTotal().subtract(amendmentMoney("total")));
            if (amendment.get("requiresAuthorization").getAsBoolean()
                    && newBalance.max(BigDecimal.ZERO).compareTo(amendmentMoney("balance").max(BigDecimal.ZERO))>0) {
                var authorization = ui.helpers.CustomerChargeAuthorizationDialog.capture(this,amendment.get("customerName").getAsString());
                if (authorization==null) return;
                body.add("authorization",GSON.toJsonTree(authorization));
            }
            String key = orderSubmission.key();
            amendmentCreditApproval = null;
            orderSubmission.prepare(() -> {
                JsonObject request = body.deepCopy();
                if (amendmentCreditApproval!=null) {
                    request.addProperty("creditApprovalToken",amendmentCreditApproval.lanApprovalToken());
                    request.addProperty("creditApprovalReason",amendmentCreditApproval.reason());
                }
                var result = LanApiClient.customOrderWorkflowMutation(request,key);
                List<String> failures = new ArrayList<>();
                var ids = result.getAsJsonArray("lineIds");
                for (int i=0;i<uploads.size();i++) for (var upload : uploads.get(i)) {
                    try {
                        CustomOrderMediaDialog.uploadOne(amendmentOrderId,ids.get(i).getAsLong(),"ATTACHMENT",
                                upload.path(),upload.token(),upload.reason(),null);
                    } catch (Exception ex) {
                        failures.add(upload.path().getFileName()+": "+message(ex));
                    }
                }
                return new SaveOutcome(amendment.get("number").getAsString(),failures,null);
            });
            submitAmendment();
        } catch (Exception ex) {
            error(ex);
        } finally {
            if (orderSubmission.pending()==null) orderSubmission.failed();
        }
    }

    private void submitAmendment() {
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        loadingState.loading(false,java.time.Instant.now());
        UiTaskRunner.submit(this,"custom-orders.save-amendment",orderSubmission.pending(),outcome -> {
            orderSubmission.completed();
            SessionDataCache.invalidate("custom-orders:orders");
            SessionDataCache.invalidate("custom-orders:LOOKUP:");
            SessionDataCache.invalidate("custom-orders:ALL:");
            JOptionPane.showMessageDialog(this,outcome.fileErrors().isEmpty()?"Order changes saved."
                    :"Order changes saved. Add the remaining attachments in Files & Design Approval.\n"+String.join("\n",outcome.fileErrors()));
            amendmentCompletion.accept(true);
            dispose();
        },failure -> {
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);
            if (creditApprovalRequired(failure)) {
                loadingState.ready(java.time.Instant.now());
                    amendmentCreditApproval=requestCreditApproval(failure,draftApproval());
                if (amendmentCreditApproval==null) orderSubmission.completed();
                else { orderSubmission.failed(); saveAmendment(); }
                return;
            }
            boolean rejected=orderSubmission.failed(failure);
            if (!rejected) setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
            loadingState.failed(message(failure),false,this::saveAmendment);
            JOptionPane.showMessageDialog(this,message(failure),"Edit Custom Order",JOptionPane.ERROR_MESSAGE);
        });
    }

    private List<List<FileUploadApproval>> approveOrderFiles(List<CartLine> pendingLines) throws Exception {
        List<List<FileUploadApproval>> pendingApprovals=new ArrayList<>();
        for(CartLine pendingLine:pendingLines){
            List<FileUploadApproval> approvals=new ArrayList<>();
            for(Path path:pendingLine.pendingFiles()){
                String token=null,reason=null;
                if(Files.size(path)>customOrderFileLimitBytes){
                    if(can("CUSTOM_ORDER_FILE_SIZE_OVERRIDE")){
                        reason=JOptionPane.showInputDialog(this,"Reason for uploading "+path.getFileName()+" above the company limit:");
                        if(reason==null)return null;
                    }else{
                        var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_FILE_SIZE_OVERRIDE","Custom Order File Size Override","Reason for uploading "+path.getFileName()+" above the company limit:");
                        if(approval==null)return null;
                        token=approval.lanApprovalToken();reason=approval.reason();
                    }
                    if(reason==null||reason.isBlank())throw new IllegalArgumentException("Enter a file size override reason.");
                }
                approvals.add(new FileUploadApproval(path,token,reason));
            }
            pendingApprovals.add(approvals);
        }
        return pendingApprovals;
    }

    private void prepareOrder(boolean printOrderSlip){
        if(editingLine>=0 || quickPick!=null || hasItemBatch()){JOptionPane.showMessageDialog(this,"Add or finish the current items before saving.");return;}
        try{
            if(lines.isEmpty())throw new IllegalArgumentException("Add at least one order line.");
            LanApiClient.StoreExpenseAccount expense = storeExpenseSelected() ? expenseAccount : null;
            if (expense != null && (pricePending() || websiteShirtRequestId != null)) {
                throw new IllegalArgumentException(pricePending() ? "Finalize the price before charging to the store expense account."
                        : "Select the customer account for this website shirt request.");
            }
            String customer=expense == null ? guidedOrder.customerInfoPanel.getCustomerName() : expense.name();
            if(customer.isBlank())throw new IllegalArgumentException("Enter a customer name.");
            boolean oneTimeCustomer=expense == null && guidedOrder.customerInfoPanel.isOneTimeCustomer();
            if(oneTimeCustomer && websiteShirtRequestId!=null)throw new IllegalArgumentException("Select the customer account for this website shirt request.");
            if(oneTimeCustomer && customer.length()>200)throw new IllegalArgumentException("Enter a one-time customer name of up to 200 characters.");
            String phone=expense == null ? guidedOrder.customerInfoPanel.getCustomerPhone() : "";
            if(expense == null && !oneTimeCustomer && phone.isBlank())throw new IllegalArgumentException("Enter a customer phone number.");
            if (expense == null) guidedOrder.customerInfoPanel.requireResolvedPhone();
            LocalDate due=guidedOrder.dueDateEnabledBox.isSelected()?guidedOrder.dueDateField.getSelectedDate():null;
            if(guidedOrder.dueDateEnabledBox.isSelected() && due==null)throw new IllegalArgumentException("Choose a due date or clear the due date option.");
            BigDecimal total=total(),paid=expense == null ? wholeDollar(guidedOrder.upfrontPaymentField,"upfront payment",true) : BigDecimal.ZERO;
            if(paid.signum()<0||(!pricePending()&&paid.compareTo(total)>0))throw new IllegalArgumentException("Upfront payment must be between zero and the total.");
            String method=expense == null ? selectedPaymentMethod : "STORE_EXPENSE";if(paid.signum()>0&&(method==null||method.isBlank()))throw new IllegalArgumentException("Select a payment method.");
            if ("ACCOUNT".equals(method) && customerCreditOnHold())
                throw new IllegalArgumentException("Credit is on hold. Choose a deposit payment method.");
            if("ACCOUNT".equals(method)&&pricePending())throw new IllegalArgumentException("Finalize the price before charging to account.");
            if("ACCOUNT".equals(method)&&paid.signum()>0)throw new IllegalArgumentException("Account charges use the unpaid balance. Leave upfront payment at 0.");
            if(paid.signum()>0&&requiresPaymentReference(method)&&guidedOrder.paymentReferenceField.getText().isBlank())throw new IllegalArgumentException("Enter a payment reference.");
            BigDecimal required=minimumDeposit();
            String deferReason=null,deferToken=null;
            if(pricePending()) {
                if(can("CUSTOM_ORDER_DEFER_PRICING")) {
                    deferReason=JOptionPane.showInputDialog(this,"Reason for accepting this order before its price is known:");
                    if(deferReason==null)return;
                } else {
                    var approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_DEFER_PRICING","Defer Custom Order Pricing","Reason for accepting an order before final pricing:");
                    if(approval==null)return;deferReason=approval.reason();deferToken=approval.lanApprovalToken();
                }
                if(deferReason.isBlank())throw new IllegalArgumentException("Enter a pricing deferral reason.");
                required=BigDecimal.ZERO;
            }
            String depositReason=null,depositToken=null;
            if(paid.compareTo(required)<0){
                if (customerCreditOnHold())
                    throw new IllegalArgumentException("Credit is on hold. Collect the required deposit of $" + money(required) + ".");
                if(can("CUSTOM_ORDER_DEPOSIT_OVERRIDE")||can("CUSTOM_ORDER_OVERRIDES")){
                    depositReason=guidedOrder.depositOverrideReasonField.getText().trim();if(depositReason.isBlank())depositReason=JOptionPane.showInputDialog(this,"Reason for accepting less than the required deposit:","Deposit Override",JOptionPane.QUESTION_MESSAGE);
                    if(depositReason==null)return;
                }else{
                    ManagerApprovalService.ApprovalResult approval=ManagerApprovalService.requestApproval(this,draftApproval(),"CUSTOM_ORDER_DEPOSIT_OVERRIDE","Custom Order Deposit Override","Reason for custom order deposit override:");
                    if(approval==null)return;depositReason=approval.reason();depositToken=approval.lanApprovalToken();
                }
                if(depositReason==null||depositReason.isBlank())throw new IllegalArgumentException("Enter a deposit override reason.");
            }
            CustomerOption selected=expense == null ? guidedOrder.customerInfoPanel.getSelectedCustomer() : null;
            if(selected==null && expense==null && !oneTimeCustomer && !guidedOrder.customerInfoPanel.newCustomerEmail().isBlank()){
                selected=new CustomerOption(null,customer,phone,"",guidedOrder.customerInfoPanel.newCustomerEmail(),false,false,BigDecimal.ZERO,false);
            }
            LanApiClient.ChargeAuthorization authorization=null;if(!pricePending()&&total.subtract(paid).signum()>0&&selected!=null&&selected.requireChargeAuthorization()){authorization=ui.helpers.CustomerChargeAuthorizationDialog.capture(this,selected.name());if(authorization==null)return;}
            List<OrderLineRequest>requests=approvedCartRequests();if(requests==null)return;
            List<CartLine> pendingLines=List.copyOf(lines);
            List<List<FileUploadApproval>> pendingApprovals=approveOrderFiles(pendingLines);
            if (pendingApprovals==null) return;
            var expenseAuthorization = expense == null ? null : ui.helpers.CustomerChargeAuthorizationDialog.captureExpense(
                    this, expense.name(), SessionManager.getCurrentUserDisplayName(), total);
            if (expense != null && expenseAuthorization == null) return;
            String sourceWebsiteShirtRequestId=websiteShirtRequestId;
            OrderSaveRequest request=new OrderSaveRequest(selected,customer,phone,due,total,paid,total.subtract(paid),method,guidedOrder.paymentReferenceField.getText(),paid.signum()==0?"UNPAID":paid.compareTo(total)==0?"PAID":"PARTIAL",SessionManager.getCurrentUserId(),SessionManager.getCurrentUserDisplayName(),SessionManager.getCurrentLocationId(),SessionManager.getCurrentLocationName(),SessionManager.getCurrentDeviceId(),"",required,depositReason,null,null,guidedOrder.orderNotesArea.getText(),requests,depositToken,authorization,guidedOrder.customerInfoPanel.applyCustomerDiscount(),pricePending()?"PENDING":"FINAL",deferReason,deferToken);
            String submissionKey=orderSubmission.key();
            orderCreditApproval=null;
            ManagerApprovalService.OverrideContext submittingOverride = draftOverride;
            orderSubmission.prepare(()->{
                var approval=orderCreditApproval;
                String number=LanApiClient.saveCustomOrder(request,submissionKey,oneTimeCustomer,
                        approval==null?null:approval.lanApprovalToken(),approval==null?null:approval.reason(),expense,expenseAuthorization,
                        submittingOverride.id(),submittingOverride.target());
                if (expense == null) try{EmailOutboxService.queueCustomOrderConfirmation(number,true);}catch(Exception ignored){}
                List<String> fileErrors=new ArrayList<>();
                if(pendingLines.stream().anyMatch(line->!line.pendingFiles().isEmpty()))try{
                    var orders=LanApiClient.customOrderWorkflowRead("LOOKUP",null,number).getAsJsonArray("orders");Long savedId=null;
                    for(var item:orders){JsonObject order=item.getAsJsonObject();if(number.equals(order.get("orderNumber").getAsString())){savedId=order.get("orderId").getAsLong();break;}}
                    if(savedId==null)throw new IllegalStateException("Saved order could not be found for file upload.");
                    var savedLines=LanApiClient.customOrderWorkflowRead("PRODUCTION",savedId,null).getAsJsonArray("lines");
                    if(savedLines.size()!=pendingLines.size())throw new IllegalStateException("Saved order lines did not match the selected files.");
                    for(int i=0;i<pendingLines.size();i++){long lineId=savedLines.get(i).getAsJsonObject().get("lineId").getAsLong();for(FileUploadApproval upload:pendingApprovals.get(i))try{CustomOrderMediaDialog.uploadOne(savedId,lineId,"ATTACHMENT",upload.path(),upload.token(),upload.reason(),null);}catch(Exception uploadFailure){fileErrors.add(upload.path().getFileName()+": "+uploadFailure.getMessage());}}
                }catch(Exception uploadFailure){fileErrors.add(uploadFailure.getMessage());}
                if(sourceWebsiteShirtRequestId!=null)try{
                    var found=LanApiClient.customOrderWorkflowRead("LOOKUP",null,number).getAsJsonArray("orders");Long orderId=null;for(var e:found){var o=e.getAsJsonObject();if(number.equals(o.get("orderNumber").getAsString()))orderId=o.get("orderId").getAsLong();}
                    if(orderId==null)throw new IllegalStateException("Saved order ID unavailable.");JsonObject link=new JsonObject();link.addProperty("action","QUOTE_LINK_ORDER");link.addProperty("requestId",sourceWebsiteShirtRequestId);link.addProperty("customOrderId",orderId);LanApiClient.storefrontAdmin(link,UUID.randomUUID().toString());
                }catch(Exception e){fileErrors.add("Website request link: "+e.getMessage()+". Use Company Preferences → Custom requests → Link SmartStock order.");}
                Long overrideOrder = null;
                if (submittingOverride.active()) {
                    try {
                        var orders=LanApiClient.customOrderWorkflowRead("LOOKUP",null,number).getAsJsonArray("orders");
                        for (var item : orders) {
                            var saved = item.getAsJsonObject();
                            if (number.equals(saved.get("orderNumber").getAsString())) {
                                overrideOrder = saved.get("orderId").getAsLong();
                                break;
                            }
                        }
                    } catch (Exception lookupFailure) {
                        fileErrors.add("Could not reopen the saved order with its override.");
                    }
                }
                return new SaveOutcome(number,fileErrors,overrideOrder);
            });
            submitOrder(printOrderSlip);
        }catch(Exception e){error(e);}
    }
    private void submitOrder(boolean printOrderSlip){
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this,"custom-orders.save",orderSubmission.pending(),outcome->{
                loadingState.ready(java.time.Instant.now());
                JOptionPane.showMessageDialog(this,"Custom order "+outcome.orderNumber()+" saved."+(outcome.fileErrors().isEmpty()?"":"\nSome attachments need to be added from Files & Design Approval:\n"+String.join("\n",outcome.fileErrors())));
                orderSubmission.completed();
                if (outcome.overrideOrderId() != null && draftOverride.active()) {
                    var orderWorkspace = new ui.screens.Orders();
                    orderWorkspace.continueOrderOverride(outcome.overrideOrderId(), draftOverride);
                    orderWorkspace.openQueueOrder(outcome.overrideOrderId(), outcome.orderNumber());
                    draftOverride = new ManagerApprovalService.OverrideContext("CUSTOM_ORDER");
                    WindowHelper.showPosWindow(orderWorkspace, this);
                }
                SessionDataCache.invalidate("custom-orders:");clearOrder();loadOrders();
                if(printOrderSlip || alwaysPrintOrderSlip)promptAndPrintSlip(outcome.orderNumber());
            },failure->{
                if (creditApprovalRequired(failure)) {
                    loadingState.ready(java.time.Instant.now());
                    orderCreditApproval=requestCreditApproval(failure,draftApproval());
                    if (orderCreditApproval==null) orderSubmission.completed();
                    else {
                        orderSubmission.failed();
                        saveOrder(printOrderSlip);
                    }
                    return;
                }
                if (orderSubmission.failed(failure)) {
                    Throwable cause = failure;
                    while (cause.getCause()!=null) cause=cause.getCause();
                    if (cause instanceof LanApiClient.LanApiException api && "CUSTOMER_PHONE_IN_USE".equals(api.code())) {
                        loadingState.ready(java.time.Instant.now());
                        guidedOrder.showCustomerConflict();
                        return;
                    }
                    loadingState.failed(failure.getMessage(),false,()->saveOrder(printOrderSlip));
                    return;
                }
                loadingState.failed("Order save could not be confirmed. Retry checks the original order: "+failure.getMessage(),false,()->saveOrder(printOrderSlip));});
    }
    private CustomOrderHoldTransfer.Prepared pendingHold;
    private String pendingHoldId,pendingResumeId,pendingResumeKey;
    private CustomOrderHoldTransfer.Restored pendingResume;
    private final Map<Component,Boolean> holdEnabled=new java.util.IdentityHashMap<>();
    private void lockHeldDraft(Component component){
        holdEnabled.putIfAbsent(component,component.isEnabled());
        if(component instanceof JButton button&&"Hold Cart".equals(button.getText()))return;
        component.setEnabled(false);if(component instanceof Container container)for(Component child:container.getComponents())lockHeldDraft(child);
    }
    private void unlockHeldDraft(){holdEnabled.forEach(Component::setEnabled);holdEnabled.clear();setDefaultCloseOperation(DISPOSE_ON_CLOSE);}
    private <T> void holdTask(String text,java.util.concurrent.Callable<T> work,Consumer<T> success){
        JDialog dialog=new JDialog(this,text,true);dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JProgressBar progress=new JProgressBar();progress.setIndeterminate(true);JPanel panel=new JPanel(new BorderLayout(12,12));panel.setBorder(new EmptyBorder(20,20,20,20));panel.add(new JLabel(text),BorderLayout.NORTH);panel.add(progress);dialog.add(panel);dialog.pack();dialog.setLocationRelativeTo(this);
        new SwingWorker<T,Void>(){
            protected T doInBackground()throws Exception{return work.call();}
            protected void done(){dialog.dispose();try{success.accept(get());}catch(Exception e){Throwable cause=e instanceof java.util.concurrent.ExecutionException?e.getCause():e;if(cause instanceof LanApiClient.LanApiException api&&"CUSTOM_HOLD_UNAVAILABLE".equals(api.code())&&pendingResumeId!=null){pendingResume=null;pendingResumeId=null;pendingResumeKey=null;unlockHeldDraft();JOptionPane.showMessageDialog(CustomOrders.this,"This held cart has already been resumed on another register.");return;}JOptionPane.showMessageDialog(CustomOrders.this,message(cause)+"\nYour cart has been kept. Retry the same action to confirm it.","Custom Order Hold",JOptionPane.ERROR_MESSAGE);}}
        }.execute();dialog.setVisible(true);
    }
    private void holdCart(){
        if(awaitingScan())return;
        if(guidedOrder.hasUnappliedPrint()){
            JOptionPane.showMessageDialog(this,"Apply or clear the current print instructions before holding this order.");
            return;
        }
        if (storeExpenseSelected()) {
            JOptionPane.showMessageDialog(this,"Clear the store expense selection before holding the cart, then select it after resuming.");
            return;
        }
        if(orderSubmission.unresolved()){JOptionPane.showMessageDialog(this,"Confirm the pending order by retrying Save first.");return;}
        if(pendingResumeId!=null){JOptionPane.showMessageDialog(this,"Retry Resume Held Cart to confirm the pending resume first.");return;}
        if(pendingHoldId!=null){int choice=JOptionPane.showOptionDialog(this,"The previous hold has not been confirmed.","Pending Hold",JOptionPane.DEFAULT_OPTION,JOptionPane.QUESTION_MESSAGE,null,new String[]{"Retry Hold","Cancel Pending Hold","Keep Cart Open"},"Retry Hold");if(choice==1){holdTask("Checking pending hold…",()->CustomOrderHoldTransfer.call("ABANDON",pendingHoldId),result->{if("HELD".equals(result.get("status").getAsString())){heldSuccessfully();}else if("RESUMED".equals(result.get("status").getAsString())){pendingHold=null;pendingHoldId=null;unlockHeldDraft();clearOrder();JOptionPane.showMessageDialog(this,"This cart was already resumed on another register.");}else{pendingHold=null;pendingHoldId=null;unlockHeldDraft();}});return;}if(choice!=0)return;holdTask("Confirming held cart…",()->{if(pendingHold==null)throw new IllegalStateException("Retry could not prepare the draft.");CustomOrderHoldTransfer.hold(pendingHold);return true;},ignored->heldSuccessfully());return;}
        if(lines.isEmpty()){JOptionPane.showMessageDialog(this,"Add at least one item before holding the cart.");return;}
        if(hasItemBatch()||!guidedOrder.sizeSetEditor.selections().isEmpty()||editingLine>=0||customerItem!=null||inventoryProductId!=null||quickPick!=null||!draftFiles.isEmpty()||guidedOrder.printAddonModel.getRowCount()>0||!guidedOrder.lineNotesArea.getText().isBlank()||!guidedOrder.widthField.getText().isBlank()||!guidedOrder.lengthField.getText().isBlank()){
            JOptionPane.showMessageDialog(this,"Add or save the item you are working on before holding the cart.");return;
        }
        String name=JOptionPane.showInputDialog(this,"Name for this held cart:",guidedOrder.customerInfoPanel.getCustomerName().isBlank()?"Custom order":guidedOrder.customerInfoPanel.getCustomerName());if(name==null)return;name=name.trim();if(name.isBlank()||name.length()>200){JOptionPane.showMessageDialog(this,"Enter a hold name of up to 200 characters.");return;}
        Map<Path,String> ids=new java.util.LinkedHashMap<>();Map<String,Path> files=new java.util.LinkedHashMap<>();List<CustomOrderHeldDraft.Line> saved=new ArrayList<>();
        for(var line:lines){List<String> attached=new ArrayList<>();for(Path path:line.pendingFiles()){String id=ids.computeIfAbsent(path.toAbsolutePath().normalize(),p->UUID.randomUUID().toString());files.put(id,path);attached.add(id);}saved.add(new CustomOrderHeldDraft.Line(line.request(),line.item(),line.variant(),attached,line.setId(),line.personalization(),line.identity()));}
        var draft=new CustomOrderHeldDraft(guidedOrder.customerInfoPanel.draft(),pricePending(),guidedOrder.dueDateEnabledBox.isSelected(),guidedOrder.dueDateField.getText(),guidedOrder.orderNotesArea.getText(),selectedPaymentMethod,guidedOrder.paymentReferenceField.getText(),guidedOrder.upfrontPaymentField.getText(),guidedOrder.depositOverrideReasonField.getText(),saved,List.of());
        String holdName=name,id=UUID.randomUUID().toString();
        holdTask("Saving held cart and files…",()->{
            var prepared=CustomOrderHoldTransfer.prepare(id,holdName,draft,files);
            pendingHold=prepared;pendingHoldId=id;CustomOrderHoldTransfer.hold(prepared);return true;
        },ignored->heldSuccessfully());
        if(pendingHoldId!=null){lockHeldDraft(guidedOrder);setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);JOptionPane.showMessageDialog(this,"Hold could not be confirmed. Click Hold Cart again to retry safely before changing or closing this cart.");}
    }
    private void heldSuccessfully(){pendingHold=null;pendingHoldId=null;unlockHeldDraft();clearOrder();JOptionPane.showMessageDialog(this,"Cart held. It can be resumed on any register in this store.");}
    private void resumeHeldCart(){
        if(awaitingScan())return;
        if(pendingHoldId!=null){JOptionPane.showMessageDialog(this,"Retry Hold Cart to confirm the pending hold first.");return;}
        if(orderSubmission.unresolved()||!lines.isEmpty()||editingLine>=0||hasItemBatch()||!draftFiles.isEmpty()){
            JOptionPane.showMessageDialog(this,"Hold or clear the current cart before resuming another one.");return;
        }
        if(pendingResumeId!=null){claimHeldCart();return;}
        holdTask("Loading held carts…",()->CustomOrderHoldTransfer.call("LIST",null).getAsJsonArray("holds"),holds->{
            if(holds.isEmpty()){JOptionPane.showMessageDialog(this,"There are no held custom-order carts in this store.");return;}
            String[] labels=new String[holds.size()];for(int i=0;i<labels.length;i++){var row=holds.get(i).getAsJsonObject();labels[i]=row.get("name").getAsString()+" — "+row.get("items").getAsInt()+" items — "+row.get("createdAt").getAsString();}
            JComboBox<String> selector=new JComboBox<>(labels);if(JOptionPane.showConfirmDialog(this,selector,"Resume Held Custom Cart",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            String id=holds.get(selector.getSelectedIndex()).getAsJsonObject().get("id").getAsString();
            holdTask("Restoring held cart and files…",()->CustomOrderHoldTransfer.download(id),restored->{
                // Validate and construct all rows before claiming the hold.
                for(var line:restored.draft().lines())cartRow(new CartLine(line.request(),line.files().stream().map(restored.files()::get).toList(),line.item(),line.variant(),line.setId(),line.personalization()));
                pendingResume=restored;pendingResumeId=id;pendingResumeKey=UUID.randomUUID().toString();claimHeldCart();
            });
        });
    }
    private void claimHeldCart(){
        holdTask("Claiming held cart…",()->LanApiClient.customOrderHold(CustomOrderHoldTransfer.request("RESUME",pendingResumeId),pendingResumeKey),result->{
            unlockHeldDraft();restoreHeldDraft(pendingResume);pendingResume=null;pendingResumeId=null;pendingResumeKey=null;
        });
        if(pendingResumeId!=null){lockHeldDraft(guidedOrder);for(var entry:holdEnabled.entrySet())if(entry.getKey() instanceof JButton button&&"Resume Held Cart".equals(button.getText()))button.setEnabled(true);setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);}
    }
    private void restoreHeldDraft(CustomOrderHoldTransfer.Restored restored){
        var draft=restored.draft();guidedOrder.pricePendingBox.setSelected(draft.pricePending());guidedOrder.customerInfoPanel.restoreDraft(draft.customer());refreshAccess(true);guidedOrder.dueDateEnabledBox.setSelected(draft.dueEnabled());guidedOrder.dueDateField.setText(draft.dueDate());guidedOrder.dueDateField.setEnabled(draft.dueEnabled());guidedOrder.orderNotesArea.setText(draft.notes());guidedOrder.upfrontPaymentField.setText(draft.deposit());guidedOrder.depositOverrideReasonField.setText(draft.depositOverrideReason());selectedPaymentMethod=draft.paymentMethod();guidedOrder.paymentMethodGroup.clearSelection();
        if(selectedPaymentMethod!=null)switch(selectedPaymentMethod){case "CASH"->guidedOrder.cashPaymentButton.setSelected(true);case "CARD"->guidedOrder.cardPaymentButton.setSelected(true);case "CHEQUE"->guidedOrder.chequePaymentButton.setSelected(true);case "MMG"->guidedOrder.mmgPaymentButton.setSelected(true);case "ACCOUNT"->guidedOrder.accountPaymentButton.setSelected(true);default->{}}
        if(requiresPaymentReference(selectedPaymentMethod))guidedOrder.paymentReferenceField.setText(draft.paymentReference());
        lines.clear();guidedOrder.orderLineModel.setRowCount(0);for(var line:draft.lines()){CartLine cart=new CartLine(line.request(),new ArrayList<>(line.files().stream().map(restored.files()::get).toList()),line.item(),line.variant(),line.setId(),line.personalization(),line.identity()!=null?line.identity():OrderPieces.Identity.create(line.request(),line.personalization()));lines.add(cart);guidedOrder.orderLineModel.addRow(cartRow(cart));}clearLine();updateTotal();guidedOrder.showLinesStep();
    }
    private List<CustomOrderSizeSetEditor.SizeQuantity> setSizes(String id){
        Map<VariantOption,Integer> quantities=new java.util.LinkedHashMap<>();
        for(CartLine line:lines)if(id.equals(line.setId()))quantities.merge(line.variant(),1,Integer::sum);
        return quantities.entrySet().stream().map(e->new CustomOrderSizeSetEditor.SizeQuantity(e.getKey(),e.getValue())).toList();
    }
    private void rebuildCartDisplay(){
        if(cartSorter==null||buildingSet)return;
        cartSorter.setRowFilter(null);guidedOrder.orderLineModel.setRowCount(0);
        Map<String,Integer> numbers=new java.util.HashMap<>();
        for(int index=0;index<lines.size();index++){
            CartLine line=lines.get(index);Object[] row=cartRow(line);String id=line.setId();
            row[34]=line.request().quickPick()!=null?line.request().quickPick().quantity():numbers.merge((id==null?"line:"+index:id)+":"+line.request().customVariantId(),1,Integer::sum);
            guidedOrder.orderLineModel.addRow(row);
        }
    }
    private Object[] cartRow(CartLine line){
        var r=line.request();return new Object[]{r.customItemId(),r.customVariantId(),r.itemName(),r.variantName()==null?"":r.variantName(),r.pricingType(),pricePending()?"Price pending":money(r.unitPrice()),r.customizationDetails(),r.orderInstructions(),r.widthValue(),r.lengthValue(),r.dimensionUnit(),r.areaValue(),r.areaUnit(),r.areaPrice(),null,"",null,"",money(r.printCharge()),money(r.baseItemPrice()),r.printLineCount(),printSummary(r.printAddons()),"",money(r.originalLineTotal()),decimalText(r.lineDiscountPercent()),money(r.lineDiscountAmount()),r.lineDiscountReason(),"0",r.originalBasePrice(),r.priceOverridePrice(),r.priceOverrideReason(),line.pendingFiles().size(),r.itemSize(),r.itemColor(),1};
    }
    private void clearOrder(){if(pendingHoldId!=null||pendingResumeId!=null){JOptionPane.showMessageDialog(this,"Retry the pending hold or resume first.");return;}if(orderSubmission.unresolved()){JOptionPane.showMessageDialog(this,"Confirm the pending order by retrying Save before clearing it.");return;}draftOverride.endInBackground();draftOverride=new ManagerApprovalService.OverrideContext("CUSTOM_ORDER");websiteShirtRequestId=null;guidedOrder.storeExpenseBox.setSelected(false);guidedOrder.setStoreExpenseSelected(false);lines.clear();guidedOrder.pricePendingBox.setSelected(false);guidedOrder.orderLineModel.setRowCount(0);guidedOrder.customerInfoPanel.clear();guidedOrder.dueDateEnabledBox.setSelected(false);guidedOrder.dueDateField.setText("");guidedOrder.dueDateField.setEnabled(false);guidedOrder.orderNotesArea.setText("");guidedOrder.upfrontPaymentField.setText("0");guidedOrder.paymentReferenceField.setText("");guidedOrder.depositOverrideReasonField.setText("");selectedPaymentMethod=null;guidedOrder.paymentMethodGroup.clearSelection();guidedOrder.showLinesStep();clearLine();updateTotal();}

    private boolean validateStep(int step){
        if(step==0&&awaitingScan())return false;
        if(step==0 && guidedOrder.hasUnappliedPrint()){
            JOptionPane.showMessageDialog(this,"Apply the print instructions or clear the print fields first.");
            return false;
        }
        if(step==0&&!pricePending()&&lines.stream().anyMatch(l->l.request().customerItem()!=null&&OrderPieces.addons(l.request()).isEmpty())){
            JOptionPane.showMessageDialog(this,"Add printing to each customer-supplied piece before continuing.");
            return false;
        }
        if (hasItemBatch()) {
            JOptionPane.showMessageDialog(this, "Add or cancel the current items before continuing.");
            return false;
        }
        if(editingLine>=0){JOptionPane.showMessageDialog(this,"Update the edited line or cancel editing before continuing.");return false;}
        if(step==0&&lines.isEmpty()){JOptionPane.showMessageDialog(this,"Add at least one custom order line before review.");return false;}
        return true;
    }

    private void refreshStep(int step) {
        updateTotal();
        if (step!=1 && step!=2) return;
        guidedOrder.reviewLineCountLabel.setText("Order review · "+lines.stream().mapToInt(OrderPieces::quantity).sum()+" pieces");
        guidedOrder.reviewOrderTotalLabel.setText(pricePending()?"Order Total: Price pending":"Order Total: $"+money(total()));
        guidedOrder.reviewMinimumDepositLabel.setText(pricePending()?"Optional deposit":"Minimum Deposit Required: $"+money(minimumDeposit()));
        guidedOrder.reviewLineModel.clear();
        var positions=OrderPieces.reviewPositions(lines);
        for (var group:cartQuantityGroups().entrySet()) {
            CartLine line=group.getKey();
            int quantity=group.getValue();
            OrderLineRequest r=line.request();
            String addOns=printSummary(r.printAddons());
            var parts=new java.util.LinkedHashSet<String>();
            for(String part:new String[]{r.itemName(),r.variantName(),r.itemSize(),r.itemColor()})
                if(part!=null&&!part.isBlank())parts.add(part);
            String item=String.join(" / ",parts)+" × "+quickPickUnits(r,quantity);
            String amount=pricePending()?"Pending":String.format(java.util.Locale.US,"G$%,.0f",r.unitPrice().multiply(BigDecimal.valueOf(quantity)));
            String text=OrderPieces.variation(line).product().source();
            if(positions.containsKey(line))text+=" · "+positions.get(line);
            if(!pricePending() && r.baseItemPrice()!=null)
                text+=String.format(java.util.Locale.US," · G$%,.0f base",r.baseItemPrice());
            if(r.customizationDetails()!=null&&!r.customizationDetails().isBlank())text+="\n"+r.customizationDetails();
            text+=addOns.isBlank()?"\nNo print":"\nPrint add-ons: "+addOns;
            if(r.orderInstructions()!=null&&!r.orderInstructions().isBlank())text+="\n"+r.orderInstructions();
            guidedOrder.reviewLineModel.addElement(new CustomOrdersNewOrderTabPanel.ReviewRow(item,amount,text));
        }
    }
    private boolean customerCreditOnHold() {
        var customer = guidedOrder.customerInfoPanel.getSelectedCustomer();
        return customer != null && customer.creditOnHold();
    }

    private boolean customerDepositExempt() {
        var customer = guidedOrder.customerInfoPanel.getSelectedCustomer();
        return customer != null && customer.customerId() != null
                && customer.customOrderDepositExempt() && !customer.creditOnHold();
    }

    private BigDecimal minimumDeposit() {
        if (storeExpenseSelected() || pricePending() || customerDepositExempt()
                || ("ACCOUNT".equals(selectedPaymentMethod) && !customerCreditOnHold())) return BigDecimal.ZERO;
        return CurrencyFormatter.normalize(total().multiply(minimumDepositPercent)
                .divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
    }
    private void updatePaymentPreview(){if(guidedOrder==null)return;
        guidedOrder.paymentTotalLabel.setText(pricePending()?"Price pending":"Order total   G$"+money(total()));
        if (storeExpenseSelected()) {
            guidedOrder.customerSummaryLabel.setText(expenseAccount.name());
            guidedOrder.paymentMinimumDepositLabel.setText("No deposit required");
            guidedOrder.depositOverrideNoticeLabel.setText(pricePending() ? "Finalize pricing before charging the store expense." : "A signature is required when saving.");
            guidedOrder.balanceDueLabel.setText(pricePending() ? "Expense value pending" : "Expense value: $" + money(total()));
            return;
        }
        boolean creditOnHold = customerCreditOnHold();
        boolean canChargeAccount = !guidedOrder.customerInfoPanel.isOneTimeCustomer() && !creditOnHold && !pricePending();
        guidedOrder.accountPaymentButton.setEnabled(canChargeAccount);
        if (!canChargeAccount && "ACCOUNT".equals(selectedPaymentMethod)) {
            guidedOrder.paymentMethodGroup.clearSelection();
            selectedPaymentMethod = null;
        }
        BigDecimal paid;
        try {
            String entered = guidedOrder.upfrontPaymentField.getText().trim();
            paid = entered.isEmpty() ? BigDecimal.ZERO : new BigDecimal(entered);
        } catch (NumberFormatException e) {
            paid = BigDecimal.ZERO;
        }
        BigDecimal required = minimumDeposit();
        guidedOrder.paymentMinimumDepositLabel.setText(pricePending()
                ? creditOnHold ? "Deposit required when the price is finalized" : "Optional deposit — final price is pending"
                : customerDepositExempt() ? "No deposit required — customer account setting"
                : "Minimum Deposit Required: $" + money(required));
        guidedOrder.balanceDueLabel.setText(pricePending() ? "Balance Due: Price pending"
                : "Balance Due: $" + money(total().subtract(paid).max(BigDecimal.ZERO)));
        guidedOrder.depositOverrideNoticeLabel.setText(creditOnHold ? "Credit is on hold."
                : paid.compareTo(required) < 0 ? "A deposit override and reason are required." : " ");
        boolean ref = requiresPaymentReference(selectedPaymentMethod);
        guidedOrder.paymentOptions(ref, paid.compareTo(required)<0 && !creditOnHold,
                !"ACCOUNT".equals(selectedPaymentMethod), !pricePending());
        guidedOrder.paymentReferenceField.setEnabled(ref);
        if (!ref) guidedOrder.paymentReferenceField.setText("");
    }
    static boolean requiresPaymentReference(String paymentMethod){return "CARD".equals(paymentMethod)||"CHEQUE".equals(paymentMethod)||"MMG".equals(paymentMethod);}
    private void updateAreaPreview(){if(guidedOrder==null)return;CustomItemOption item=(CustomItemOption)guidedOrder.orderItemBox.getSelectedItem();if(item==null||!"AREA".equals(item.pricingType())){guidedOrder.areaCalculationLabel.setText(" ");return;}try{BigDecimal w=nullable(guidedOrder.widthField),l=nullable(guidedOrder.lengthField),rate=decimal(guidedOrder.linePriceField,"line price",false);if(w==null||l==null||rate==null){guidedOrder.areaCalculationLabel.setText("Enter width and length to calculate area.");return;}BigDecimal area=billableArea(w,l,item.maxWidth(),item.dimensionUnit(),item.areaPriceUnit());guidedOrder.areaCalculationLabel.setText("Charged: "+decimalText(billingWidth(w,item.maxWidth()))+" x "+decimalText(l)+" "+item.dimensionUnit()+" = "+area.stripTrailingZeros().toPlainString()+" "+item.areaPriceUnit()+" = $"+money(area.multiply(rate)));}catch(Exception e){guidedOrder.areaCalculationLabel.setText("Enter valid dimensions.");}}
    private String printSummary(List<PrintAddonRequest>a){if(a==null)return "";StringBuilder s=new StringBuilder();for(PrintAddonRequest x:a){if(s.length()>0)s.append("; ");s.append(x.materialName()).append(" / ").append(x.printSizeName()).append(x.printDescription()==null||x.printDescription().isBlank()?"":" / "+x.printDescription()).append(pricePending()?" · Price pending":" $"+money(x.printCharge()));}return s.toString();}
    private void updatePrintAddonSummary(){if(guidedOrder==null)return;List<PrintAddonRequest>addOns=printAddons();String summary=printSummary(addOns);guidedOrder.printAddonSummaryLabel.setText(addOns.isEmpty()?"No print add-ons added.":"Print add-ons ("+addOns.size()+"): "+summary);guidedOrder.printAddonSummaryLabel.setToolTipText(addOns.isEmpty()?null:summary);updateItemBatchSummary();}
    private static Long longValue(Object v){if(v==null||String.valueOf(v).isBlank()||"null".equals(String.valueOf(v)))return null;return Long.valueOf(String.valueOf(v));}
    private static void selectItem(JComboBox<CustomItemOption>b,Long id){for(int i=0;i<b.getItemCount();i++)if(java.util.Objects.equals(id,b.getItemAt(i).customItemId())){b.setSelectedIndex(i);return;}}
    private static void selectVariant(JComboBox<VariantOption>b,Long id){for(int i=0;i<b.getItemCount();i++)if(java.util.Objects.equals(id,b.getItemAt(i).variantId())){b.setSelectedIndex(i);return;}}

    private static Catalog fetchCatalog() throws Exception {
var snapshot=UiTaskRunner.supplyAsync(CustomOrderDataService::loadCatalogSnapshot);var settings=UiTaskRunner.supplyAsync(CompanyCustomizationManager::loadCustomOrderSettings);var slip=UiTaskRunner.supplyAsync(CompanyCustomizationManager::loadCustomOrderSlipSettings);var catalog=snapshot.join();var orderSettings=settings.join();BigDecimal deposit=orderSettings.minimumDepositPercent();var slipSettings=slip.join();return new Catalog(catalog.items(),catalog.materials(),catalog.placements(),catalog.initialCustomers(),catalog.expenseAccount(),deposit==null?BigDecimal.ZERO:deposit,orderSettings.fileLimitBytes(),orderSettings.roundToNearestTwenty(),slipSettings.enabled()&&slipSettings.autoPrint());
    }

    /** Background login warmup; historical order requests are deliberately excluded. */
    public static void warmAfterLogin() {
        long generation=SessionDataCache.generation();
        if(can("CREATE_CUSTOM_ORDER")) warmValue(generation,"custom-orders:catalog",CustomOrders::fetchCatalog);
        if(can("CUSTOM_ORDER_LOOKUP")||can("MANAGE_CUSTOM_ORDERS")||can("CREATE_CUSTOM_ORDER")||can("CUSTOM_ORDER_OVERRIDES")) {
            warmValue(generation,"custom-orders:LOOKUP:",()->new LookupSnapshot(readWorkflow("LOOKUP","")));
            warmValue(generation,"custom-orders:orders",()->new OrderSnapshot(readWorkflow("CURRENT_MINE","")));
        }
    }
    private static <T> void warmValue(long generation,String key,java.util.concurrent.Callable<T> load) {
        UiTaskRunner.supplyAsync(()->{
            if(generation!=SessionDataCache.generation())return null;
            T value=load.call();
            SessionDataCache.putIfGeneration(generation,key,value);
            return value;
        }).exceptionally(failure->null);
    }
    private static List<LanCustomOrderWorkflowService.OrderRow> readWorkflow(String action,String search)throws Exception {
        return GSON.fromJson(LanApiClient.customOrderWorkflowRead(action,null,search).get("orders"),
                new TypeToken<List<LanCustomOrderWorkflowService.OrderRow>>(){}.getType());
    }
    private void loadOrders(){CachedUiLoader.load(this,"custom-orders:orders",OrderSnapshot.class,SessionDataCache.SCREEN_TTL,loadingState,()->new OrderSnapshot(workflow("CURRENT_MINE","")),snapshot->{renderOrders(myModel,snapshot.mine(),false);if(lookup!=null)lookup.load(handler());if(allOrders!=null&&tabsShowingAllOrders())allOrders.load(handler());});}
    private List<LanCustomOrderWorkflowService.OrderRow>workflow(String action,String search)throws Exception{return GSON.fromJson(LanApiClient.customOrderWorkflowRead(action,null,search).get("orders"),new TypeToken<List<LanCustomOrderWorkflowService.OrderRow>>(){}.getType());}
    private void renderOrders(DefaultTableModel m,List<LanCustomOrderWorkflowService.OrderRow>rows,boolean all){m.setRowCount(0);for(var x:rows)m.addRow(m.findColumn("Production")>=0?CustomOrderListColumns.workspaceValues(x):CustomOrderListColumns.values(x,all));}
    private void loadLookupOrdersAsync(DefaultTableModel model,String search) {
        String query=search==null?"":search.trim();
        CustomOrdersLookupTabPanel target=allOrders!=null&&model==allOrders.model?allOrders:lookup;
        boolean all=target==allOrders;
        String action="ALL";
        CachedUiLoader.load(this,"custom-orders."+action,"custom-orders:"+action+":"+query,
                LookupSnapshot.class,SessionDataCache.SCREEN_TTL,loadingState,
                ()->new LookupSnapshot(workflow(action,query)),snapshot->{
            if(!query.equals(target.searchField.getText().trim()))return;
            Long selectedId=target==lookup&&requestedLookupOrder!=null?requestedLookupOrder:selected(target.table,model);
            renderOrders(model,snapshot.rows(),false);
            target.orderList.refreshModel();
            if(selectedId!=null)for(int row=0;row<model.getRowCount();row++)
                if(selectedId.toString().equals(String.valueOf(model.getValueAt(row,0)))){
                    int view=target.table.convertRowIndexToView(row);
                    if(view>=0)target.table.setRowSelectionInterval(view,view);
                    if(target==lookup)requestedLookupOrder=null;
                    break;
                }
            if(selectedId==null&&target.table.getRowCount()>0)target.table.setRowSelectionInterval(0,0);
        });
    }
    private void loadDetails(Long id, JTextArea area) {
        area.setText("Loading order details...");
        UiTaskRunner.submit(this, "custom-orders.details", () ->
                        LanApiClient.customOrderWorkflowRead("DETAILS", id, null)
                                .get("details").getAsString(),
                details -> {
                    area.setText(details);
                    area.setCaretPosition(0);
                }, failure -> area.setText("Unable to load order details. Select the order to retry."));
    }
    private void promptAndPrintSlip(String orderNumber) {
        JSpinner receipts = new JSpinner(new SpinnerNumberModel(2, 0, 100, 1));
        JSpinner labels = new JSpinner(new SpinnerNumberModel(1, 0, CustomOrderLabelPrinter.MAX_LABEL_COUNT, 1));
        JPanel panel = form();
        row(panel, 0, "Receipts to print:", receipts);
        row(panel, 1, "Labels to print:", labels);
        row(panel, 2, "Use 0 to skip either type.", new JLabel(""));
        while (JOptionPane.showConfirmDialog(this, panel, "Print Custom Order", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                receipts.commitEdit();
                labels.commitEdit();
                int receiptCount = (Integer) receipts.getValue();
                int labelCount = (Integer) labels.getValue();
                if (receiptCount > 0 || labelCount > 0) printSlipAndLabelsAsync(orderNumber, receiptCount, labelCount);
                return;
            } catch (java.text.ParseException ex) {
                JOptionPane.showMessageDialog(this, "Enter whole numbers from 0 to 100.", "Print Custom Order", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void printSlipAndLabelsAsync(String orderNumber, int receiptCount, int count) {
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this, "custom-orders.print-slip", () -> {
            CustomOrderSlipData data = CustomOrderSlipBuilder.buildFromOrderNumber(orderNumber);
            int printed = 0;
            try {
                for (; printed < receiptCount; printed++) CustomOrderSlipPrinter.print(data);
            } catch (Exception ex) {
                return new OrderPrintResult(data, ex, null, printed);
            }
            if (count == 0) return new OrderPrintResult(data, null, null, printed);
            try {
                CustomOrderLabelPrinter.print(data, count);
                return new OrderPrintResult(data, null, null, printed);
            } catch (Exception ex) {
                return new OrderPrintResult(data, null, ex, printed);
            }
        }, result -> {
            if (result.slipFailure() != null) {
                loadingState.failed("Order " + orderNumber + " was saved, but its slip did not print: " + message(result.slipFailure()), false,
                        () -> printSlipAndLabelsAsync(orderNumber, receiptCount - result.slipsPrinted(), count));
            } else if (result.labelFailure() != null) {
                loadingState.failed("The order slip printed, but the order label did not: " + message(result.labelFailure()), false,
                        () -> printLabelsAsync(orderNumber, count));
            } else {
                loadingState.ready(java.time.Instant.now());
                if (count == 0) {
                    JOptionPane.showMessageDialog(this, receiptCount + " receipt copies sent to the printer. Order labels were skipped.");
                } else {
                    JOptionPane.showMessageDialog(this, receiptCount + " receipt copies and " + count + " label" + (count == 1 ? "" : "s") + " sent to the printers.");
                }
            }
        }, failure -> loadingState.failed("Unable to load order " + orderNumber + " for printing: " + message(failure), false,
                () -> printSlipAndLabelsAsync(orderNumber, receiptCount, count)));
    }

    private void promptAndPrintLabels(String orderNumber) {
        Integer count = CustomOrderLabelPrinter.promptLabelCount(this);
        if (count != null) printLabelsAsync(orderNumber, count);
    }

    private void printLabelsAsync(String orderNumber, int count) {
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this, "custom-orders.print-labels", () -> {
            CustomOrderSlipData data = CustomOrderSlipBuilder.buildFromOrderNumber(orderNumber);
            CustomOrderLabelPrinter.print(data, count);
            return data;
        }, ignored -> {
            loadingState.ready(java.time.Instant.now());
            JOptionPane.showMessageDialog(this, count + " order label" + (count == 1 ? "" : "s") + " sent to the label printer.");
        }, failure -> loadingState.failed("Order labels did not print: " + message(failure), false,
                () -> printLabelsAsync(orderNumber, count)));
    }
    private CustomOrdersLookupTabPanel.Handler handler() {
        return new CustomOrdersLookupTabPanel.Handler() {
            public boolean canCreateOrders(){return can("CREATE_CUSTOM_ORDER");}
            public void newOrder(){CustomOrders form=new CustomOrders();form.addWindowListener(new java.awt.event.WindowAdapter(){@Override public void windowClosed(java.awt.event.WindowEvent e){loadOrders();}});form.setVisible(true);}
            public boolean canAssignOrders(){return can("MANAGE_CUSTOM_ORDERS")||can("CUSTOM_ORDER_OVERRIDES");}
            public void setMissingDueDate(long orderId,LocalDate date,Consumer<Boolean> completion){
                JsonObject body=mutation("SET_DUE_DATE",orderId);body.addProperty("dueDate",date.toString());
                executeAsync(body,"Due date saved.",completion);
            }
            public void loadAssignmentEmployees(Consumer<List<services.CustomOrderDataService.EmployeeOption>> completion){
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.assignment-options",LanApiClient::loadCustomOrderEmployees,completion,failure->{completion.accept(null);error(new Exception(failure));});
            }
            public void assignOrder(long id,Integer employeeId,String state,Consumer<Boolean> completion){
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.assign",()->{LanApiClient.assignCustomOrder(id,employeeId,state,UUID.randomUUID().toString());return true;},completion,failure->{completion.accept(false);error(new Exception(failure));});
            }
            public void changeAssignment(Long id){
                if(id==null)return;
                JsonObject details=lookup==null?null:lookup.workspace.selected();
                if(details==null)return;
                final String state=CustomOrderDetailsPanel.text(details.getAsJsonObject("summary"),"status");
                final String assigned=CustomOrderDetailsPanel.text(details.getAsJsonObject("summary"),"assigned_to_name");
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.assignment-options",LanApiClient::loadCustomOrderEmployees,employees->{
                    if(!id.equals(selected(lookup.table,lookup.model)))return;
                    JComboBox<services.CustomOrderDataService.EmployeeOption> employee=new JComboBox<>();employee.addItem(new services.CustomOrderDataService.EmployeeOption(null,"Unassigned"));for(var option:employees)employee.addItem(option);
                    for(int i=0;i<employee.getItemCount();i++)if(employee.getItemAt(i).name().equals(assigned)){employee.setSelectedIndex(i);break;}
                    if(JOptionPane.showConfirmDialog(CustomOrders.this,employee,"Assign order",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
                    var chosen=(services.CustomOrderDataService.EmployeeOption)employee.getSelectedItem();
                    UiTaskRunner.submit(CustomOrders.this,"custom-orders.assign",()->{LanApiClient.assignCustomOrder(id,chosen.userId(),state,UUID.randomUUID().toString());return true;},saved->loadOrders(),failure->error(new Exception(failure)));
                },failure->error(new Exception(failure)));
            }
            public void addMoreActions(JPopupMenu menu,java.util.function.Supplier<Long> selected){
                if ("ADMIN".equalsIgnoreCase(SessionManager.getCurrentRole()) && !services.RemoteAdminPolicy.isRemoteAdminClient()) {
                    JMenuItem discount = new JMenuItem("Discount Remaining Balance…");
                    discount.addActionListener(e -> discountRemainingBalance(selected.get()));
                    menu.add(discount);
                }
                if (can("MANAGE_CUSTOM_ORDERS") || can("CUSTOM_ORDER_OVERRIDES")) {
                    JMenuItem share=new JMenuItem("Assign to another store");
                    share.setEnabled(selected.get()!=null);
                    share.addActionListener(e->{
                        Long id=selected.get();
                        if(id!=null)CrossStoreOrdersPanel.assign(CustomOrders.this,id,CustomOrders.this::loadOrders);
                    });
                    menu.add(share);
                    JMenuItem charge=new JMenuItem("Charge Balance to Credit");
                    charge.addActionListener(e->{
                        Long id=selected.get();
                        if (id==null) {
                            JOptionPane.showMessageDialog(CustomOrders.this,"Select an order first.");
                            return;
                        }
                        if (JOptionPane.showConfirmDialog(CustomOrders.this,
                                "Charge the selected order's unpaid balance to the linked business account?",
                                "Charge Balance to Credit",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION) return;
                        executeAsync(mutation("CHARGE_BALANCE",id),"Order balance charged to business credit.",
                                saved->{if(saved){loadOrders();lookup.load(handler());}});
                    });
                    menu.add(charge);
                }
                if(can("RECORD_CUSTOM_ORDER_SPOILS")||can("REVERSE_CUSTOM_ORDER_SPOILS")||can("MANAGE_CUSTOM_ORDERS")){
                    JMenuItem phone=new JMenuItem("Custom Order Spoils / Phone QR");phone.addActionListener(e->new ui.screens.MobileItemWebDialog(CustomOrders.this,"spoils=1").setVisible(true));menu.add(phone);
                    JMenuItem history=new JMenuItem("Internal Spoil History");history.addActionListener(e->{Long id=selected.get();if(id!=null)CustomOrderSpoilDialog.show(CustomOrders.this,id);else JOptionPane.showMessageDialog(CustomOrders.this,"Select an order first.");});menu.add(history);
                }
                if(can("COMPANY_PREFERENCES")){
                    JMenuItem portfolio=new JMenuItem("Add to Made at Deckers");portfolio.addActionListener(e->{Long id=selected.get();if(id==null)return;JsonObject details=lookup.workspace.selected();if(details==null)return;String status=CustomOrderDetailsPanel.text(details.getAsJsonObject("summary"),"status");if(!List.of("COMPLETED","DELIVERED").contains(status)){JOptionPane.showMessageDialog(CustomOrders.this,"Complete the custom order before creating a project draft.");return;}JsonObject request=new JsonObject();request.addProperty("action","PROJECT_DRAFT");request.addProperty("sourceOrderId",id);UiTaskRunner.submit(CustomOrders.this,"custom-orders.project-draft",()->LanApiClient.storefrontAdmin(request,UUID.randomUUID().toString()),result->JOptionPane.showMessageDialog(CustomOrders.this,"Private project draft created. Add approved details and photos in Company Preferences → Made at Deckers."),failure->error(new Exception(failure)));});menu.add(portfolio);
                }
            }
            public void loadLookupOrders(DefaultTableModel model, String search) { loadLookupOrdersAsync(model, search); }
            public Long selectedLookupOrderId(JTable table, DefaultTableModel model) { return selected(table, model); }
            public void loadOrderDetails(Long id, JTextArea area) { loadDetails(id, area); }
            public void loadStructuredOrderDetails(Long id, CustomOrderDetailsPanel panel) {
                if (savedOrderOverride != null && !java.util.Objects.equals(id, overrideOrderId)
                        && !java.util.Objects.equals(requestedLookupOrder, overrideOrderId)) {
                    savedOrderOverride.endInBackground();
                }
                long token=panel.loading();
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.structured-details",()->LanApiClient.customOrderWorkflowRead("DETAILS_V2",id,null).getAsJsonObject("orderDetails"),data->panel.showDetails(token,data),failure->panel.failed(token,message(failure)));
            }
            public void loadReturnableLines(Long id, Consumer<List<CustomOrdersLookupTabPanel.LineReturnOption>> completion) { loadReturnableLinesAsync(id, completion); }
            public void loadDeliverableLines(Long id, Consumer<List<CustomOrdersLookupTabPanel.LineDeliveryOption>> completion) { loadDeliverableLinesAsync(id, completion); }
            public void loadProductionLines(Long id, Consumer<List<CustomOrdersLookupTabPanel.ProductionLineOption>> completion) { loadProductionLinesAsync(id, completion); }
            public BigDecimal parseNullableMoneyValue(Object value) { try { return new BigDecimal(String.valueOf(value).replace(",", "")); } catch (Exception ex) { return null; } }
            public void applyLookupPayment(Long id, String amount, String method, String reference, Component parent, Consumer<Boolean> completion) {
                try {
                    JsonObject body = mutation("PAYMENT", id);
                    body.addProperty("amount", parseOrderPaymentAmount(amount));
                    body.addProperty("method", method);
                    body.addProperty("reference", reference);
                    executeAsync(body, "Payment applied.", completion);
                } catch (Exception ex) { error(ex); completion.accept(false); }
            }
            public void applyLookupLineRefund(Long id, List<CustomOrdersLookupTabPanel.LineReturnRequest> requests, String method, String reference, String reason, Component parent, Consumer<Boolean> completion) {
                List<LanCustomOrderWorkflowService.ReturnRequest> returns = requests.stream()
                        .map(request -> new LanCustomOrderWorkflowService.ReturnRequest(request.lineId(), request.refundAmount(), request.partial(), request.restockAction()))
                        .toList();
                JsonObject body = mutation("LINE_RETURN", id);
                body.add("returns", GSON.toJsonTree(returns));
                body.addProperty("method", method);
                body.addProperty("reference", reference);
                body.addProperty("reason", reason);
                executeRefundWithApprovalAsync(body, completion);
            }
            public void updateLookupLineDelivery(Long id, List<Long> ids, String status, String notes, Component parent, Consumer<Boolean> completion) {
                if ("DELIVERED".equals(status)) { markLookupLinesDelivered(id,ids,notes,parent,completion); return; }
                JsonObject body=mutation("CALL_LINES",id);
                body.add("lineIds",GSON.toJsonTree(ids));
                body.addProperty("status",status);
                body.addProperty("notes",notes);
                executeAsync(body,"Call status recorded.",completion);
            }
            public void markLookupLinesDelivered(Long id, List<Long> ids, String notes, Component parent, Consumer<Boolean> completion) {
                JsonObject body = mutation("DELIVER_LINES", id);
                body.add("lineIds", GSON.toJsonTree(ids));
                body.addProperty("notes", notes);
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.delivery-pricing",()->LanApiClient.customOrderWorkflowRead("DETAILS_V2",id,null),details->{
                    JsonObject summary=details.getAsJsonObject("orderDetails").getAsJsonObject("summary");
                    if(summary.has("pricing_state")&&"PENDING".equals(summary.get("pricing_state").getAsString())) {
                        var approval=ManagerApprovalService.requestApproval(CustomOrders.this,overrideFor(id),"CUSTOM_ORDER_UNPRICED_DELIVERY_OVERRIDE","Deliver Custom Order Before Pricing","Reason for delivering this order before final pricing:");
                        if(approval==null){completion.accept(false);return;}body.addProperty("unpricedDeliveryReason",approval.reason());body.addProperty("unpricedDeliveryApprovalToken",approval.lanApprovalToken());
                    }
                    executeAsync(body,"Selected lines delivered.",completion);
                },failure->{error(new Exception(message(failure)));completion.accept(false);});
            }
            public void updateProductionLines(Long id, List<Long> ids, String status, String notes, Component parent, Consumer<Boolean> completion) {
                JsonObject body = mutation("PRODUCTION", id);
                body.add("lineIds", GSON.toJsonTree(ids));
                body.addProperty("status", status);
                body.addProperty("notes", notes);
                executeAsync(body, "Production updated.", completion);
            }
            public boolean canFinalizePrice(){return can("MANAGE_CUSTOM_ORDERS");}
            public boolean canExchangeItems(){return "ADMIN".equalsIgnoreCase(SessionManager.getCurrentRole()) && !services.RemoteAdminPolicy.isRemoteAdminClient();}
            public void exchangeItem(Long id,Consumer<Boolean> completion) {
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.exchange",()->LanApiClient.customOrderWorkflowRead("DETAILS_V2",id,null).getAsJsonObject("orderDetails"),
                        details->CustomOrderExchangeDialog.show(CustomOrders.this,id,details,completion),failure->{error(new Exception(message(failure)));completion.accept(false);});
            }
            public void finalizePrice(Long id,Consumer<Boolean> completion) {
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.pricing",()->GSON.fromJson(LanApiClient.customOrderWorkflowRead("PRICING",id,null).get("pricing"),services.CustomOrderPricingService.PricingDetails.class),details->{
                    JsonObject body=CustomOrderPricingDialog.prompt(CustomOrders.this,id,details,false,overrideFor(id));if(body==null){completion.accept(false);return;}executeAsync(body,"Final price saved.",completion);
                },failure->{error(new Exception(message(failure)));completion.accept(false);});
            }
            public void refundPendingDeposit(Long id,String method,String reference,Consumer<Boolean> completion) {
                String amount=JOptionPane.showInputDialog(CustomOrders.this,"Deposit amount to refund:");if(amount==null){completion.accept(false);return;}
                String reason=JOptionPane.showInputDialog(CustomOrders.this,"Reason for refunding the deposit:");if(reason==null){completion.accept(false);return;}
                try{JsonObject body=mutation("DEPOSIT_REFUND",id);body.addProperty("amount",parseOrderPaymentAmount(amount));body.addProperty("method",method);body.addProperty("reference",reference);body.addProperty("reason",reason);executeRefundWithApprovalAsync(body,completion);}catch(Exception ex){error(ex);completion.accept(false);}
            }
            public boolean canCancelOrders() { return can("CUSTOM_ORDER_OVERRIDES"); }
            public void loadCancellationLines(Long id,Consumer<List<CustomOrdersLookupTabPanel.LineReturnOption>> completion) {
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.cancellation-lines",()->{
                    var json=LanApiClient.customOrderWorkflowRead("CANCELLATION_LINES",id,null);
                    List<LanCustomOrderWorkflowService.ReturnLine> rows=GSON.fromJson(json.get("lines"),new TypeToken<List<LanCustomOrderWorkflowService.ReturnLine>>(){}.getType());
                    return rows.stream().map(r->new CustomOrdersLookupTabPanel.LineReturnOption(r.lineId(),r.item(),r.variant(),r.lineTotal(),r.returned(),r.remaining())).toList();
                },completion,failure->{error(new Exception(message(failure)));completion.accept(null);});
            }
            public void cancelOrder(Long id,CustomOrdersLookupTabPanel.CancellationRequest request,Consumer<Boolean> completion) {
                JsonObject body=mutation("CANCEL_ORDER",id);body.addProperty("reason",request.reason());
                body.addProperty("method",request.method());body.addProperty("reference",request.reference());
                body.add("returns",GSON.toJsonTree(request.lines().stream().map(r->new LanCustomOrderWorkflowService.ReturnRequest(r.lineId(),r.refundAmount(),false,r.restockAction())).toList()));
                executeAsync(body,"STORE_EXPENSE".equals(request.method()) ? "Order cancelled and store expense reversed."
                        : "Order cancelled. Returns, refunds and stock handling recorded.",completion);
            }
            public boolean canReversePayments(){return can("REVERSE_CUSTOM_ORDER_PAYMENTS");}
            public void reversePayment(Long id,JsonObject payment,Consumer<Boolean> completion){
                String method=payment.get("payment_method").getAsString();
                String reason=JOptionPane.showInputDialog(CustomOrders.this,"Reason for reversing this payment:");
                if(reason==null||reason.isBlank()){completion.accept(false);return;}
                String reference="";
                if(!"CASH".equals(method)){
                    reference=JOptionPane.showInputDialog(CustomOrders.this,"Refund transaction reference (refund through "+method+" first):");
                    if(reference==null){completion.accept(false);return;}
                }
                if(JOptionPane.showConfirmDialog(CustomOrders.this,"Refund G$"+payment.get("payment_amount").getAsBigDecimal().toPlainString()+" through "+method+" and reverse this payment?\nThe order balance will increase. Items and the order total stay unchanged.","Reverse payment",JOptionPane.OK_CANCEL_OPTION,JOptionPane.WARNING_MESSAGE)!=JOptionPane.OK_OPTION){completion.accept(false);return;}
                JsonObject body=mutation("REVERSE_PAYMENT",id);body.addProperty("paymentId",payment.get("custom_order_payment_id").getAsLong());body.addProperty("reference",reference);body.addProperty("reason",reason);
                executeAsync(body,"Payment reversed and refund recorded.",completion);
            }
            public boolean canEditOrder() { return can("MANAGE_CUSTOM_ORDERS") || can("CUSTOM_ORDER_OVERRIDES"); }
            public void editOrder(Long id,JsonObject draft,List<Long> scope,Consumer<Boolean> completion) {
                var editor = new CustomOrders(CustomOrders.this,id,draft,scope,completion);
                WindowHelper.showPosWindow(editor,CustomOrders.this);
            }
            public void loadEditDraft(Long id,Consumer<JsonObject> completion) {
                UiTaskRunner.submit(CustomOrders.this,"custom-orders.edit-draft",
                        ()-> {
                            var draft = LanApiClient.customOrderWorkflowRead("EDIT_DRAFT",id,null).getAsJsonObject("draft");
                            var variants = new JsonObject();
                            for (var element : draft.getAsJsonArray("lines")) {
                                var request = element.getAsJsonObject().getAsJsonObject("request");
                                if (!request.has("customItemId") || !request.has("customVariantId")) continue;
                                long itemId=request.get("customItemId").getAsLong();
                                if (!variants.has(Long.toString(itemId)))
                                    variants.add(Long.toString(itemId),GSON.toJsonTree(CustomOrderDataService.listActiveVariants(itemId)));
                            }
                            draft.add("variants",variants);
                            return draft;
                        },completion,failure->error(new Exception(message(failure))));
            }
            public void refundOverpayment(Long id,BigDecimal amount,String method,String reference,String reason,Consumer<Boolean> completion) {
                JsonObject body=mutation("OVERPAYMENT_REFUND",id);
                body.addProperty("amount",amount);
                body.addProperty("method",method);
                body.addProperty("reference",reference);
                body.addProperty("reason",reason);
                executeRefundWithApprovalAsync(body,completion);
            }
            public boolean canRefundPayments() { return can("CUSTOM_ORDER_LINE_RETURNS") || can("CUSTOM_ORDER_REFUNDS") || can("CUSTOM_ORDER_OVERRIDES"); }
            public boolean canDeliverOrderLines() { return can("CUSTOM_ORDER_LINE_DELIVERY") || can("CUSTOM_ORDER_OVERRIDES"); }
            public boolean canUpdateProduction() { return can("CUSTOM_ORDER_PRODUCTION_STEPS") || can("CUSTOM_ORDER_OVERRIDES"); }
            public void previewOrderSlip(String orderNumber) { try { WindowHelper.showPosWindow(new CustomOrderSlipPreview(orderNumber), CustomOrders.this); } catch (Exception ex) { error(ex); } }
            public void printOrderSlip(String orderNumber) { promptAndPrintSlip(orderNumber); }
            public void openMedia(Long orderId, Component parent) { CustomOrderMediaDialog.show(parent,orderId,overrideFor(orderId)); }
            public void reprintOrderLabels(String orderNumber) { promptAndPrintLabels(orderNumber); }
            public void refreshRelatedOrders() { loadOrders(); }
        };
    }

    private void loadReturnableLinesAsync(Long id, Consumer<List<CustomOrdersLookupTabPanel.LineReturnOption>> completion) {
        UiTaskRunner.submit(this, "custom-orders.return-lines", () -> {
            var json = LanApiClient.customOrderWorkflowRead("RETURNS", id, null);
            List<LanCustomOrderWorkflowService.ReturnLine> rows = GSON.fromJson(json.get("lines"), new TypeToken<List<LanCustomOrderWorkflowService.ReturnLine>>() { }.getType());
            return rows.stream().map(row -> new CustomOrdersLookupTabPanel.LineReturnOption(row.lineId(), row.item(), row.variant(), row.lineTotal(), row.returned(), row.remaining())).toList();
        }, completion, failure -> failInline("Could not load refundable lines.", failure, () -> loadReturnableLinesAsync(id, completion), completion));
    }

    private void loadDeliverableLinesAsync(Long id, Consumer<List<CustomOrdersLookupTabPanel.LineDeliveryOption>> completion) {
        UiTaskRunner.submit(this, "custom-orders.delivery-lines", () -> {
            var json = LanApiClient.customOrderWorkflowRead("DELIVERIES", id, null);
            List<LanCustomOrderWorkflowService.DeliveryLine> rows = GSON.fromJson(json.get("lines"), new TypeToken<List<LanCustomOrderWorkflowService.DeliveryLine>>() { }.getType());
            return rows.stream().map(row -> new CustomOrdersLookupTabPanel.LineDeliveryOption(row.lineId(), row.item(), row.variant(), row.deliveryStatus(), row.returnStatus())).toList();
        }, completion, failure -> failInline("Could not load deliverable lines.", failure, () -> loadDeliverableLinesAsync(id, completion), completion));
    }

    private void loadProductionLinesAsync(Long id, Consumer<List<CustomOrdersLookupTabPanel.ProductionLineOption>> completion) {
        UiTaskRunner.submit(this, "custom-orders.production-lines", () -> {
            var json = LanApiClient.customOrderWorkflowRead("PRODUCTION", id, null);
            List<LanCustomOrderWorkflowService.ProductionLine> rows = GSON.fromJson(json.get("lines"), new TypeToken<List<LanCustomOrderWorkflowService.ProductionLine>>() { }.getType());
            return rows.stream().map(row -> new CustomOrdersLookupTabPanel.ProductionLineOption(row.lineId(), row.item(), row.variant(), productionLabel(row.productionStatus()), row.deliveryStatus())).toList();
        }, completion, failure -> failInline("Could not load production lines.", failure, () -> loadProductionLinesAsync(id, completion), completion));
    }

    private <T> void failInline(String message, Throwable failure, Runnable retry, Consumer<T> completion) {
        loadingState.failed(message + " " + failure.getMessage(), false, retry);
        completion.accept(null);
    }

    static BigDecimal parseOrderPaymentAmount(String text) {
        if(text==null||text.isBlank())throw new IllegalArgumentException("Enter a payment amount.");
        BigDecimal amount;
        try{amount=new BigDecimal(text.trim().replace(",",""));}
        catch(NumberFormatException e){throw new IllegalArgumentException("Enter a valid payment amount.");}
        if(amount.signum()<=0)throw new IllegalArgumentException("Payment amount must be greater than zero.");
        return amount;
    }
    private boolean creditApprovalRequired(Throwable failure) {
        while (failure.getCause()!=null) failure=failure.getCause();
        return failure instanceof LanApiClient.LanApiException api
                && "CUSTOM_ORDER_CREDIT_APPROVAL_REQUIRED".equals(api.code());
    }

    private ManagerApprovalService.ApprovalResult requestCreditApproval(Throwable failure, ManagerApprovalService.OverrideContext override) {
        try {
            return ManagerApprovalService.requestApproval(this,override,"SET_CREDIT_LIMIT","Custom Order Credit Limit Override",
                    message(failure)+"  Enter the reason for approving this charge:");
        } catch (RuntimeException ex) {
            error(ex);
            return null;
        }
    }

    private void discountRemainingBalance(Long id) {
        JsonObject details = lookup.workspace.selected();
        JsonObject order = details == null ? null : details.getAsJsonObject("summary");
        if (id == null || order == null || !id.toString().equals(CustomOrderDetailsPanel.text(order,"custom_order_id"))) {
            JOptionPane.showMessageDialog(this,"Select an order and wait for its details to load.");
            return;
        }
        BigDecimal total = OrdersDetailWorkspace.decimal(order,"total_amount");
        BigDecimal balance = OrdersDetailWorkspace.decimal(order,"balance_due");
        if (balance.signum() <= 0 || !"FINAL".equals(CustomOrderDetailsPanel.text(order,"pricing_state"))
                || "CANCELLED".equals(CustomOrderDetailsPanel.text(order,"status"))
                || "STORE_EXPENSE".equals(CustomOrderDetailsPanel.text(order,"payment_method"))
                || Boolean.parseBoolean(CustomOrderDetailsPanel.text(order,"invoice_billed"))) {
            JOptionPane.showMessageDialog(this,"Select a finalized customer order with an outstanding balance that isn't billed on an invoice.");
            return;
        }
        JTextField reason = new JTextField(32);
        OrdersDesign.field(reason);
        Object[] prompt = {
            CustomOrderDetailsPanel.text(order,"order_number")+"   "+CustomOrderDetailsPanel.text(order,"customer_name"),
            "Current total   "+CurrencyFormatter.format(total),
            "Discount   "+CurrencyFormatter.format(balance),
            "New total   "+CurrencyFormatter.format(total.subtract(balance))+"     Balance   "+CurrencyFormatter.format(BigDecimal.ZERO),
            "No payment will be recorded. Fully delivered orders will leave Current orders.",
            "Reason for discount (required)",reason
        };
        while (JOptionPane.showOptionDialog(this,prompt,"Discount Remaining Balance",JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.QUESTION_MESSAGE,null,new String[]{"Apply Discount","Cancel"},"Cancel")==0) {
            String explanation = reason.getText().trim();
            if (explanation.isBlank() || explanation.length()>500) {
                JOptionPane.showMessageDialog(this,"Enter a reason of up to 500 characters.");
                continue;
            }
            JsonObject body = mutation("DISCOUNT_BALANCE",id);
            body.addProperty("expectedBalance",balance.toPlainString());
            body.addProperty("expectedTotal",total.toPlainString());
            body.addProperty("reason",explanation);
            executeAsync(body,"Discount of "+CurrencyFormatter.format(balance)+" applied.",
                    saved -> { if (saved) { loadOrders(); lookup.load(handler()); } });
            return;
        }
    }

    private void executeAsync(JsonObject body, String message, Consumer<Boolean> completion) {
        String action = body.get("action").getAsString().toLowerCase();
        String requestKey=mutationKeys.computeIfAbsent(body,ignored->UUID.randomUUID().toString());
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this, "custom-orders.mutation." + action, () -> {
            LanApiClient.customOrderWorkflowMutation(body, requestKey);
            SessionDataCache.invalidate("custom-orders:orders");
            SessionDataCache.invalidate("custom-orders:LOOKUP:");
            SessionDataCache.invalidate("custom-orders:ALL:");
            return Boolean.TRUE;
        }, ignored -> {
            loadingState.ready(java.time.Instant.now());
            JOptionPane.showMessageDialog(this, message);
            completion.accept(true);
        }, failure -> {
            if (creditApprovalRequired(failure)) {
                loadingState.ready(java.time.Instant.now());
                var approval=requestCreditApproval(failure,overrideFor(body.get("orderId").getAsLong()));
                if (approval==null) {
                    completion.accept(false);
                } else {
                    JsonObject approved=body.deepCopy();
                    approved.addProperty("creditApprovalToken",approval.lanApprovalToken());
                    approved.addProperty("creditApprovalReason",approval.reason());
                    executeAsync(approved,message,completion);
                }
                return;
            }
            loadingState.failed(failure.getMessage(), false, () -> executeAsync(body, message, completion));
            JOptionPane.showMessageDialog(this, "The order change could not be saved: " + message(failure), "Custom Order", JOptionPane.ERROR_MESSAGE);
            completion.accept(false);
        });
    }

    private void executeRefundWithApprovalAsync(JsonObject body, Consumer<Boolean> completion) {
        String requestKey=mutationKeys.computeIfAbsent(body,ignored->UUID.randomUUID().toString());
        loadingState.loading(false, java.time.Instant.now());
        UiTaskRunner.submit(this, "custom-orders.mutation.line-return", () -> {
            LanApiClient.customOrderWorkflowMutation(body, requestKey);
            SessionDataCache.invalidate("custom-orders:orders");
            SessionDataCache.invalidate("custom-orders:LOOKUP:");
            SessionDataCache.invalidate("custom-orders:ALL:");
            return Boolean.TRUE;
        }, ignored -> finishRefund(body, completion), failure -> {
            if (!(failure instanceof LanApiClient.LanApiException apiFailure) || !"APPROVAL_REQUIRED".equals(apiFailure.code())) {
                loadingState.failed(failure.getMessage(), false, () -> executeRefundWithApprovalAsync(body, completion));
                if ("OVERPAYMENT_REFUND".equals(body.get("action").getAsString())) error(new Exception(message(failure)));
                completion.accept(false);
                return;
            }
            try {
                ManagerApprovalService.ApprovalResult approval = ManagerApprovalService.requestApproval(this,overrideFor(body.get("orderId").getAsLong()),
                        "CUSTOM_ORDER_REFUND_APPROVAL", "Custom Order Refund Approval",
                        "Reason for custom order refund approval:");
                if (approval == null) { completion.accept(false); return; }
                body.addProperty("approvalToken", approval.lanApprovalToken());
                body.addProperty("approvalReason", approval.reason());
                executeAsync(body, returnConfirmation(body), completion);
            } catch (Exception ex) {
                error(ex);
                completion.accept(false);
            }
        });
    }

    private static String returnConfirmation(JsonObject body) {
        return "STORE_EXPENSE".equals(body.get("method").getAsString()) ? "Store expense adjusted." : "Refund recorded.";
    }

    private void finishRefund(JsonObject body, Consumer<Boolean> completion) {
        loadingState.ready(java.time.Instant.now());
        JOptionPane.showMessageDialog(this, returnConfirmation(body));
        completion.accept(true);
    }
    private static JsonObject mutation(String action,long order){JsonObject b=new JsonObject();b.addProperty("action",action);b.addProperty("orderId",order);return b;}

    static String designOrientation(String details) {
        if (details != null) {
            for (String part : details.split(" \\| ")) {
                if (part.equals("Orientation: Portrait")) return "Portrait";
                if (part.equals("Orientation: Landscape")) return "Landscape";
            }
        }
        return "Select orientation";
    }

    static BigDecimal billingWidth(BigDecimal designWidth, BigDecimal maximumWidth) {
        return maximumWidth != null && maximumWidth.signum() > 0 ? maximumWidth : designWidth;
    }

    static BigDecimal billableArea(BigDecimal designWidth, BigDecimal length, BigDecimal maximumWidth,
                                   String dimensionUnit, String areaUnit) {
        return services.CustomOrderAreaPricing.billableArea(designWidth, length, maximumWidth, dimensionUnit, areaUnit);
    }
    private static boolean can(String permission){return PermissionManager.hasPermission(permission);}private static DefaultTableModel model(String...c){return new DefaultTableModel(c,0){public boolean isCellEditable(int r,int c){return false;}};}private static JTextArea details(){JTextArea a=new JTextArea();a.setEditable(false);a.setLineWrap(true);a.setWrapStyleWord(true);return a;}private static JPanel form(){JPanel p=new JPanel(new GridBagLayout());p.setBorder(new EmptyBorder(8,8,8,8));return p;}private static void row(JPanel p,int y,String label,Component c){GridBagConstraints g=new GridBagConstraints();g.insets=new Insets(4,4,4,4);g.gridy=y;g.gridx=0;g.anchor=GridBagConstraints.WEST;p.add(new JLabel(label),g);g.gridx=1;g.weightx=1;g.fill=GridBagConstraints.HORIZONTAL;p.add(c,g);}static String money(BigDecimal v){return CurrencyFormatter.normalize(v).toPlainString();}private static String decimalText(BigDecimal v){return v==null?"":v.stripTrailingZeros().toPlainString();}private static BigDecimal decimal(JTextField f,String label,boolean required){String v=f.getText().trim();if(v.isBlank()){if(required)throw new IllegalArgumentException("Enter "+label+".");return null;}try{return new BigDecimal(v);}catch(Exception e){throw new IllegalArgumentException("Enter a valid "+label+".");}}static BigDecimal wholeDollar(JTextField f,String label,boolean required){BigDecimal v=decimal(f,label,required);if(v==null)return null;BigDecimal whole=CurrencyFormatter.normalize(v);if(v.compareTo(whole)!=0)throw new IllegalArgumentException("Enter "+label+" in whole dollars; cents are not used.");return whole;}private static BigDecimal nullable(JTextField f){return decimal(f,"value",false);}private static int integer(JTextField f,String label,int min){try{int v=Integer.parseInt(f.getText().trim());if(v<min)throw new Exception();return v;}catch(Exception e){throw new IllegalArgumentException("Enter a valid "+label+" of at least "+min+".");}}private static Long selected(JTable t,DefaultTableModel m){int r=t.getSelectedRow();return r<0?null:Long.valueOf(m.getValueAt(t.convertRowIndexToModel(r),0).toString());}private static String selectedNumber(JTable t,DefaultTableModel m){int r=t.getSelectedRow();return r<0?null:String.valueOf(m.getValueAt(t.convertRowIndexToModel(r),1));}private static String payment(LanCustomOrderWorkflowService.OrderRow x){return x.paymentMethod()+(x.paymentStatus().isBlank()?"":" / "+x.paymentStatus());}private static String productionLabel(String v){return switch(v){case"STARTED"->"In progress";case"WAITING_FOR_APPROVAL"->"Waiting for approval";case"DESIGN_APPROVED"->"Design Approved";case"PRINTED"->"Printed";case"FINISHED"->"Finished";case"QUALITY_CHECKED"->"Quality Checked";case"READY"->"Ready";default->"Not Started";};}private static void filter(TableRowSorter<DefaultTableModel>s,JTextField q,JComboBox<String>status){List<RowFilter<Object,Object>>filters=new ArrayList<>();if(!q.getText().isBlank())filters.add(RowFilter.regexFilter("(?i)"+Pattern.quote(q.getText().trim())));if(!"All".equals(status.getSelectedItem()))filters.add(RowFilter.regexFilter("^"+Pattern.quote(String.valueOf(status.getSelectedItem()))+"$",2));s.setRowFilter(filters.isEmpty()?null:RowFilter.andFilter(filters));}private static javax.swing.event.DocumentListener listener(Runnable r){return new javax.swing.event.DocumentListener(){public void insertUpdate(javax.swing.event.DocumentEvent e){r.run();}public void removeUpdate(javax.swing.event.DocumentEvent e){r.run();}public void changedUpdate(javax.swing.event.DocumentEvent e){r.run();}};}private static String message(Throwable e){return e==null?"Unknown error":e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}private void error(Exception e){JOptionPane.showMessageDialog(this,e.getMessage()==null?e.getClass().getSimpleName():e.getMessage(),getTitle(),JOptionPane.ERROR_MESSAGE);}
    record CartLine(OrderLineRequest request,List<Path> pendingFiles,CustomItemOption item,VariantOption variant,String setId,
                    CustomOrderShirtText.Saved personalization, OrderPieces.Identity identity){
        CartLine(OrderLineRequest request,List<Path> files,CustomItemOption item,VariantOption variant,String setId,CustomOrderShirtText.Saved saved){
            this(request,files,item,variant,setId,saved,OrderPieces.Identity.create(request,saved));
        }
        CartLine displayKey(){return new CartLine(request,pendingFiles,item,variant,setId,personalization,null);}
        CartLine(OrderLineRequest request,List<Path> files,CustomItemOption item,VariantOption variant,String setId){this(request,files,item,variant,setId,null);}
        CartLine(OrderLineRequest request,List<Path> files,CustomItemOption item,VariantOption variant){this(request,files,item,variant,null);}
        CartLine(OrderLineRequest request){this(request,new ArrayList<>(),null,null,null);}
    }
    private record FileUploadApproval(Path path,String token,String reason){}
    public void continueOrderOverride(long orderId, ManagerApprovalService.OverrideContext context) {
        context.movedTo(Long.toString(orderId));
        savedOrderOverride = context;
        overrideOrderId = orderId;
    }

    private record SaveOutcome(String orderNumber,List<String> fileErrors,Long overrideOrderId){}
    private record Catalog(List<CustomItemOption>items,List<PrintMaterialOption>materials,
                           List<String>placements,List<CustomerOption>initialCustomers,LanApiClient.StoreExpenseAccount expenseAccount,
                           BigDecimal minimumDepositPercent,long fileLimitBytes,boolean roundToNearestTwenty,
                           boolean alwaysPrintOrderSlip){}
    private record OrderSnapshot(List<LanCustomOrderWorkflowService.OrderRow>mine){}
    private record OrderPrintResult(CustomOrderSlipData data,Exception slipFailure,Exception labelFailure,int slipsPrinted){}
    private record LookupSnapshot(List<LanCustomOrderWorkflowService.OrderRow>rows){}
    private record VariantSnapshot(long itemId,List<VariantOption>variants){}
    private record PresetSnapshot(long materialId,List<PrintSizePresetOption>presets){}

}

package services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Register-side quotation and invoice command gateway. */
public final class QuotationInvoiceService {
    private static final Gson GSON=LanJson.create();
    private QuotationInvoiceService(){}
    public static QuotationInvoiceViewService.CustomerOption createCustomer(String name, String phone, String key)
            throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("phone", phone);
        JsonObject response = LanApiClient.quotationMutation("CREATE_CUSTOMER", body, key);
        var customer = GSON.fromJson(response.get("customer"), QuotationInvoiceViewService.CustomerOption.class);
        if (customer == null || customer.customerId() <= 0) {
            throw new SQLException("The server returned no customer account.");
        }
        return customer;
    }
    public static QuotationResult createQuotation(int customerId,LocalDate validUntil,LocalDate productionDueDate,String notes,List<QuotationLineInput>lines)throws SQLException{JsonObject b=base(customerId,validUntil,productionDueDate,notes,lines);return result("CREATE",b,"quotation",QuotationResult.class);}
    public static QuotationResult createQuotation(int customerId,LocalDate validUntil,LocalDate productionDueDate,String notes,List<QuotationLineInput>lines,boolean applyCustomerDiscount)throws SQLException{JsonObject b=base(customerId,validUntil,productionDueDate,notes,lines);b.addProperty("applyCustomerDiscount",applyCustomerDiscount);return result("CREATE",b,"quotation",QuotationResult.class);}
    public static QuotationResult createQuotation(int customerId, LocalDate validUntil, LocalDate due, String notes,
            List<QuotationLineInput> lines, boolean applyDiscount, BigDecimal usdExchangeRate) throws SQLException {
        return saveQuotation(null, customerId, validUntil, due, notes, lines, applyDiscount, usdExchangeRate,
                false, UUID.randomUUID().toString());
    }

    public static QuotationResult saveQuotation(Long quotationId, int customerId, LocalDate validUntil, LocalDate due,
            String notes, List<QuotationLineInput> lines, boolean applyDiscount, BigDecimal usdExchangeRate,
            boolean issue, String mutationKey) throws SQLException {
        JsonObject body = base(customerId, validUntil, due, notes, lines);
        if (quotationId != null) body.addProperty("quotationId", quotationId);
        body.addProperty("applyCustomerDiscount", applyDiscount);
        addCurrency(body, usdExchangeRate);
        String action = quotationId == null ? "CREATE" : "UPDATE";
        if (issue) action += "_AND_ISSUE";
        JsonObject response;
        try {
            response = LanApiClient.quotationMutation(action, body, mutationKey);
        } catch (Exception error) {
            throw sql(error);
        }
        var quotation = GSON.fromJson(response.get("quotation"), QuotationResult.class);
        if (quotation == null) throw new SQLException("The server returned no quotation result.");
        return quotation;
    }

    public static void issueQuotation(long id)throws SQLException{mutate("ISSUE",id,null);}
    public static QuotationResult updateDraftQuotation(long id,int customerId,LocalDate validUntil,LocalDate productionDueDate,String notes,List<QuotationLineInput>lines)throws SQLException{JsonObject b=base(customerId,validUntil,productionDueDate,notes,lines);b.addProperty("quotationId",id);return result("UPDATE",b,"quotation",QuotationResult.class);}
    public static QuotationResult updateDraftQuotation(long id,int customerId,LocalDate validUntil,LocalDate productionDueDate,String notes,List<QuotationLineInput>lines,boolean applyCustomerDiscount)throws SQLException{JsonObject b=base(customerId,validUntil,productionDueDate,notes,lines);b.addProperty("quotationId",id);b.addProperty("applyCustomerDiscount",applyCustomerDiscount);return result("UPDATE",b,"quotation",QuotationResult.class);}
    public static QuotationResult updateDraftQuotation(long id, int customerId, LocalDate validUntil, LocalDate due,
            String notes, List<QuotationLineInput> lines, boolean applyDiscount, BigDecimal usdExchangeRate) throws SQLException {
        return saveQuotation(id, customerId, validUntil, due, notes, lines, applyDiscount, usdExchangeRate,
                false, UUID.randomUUID().toString());
    }

    static void addCurrency(JsonObject body, BigDecimal usdExchangeRate) {
        body.addProperty("currency", usdExchangeRate == null ? "GYD" : "USD");
        if (usdExchangeRate != null) body.addProperty("usdExchangeRate", usdExchangeRate);
    }

    public static void cancelInvoice(long id,String reason)throws SQLException{cancelDocument("CANCEL_INVOICE","invoiceId",id,reason,null);}
    public static void cancelDelivery(long id,String reason)throws SQLException{cancelDocument("CANCEL_DELIVERY","deliveryEventId",id,reason,null);}
    public static void cancelInvoicePayment(long id,String reason,String reference)throws SQLException{cancelDocument("CANCEL_PAYMENT","transactionId",id,reason,reference);}
    private static void cancelDocument(String action,String field,long id,String reason,String reference)throws SQLException{
        JsonObject b=new JsonObject();b.addProperty(field,id);b.addProperty("reason",reason);b.addProperty("reference",reference);mutate(action,null,b);
    }
    public static void cancelQuotation(long id,String reason)throws SQLException{JsonObject b=new JsonObject();b.addProperty("quotationId",id);b.addProperty("reason",reason);mutate("CANCEL",null,b);}
    public static InvoiceResult acceptQuotation(long id)throws SQLException{JsonObject b=new JsonObject();b.addProperty("quotationId",id);return result("ACCEPT",b,"invoice",InvoiceResult.class);}
    public static PaymentReceiptRef recordPayment(long id,BigDecimal amount,String method,String reference)throws SQLException{return recordPayment(id,amount,method,reference,null,null);}
    public static PaymentReceiptRef recordPayment(long id,BigDecimal amount,String method,String reference,String approvalToken,String approvalReason)throws SQLException{JsonObject b=new JsonObject();b.addProperty("invoiceId",id);b.addProperty("amount",amount);b.addProperty("method",method);b.addProperty("reference",reference);b.addProperty("approvalToken",approvalToken);b.addProperty("approvalReason",approvalReason);return resultNullable("PAYMENT",b,"receipt",PaymentReceiptRef.class);}
    public static void chargeInvoiceToAccount(long id,String reason)throws SQLException{chargeInvoiceToAccount(id,reason,null,null);}
    public static void chargeInvoiceToAccount(long id,String reason,String approvalToken,String approvalReason)throws SQLException{JsonObject b=new JsonObject();b.addProperty("invoiceId",id);b.addProperty("reason",reason);b.addProperty("approvalToken",approvalToken);b.addProperty("approvalReason",approvalReason);mutate("ACCOUNT",null,b);}
    public static void chargeInvoiceToAccount(long id,String reason,String approvalToken,String approvalReason,LanApiClient.ChargeAuthorization authorization)throws SQLException{JsonObject b=new JsonObject();b.addProperty("invoiceId",id);b.addProperty("reason",reason);b.addProperty("approvalToken",approvalToken);b.addProperty("approvalReason",approvalReason);b.add("authorization",GSON.toJsonTree(authorization));mutate("ACCOUNT",null,b);}
    public static DeliveryResult postDelivery(long id,String method,String receiver,String notes,List<DeliveryLineInput>lines)throws SQLException{JsonObject b=new JsonObject();b.addProperty("invoiceId",id);b.addProperty("deliveryMethod",method);b.addProperty("receiverName",receiver);b.addProperty("notes",notes);b.add("lines",GSON.toJsonTree(lines));return result("DELIVERY",b,"delivery",DeliveryResult.class);}
    private static JsonObject base(int customerId,LocalDate until,LocalDate due,String notes,List<QuotationLineInput>lines){JsonObject b=new JsonObject();b.addProperty("customerId",customerId);b.addProperty("validUntil",until==null?null:until.toString());b.addProperty("productionDueDate",due==null?null:due.toString());b.addProperty("notes",notes);b.add("lines",GSON.toJsonTree(lines));return b;}
    private static void mutate(String action,Long id,JsonObject b)throws SQLException{if(b==null)b=new JsonObject();if(id!=null)b.addProperty("quotationId",id);try{LanApiClient.quotationMutation(action,b,UUID.randomUUID().toString());}catch(Exception e){throw sql(e);}}
    private static <T>T result(String action,JsonObject b,String field,Class<T>type)throws SQLException{T value=resultNullable(action,b,field,type);if(value==null)throw new SQLException("The server returned no "+field+" result.");return value;}
    private static <T>T resultNullable(String action,JsonObject b,String field,Class<T>type)throws SQLException{try{JsonObject r=LanApiClient.quotationMutation(action,b,UUID.randomUUID().toString());return !r.has(field)||r.get(field).isJsonNull()?null:GSON.fromJson(r.get(field),type);}catch(Exception e){throw sql(e);}}
    private static SQLException sql(Exception e){return e instanceof SQLException s?s:new SQLException(e.getMessage(),e);}
    public record QuotationLineInput(Integer productId,String itemName,String sku,int quantity,BigDecimal unitPrice,BigDecimal originalUnitPrice,BigDecimal discountPercent,String deliveryMethod,String notes,String priceOverrideReason,Integer priceOverrideByUserId,String priceOverrideByName,String priceOverrideApprovalToken,CustomLineInput custom){}
    public record CustomLineInput(Long customItemId,Long customVariantId,String variantName,String pricingType,BigDecimal widthValue,BigDecimal lengthValue,String dimensionUnit,BigDecimal areaValue,String areaUnit,BigDecimal areaPrice,String customizationDetails,String orderInstructions,List<PrintAddonInput>printAddons,String itemSize,String itemColor){
        public CustomLineInput(Long customItemId,Long customVariantId,String variantName,String pricingType,BigDecimal widthValue,BigDecimal lengthValue,String dimensionUnit,BigDecimal areaValue,String areaUnit,BigDecimal areaPrice,String customizationDetails,String orderInstructions,List<PrintAddonInput>printAddons){this(customItemId,customVariantId,variantName,pricingType,widthValue,lengthValue,dimensionUnit,areaValue,areaUnit,areaPrice,customizationDetails,orderInstructions,printAddons,null,null);}
    }
    public record PrintAddonInput(Long printMaterialId,String materialName,Long printSizePresetId,String printSizeName,String pricingMode,String description,int lineCount,BigDecimal charge){}
    public record DeliveryLineInput(long salesInvoiceLineId,int quantityDelivered){}
    public record QuotationResult(long quotationId,String quotationNumber){}
    public record InvoiceResult(long invoiceId,String invoiceNumber,Long customOrderId,String customOrderNumber){}
    public record DeliveryResult(long deliveryEventId,String deliveryNumber){}
    public record PaymentReceiptRef(int customerId,long transactionId){}
}

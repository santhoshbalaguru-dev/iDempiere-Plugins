package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class OrderTools {

    private static final Logger log = LoggerFactory.getLogger(OrderTools.class);

    private static final int MAX_MATCHES = 5;
    /** Document numbers are short; this also keeps quotes and operators out of the filter. */
    private static final Pattern SAFE_DOCUMENT_NO = Pattern.compile("[A-Za-z0-9._/\\- ]{1,30}");
    /** Values an LLM tends to send when it means "no restriction". */
    private static final Set<String> ANY_TYPE = Set.of("all", "both", "any", "either", "null", "none");
    private static final String SELECT =
            "C_Order_ID,DocumentNo,DateOrdered,DatePromised,C_BPartner_ID,TotalLines,GrandTotal,"
                    + "C_Currency_ID,DocStatus,IsSOTrx,C_DocTypeTarget_ID,POReference";
    /** Sort so repeated calls return rows in a stable order. */
    private static final String ORDER_BY = "DateOrdered desc,C_Order_ID desc";

    private final IdempiereClient idempiere;

    public OrderTools(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    public record OrderSummary(int orderId, String documentNo, String orderType, String documentType,
                               String dateOrdered, String datePromised, String businessPartner,
                               BigDecimal totalLines, BigDecimal grandTotal, String currency,
                               String status, String poReference) {}

    public record OrderLookupResult(int returned, int totalMatching, List<OrderSummary> orders,
                                    String note) {}

    @Tool(name = "getOrderDetails",
            description = "Looks up the header of a sales or purchase order, by document number or by "
                    + "internal order ID (C_Order_ID). Returns the order type, document type, dates, "
                    + "business partner, total of lines, grand total, currency and status. Use this for "
                    + "questions about one specific order. Provide documentNo or orderId; leave the other "
                    + "out. Only orders the current user may see are returned.")
    public OrderLookupResult getOrderDetails(
            @ToolParam(description = "The order's document number, for example 800001. Leave out if unknown.",
                    required = false) String documentNo,
            @ToolParam(description = "The internal numeric C_Order_ID, only when the user gives that. "
                    + "Leave out if unknown; do not send 0.",
                    required = false) Integer orderId,
            @ToolParam(description = "Either 'sales' or 'purchase'. Leave out to search both.",
                    required = false) String orderType,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);

        // Models often send 0 or "" for an optional value they don't have.
        String docNo = documentNo == null ? "" : documentNo.trim();
        boolean hasOrderId = orderId != null && orderId > 0;
        boolean hasDocNo = !docNo.isEmpty();

        String idFilter;
        if (hasOrderId) {
            idFilter = "C_Order_ID eq " + orderId;
        } else if (hasDocNo && SAFE_DOCUMENT_NO.matcher(docNo).matches()) {
            idFilter = "DocumentNo eq '" + docNo + "'";
        } else {
            return new OrderLookupResult(0, 0, List.of(),
                    "Provide a valid documentNo (letters, digits and . _ / - only) or a positive numeric orderId.");
        }

        String filter = idFilter;
        String type = orderType == null ? "" : orderType.trim().toLowerCase();
        if (!type.isEmpty() && !ANY_TYPE.contains(type)) {
            if (type.equals("sales") || type.equals("sale")) {
                filter += " and IsSOTrx eq true";
            } else if (type.equals("purchase") || type.equals("purchasing")) {
                filter += " and IsSOTrx eq false";
            } else {
                return new OrderLookupResult(0, 0, List.of(),
                        "orderType must be 'sales' or 'purchase', or left out.");
            }
        }

        JsonNode res = idempiere.query(token, "c_order", filter, SELECT, ORDER_BY, MAX_MATCHES);

        List<OrderSummary> orders = new ArrayList<>();
        boolean missingFields = false;
        for (JsonNode r : res.path("records")) {
            if (!r.hasNonNull("IsSOTrx") || !r.hasNonNull("GrandTotal") || !r.hasNonNull("DocStatus")) {
                missingFields = true;
            }
            int id = r.path("id").asInt(r.path("C_Order_ID").asInt());
            orders.add(new OrderSummary(
                    id,
                    JsonText.of(r, "DocumentNo"),
                    orderTypeOf(r),
                    JsonText.of(r, "C_DocTypeTarget_ID"),
                    JsonText.of(r, "DateOrdered"),
                    JsonText.of(r, "DatePromised"),
                    JsonText.of(r, "C_BPartner_ID"),
                    decimalOrNull(r, "TotalLines"),
                    decimalOrNull(r, "GrandTotal"),
                    JsonText.of(r, "C_Currency_ID"),
                    JsonText.of(r, "DocStatus"),
                    JsonText.of(r, "POReference")));
        }
        int total = res.path("row-count").asInt(orders.size());
        log.info("tool=getOrderDetails returned={} total={}", orders.size(), total);

        List<String> notes = new ArrayList<>();
        if (orders.isEmpty()) {
            notes.add("No order matched. It may not exist, or it may be outside what this user can access.");
        } else if (total > orders.size()) {
            notes.add("More orders matched than are shown; ask the user to narrow it down.");
        }
        if (missingFields) {
            notes.add("Some fields were not returned for this user's role; null means unknown, not zero or empty.");
        }
        return new OrderLookupResult(orders.size(), total, orders,
                notes.isEmpty() ? null : String.join(" ", notes));
    }

    /** "sales" / "purchase", or "unknown" when the field was not returned. */
    private static String orderTypeOf(JsonNode r) {
        if (!r.hasNonNull("IsSOTrx")) {
            return "unknown";
        }
        return r.path("IsSOTrx").asBoolean() ? "sales" : "purchase";
    }

    /** Null when the field is absent, so a hidden column is not reported as 0. */
    private static BigDecimal decimalOrNull(JsonNode r, String field) {
        JsonNode n = r.path(field);
        return n.isNumber() ? n.decimalValue() : null;
    }
}
package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class PurchaseOrderTools {

    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderTools.class);

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final String DEFAULT_STATUS = "pending";

    /**
     * Status groups the model can ask for, mapped to iDempiere DocStatus codes.
     * "pending" keeps the original meaning: Drafted or In Progress.
     */
    private static final Map<String, List<String>> STATUS_GROUPS = Map.of(
            "pending", List.of("DR", "IP"),
            "drafted", List.of("DR"),
            "in_progress", List.of("IP"),
            "not_completed", List.of("DR", "IP", "NA", "WP", "WC"),
            "not_approved", List.of("NA"),
            "completed", List.of("CO"));

    private static final String SELECT =
            "C_Order_ID,DocumentNo,DateOrdered,DatePromised,C_BPartner_ID,GrandTotal,C_Currency_ID,DocStatus";
    /** Stable order: many orders share a date. */
    private static final String ORDER_BY = "DateOrdered desc,C_Order_ID desc";

    private static final Comparator<JsonNode> NEWEST_FIRST =
            Comparator.comparing((JsonNode r) -> r.path("DateOrdered").asText(""))
                    .thenComparingInt(r -> r.path("id").asInt(r.path("C_Order_ID").asInt()))
                    .reversed();

    private final IdempiereClient idempiere;

    public PurchaseOrderTools(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    public record PurchaseOrderSummary(String documentNo, String dateOrdered, String datePromised,
                                       String vendor, BigDecimal grandTotal, String currency,
                                       String status) {}

    public record PendingPurchaseOrders(int returned, int totalMatching,
                                        List<PurchaseOrderSummary> orders, String note) {}

    @Tool(name = "getPendingPurchaseOrders",
            description = "Lists purchase orders by status group, newest first. By default it lists pending "
                    + "orders, meaning Drafted or In Progress. Returns document number, order date, promised "
                    + "date, vendor, grand total, currency and status. Only shows orders the current user is "
                    + "allowed to see.")
    public PendingPurchaseOrders getPendingPurchaseOrders(
            @ToolParam(description = "Maximum number of orders to return, 1 to 50. Defaults to 20.",
                    required = false) Integer limit,
            @ToolParam(description = "Status group: 'pending' (Drafted or In Progress, the default), "
                    + "'drafted', 'in_progress', 'not_approved', 'completed', or 'not_completed' "
                    + "(everything not yet completed, including waiting and not-approved states). "
                    + "Leave out for the default.",
                    required = false) String status,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        // Models often send 0 or a negative number for "no limit given".
        int top = (limit == null || limit <= 0) ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        String key = (status == null || status.isBlank())
                ? DEFAULT_STATUS
                : status.trim().toLowerCase().replace(' ', '_').replace('-', '_');
        List<String> codes = STATUS_GROUPS.get(key);
        if (codes == null) {
            return new PendingPurchaseOrders(0, 0, List.of(),
                    "status must be one of: " + String.join(", ", STATUS_GROUPS.keySet()) + ", or left out.");
        }

        // One simple query per status code, merged here. This avoids relying on the REST
        // filter parser to handle a parenthesised OR group.
        List<JsonNode> rows = new ArrayList<>();
        int total = 0;
        for (String code : codes) {
            String filter = "IsSOTrx eq false and DocStatus eq '" + code + "'";
            JsonNode res = idempiere.query(token, "c_order", filter, SELECT, ORDER_BY, top);
            int before = rows.size();
            res.path("records").forEach(rows::add);
            total += res.path("row-count").asInt(rows.size() - before);
        }
        rows.sort(NEWEST_FIRST);
        if (rows.size() > top) {
            rows = rows.subList(0, top);
        }

        boolean missingFields = false;
        List<PurchaseOrderSummary> orders = new ArrayList<>();
        for (JsonNode r : rows) {
            if (!r.hasNonNull("GrandTotal") || !r.hasNonNull("DocStatus")) {
                missingFields = true;
            }
            orders.add(new PurchaseOrderSummary(
                    JsonText.of(r, "DocumentNo"),
                    JsonText.of(r, "DateOrdered"),
                    JsonText.of(r, "DatePromised"),
                    JsonText.of(r, "C_BPartner_ID"),
                    decimalOrNull(r, "GrandTotal"),
                    JsonText.of(r, "C_Currency_ID"),
                    JsonText.of(r, "DocStatus")));
        }
        log.info("tool=getPendingPurchaseOrders status={} returned={} total={}", key, orders.size(), total);

        String note = missingFields
                ? "Some fields were not returned for this user's role; null means unknown, not zero or empty."
                : null;
        return new PendingPurchaseOrders(orders.size(), total, orders, note);
    }

    /** Null when the field is absent, so a hidden column is not reported as 0. */
    private static BigDecimal decimalOrNull(JsonNode r, String field) {
        JsonNode n = r.path(field);
        return n.isNumber() ? n.decimalValue() : null;
    }
}
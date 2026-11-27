package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class SalesOrderTools {

    private static final Logger log = LoggerFactory.getLogger(SalesOrderTools.class);

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final String SELECT =
            "C_Order_ID,DocumentNo,DateOrdered,DatePromised,C_BPartner_ID,GrandTotal,C_Currency_ID,DocStatus";
    private static final String ORDER_BY = "DateOrdered desc,C_Order_ID desc";

    private final IdempiereClient idempiere;
    private final PartnerLookup partners;

    public SalesOrderTools(IdempiereClient idempiere, PartnerLookup partners) {
        this.idempiere = idempiere;
        this.partners = partners;
    }

    public record SalesOrderSummary(String documentNo, String dateOrdered, String datePromised,
                                    String customer, BigDecimal grandTotal, String currency,
                                    String status) {}

    public record PendingSalesOrders(int returned, int totalMatching, List<SalesOrderSummary> orders,
                                     String note) {}

    @Tool(name = "getPendingSalesOrders",
            description = "Lists sales orders by status group, newest first. By default it lists pending "
                    + "orders, meaning Drafted or In Progress. Can be limited to one customer. Returns "
                    + "document number, order date, promised date, customer, grand total, currency and "
                    + "status. Only shows orders the current user is allowed to see.")
    public PendingSalesOrders getPendingSalesOrders(
            @ToolParam(description = "Maximum number of orders to return, 1 to 50. Defaults to 20.",
                    required = false) Integer limit,
            @ToolParam(description = "Status group: 'pending' (Drafted or In Progress, the default), "
                    + "'drafted', 'in_progress', 'not_approved', 'completed', or 'not_completed'. "
                    + "Leave out for the default.", required = false) String status,
            @ToolParam(description = "Customer name or search key, to list only that customer's orders.",
                    required = false) String customer,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);

        String key = ToolSupport.option(status).replace(' ', '_').replace('-', '_');
        if (key.isEmpty()) {
            key = "pending";
        }
        List<String> codes = ToolSupport.STATUS_GROUPS.get(key);
        if (codes == null) {
            return new PendingSalesOrders(0, 0, List.of(),
                    "status must be one of: " + String.join(", ", ToolSupport.STATUS_GROUPS.keySet())
                            + ", or left out.");
        }

        String partnerClause = "";
        if (!ToolSupport.text(customer).isEmpty()) {
            PartnerLookup.Single one = partners.resolveOne(token, customer, PartnerLookup.Role.CUSTOMER);
            if (one.partner() == null) {
                return new PendingSalesOrders(0, 0, List.of(), one.note());
            }
            partnerClause = " and C_BPartner_ID eq " + one.partner().id();
        }

        // One simple query per status code, merged here, so no parenthesised OR is needed.
        List<JsonNode> rows = new ArrayList<>();
        int total = 0;
        for (String code : codes) {
            String filter = "IsSOTrx eq true and DocStatus eq '" + code + "'" + partnerClause;
            JsonNode res = idempiere.query(token, "c_order", filter, SELECT, ORDER_BY, top);
            int before = rows.size();
            res.path("records").forEach(rows::add);
            total += res.path("row-count").asInt(rows.size() - before);
        }
        rows.sort(ToolSupport.NEWEST_ORDER_FIRST);
        if (rows.size() > top) {
            rows = rows.subList(0, top);
        }

        boolean missingFields = false;
        List<SalesOrderSummary> orders = new ArrayList<>();
        for (JsonNode r : rows) {
            if (!r.hasNonNull("GrandTotal") || !r.hasNonNull("DocStatus")) {
                missingFields = true;
            }
            orders.add(new SalesOrderSummary(
                    JsonText.of(r, "DocumentNo"),
                    JsonText.of(r, "DateOrdered"),
                    JsonText.of(r, "DatePromised"),
                    JsonText.of(r, "C_BPartner_ID"),
                    ToolSupport.decimalOrNull(r, "GrandTotal"),
                    JsonText.of(r, "C_Currency_ID"),
                    JsonText.of(r, "DocStatus")));
        }
        log.info("tool=getPendingSalesOrders status={} returned={} total={}", key, orders.size(), total);

        String note = missingFields
                ? "Some fields were not returned for this user's role; null means unknown, not zero or empty."
                : null;
        return new PendingSalesOrders(orders.size(), total, orders, note);
    }
}

package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class ShipmentTools {

    private static final Logger log = LoggerFactory.getLogger(ShipmentTools.class);

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final int MAX_ORDERS = 5;
    private static final String SELECT =
            "M_InOut_ID,DocumentNo,MovementDate,C_BPartner_ID,C_Order_ID,DocStatus,IsSOTrx,M_Warehouse_ID";

    private static final Comparator<JsonNode> NEWEST_FIRST =
            Comparator.comparing((JsonNode r) -> r.path("MovementDate").asText(""))
                    .thenComparingInt(r -> ToolSupport.idOf(r, "M_InOut_ID"))
                    .reversed();

    private final IdempiereClient idempiere;
    private final PartnerLookup partners;

    public ShipmentTools(IdempiereClient idempiere, PartnerLookup partners) {
        this.idempiere = idempiere;
        this.partners = partners;
    }

    public record InOutSummary(String documentNo, String kind, String movementDate, String businessPartner,
                               String order, String warehouse, String status) {}

    public record InOutList(int returned, int totalMatching, List<InOutSummary> documents, String note) {}

    @Tool(name = "getShipmentsAndReceipts",
            description = "Lists goods shipments (to customers) and goods receipts (from vendors), newest "
                    + "first. Use it to check whether an order has been shipped or received: pass the order's "
                    + "document number. Can also filter by partner. Returns document number, kind, movement "
                    + "date, partner, related order, warehouse and status. Only documents the user may see "
                    + "are returned.")
    public InOutList getShipmentsAndReceipts(
            @ToolParam(description = "Document number of the sales or purchase order the goods belong to.",
                    required = false) String orderDocumentNo,
            @ToolParam(description = "Customer or vendor name or search key.", required = false) String partner,
            @ToolParam(description = "'shipment' (to customers) or 'receipt' (from vendors). Leave out for both.",
                    required = false) String kind,
            @ToolParam(description = "Maximum number of documents to return, 1 to 50. Defaults to 20.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);

        String k = ToolSupport.option(kind);
        String typeClause;
        PartnerLookup.Role role = PartnerLookup.Role.ANY;
        switch (k) {
            case "" -> typeClause = "";
            case "shipment", "shipments" -> {
                typeClause = " and IsSOTrx eq true";
                role = PartnerLookup.Role.CUSTOMER;
            }
            case "receipt", "receipts" -> {
                typeClause = " and IsSOTrx eq false";
                role = PartnerLookup.Role.VENDOR;
            }
            default -> {
                return new InOutList(0, 0, List.of(), "kind must be 'shipment' or 'receipt', or left out.");
            }
        }

        String partnerClause = "";
        if (!ToolSupport.text(partner).isEmpty()) {
            PartnerLookup.Single one = partners.resolveOne(token, partner, role);
            if (one.partner() == null) {
                return new InOutList(0, 0, List.of(), one.note());
            }
            partnerClause = " and C_BPartner_ID eq " + one.partner().id();
        }

        // Resolve the order number to order IDs first (a number can exist as both sales and purchase).
        List<Integer> orderIds = new ArrayList<>();
        String docNo = ToolSupport.text(orderDocumentNo);
        if (!docNo.isEmpty()) {
            if (!ToolSupport.SAFE_DOCUMENT_NO.matcher(docNo).matches()) {
                return new InOutList(0, 0, List.of(),
                        "orderDocumentNo may only contain letters, digits and . _ / - characters.");
            }
            JsonNode orders = idempiere.query(token, "c_order", "DocumentNo eq '" + docNo + "'" + typeClause,
                    "C_Order_ID", null, MAX_ORDERS);
            for (JsonNode o : orders.path("records")) {
                orderIds.add(ToolSupport.idOf(o, "C_Order_ID"));
            }
            if (orderIds.isEmpty()) {
                return new InOutList(0, 0, List.of(),
                        "No order matched document number " + docNo
                                + ". It may not exist, or it may be outside what this user can access.");
            }
        }

        List<JsonNode> rows = new ArrayList<>();
        int total = 0;
        if (orderIds.isEmpty()) {
            JsonNode res = idempiere.query(token, "m_inout", "IsActive eq true" + typeClause + partnerClause,
                    SELECT, "MovementDate desc,M_InOut_ID desc", top);
            res.path("records").forEach(rows::add);
            total = res.path("row-count").asInt(rows.size());
        } else {
            for (int orderId : orderIds) {
                JsonNode res = idempiere.query(token, "m_inout",
                        "C_Order_ID eq " + orderId + typeClause + partnerClause,
                        SELECT, "MovementDate desc,M_InOut_ID desc", top);
                int before = rows.size();
                res.path("records").forEach(rows::add);
                total += res.path("row-count").asInt(rows.size() - before);
            }
        }
        rows.sort(NEWEST_FIRST);
        if (rows.size() > top) {
            rows = rows.subList(0, top);
        }

        List<InOutSummary> docs = new ArrayList<>();
        boolean missingFields = false;
        for (JsonNode r : rows) {
            if (!r.hasNonNull("IsSOTrx") || !r.hasNonNull("DocStatus")) {
                missingFields = true;
            }
            docs.add(new InOutSummary(
                    JsonText.of(r, "DocumentNo"),
                    r.hasNonNull("IsSOTrx") ? (r.path("IsSOTrx").asBoolean() ? "shipment" : "receipt") : "unknown",
                    JsonText.of(r, "MovementDate"),
                    JsonText.of(r, "C_BPartner_ID"),
                    JsonText.of(r, "C_Order_ID"),
                    JsonText.of(r, "M_Warehouse_ID"),
                    JsonText.of(r, "DocStatus")));
        }
        log.info("tool=getShipmentsAndReceipts returned={} total={}", docs.size(), total);

        List<String> notes = new ArrayList<>();
        if (docs.isEmpty()) {
            notes.add(docNo.isEmpty()
                    ? "No shipments or receipts matched."
                    : "No shipment or receipt is linked to this order yet, or none is visible to this user.");
        } else if (total > docs.size()) {
            notes.add("More documents matched than are shown.");
        }
        if (missingFields) {
            notes.add("Some fields were not returned for this user's role; null means unknown.");
        }
        return new InOutList(docs.size(), total, docs, notes.isEmpty() ? null : String.join(" ", notes));
    }
}

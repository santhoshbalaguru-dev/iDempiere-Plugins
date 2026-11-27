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
public class OrderLineTools {

    private static final Logger log = LoggerFactory.getLogger(OrderLineTools.class);

    private static final int MAX_LINES = 100;
    private static final String HEADER_SELECT = "C_Order_ID,DocumentNo,IsSOTrx,C_BPartner_ID,DocStatus";
    private static final String LINE_SELECT =
            "Line,M_Product_ID,C_Charge_ID,Description,QtyOrdered,QtyDelivered,QtyInvoiced,"
                    + "PriceActual,LineNetAmt,C_UOM_ID";

    private final IdempiereClient idempiere;

    public OrderLineTools(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    public record OrderLine(int line, String product, String description, BigDecimal qtyOrdered,
                            BigDecimal qtyDelivered, BigDecimal qtyInvoiced, BigDecimal qtyOutstanding,
                            BigDecimal unitPrice, BigDecimal lineAmount, String uom) {}

    public record OrderLinesResult(String documentNo, String orderType, String businessPartner,
                                   String status, int returned, int totalLines, List<OrderLine> lines,
                                   String note) {}

    @Tool(name = "getOrderLines",
            description = "Lists the lines of one sales or purchase order: product, quantity ordered, "
                    + "delivered (shipped or received) and invoiced, outstanding quantity, unit price and "
                    + "line amount. Use it for 'what is on order X?' and 'has order X been received or "
                    + "shipped?'. Provide documentNo or orderId. Only orders the user may see are returned.")
    public OrderLinesResult getOrderLines(
            @ToolParam(description = "The order's document number, for example 800001.",
                    required = false) String documentNo,
            @ToolParam(description = "The internal numeric C_Order_ID. Leave out if unknown; do not send 0.",
                    required = false) Integer orderId,
            @ToolParam(description = "Either 'sales' or 'purchase'. Leave out to search both.",
                    required = false) String orderType,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);

        String docNo = ToolSupport.text(documentNo);
        String idFilter;
        if (orderId != null && orderId > 0) {
            idFilter = "C_Order_ID eq " + orderId;
        } else if (!docNo.isEmpty() && ToolSupport.SAFE_DOCUMENT_NO.matcher(docNo).matches()) {
            idFilter = "DocumentNo eq '" + docNo + "'";
        } else {
            return empty("Provide a valid documentNo (letters, digits and . _ / - only) or a positive numeric orderId.");
        }
        String typeClause = ToolSupport.saleOrPurchaseClause(orderType);
        if (typeClause == null) {
            return empty("orderType must be 'sales' or 'purchase', or left out.");
        }

        JsonNode headers = idempiere.query(token, "c_order", idFilter + typeClause, HEADER_SELECT, null, 5);
        JsonNode records = headers.path("records");
        if (records.size() == 0) {
            return empty("No order matched. It may not exist, or it may be outside what this user can access.");
        }
        if (records.size() > 1) {
            return empty("Several orders share this document number (for example a sales and a purchase "
                    + "order). Ask the user whether they mean a sales or a purchase order.");
        }
        JsonNode h = records.path(0);
        int id = ToolSupport.idOf(h, "C_Order_ID");
        String type = h.hasNonNull("IsSOTrx") ? (h.path("IsSOTrx").asBoolean() ? "sales" : "purchase") : "unknown";

        JsonNode res = idempiere.query(token, "c_orderline", "C_Order_ID eq " + id, LINE_SELECT, "Line", MAX_LINES);
        List<OrderLine> lines = new ArrayList<>();
        for (JsonNode r : res.path("records")) {
            BigDecimal ordered = ToolSupport.decimalOrNull(r, "QtyOrdered");
            BigDecimal delivered = ToolSupport.decimalOrNull(r, "QtyDelivered");
            BigDecimal outstanding = (ordered != null && delivered != null) ? ordered.subtract(delivered) : null;
            lines.add(new OrderLine(
                    r.path("Line").asInt(),
                    ToolSupport.firstNonBlank(JsonText.of(r, "M_Product_ID"), JsonText.of(r, "C_Charge_ID")),
                    JsonText.of(r, "Description"),
                    ordered,
                    delivered,
                    ToolSupport.decimalOrNull(r, "QtyInvoiced"),
                    outstanding,
                    ToolSupport.decimalOrNull(r, "PriceActual"),
                    ToolSupport.decimalOrNull(r, "LineNetAmt"),
                    JsonText.of(r, "C_UOM_ID")));
        }
        int total = res.path("row-count").asInt(lines.size());
        log.info("tool=getOrderLines returned={} total={}", lines.size(), total);

        String note = total > lines.size() ? "Only the first " + lines.size() + " lines are shown." : null;
        return new OrderLinesResult(JsonText.of(h, "DocumentNo"), type, JsonText.of(h, "C_BPartner_ID"),
                JsonText.of(h, "DocStatus"), lines.size(), total, lines, note);
    }

    private static OrderLinesResult empty(String note) {
        return new OrderLinesResult(null, null, null, null, 0, 0, List.of(), note);
    }
}

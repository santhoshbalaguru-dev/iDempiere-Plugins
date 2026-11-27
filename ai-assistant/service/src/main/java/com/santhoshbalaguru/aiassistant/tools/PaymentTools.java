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
public class PaymentTools {

    private static final Logger log = LoggerFactory.getLogger(PaymentTools.class);

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final String SELECT =
            "DocumentNo,DateTrx,C_BPartner_ID,PayAmt,C_Currency_ID,IsReceipt,DocStatus,TenderType,C_Invoice_ID";

    private final IdempiereClient idempiere;
    private final PartnerLookup partners;

    public PaymentTools(IdempiereClient idempiere, PartnerLookup partners) {
        this.idempiere = idempiere;
        this.partners = partners;
    }

    public record PaymentSummary(String documentNo, String direction, String dateTrx, String businessPartner,
                                 BigDecimal amount, String currency, String status, String tenderType,
                                 String invoice) {}

    public record PaymentList(int returned, int totalMatching, List<PaymentSummary> payments, String note) {}

    @Tool(name = "getPayments",
            description = "Lists payments, newest first. A 'receipt' is money received from a customer and a "
                    + "'payment' is money paid to a vendor. Can be filtered by partner and by date range. "
                    + "Returns document number, direction, date, partner, amount, currency, status, tender "
                    + "type and the invoice it was allocated to, if any. Only payments the user may see "
                    + "are returned.")
    public PaymentList getPayments(
            @ToolParam(description = "Customer or vendor name or search key.", required = false) String partner,
            @ToolParam(description = "'receipt' (from customers) or 'payment' (to vendors). Leave out for both.",
                    required = false) String direction,
            @ToolParam(description = "Earliest transaction date, format YYYY-MM-DD.",
                    required = false) String fromDate,
            @ToolParam(description = "Latest transaction date, format YYYY-MM-DD.",
                    required = false) String toDate,
            @ToolParam(description = "Maximum number of payments to return, 1 to 50. Defaults to 20.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);

        StringBuilder filter = new StringBuilder("IsActive eq true");

        String dir = ToolSupport.option(direction);
        PartnerLookup.Role role = PartnerLookup.Role.ANY;
        switch (dir) {
            case "" -> { }
            case "receipt", "receipts", "incoming" -> {
                filter.append(" and IsReceipt eq true");
                role = PartnerLookup.Role.CUSTOMER;
            }
            case "payment", "payments", "outgoing" -> {
                filter.append(" and IsReceipt eq false");
                role = PartnerLookup.Role.VENDOR;
            }
            default -> {
                return new PaymentList(0, 0, List.of(), "direction must be 'receipt' or 'payment', or left out.");
            }
        }

        String from = ToolSupport.text(fromDate);
        String to = ToolSupport.text(toDate);
        if (!from.isEmpty()) {
            if (!ToolSupport.isIsoDate(from)) {
                return new PaymentList(0, 0, List.of(), "fromDate must be in YYYY-MM-DD format.");
            }
            filter.append(" and DateTrx ge '").append(from).append("'");
        }
        if (!to.isEmpty()) {
            if (!ToolSupport.isIsoDate(to)) {
                return new PaymentList(0, 0, List.of(), "toDate must be in YYYY-MM-DD format.");
            }
            filter.append(" and DateTrx le '").append(to).append("'");
        }

        if (!ToolSupport.text(partner).isEmpty()) {
            PartnerLookup.Single one = partners.resolveOne(token, partner, role);
            if (one.partner() == null) {
                return new PaymentList(0, 0, List.of(), one.note());
            }
            filter.append(" and C_BPartner_ID eq ").append(one.partner().id());
        }

        JsonNode res = idempiere.query(token, "c_payment", filter.toString(), SELECT,
                "DateTrx desc,C_Payment_ID desc", top);

        List<PaymentSummary> list = new ArrayList<>();
        boolean missingFields = false;
        for (JsonNode r : res.path("records")) {
            if (!r.hasNonNull("PayAmt") || !r.hasNonNull("IsReceipt")) {
                missingFields = true;
            }
            list.add(new PaymentSummary(
                    JsonText.of(r, "DocumentNo"),
                    r.hasNonNull("IsReceipt") ? (r.path("IsReceipt").asBoolean() ? "receipt" : "payment") : "unknown",
                    JsonText.of(r, "DateTrx"),
                    JsonText.of(r, "C_BPartner_ID"),
                    ToolSupport.decimalOrNull(r, "PayAmt"),
                    JsonText.of(r, "C_Currency_ID"),
                    JsonText.of(r, "DocStatus"),
                    JsonText.of(r, "TenderType"),
                    JsonText.of(r, "C_Invoice_ID")));
        }
        int total = res.path("row-count").asInt(list.size());
        log.info("tool=getPayments returned={} total={}", list.size(), total);

        List<String> notes = new ArrayList<>();
        if (list.isEmpty()) {
            notes.add("No payments matched these criteria, or they are outside what this user can access.");
        } else if (total > list.size()) {
            notes.add("More payments matched than are shown; narrow the date range or partner.");
        }
        if (missingFields) {
            notes.add("Some fields were not returned for this user's role; null means unknown, not zero or empty.");
        }
        return new PaymentList(list.size(), total, list, notes.isEmpty() ? null : String.join(" ", notes));
    }
}

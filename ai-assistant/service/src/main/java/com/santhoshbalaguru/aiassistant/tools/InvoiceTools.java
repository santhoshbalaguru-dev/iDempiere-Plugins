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

/**
 * Invoice lookups. Open amounts and due dates come from the RV_OpenItem view (REST model
 * "rv_openitem"), because c_invoice has no due-date or open-amount column. The user's role needs
 * access to that view; if it is missing, open amounts come back as null.
 */
@Component
public class InvoiceTools {

    private static final Logger log = LoggerFactory.getLogger(InvoiceTools.class);

    private static final int MAX_MATCHES = 5;
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final String INVOICE_SELECT =
            "C_Invoice_ID,DocumentNo,DateInvoiced,C_BPartner_ID,TotalLines,GrandTotal,C_Currency_ID,"
                    + "DocStatus,IsPaid,IsSOTrx,C_DocTypeTarget_ID";
    private static final String OPEN_SELECT =
            "DocumentNo,C_BPartner_ID,DateInvoiced,DueDate,DaysDue,GrandTotal,OpenAmt,C_Currency_ID,IsSOTrx";

    private final IdempiereClient idempiere;
    private final PartnerLookup partners;

    public InvoiceTools(IdempiereClient idempiere, PartnerLookup partners) {
        this.idempiere = idempiere;
        this.partners = partners;
    }

    public record InvoiceSummary(int invoiceId, String documentNo, String invoiceType, String documentType,
                                 String dateInvoiced, String businessPartner, BigDecimal totalLines,
                                 BigDecimal grandTotal, String currency, String status, Boolean paid,
                                 BigDecimal openAmount) {}

    public record InvoiceLookupResult(int returned, int totalMatching, List<InvoiceSummary> invoices,
                                      String note) {}

    public record OverdueInvoice(String documentNo, String invoiceType, String businessPartner,
                                 String dateInvoiced, String dueDate, Integer daysOverdue,
                                 BigDecimal grandTotal, BigDecimal openAmount, String currency) {}

    public record OverdueInvoices(int returned, int totalMatching, List<OverdueInvoice> invoices,
                                  String note) {}

    @Tool(name = "getInvoiceDetails",
            description = "Looks up the header of a sales (customer) or purchase (vendor) invoice by document "
                    + "number or internal invoice ID. Returns type, dates, business partner, totals, currency, "
                    + "status, whether it is paid and the open amount still due. Provide documentNo or "
                    + "invoiceId. Only invoices the current user may see are returned.")
    public InvoiceLookupResult getInvoiceDetails(
            @ToolParam(description = "The invoice's document number.", required = false) String documentNo,
            @ToolParam(description = "The internal numeric C_Invoice_ID. Leave out if unknown; do not send 0.",
                    required = false) Integer invoiceId,
            @ToolParam(description = "Either 'sales' or 'purchase'. Leave out to search both.",
                    required = false) String invoiceType,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);

        String docNo = ToolSupport.text(documentNo);
        String idFilter;
        if (invoiceId != null && invoiceId > 0) {
            idFilter = "C_Invoice_ID eq " + invoiceId;
        } else if (!docNo.isEmpty() && ToolSupport.SAFE_DOCUMENT_NO.matcher(docNo).matches()) {
            idFilter = "DocumentNo eq '" + docNo + "'";
        } else {
            return new InvoiceLookupResult(0, 0, List.of(),
                    "Provide a valid documentNo (letters, digits and . _ / - only) or a positive numeric invoiceId.");
        }
        String typeClause = ToolSupport.saleOrPurchaseClause(invoiceType);
        if (typeClause == null) {
            return new InvoiceLookupResult(0, 0, List.of(), "invoiceType must be 'sales' or 'purchase', or left out.");
        }

        JsonNode res = idempiere.query(token, "c_invoice", idFilter + typeClause, INVOICE_SELECT,
                "DateInvoiced desc,C_Invoice_ID desc", MAX_MATCHES);

        List<InvoiceSummary> invoices = new ArrayList<>();
        boolean missingFields = false;
        boolean openUnknown = false;
        for (JsonNode r : res.path("records")) {
            if (!r.hasNonNull("IsSOTrx") || !r.hasNonNull("GrandTotal") || !r.hasNonNull("DocStatus")) {
                missingFields = true;
            }
            int id = ToolSupport.idOf(r, "C_Invoice_ID");
            Boolean paid = ToolSupport.boolOrNull(r, "IsPaid");
            BigDecimal open = openAmount(token, id, paid);
            if (open == null) {
                openUnknown = true;
            }
            invoices.add(new InvoiceSummary(
                    id,
                    JsonText.of(r, "DocumentNo"),
                    r.hasNonNull("IsSOTrx") ? (r.path("IsSOTrx").asBoolean() ? "sales" : "purchase") : "unknown",
                    JsonText.of(r, "C_DocTypeTarget_ID"),
                    JsonText.of(r, "DateInvoiced"),
                    JsonText.of(r, "C_BPartner_ID"),
                    ToolSupport.decimalOrNull(r, "TotalLines"),
                    ToolSupport.decimalOrNull(r, "GrandTotal"),
                    JsonText.of(r, "C_Currency_ID"),
                    JsonText.of(r, "DocStatus"),
                    paid,
                    open));
        }
        int total = res.path("row-count").asInt(invoices.size());
        log.info("tool=getInvoiceDetails returned={} total={}", invoices.size(), total);

        List<String> notes = new ArrayList<>();
        if (invoices.isEmpty()) {
            notes.add("No invoice matched. It may not exist, or it may be outside what this user can access.");
        } else if (total > invoices.size()) {
            notes.add("More invoices matched than are shown; ask the user to narrow it down.");
        }
        if (missingFields) {
            notes.add("Some fields were not returned for this user's role; null means unknown, not zero or empty.");
        }
        if (openUnknown) {
            notes.add("The open amount could not be determined for some invoices.");
        }
        return new InvoiceLookupResult(invoices.size(), total, invoices,
                notes.isEmpty() ? null : String.join(" ", notes));
    }

    @Tool(name = "getOverdueInvoices",
            description = "Lists unpaid invoices that are past their due date, most overdue first. Use "
                    + "'sales' for customer receivables (money owed to us) and 'purchase' for vendor payables "
                    + "(money we owe). Returns document number, partner, dates, days overdue, total, open "
                    + "amount and currency. Only invoices the current user may see are returned.")
    public OverdueInvoices getOverdueInvoices(
            @ToolParam(description = "'sales' for customer invoices, 'purchase' for vendor invoices. "
                    + "Leave out for both.", required = false) String invoiceType,
            @ToolParam(description = "Customer or vendor name or search key, to list only that partner.",
                    required = false) String partner,
            @ToolParam(description = "Only invoices at least this many days overdue. Defaults to 1.",
                    required = false) Integer minDaysOverdue,
            @ToolParam(description = "Maximum number of invoices to return, 1 to 50. Defaults to 20.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);
        int minDays = (minDaysOverdue == null || minDaysOverdue < 1) ? 1 : minDaysOverdue;

        String typeClause = ToolSupport.saleOrPurchaseClause(invoiceType);
        if (typeClause == null) {
            return new OverdueInvoices(0, 0, List.of(), "invoiceType must be 'sales' or 'purchase', or left out.");
        }

        String partnerClause = "";
        if (!ToolSupport.text(partner).isEmpty()) {
            PartnerLookup.Role role = typeClause.contains("true") ? PartnerLookup.Role.CUSTOMER
                    : typeClause.contains("false") ? PartnerLookup.Role.VENDOR : PartnerLookup.Role.ANY;
            PartnerLookup.Single one = partners.resolveOne(token, partner, role);
            if (one.partner() == null) {
                return new OverdueInvoices(0, 0, List.of(), one.note());
            }
            partnerClause = " and C_BPartner_ID eq " + one.partner().id();
        }

        String filter = "DaysDue ge " + minDays + typeClause + partnerClause;
        JsonNode res = idempiere.query(token, "rv_openitem", filter, OPEN_SELECT,
                "DaysDue desc,C_Invoice_ID desc", top);

        List<OverdueInvoice> list = new ArrayList<>();
        for (JsonNode r : res.path("records")) {
            list.add(new OverdueInvoice(
                    JsonText.of(r, "DocumentNo"),
                    r.hasNonNull("IsSOTrx") ? (r.path("IsSOTrx").asBoolean() ? "sales" : "purchase") : "unknown",
                    JsonText.of(r, "C_BPartner_ID"),
                    JsonText.of(r, "DateInvoiced"),
                    JsonText.of(r, "DueDate"),
                    r.hasNonNull("DaysDue") ? r.path("DaysDue").asInt() : null,
                    ToolSupport.decimalOrNull(r, "GrandTotal"),
                    ToolSupport.decimalOrNull(r, "OpenAmt"),
                    JsonText.of(r, "C_Currency_ID")));
        }
        int total = res.path("row-count").asInt(list.size());
        log.info("tool=getOverdueInvoices returned={} total={}", list.size(), total);

        String note = list.isEmpty() ? "No overdue invoices found for these criteria."
                : (total > list.size() ? "More overdue invoices exist than are shown." : null);
        return new OverdueInvoices(list.size(), total, list, note);
    }

    /** Sum of open amounts for one invoice; null when it can't be determined. */
    private BigDecimal openAmount(String token, int invoiceId, Boolean paid) {
        try {
            JsonNode res = idempiere.query(token, "rv_openitem", "C_Invoice_ID eq " + invoiceId,
                    "OpenAmt", null, 20);
            BigDecimal sum = BigDecimal.ZERO;
            boolean any = false;
            for (JsonNode r : res.path("records")) {
                BigDecimal v = ToolSupport.decimalOrNull(r, "OpenAmt");
                if (v != null) {
                    sum = sum.add(v);
                    any = true;
                }
            }
            if (any) {
                return sum;
            }
            return Boolean.TRUE.equals(paid) ? BigDecimal.ZERO : null;
        } catch (RuntimeException e) {
            log.warn("open amount lookup failed for invoice {}: {}", invoiceId, e.getMessage());
            return null;
        }
    }
}

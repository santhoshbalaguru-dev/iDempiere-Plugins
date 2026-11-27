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
public class DocumentStatusTools {

    private static final Logger log = LoggerFactory.getLogger(DocumentStatusTools.class);

    private static final int PER_TABLE = 5;

    private final IdempiereClient idempiere;

    public DocumentStatusTools(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    public record DocumentStatus(String kind, String documentNo, String date, String businessPartner,
                                 BigDecimal grandTotal, String status) {}

    public record DocumentStatusResult(int returned, List<DocumentStatus> documents, String note) {}

    @Tool(name = "getDocumentStatus",
            description = "Finds every document with a given document number across orders, invoices and "
                    + "shipments/receipts, and reports each one's kind, date, partner, total and status. Use "
                    + "it when the user gives a document number without saying what kind of document it is, "
                    + "for example 'what is the status of 800001?'. Only documents the user may see are returned.")
    public DocumentStatusResult getDocumentStatus(
            @ToolParam(description = "The document number, for example 800001.") String documentNo,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        String docNo = ToolSupport.text(documentNo);
        if (!ToolSupport.SAFE_DOCUMENT_NO.matcher(docNo).matches()) {
            return new DocumentStatusResult(0, List.of(),
                    "Provide a valid documentNo (letters, digits and . _ / - only).");
        }
        String filter = "DocumentNo eq '" + docNo + "'";

        List<DocumentStatus> docs = new ArrayList<>();
        List<String> failed = new ArrayList<>();

        collect(token, "c_order", filter,
                "DocumentNo,DateOrdered,C_BPartner_ID,GrandTotal,DocStatus,IsSOTrx",
                "DateOrdered", "sales order", "purchase order", docs, failed);
        collect(token, "c_invoice", filter,
                "DocumentNo,DateInvoiced,C_BPartner_ID,GrandTotal,DocStatus,IsSOTrx",
                "DateInvoiced", "sales invoice", "purchase invoice", docs, failed);
        collect(token, "m_inout", filter,
                "DocumentNo,MovementDate,C_BPartner_ID,DocStatus,IsSOTrx",
                "MovementDate", "shipment", "receipt", docs, failed);

        log.info("tool=getDocumentStatus returned={} failed={}", docs.size(), failed.size());

        List<String> notes = new ArrayList<>();
        if (docs.isEmpty()) {
            notes.add("No document matched. It may not exist, or it may be outside what this user can access.");
        } else if (docs.size() > 1) {
            notes.add("Several documents share this number; ask the user which kind they mean if it matters.");
        }
        if (!failed.isEmpty()) {
            notes.add("Could not search: " + String.join(", ", failed) + ".");
        }
        return new DocumentStatusResult(docs.size(), docs, notes.isEmpty() ? null : String.join(" ", notes));
    }

    private void collect(String token, String table, String filter, String select, String dateField,
                         String salesKind, String purchaseKind, List<DocumentStatus> out, List<String> failed) {
        try {
            JsonNode res = idempiere.query(token, table, filter, select, null, PER_TABLE);
            for (JsonNode r : res.path("records")) {
                String kind = !r.hasNonNull("IsSOTrx") ? salesKind + " / " + purchaseKind
                        : (r.path("IsSOTrx").asBoolean() ? salesKind : purchaseKind);
                out.add(new DocumentStatus(
                        kind,
                        JsonText.of(r, "DocumentNo"),
                        JsonText.of(r, dateField),
                        JsonText.of(r, "C_BPartner_ID"),
                        ToolSupport.decimalOrNull(r, "GrandTotal"),
                        JsonText.of(r, "DocStatus")));
            }
        } catch (RuntimeException e) {
            log.warn("document status lookup failed on {}: {}", table, e.getMessage());
            failed.add(table);
        }
    }
}

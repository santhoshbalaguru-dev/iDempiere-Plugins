package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class SalesAnalyticsTools {

    private static final Logger log = LoggerFactory.getLogger(SalesAnalyticsTools.class);

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 25;
    /** Invoices read per call. Totals are summed here because the REST API has no aggregation. */
    private static final int FETCH_CAP = 1000;

    private final IdempiereClient idempiere;

    public SalesAnalyticsTools(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    public record CustomerSales(String customer, String currency, int invoiceCount, BigDecimal netSales) {}

    public record TopCustomers(String fromDate, String toDate, int invoicesRead, List<CustomerSales> customers,
                               String note) {}

    @Tool(name = "getTopCustomers",
            description = "Ranks customers by net sales (invoice lines total, excluding tax) over a date range, "
                    + "using completed sales invoices. Returns customer, currency, number of invoices and net "
                    + "sales. Defaults to the current year to date. Only invoices the user may see are counted.")
    public TopCustomers getTopCustomers(
            @ToolParam(description = "Start date, format YYYY-MM-DD. Defaults to 1 January of this year.",
                    required = false) String fromDate,
            @ToolParam(description = "End date, format YYYY-MM-DD. Defaults to today.",
                    required = false) String toDate,
            @ToolParam(description = "How many customers to return, 1 to 25. Defaults to 10.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);

        String from = ToolSupport.text(fromDate);
        String to = ToolSupport.text(toDate);
        if (from.isEmpty()) {
            from = LocalDate.now().withDayOfYear(1).toString();
        }
        if (to.isEmpty()) {
            to = LocalDate.now().toString();
        }
        if (!ToolSupport.isIsoDate(from) || !ToolSupport.isIsoDate(to)) {
            return new TopCustomers(null, null, 0, List.of(), "Dates must be in YYYY-MM-DD format.");
        }
        if (from.compareTo(to) > 0) {
            return new TopCustomers(from, to, 0, List.of(), "fromDate must not be after toDate.");
        }

        String filter = "IsSOTrx eq true and DocStatus eq 'CO' and DateInvoiced ge '" + from
                + "' and DateInvoiced le '" + to + "'";
                JsonNode res = idempiere.queryAll(token, "c_invoice", filter, "C_BPartner_ID,TotalLines,C_Currency_ID",
                "DateInvoiced desc", FETCH_CAP, 100);

        Map<String, BigDecimal> sums = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String[]> labels = new LinkedHashMap<>();
        int read = 0;
        for (JsonNode r : res.path("records")) {
            BigDecimal net = ToolSupport.decimalOrNull(r, "TotalLines");
            if (net == null) {
                continue;
            }
            read++;
            String customer = JsonText.of(r, "C_BPartner_ID");
            String currency = JsonText.of(r, "C_Currency_ID");
            String key = customer + "|" + currency;
            sums.merge(key, net, BigDecimal::add);
            counts.merge(key, 1, Integer::sum);
            labels.putIfAbsent(key, new String[] {customer, currency});
        }

        List<CustomerSales> ranked = new ArrayList<>();
        sums.forEach((key, sum) -> ranked.add(new CustomerSales(
                labels.get(key)[0], labels.get(key)[1], counts.get(key), sum)));
        ranked.sort(Comparator.comparing(CustomerSales::netSales).reversed());
        List<CustomerSales> result = ranked.size() > top ? ranked.subList(0, top) : ranked;

        int totalInvoices = res.path("row-count").asInt(read);
        log.info("tool=getTopCustomers invoicesRead={} totalInvoices={} customers={}", read, totalInvoices, ranked.size());

        List<String> notes = new ArrayList<>();
        if (read == 0) {
            notes.add("No completed sales invoices found in this period, or none visible to this user.");
        }
        if (totalInvoices > read) {
            notes.add("Only the newest " + read + " of " + totalInvoices
                    + " invoices were read, so the ranking is incomplete; use a shorter date range.");
        }
        notes.add("Credit memos are not netted off, and amounts in different currencies are listed separately.");
        return new TopCustomers(from, to, read, result, String.join(" ", notes));
    }
}

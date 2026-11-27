package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.math.BigDecimal;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class BusinessPartnerTools {

    private static final Logger log = LoggerFactory.getLogger(BusinessPartnerTools.class);

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 25;
    private static final String BALANCE_SELECT =
            "SO_CreditLimit,SO_CreditUsed,SOCreditStatus,TotalOpenBalance,ActualLifetimeValue";

    private final PartnerLookup partners;
    private final IdempiereClient idempiere;

    public BusinessPartnerTools(PartnerLookup partners, IdempiereClient idempiere) {
        this.partners = partners;
        this.idempiere = idempiere;
    }

    public record PartnerSearchResult(int returned, int totalMatching,
                                      List<PartnerLookup.Partner> partners, String note) {}

    public record PartnerBalance(String partner, String searchKey, BigDecimal creditLimit,
                                 BigDecimal creditUsed, String creditStatus,
                                 BigDecimal totalOpenBalance, BigDecimal lifetimeValue, String note) {}

    @Tool(name = "findBusinessPartner",
            description = "Searches business partners (customers and vendors) by name or search key. "
                    + "Returns search key, name, whether it is a customer and/or vendor, and its group. "
                    + "Use this when the user gives a partner name and you need to confirm who they mean. "
                    + "Only partners the current user may see are returned.")
    public PartnerSearchResult findBusinessPartner(
            @ToolParam(description = "Part of the partner's name, or its exact search key.") String query,
            @ToolParam(description = "'customer' or 'vendor'. Leave out to search both.",
                    required = false) String type,
            @ToolParam(description = "Maximum number of partners to return, 1 to 25. Defaults to 10.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        String q = ToolSupport.text(query);
        if (!ToolSupport.SAFE_TEXT.matcher(q).matches()) {
            return new PartnerSearchResult(0, 0, List.of(),
                    "Provide a search text of up to 60 characters (letters, digits and . , & _ / - only).");
        }
        PartnerLookup.Role role = PartnerLookup.parseRole(type);
        if (role == null) {
            return new PartnerSearchResult(0, 0, List.of(), "type must be 'customer' or 'vendor', or left out.");
        }
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);

        PartnerLookup.Matches m = partners.search(token, q, role, top);
        log.info("tool=findBusinessPartner returned={} total={}", m.returned(), m.totalMatching());

        String note = m.returned() == 0
                ? "No business partner matched. It may not exist, or it may be outside what this user can access."
                : (m.totalMatching() > m.returned() ? "More partners matched than are shown; narrow the search." : null);
        return new PartnerSearchResult(m.returned(), m.totalMatching(), m.partners(), note);
    }

    @Tool(name = "getPartnerBalance",
            description = "Shows a business partner's credit position: credit limit, credit used, credit "
                    + "status, total open balance and lifetime value. For a customer a positive open balance "
                    + "means they owe the company money. Use for questions like 'how much does customer X owe?'.")
    public PartnerBalance getPartnerBalance(
            @ToolParam(description = "The partner's name or search key.") String partner,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        PartnerLookup.Single one = partners.resolveOne(token, partner, PartnerLookup.Role.ANY);
        if (one.partner() == null) {
            return new PartnerBalance(null, null, null, null, null, null, null, one.note());
        }
        PartnerLookup.Partner p = one.partner();

        JsonNode res = idempiere.query(token, "c_bpartner", "C_BPartner_ID eq " + p.id(),
                BALANCE_SELECT, null, 1);
        JsonNode r = res.path("records").path(0);
        log.info("tool=getPartnerBalance found={}", !r.isMissingNode());
        if (r.isMissingNode()) {
            return new PartnerBalance(p.name(), p.searchKey(), null, null, null, null, null,
                    "Balance details are not available for this user.");
        }
        boolean hidden = !r.hasNonNull("TotalOpenBalance");
        return new PartnerBalance(p.name(), p.searchKey(),
                ToolSupport.decimalOrNull(r, "SO_CreditLimit"),
                ToolSupport.decimalOrNull(r, "SO_CreditUsed"),
                JsonText.of(r, "SOCreditStatus"),
                ToolSupport.decimalOrNull(r, "TotalOpenBalance"),
                ToolSupport.decimalOrNull(r, "ActualLifetimeValue"),
                hidden ? "Some balance fields were not returned for this user's role; null means unknown, not zero."
                        : null);
    }
}

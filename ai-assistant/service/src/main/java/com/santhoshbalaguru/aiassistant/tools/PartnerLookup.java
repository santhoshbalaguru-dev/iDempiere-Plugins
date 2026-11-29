package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Resolves a typed partner name or search key to a C_BPartner_ID, so other tools can filter by
 * partner without the model ever handling internal IDs. Not a tool itself.
 */
@Component
public class PartnerLookup {

    public enum Role { ANY, CUSTOMER, VENDOR }

    public record Partner(int id, String searchKey, String name, boolean customer, boolean vendor,
                          String group) {}

    public record Matches(int returned, int totalMatching, List<Partner> partners) {}

    /** Exactly one partner, or a note explaining why not (none found, several found, bad input). */
    public record Single(Partner partner, String note) {}

    private static final String SELECT = "C_BPartner_ID,Value,Name,IsCustomer,IsVendor,C_BP_Group_ID";

    private final IdempiereClient idempiere;

    public PartnerLookup(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    /** Returns null when the value is not recognised. */
    public static Role parseRole(String type) {
        String t = ToolSupport.option(type);
        return switch (t) {
            case "" -> Role.ANY;
            case "customer", "customers" -> Role.CUSTOMER;
            case "vendor", "vendors", "supplier", "suppliers" -> Role.VENDOR;
            default -> null;
        };
    }

    /** Exact search-key match first; otherwise a "name contains" match. */
    public Matches search(String token, String text, Role role, int max) {
        String t = ToolSupport.text(text);
        if (!ToolSupport.SAFE_TEXT.matcher(t).matches()) {
            return new Matches(0, 0, List.of());
        }
        String roleClause = switch (role) {
            case CUSTOMER -> " and IsCustomer eq true";
            case VENDOR -> " and IsVendor eq true";
            default -> "";
        };
        Matches exact = run(token, "Value eq '" + t + "'" + roleClause, max);
        if (exact.returned() > 0) {
            return exact;
        }
        return run(token, "contains(tolower(Name),'" + t.toLowerCase() + "')" + roleClause, max);
    }

    public Single resolveOne(String token, String text, Role role) {
        String t = ToolSupport.text(text);
        if (t.isEmpty()) {
            return new Single(null, "Provide a business partner name or search key.");
        }
        if (!ToolSupport.SAFE_TEXT.matcher(t).matches()) {
            return new Single(null,
                    "The partner name may only contain letters, digits and . , & _ / - characters.");
        }
        Matches m = search(token, t, role, 5);
        if (m.returned() == 0) {
            return new Single(null, "No business partner matched '" + t
                    + "'. It may not exist, or it may be outside what this user can access.");
        }
        if (m.returned() == 1 && m.totalMatching() <= 1) {
            return new Single(m.partners().get(0), null);
        }
        List<String> names = new ArrayList<>();
        for (Partner p : m.partners()) {
            names.add(p.name() + " (" + p.searchKey() + ")");
        }
        String more = m.totalMatching() > m.returned() ? ", and more" : "";
        return new Single(null, "Several partners match '" + t + "': " + String.join("; ", names) + more
                + ". Ask the user which one they mean.");
    }

    private Matches run(String token, String filter, int max) {
        JsonNode res = idempiere.query(token, "c_bpartner", filter, SELECT, "Name", max);
        List<Partner> list = new ArrayList<>();
        for (JsonNode r : res.path("records")) {
            list.add(new Partner(
                    ToolSupport.idOf(r, "C_BPartner_ID"),
                    JsonText.of(r, "Value"),
                    JsonText.of(r, "Name"),
                    r.path("IsCustomer").asBoolean(),
                    r.path("IsVendor").asBoolean(),
                    JsonText.of(r, "C_BP_Group_ID")));
        }
        return new Matches(list.size(), res.path("row-count").asInt(list.size()), list);
    }
}

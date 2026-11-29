package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.LinkedHashMap;

/** Small shared helpers so every tool validates input and reads JSON the same way. */
final class ToolSupport {

    private ToolSupport() {}

    /** Free text that goes inside a quoted filter value. No quotes, parentheses or operators. */
    static final Pattern SAFE_TEXT = Pattern.compile("[\\p{L}\\p{N}.,&_/\\- ]{1,60}");
    static final Pattern SAFE_DOCUMENT_NO = Pattern.compile("[A-Za-z0-9._/\\- ]{1,30}");

    /** Values an LLM tends to send for an optional option when it means "no restriction". */
    private static final Set<String> ANY = Set.of("all", "both", "any", "either", "null", "none", "n/a");

    /** Order status groups mapped to iDempiere DocStatus codes. */
        static final Map<String, List<String>> STATUS_GROUPS = new LinkedHashMap<>();
    static {
        STATUS_GROUPS.put("pending", List.of("DR", "IP"));
        STATUS_GROUPS.put("drafted", List.of("DR"));
        STATUS_GROUPS.put("in_progress", List.of("IP"));
        STATUS_GROUPS.put("not_approved", List.of("NA"));
        STATUS_GROUPS.put("completed", List.of("CO"));
        STATUS_GROUPS.put("not_completed", List.of("DR", "IP", "NA", "WP", "WC"));
    }

    static final Comparator<JsonNode> NEWEST_ORDER_FIRST =
            Comparator.comparing((JsonNode r) -> r.path("DateOrdered").asText(""))
                    .thenComparingInt(r -> idOf(r, "C_Order_ID"))
                    .reversed();

    /** Trimmed text, or "" when null. */
    static String text(String s) {
        return s == null ? "" : s.trim();
    }

    /** Lower-cased option value, or "" when null, blank or an "any"-like word. */
    static String option(String s) {
        String t = text(s).toLowerCase();
        return ANY.contains(t) ? "" : t;
    }

    /** Models often send 0 or a negative number for "no value". */
    static int limit(Integer v, int def, int max) {
        return (v == null || v <= 0) ? def : Math.min(v, max);
    }

    static boolean isIsoDate(String s) {
        try {
            LocalDate.parse(s);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /** Null when the field is absent or not numeric, so a hidden column is not reported as 0. */
    static BigDecimal decimalOrNull(JsonNode r, String field) {
        JsonNode n = r.path(field);
        return n.isNumber() ? n.decimalValue() : null;
    }

    static Boolean boolOrNull(JsonNode r, String field) {
        return r.hasNonNull(field) ? r.path(field).asBoolean() : null;
    }

    /** Record id, whether the column is a plain number or a foreign-key object {id, identifier}. */
    static int idOf(JsonNode r, String field) {
        JsonNode id = r.path("id");
        if (id.isNumber()) {
            return id.asInt();
        }
        JsonNode f = r.path(field);
        return f.isObject() ? f.path("id").asInt() : f.asInt();
    }

        /** Id of a foreign-key column, never the record's own id. */
    static int fkId(JsonNode r, String field) {
        JsonNode f = r.path(field);
        return f.isObject() ? f.path("id").asInt() : f.asInt();
    }

    /**
     * " and IsSOTrx eq true/false" for sales/purchase, "" for no restriction,
     * or null when the value is not recognised.
     */
    static String saleOrPurchaseClause(String type) {
        String t = option(type);
        if (t.isEmpty()) {
            return "";
        }
        if (t.equals("sales") || t.equals("sale")) {
            return " and IsSOTrx eq true";
        }
        if (t.equals("purchase") || t.equals("purchasing")) {
            return " and IsSOTrx eq false";
        }
        return null;
    }

    static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : b;
    }
}

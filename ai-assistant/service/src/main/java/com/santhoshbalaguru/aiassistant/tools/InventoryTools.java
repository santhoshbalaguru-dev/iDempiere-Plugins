package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
public class InventoryTools {

    private static final Logger log = LoggerFactory.getLogger(InventoryTools.class);

    private static final int STORAGE_ROWS = 200;
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 30;
    /** Each replenish rule needs one stock query, so the number examined per call is capped. */
    private static final int MAX_RULES_EXAMINED = 50;

    private final IdempiereClient idempiere;
    private final ProductTools products;

    public InventoryTools(IdempiereClient idempiere, ProductTools products) {
        this.idempiere = idempiere;
        this.products = products;
    }

    public record LocationQty(String locator, BigDecimal quantity) {}

    public record StockResult(String searchKey, String product, String uom, BigDecimal totalOnHand,
                              List<LocationQty> locations, String note) {}

    public record LowStockItem(String product, String warehouse, BigDecimal onHand, BigDecimal minimumLevel,
                               BigDecimal shortfall) {}

    public record LowStockResult(int returned, int rulesExamined, int totalRules, List<LowStockItem> items,
                                 String note) {}

    @Tool(name = "getStockOnHand",
            description = "Shows the quantity on hand of one product: the total and the quantity at each "
                    + "storage locator. Use for 'how much of X do we have?'. Provide the product name or "
                    + "search key. If several products match, the tool lists them so you can ask the user "
                    + "which one they mean.")
    public StockResult getStockOnHand(
            @ToolParam(description = "Part of the product's name, or its exact search key.") String product,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        String q = ToolSupport.text(product);
        if (!ToolSupport.SAFE_TEXT.matcher(q).matches()) {
            return new StockResult(null, null, null, null, List.of(),
                    "Provide a product name or search key (letters, digits and . , & _ / - only).");
        }

        ProductTools.Products found = products.search(token, q, 5);
        if (found.returned() == 0) {
            return new StockResult(null, null, null, null, List.of(),
                    "No product matched '" + q + "'. It may not exist, or it may be outside what this user can access.");
        }
        if (found.returned() > 1 || found.totalMatching() > 1) {
            List<String> names = new ArrayList<>();
            for (ProductTools.Product p : found.products()) {
                names.add(p.name() + " (" + p.searchKey() + ")");
            }
            return new StockResult(null, null, null, null, List.of(),
                    "Several products match '" + q + "': " + String.join("; ", names)
                            + ". Ask the user which one they mean.");
        }
        ProductTools.Product p = found.products().get(0);

                JsonNode res = idempiere.queryAll(token, "m_storageonhand", "M_Product_ID eq " + p.id(),
                "M_Locator_ID,QtyOnHand", null, STORAGE_ROWS, 100);

        Map<String, BigDecimal> byLocator = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        int rows = 0;
        for (JsonNode r : res.path("records")) {
            BigDecimal qty = ToolSupport.decimalOrNull(r, "QtyOnHand");
            if (qty == null) {
                continue;
            }
            rows++;
            total = total.add(qty);
            byLocator.merge(JsonText.of(r, "M_Locator_ID"), qty, BigDecimal::add);
        }
        List<LocationQty> locations = new ArrayList<>();
        byLocator.forEach((k, v) -> locations.add(new LocationQty(k, v)));

        int totalRows = res.path("row-count").asInt(rows);
        log.info("tool=getStockOnHand rows={} totalRows={}", rows, totalRows);

        String note = null;
        if (rows == 0) {
            note = "No stock records found. The product may have no stock, or stock may be outside what this "
                    + "user can access.";
        } else if (totalRows > rows) {
            note = "Only part of the stock records were read, so the total may be understated.";
        } else if (Boolean.FALSE.equals(p.stocked())) {
            note = "This product is not a stocked item, so quantities may not be tracked.";
        }
        return new StockResult(p.searchKey(), p.name(), p.uom(), total, locations, note);
    }

    @Tool(name = "getLowStockProducts",
            description = "Lists products whose total quantity on hand is below the minimum level set in "
                    + "their replenishment rules, biggest shortfall first. Products without a replenishment "
                    + "rule are not checked. Use for 'what do we need to reorder?'.")
    public LowStockResult getLowStockProducts(
            @ToolParam(description = "Maximum number of products to return, 1 to 30. Defaults to 20.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        int top = ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);

        JsonNode rules = idempiere.query(token, "m_replenish", "IsActive eq true",
                "M_Product_ID,M_Warehouse_ID,Level_Min", "M_Product_ID", MAX_RULES_EXAMINED);
        int totalRules = rules.path("row-count").asInt(rules.path("records").size());

        Map<Integer, BigDecimal> onHandCache = new HashMap<>();
        List<LowStockItem> low = new ArrayList<>();
        int examined = 0;
        for (JsonNode r : rules.path("records")) {
            examined++;
            BigDecimal min = ToolSupport.decimalOrNull(r, "Level_Min");
            if (min == null) {
                continue;
            }
            int productId = ToolSupport.fkId(r, "M_Product_ID");
            BigDecimal onHand = onHandCache.computeIfAbsent(productId, id -> totalOnHand(token, id));
            if (onHand != null && onHand.compareTo(min) < 0) {
                low.add(new LowStockItem(
                        JsonText.of(r, "M_Product_ID"),
                        JsonText.of(r, "M_Warehouse_ID"),
                        onHand, min, min.subtract(onHand)));
            }
        }
        low.sort(Comparator.comparing(LowStockItem::shortfall).reversed());
        if (low.size() > top) {
            low = low.subList(0, top);
        }
        log.info("tool=getLowStockProducts returned={} examined={} totalRules={}", low.size(), examined, totalRules);

        String note = "On-hand is the total across all warehouses, compared with each rule's minimum level.";
        if (totalRules > examined) {
            note += " Only the first " + examined + " of " + totalRules + " replenishment rules were checked.";
        }
        if (low.isEmpty()) {
            note += " No checked product is below its minimum.";
        }
        return new LowStockResult(low.size(), examined, totalRules, low, note);
    }

    /** Total on hand for a product across all locators, or null if it can't be read. */
    private BigDecimal totalOnHand(String token, int productId) {
        try {
                        JsonNode res = idempiere.queryAll(token, "m_storageonhand", "M_Product_ID eq " + productId,
                    "QtyOnHand", null, STORAGE_ROWS, 100);
            BigDecimal sum = BigDecimal.ZERO;
            for (JsonNode r : res.path("records")) {
                BigDecimal q = ToolSupport.decimalOrNull(r, "QtyOnHand");
                if (q != null) {
                    sum = sum.add(q);
                }
            }
            return sum;
        } catch (RuntimeException e) {
            log.warn("stock lookup failed for product {}: {}", productId, e.getMessage());
            return null;
        }
    }
}

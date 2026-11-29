package com.santhoshbalaguru.aiassistant.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.idempiere.JsonText;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

@Component
public class ProductTools {

    private static final Logger log = LoggerFactory.getLogger(ProductTools.class);

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 25;
    private static final String SELECT =
            "M_Product_ID,Value,Name,C_UOM_ID,IsStocked,ProductType,M_Product_Category_ID";

    private final IdempiereClient idempiere;

    public ProductTools(IdempiereClient idempiere) {
        this.idempiere = idempiere;
    }

    public record Product(int id, String searchKey, String name, String uom, Boolean stocked,
                          String productType, String category) {}

    public record Products(int returned, int totalMatching, List<Product> products) {}

    public record ProductSearchResult(int returned, int totalMatching, List<Product> products, String note) {}

    @Tool(name = "findProduct",
            description = "Searches products by name or search key (product code). Returns search key, name, "
                    + "unit of measure, whether it is a stocked item, product type and category. Use this "
                    + "when the user names a product and you need to confirm which one they mean. Only "
                    + "products the current user may see are returned.")
    public ProductSearchResult findProduct(
            @ToolParam(description = "Part of the product's name, or its exact search key.") String query,
            @ToolParam(description = "Maximum number of products to return, 1 to 25. Defaults to 10.",
                    required = false) Integer limit,
            ToolContext toolContext) {

        String token = (String) toolContext.getContext().get(ChatService.TOKEN_KEY);
        String q = ToolSupport.text(query);
        if (!ToolSupport.SAFE_TEXT.matcher(q).matches()) {
            return new ProductSearchResult(0, 0, List.of(),
                    "Provide a search text of up to 60 characters (letters, digits and . , & _ / - only).");
        }
        Products p = search(token, q, ToolSupport.limit(limit, DEFAULT_LIMIT, MAX_LIMIT));
        log.info("tool=findProduct returned={} total={}", p.returned(), p.totalMatching());

        String note = p.returned() == 0
                ? "No product matched. It may not exist, or it may be outside what this user can access."
                : (p.totalMatching() > p.returned() ? "More products matched than are shown; narrow the search." : null);
        return new ProductSearchResult(p.returned(), p.totalMatching(), p.products(), note);
    }

    /** Exact search-key match first, otherwise "name contains". Text must already be validated. */
    public Products search(String token, String text, int max) {
        Products exact = run(token, "Value eq '" + text + "'", max);
        if (exact.returned() > 0) {
            return exact;
        }
        return run(token, "contains(tolower(Name),'" + text.toLowerCase() + "')", max);
    }

    private Products run(String token, String filter, int max) {
        JsonNode res = idempiere.query(token, "m_product", filter, SELECT, "Name", max);
        List<Product> list = new ArrayList<>();
        for (JsonNode r : res.path("records")) {
            list.add(new Product(
                    ToolSupport.idOf(r, "M_Product_ID"),
                    JsonText.of(r, "Value"),
                    JsonText.of(r, "Name"),
                    JsonText.of(r, "C_UOM_ID"),
                    ToolSupport.boolOrNull(r, "IsStocked"),
                    JsonText.of(r, "ProductType"),
                    JsonText.of(r, "M_Product_Category_ID")));
        }
        return new Products(list.size(), res.path("row-count").asInt(list.size()), list);
    }
}

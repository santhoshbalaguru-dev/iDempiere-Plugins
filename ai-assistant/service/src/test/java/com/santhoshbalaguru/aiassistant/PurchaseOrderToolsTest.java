package com.santhoshbalaguru.aiassistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.santhoshbalaguru.aiassistant.chat.ChatService;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereClient;
import com.santhoshbalaguru.aiassistant.tools.*;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

class PurchaseOrderToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** One In Progress order; the server says 2 match in total. */
    private static final String IP_RESPONSE = """
            {"page-count":1,"records-size":1,"row-count":2,"records":[
              {"DocumentNo":"800001","DateOrdered":"2026-11-02","DatePromised":"2026-11-20",
               "C_BPartner_ID":{"id":118,"identifier":"Seed Farm Inc.","model-name":"c_bpartner"},
               "GrandTotal":1234.50,
               "C_Currency_ID":{"id":100,"identifier":"USD","model-name":"c_currency"},
               "DocStatus":{"id":"IP","identifier":"In Progress","model-name":"ad_ref_list"}}
            ]}""";

    /** One older Drafted order. */
    private static final String DR_RESPONSE = """
            {"page-count":1,"records-size":1,"row-count":1,"records":[
              {"DocumentNo":"800000","DateOrdered":"2026-10-01","GrandTotal":10.00}
            ]}""";

    private static final String EMPTY_RESPONSE = "{\"row-count\":0,\"records\":[]}";

    private static ToolContext ctx(String token) {
        return new ToolContext(Map.of(ChatService.TOKEN_KEY, token));
    }

    private static JsonNode json(String s) throws Exception {
        return MAPPER.readTree(s);
    }

    @Test
    void mapsRecordsAndForwardsTheUsersToken() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(eq("user-token"), eq("c_order"), contains("'IP'"), any(), any(), eq(5)))
                .thenReturn(json(IP_RESPONSE));
        when(client.query(eq("user-token"), eq("c_order"), contains("'DR'"), any(), any(), eq(5)))
                .thenReturn(json(EMPTY_RESPONSE));

        var tools = new PurchaseOrderTools(client);
        var result = tools.getPendingPurchaseOrders(5, null, ctx("user-token"));

        assertThat(result.returned()).isEqualTo(1);
        assertThat(result.totalMatching()).isEqualTo(2);
        var po = result.orders().get(0);
        assertThat(po.documentNo()).isEqualTo("800001");
        assertThat(po.vendor()).isEqualTo("Seed Farm Inc.");
        assertThat(po.status()).isEqualTo("In Progress");
        assertThat(po.currency()).isEqualTo("USD");
        assertThat(po.grandTotal()).isEqualByComparingTo(new BigDecimal("1234.50"));
        assertThat(result.note()).isNull();
    }

    @Test
    void defaultStatusQueriesDraftedAndInProgressOnly() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(any(), any(), any(), any(), any(), any())).thenReturn(json(EMPTY_RESPONSE));

        new PurchaseOrderTools(client).getPendingPurchaseOrders(null, null, ctx("t"));

        verify(client).query(eq("t"), eq("c_order"), contains("IsSOTrx eq false and DocStatus eq 'DR'"),
                any(), any(), any());
        verify(client).query(eq("t"), eq("c_order"), contains("IsSOTrx eq false and DocStatus eq 'IP'"),
                any(), any(), any());
        verify(client, times(2)).query(any(), any(), any(), any(), any(), any());
    }

    @Test
    void mergesStatusesNewestFirstAndSumsTotals() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(any(), any(), contains("'DR'"), any(), any(), any())).thenReturn(json(DR_RESPONSE));
        when(client.query(any(), any(), contains("'IP'"), any(), any(), any())).thenReturn(json(IP_RESPONSE));

        var result = new PurchaseOrderTools(client).getPendingPurchaseOrders(20, "pending", ctx("t"));

        assertThat(result.returned()).isEqualTo(2);
        assertThat(result.totalMatching()).isEqualTo(3);
        assertThat(result.orders()).extracting(PurchaseOrderTools.PurchaseOrderSummary::documentNo)
                .containsExactly("800001", "800000");
    }

    @Test
    void trimsMergedResultsToTheLimit() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(any(), any(), contains("'DR'"), any(), any(), any())).thenReturn(json(DR_RESPONSE));
        when(client.query(any(), any(), contains("'IP'"), any(), any(), any())).thenReturn(json(IP_RESPONSE));

        var result = new PurchaseOrderTools(client).getPendingPurchaseOrders(1, null, ctx("t"));

        assertThat(result.returned()).isEqualTo(1);
        assertThat(result.orders().get(0).documentNo()).isEqualTo("800001");
    }

    @Test
    void clampsTheLimit() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(any(), any(), any(), any(), any(), any())).thenReturn(json("{\"records\":[]}"));

        new PurchaseOrderTools(client).getPendingPurchaseOrders(10_000, null, ctx("t"));

        verify(client, times(2)).query(eq("t"), eq("c_order"), any(), any(), any(), eq(50));
    }

    @Test
    void zeroOrNegativeLimitFallsBackToTheDefault() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(any(), any(), any(), any(), any(), any())).thenReturn(json("{\"records\":[]}"));

        var tools = new PurchaseOrderTools(client);
        tools.getPendingPurchaseOrders(0, null, ctx("t"));
        tools.getPendingPurchaseOrders(-3, null, ctx("t"));

        verify(client, times(4)).query(eq("t"), eq("c_order"), any(), any(), any(), eq(20));
    }

    @Test
    void completedStatusQueriesCO() throws Exception {
        IdempiereClient client = mock(IdempiereClient.class);
        when(client.query(any(), any(), any(), any(), any(), any())).thenReturn(json(EMPTY_RESPONSE));

        new PurchaseOrderTools(client).getPendingPurchaseOrders(null, "Completed", ctx("t"));

        verify(client).query(eq("t"), eq("c_order"), contains("DocStatus eq 'CO'"), any(), any(), any());
        verify(client, times(1)).query(any(), any(), any(), any(), any(), any());
    }

    @Test
    void unknownStatusReturnsANoteWithoutCallingIdempiere() {
        IdempiereClient client = mock(IdempiereClient.class);

        var result = new PurchaseOrderTools(client).getPendingPurchaseOrders(null, "bogus", ctx("t"));

        assertThat(result.returned()).isZero();
        assertThat(result.orders()).isEmpty();
        assertThat(result.note()).contains("status must be one of");
        verifyNoInteractions(client);
    }
}
package dev.starterkit.integration;

import java.util.List;
import java.util.Optional;

import dev.starterkit.core.runtime.RequestIds;
import org.junit.jupiter.api.Test;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class HttpAndDataAdaptersTest {
    @Test
    void restClientUsesConfiguredOriginAndBindsJson() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://partner.example")
                .requestInterceptor(new PartnerRequestTrace());
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://partner.example/orders/1")).andExpect(method(HttpMethod.GET))
                .andExpect(header(RequestIds.HEADER, "trace-1"))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://partner.example/events")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"id\":1}")).andRespond(withNoContent());
        var client = new PartnerHttpClient(builder.build());
        try (var scope = RequestIds.open("trace-1")) {
            assertEquals(new Order(1), client.get("/orders/1", Order.class));
        }
        client.post("/events", new Order(1));
        assertThrows(IllegalArgumentException.class, () -> client.get("https://other.example/orders", Order.class));
        server.verify();
    }

    @Test
    void mongoUsesABoundedCopyOfTheOriginalQuery() {
        var operations = mock(MongoOperations.class);
        Query query = new Query();
        when(operations.find(any(Query.class), eq(Order.class))).thenReturn(List.of(new Order(1)));
        assertEquals(List.of(new Order(1)), new MongoDocuments(operations).find(query, Order.class, 4));
        verify(operations).find(argThat(copy -> copy != query && copy.getLimit() == 4), eq(Order.class));
        assertThrows(IllegalArgumentException.class, () -> new MongoDocuments(operations).find(query, Order.class, 0));
    }

    @Test
    void searchReturnsAnEmptyOptionalForAMissingProjection() {
        var operations = mock(ElasticsearchOperations.class);
        var index = new SearchIndex(operations);
        assertEquals(Optional.empty(), index.findById("missing", Order.class));
        verify(operations).get("missing", Order.class);
        assertThrows(IllegalArgumentException.class, () -> index.firstPage(null, Order.class, 101));
    }

    record Order(int id) {}
}

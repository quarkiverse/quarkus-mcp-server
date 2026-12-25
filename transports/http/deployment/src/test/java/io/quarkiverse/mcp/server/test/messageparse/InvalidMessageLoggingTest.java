package io.quarkiverse.mcp.server.test.messageparse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URI;
import java.util.Map;
import java.util.logging.Level;

import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.http.runtime.SseMcpMessageHandler;
import io.quarkiverse.mcp.server.http.runtime.StreamableHttpMcpMessageHandler;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.restassured.RestAssured;
import io.vertx.core.json.JsonObject;

/**
 * The body is controlled by the client, so a body that is not a JSON object must not result in a stack trace in the log.
 */
public class InvalidMessageLoggingTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withEmptyApplication()
            .setLogRecordPredicate(r -> r.getLevel().intValue() >= Level.WARNING.intValue()
                    && (StreamableHttpMcpMessageHandler.class.getName().equals(r.getLoggerName())
                            || SseMcpMessageHandler.class.getName().equals(r.getLoggerName())))
            .assertLogRecords(records -> {
                // Two invalid messages per transport
                assertEquals(4, records.size(), () -> "Unexpected log records: " + records);
                for (var record : records) {
                    assertEquals("Unable to parse the JSON message", ((ExtLogRecord) record).getFormattedMessage());
                    assertNull(record.getThrown());
                }
            });

    @Test
    public void testStreamableHttp() {
        URI endpoint = McpAssured.newConnectedStreamableClient().mcpEndpoint();
        for (String body : new String[] { "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]", "{\"jsonrpc\":" }) {
            String response = RestAssured.given()
                    .headers(Map.of("Accept", "application/json, text/event-stream"))
                    .body(body)
                    .post(endpoint)
                    .then()
                    .statusCode(200)
                    .extract().body().asString();
            assertEquals(JsonRpcErrorCodes.PARSE_ERROR,
                    new JsonObject(response).getJsonObject("error").getInteger("code"));
        }
    }

    @Test
    public void testSse() {
        URI endpoint = McpAssured.newConnectedSseClient().messageEndpoint();
        for (String body : new String[] { "[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]", "{\"jsonrpc\":" }) {
            RestAssured.given()
                    .body(body)
                    .post(endpoint)
                    .then()
                    .statusCode(200);
        }
    }

}

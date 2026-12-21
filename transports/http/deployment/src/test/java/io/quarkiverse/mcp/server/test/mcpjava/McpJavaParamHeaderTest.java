package io.quarkiverse.mcp.server.test.mcpjava;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mcpjava.server.tools.McpParamHeader;
import org.mcpjava.server.tools.Tool;
import org.mcpjava.server.tools.ToolArg;

import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.http.runtime.StreamableHttpMcpMessageHandler;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.restassured.RestAssured;
import io.vertx.core.MultiMap;
import io.vertx.core.json.JsonObject;

public class McpJavaParamHeaderTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class));

    @Test
    public void testInputSchemaContainsXMcpHeader() {
        McpStreamableTestClient client = McpAssured.newStreamableClient().setStateless().build().connect();
        client.when()
                .toolsList(tools -> {
                    JsonObject props = tools.findByName("query").inputSchema().getJsonObject("properties");
                    assertEquals("Region", props.getJsonObject("reg").getString("x-mcp-header"));
                    assertFalse(props.getJsonObject("value").containsKey("x-mcp-header"));
                })
                .thenAssertResults();
        client.disconnect();
    }

    @Test
    public void testHeaderValidation() {
        McpStreamableTestClient ok = McpAssured.newStreamableClient()
                .setStateless()
                .setAdditionalHeaders(m -> MultiMap.caseInsensitiveMultiMap().add("Mcp-Param-Region", "eu"))
                .build()
                .connect();
        ok.when()
                .toolsCall("query", Map.of("reg", "eu", "value", "x"), r -> {
                    assertFalse(r.isError());
                    assertEquals("eu:x", r.firstContent().asText().text());
                })
                .thenAssertResults();
        ok.disconnect();
    }

    @Test
    public void testMissingHeaderRejected() {
        McpStreamableTestClient client = McpAssured.newStreamableClient().setStateless().build().connect();
        JsonObject meta = new JsonObject()
                .put("io.modelcontextprotocol/protocolVersion", McpProtocolVersion.FIRST_STATELESS.version())
                .put("io.modelcontextprotocol/clientInfo", new JsonObject().put("name", "test-client").put("version", "1.0"))
                .put("io.modelcontextprotocol/clientCapabilities", new JsonObject());
        JsonObject message = new JsonObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "tools/call")
                .put("params", new JsonObject()
                        .put("name", "query")
                        .put("arguments", new JsonObject().put("reg", "eu").put("value", "x"))
                        .put("_meta", meta));
        RestAssured.given()
                .headers(Map.of(
                        "Accept", "application/json, text/event-stream",
                        StreamableHttpMcpMessageHandler.MCP_PROTOCOL_VERSION_HEADER,
                        McpProtocolVersion.FIRST_STATELESS.version(),
                        StreamableHttpMcpMessageHandler.MCP_METHOD_HEADER, "tools/call",
                        StreamableHttpMcpMessageHandler.MCP_NAME_HEADER, "query"))
                .body(message.encode())
                .post(client.mcpEndpoint())
                .then()
                .statusCode(400);
    }

    public static class MyTools {

        @Tool
        String query(@McpParamHeader("Region") @ToolArg(name = "reg") String region, String value) {
            return region + ":" + value;
        }
    }
}

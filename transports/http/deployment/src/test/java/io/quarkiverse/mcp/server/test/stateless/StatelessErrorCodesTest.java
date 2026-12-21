package io.quarkiverse.mcp.server.test.stateless;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.Elicitation;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.RequestUri;
import io.quarkiverse.mcp.server.Resource;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.Roots;
import io.quarkiverse.mcp.server.Sampling;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusUnitTest;
import io.restassured.RestAssured;
import io.vertx.core.json.JsonObject;

public class StatelessErrorCodesTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusUnitTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class, MyResources.class));

    @Test
    public void testMissingClientCapabilitySampling() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();

        client.when()
                .toolsCall("useSampling")
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, error.code());
                    assertTrue(error.message().contains("sampling"));
                    assertNotNull(error.data());
                    assertNotNull(error.data().getJsonObject("requiredCapabilities").getJsonObject("sampling"));
                })
                .send()
                .thenAssertResults();
        client.disconnect();
    }

    @Test
    public void testMissingClientCapabilityElicitation() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();

        client.when()
                .toolsCall("useElicitation")
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, error.code());
                    assertTrue(error.message().contains("elicitation"));
                    assertNotNull(error.data());
                    assertNotNull(error.data().getJsonObject("requiredCapabilities").getJsonObject("elicitation"));
                })
                .send()
                .thenAssertResults();
        client.disconnect();
    }

    @Test
    public void testMissingClientCapabilityRoots() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();

        client.when()
                .toolsCall("useRoots")
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, error.code());
                    assertTrue(error.message().contains("roots"));
                    assertNotNull(error.data());
                    assertNotNull(error.data().getJsonObject("requiredCapabilities").getJsonObject("roots"));
                })
                .send()
                .thenAssertResults();
        client.disconnect();
    }

    @Test
    public void testMissingClientCapabilityUsesBadRequestStatus() {
        // The stateless Streamable HTTP transport must respond with HTTP 400 Bad Request for a missing client
        // capability, in addition to the -32021 JSON-RPC error body (MCP spec 2026-07-28). A raw HTTP call is
        // used here because the MCP test client does not expose the HTTP status code
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build();

        JsonObject message = client.newRequest("tools/call")
                .put("params", new JsonObject().put("name", "useSampling").put("arguments", new JsonObject()));
        McpAssured.injectStatelessMeta(message);

        JsonObject response = new JsonObject(RestAssured.given()
                .when()
                .header("Accept", "application/json, text/event-stream")
                .header("Mcp-Method", "tools/call")
                .header("Mcp-Name", "useSampling")
                .header("Mcp-Protocol-Version", McpProtocolVersion.FIRST_STATELESS.version())
                .body(message.encode())
                .post(client.mcpEndpoint())
                .then()
                .statusCode(400)
                .extract().body().asString());

        JsonObject error = response.getJsonObject("error");
        assertNotNull(error, "A missing client capability must produce a JSON-RPC error");
        assertEquals(JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, error.getInteger("code"));
        assertTrue(error.getString("message").contains("sampling"));
        assertNotNull(error.getJsonObject("data").getJsonObject("requiredCapabilities").getJsonObject("sampling"));
    }

    @Test
    public void testUnsupportedProtocolVersionEchoesRequestId() {
        // An UnsupportedProtocolVersionError must echo the id of the originating request, like any other JSON-RPC
        // error response. A raw HTTP call is used here because the MCP test client cannot send an unsupported
        // protocol version. The "server/discover" method is always routed to the stateless branch, regardless of
        // the requested version
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build();

        String unsupportedVersion = "v999.0.0";
        JsonObject message = new JsonObject()
                .put("jsonrpc", "2.0")
                .put("id", 301)
                .put("method", "server/discover")
                .put("params", new JsonObject()
                        .put("_meta", new JsonObject()
                                // Must mirror the header value, otherwise the header mismatch check kicks in first
                                .put("io.modelcontextprotocol/protocolVersion", unsupportedVersion)
                                .put("io.modelcontextprotocol/clientInfo", new JsonObject()
                                        .put("name", "test-client")
                                        .put("version", "1.0"))
                                .put("io.modelcontextprotocol/clientCapabilities", new JsonObject())));

        JsonObject response = new JsonObject(RestAssured.given()
                .when()
                .header("Accept", "application/json, text/event-stream")
                .header("Mcp-Method", "server/discover")
                .header("Mcp-Protocol-Version", unsupportedVersion)
                .body(message.encode())
                .post(client.mcpEndpoint())
                .then()
                .statusCode(400)
                .extract().body().asString());

        assertEquals(301, response.getInteger("id"),
                "An unsupported protocol version error must echo the request id");

        JsonObject error = response.getJsonObject("error");
        assertNotNull(error, "An unsupported protocol version must produce a JSON-RPC error");
        assertEquals(JsonRpcErrorCodes.UNSUPPORTED_PROTOCOL_VERSION, error.getInteger("code"));
        assertEquals(unsupportedVersion, error.getJsonObject("data").getString("requested"));
        assertTrue(error.getJsonObject("data").getJsonArray("supported")
                .contains(McpProtocolVersion.FIRST_STATELESS.version()));
    }

    @Test
    public void testResourceNotFoundUsesInvalidParams() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();

        client.when()
                .resourcesRead("file:///nonexistent")
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code());
                    assertEquals("Resource not found: file:///nonexistent", error.message());
                    assertNull(error.data());
                })
                .send()
                .thenAssertResults();
        client.disconnect();
    }

    public static class MyTools {

        @Tool
        String useSampling(Sampling sampling) {
            sampling.requestBuilder();
            return "unreachable";
        }

        @Tool
        String useElicitation(Elicitation elicitation) {
            elicitation.requestBuilder();
            return "unreachable";
        }

        @Tool
        String useRoots(Roots roots) {
            roots.list();
            return "unreachable";
        }
    }

    public static class MyResources {

        @Resource(uri = "file:///project/alpha")
        ResourceResponse alpha(RequestUri uri) {
            return new ResourceResponse(List.of(new TextResourceContents(uri.value(), "content", null)));
        }
    }
}

package io.quarkiverse.mcp.server.test.tools.guardrails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Map;

import jakarta.inject.Singleton;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.ClientCapability;
import io.quarkiverse.mcp.server.DestructiveConfirmGuardrail;
import io.quarkiverse.mcp.server.ElicitationResponse;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.Tool.Annotations;
import io.quarkiverse.mcp.server.ToolGuardrails;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Context;
import io.vertx.core.json.JsonObject;

public class DestructiveConfirmGuardrailTest extends McpServerTest {

    private static final String LONG_NAME = "long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-long-name-end";

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.tools.destructive-confirm.enabled", "true")
            .overrideConfigKey("quarkus.mcp.server.support-multi-server-bindings", "true")
            .overrideConfigKey("quarkus.mcp.server.secondary.http.root-path", "/secondary/mcp")
            .overrideConfigKey("quarkus.mcp.server.tools.name-max-length", "256")
            .overrideConfigKey("quarkus.mcp.server.elicitation.default-timeout", "2s")
            .withApplicationRoot(root -> root.addClass(MyTools.class));

    @Test
    public void testStatelessElicitation() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build()
                .connect();

        // The first call must not run the tool but ask for confirmation via MRTR
        client.when()
                .toolsCall("delete")
                .withArguments(Map.of("name", "foo"))
                .withRawAssert(response -> {
                    JsonObject result = response.getJsonObject("result");
                    assertNotNull(result);
                    assertEquals("input_required", result.getString("resultType"));

                    JsonObject confirmation = result.getJsonObject("inputRequests").getJsonObject("destructiveConfirm");
                    assertNotNull(confirmation);
                    assertEquals("elicitation/create", confirmation.getString("method"));
                    JsonObject params = confirmation.getJsonObject("params");
                    assertEquals("form", params.getString("mode"));
                    assertTrue(params.getString("message").contains("delete"));
                    JsonObject schema = params.getJsonObject("requestedSchema");
                    assertEquals("boolean",
                            schema.getJsonObject("properties").getJsonObject("confirm").getString("type"));
                    assertEquals("confirm", schema.getJsonArray("required").getString(0));
                })
                .send()
                .thenAssertResults();

        // Accepting the confirmation lets the call proceed
        client.when()
                .toolsCall("delete")
                .withArguments(Map.of("name", "foo"))
                .withInputResponses(new JsonObject()
                        .put("destructiveConfirm", new JsonObject()
                                .put("action", "accept")
                                .put("content", new JsonObject().put("confirm", true))))
                .withAssert(response -> {
                    assertFalse(response.isError());
                    assertEquals("deleted:foo", response.firstContent().asText().text());
                })
                .send()
                .thenAssertResults();

        // Declining refuses the call
        client.when()
                .toolsCall("delete")
                .withArguments(Map.of("name", "foo"))
                .withInputResponses(new JsonObject()
                        .put("destructiveConfirm", new JsonObject()
                                .put("action", "decline")))
                .withAssert(response -> {
                    assertTrue(response.isError());
                    assertEquals("User declined", response.firstContent().asText().text());
                })
                .send()
                .thenAssertResults();

        // Accepting without confirming also refuses the call
        client.when()
                .toolsCall("delete")
                .withArguments(Map.of("name", "foo"))
                .withInputResponses(new JsonObject()
                        .put("destructiveConfirm", new JsonObject()
                                .put("action", "accept")
                                .put("content", new JsonObject().put("confirm", false))))
                .withAssert(response -> {
                    assertTrue(response.isError());
                    assertEquals("User declined", response.firstContent().asText().text());
                })
                .send()
                .thenAssertResults();

        // Accepting without any content is treated as a decline
        client.when()
                .toolsCall("delete")
                .withArguments(Map.of("name", "foo"))
                .withInputResponses(new JsonObject()
                        .put("destructiveConfirm", new JsonObject()
                                .put("action", "accept")))
                .withAssert(response -> {
                    assertTrue(response.isError());
                    assertEquals("User declined", response.firstContent().asText().text());
                })
                .send()
                .thenAssertResults();

        client.disconnect();
    }

    @Test
    public void testStatefulElicitation() throws InterruptedException {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build()
                .connect();

        JsonObject request = client.newRequest("tools/call")
                .put("params", new JsonObject()
                        .put("name", "delete")
                        .put("arguments", new JsonObject().put("name", "bar")));
        client.sendAndForget(request);

        JsonObject elicitation = client.waitForRequests(1).requests().get(0);
        assertEquals("elicitation/create", elicitation.getString("method"));
        JsonObject params = elicitation.getJsonObject("params");
        assertEquals("form", params.getString("mode"));
        assertTrue(params.getString("message").contains("delete"));
        assertFalse(params.getString("message").contains("bar"));
        assertEquals("boolean",
                params.getJsonObject("requestedSchema").getJsonObject("properties").getJsonObject("confirm")
                        .getString("type"));

        client.sendAndForget(new JsonObject()
                .put("jsonrpc", "2.0")
                .put("result", new JsonObject()
                        .put("action", ElicitationResponse.Action.ACCEPT.toString().toLowerCase(Locale.ROOT))
                        .put("content", new JsonObject().put("confirm", true)))
                .put("id", elicitation.getLong("id")));

        JsonObject response = client.waitForResponse(request);
        JsonObject result = response.getJsonObject("result");
        assertNotNull(result);
        assertFalse(result.getBoolean("isError"));
        assertEquals("deleted:bar", result.getJsonArray("content").getJsonObject(0).getString("text"));

        client.disconnect();
    }

    @Test
    public void testEnablementIsPerServerAndExplicitRegistrationStillWorks() {
        McpStreamableTestClient otherServer = McpAssured.newStreamableClient()
                .setMcpPath("/secondary/mcp")
                .setStateless()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build().connect();
        Map<String, Object> args = Map.of("name", "sample");
        otherServer.when().toolsCall("delete", args, response -> {
            assertFalse(response.isError());
            assertEquals("deleted:sample", response.firstContent().asText().text());
        }).thenAssertResults();
        otherServer.when().toolsCall("explicit")
                .withArguments(args)
                .withRawAssert(response -> {
                    JsonObject result = response.getJsonObject("result");
                    assertEquals("input_required", result.getString("resultType"));
                    assertTrue(result.getJsonObject("inputRequests").containsKey("destructiveConfirm"));
                }).send().thenAssertResults();
        otherServer.disconnect();
    }

    @Test
    public void testConfirmationPromptIsBoundedAndOmitsArguments() {
        McpStreamableTestClient client = statelessClient();
        String text = "sample-value".repeat(100);
        client.when().toolsCall(LONG_NAME)
                .withArguments(Map.of("name", text))
                .withRawAssert(response -> {
                    String message = response.getJsonObject("result").getJsonObject("inputRequests")
                            .getJsonObject("destructiveConfirm").getJsonObject("params").getString("message");
                    assertTrue(message.contains("long-name"));
                    assertTrue(message.contains("..."));
                    assertFalse(message.contains("sample-value"));
                    assertFalse(message.contains(LONG_NAME));
                    assertTrue(message.length() < 180);
                }).send().thenAssertResults();
        client.disconnect();
    }

    @Test
    public void testReactiveToolResumesOnEventLoop() throws InterruptedException {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build().connect();
        JsonObject request = client.newRequest("tools/call")
                .put("params", new JsonObject().put("name", "reactive"));
        client.sendAndForget(request);
        JsonObject elicitation = client.waitForRequests(1).requests().get(0);
        client.sendAndForget(new JsonObject().put("jsonrpc", "2.0")
                .put("result", new JsonObject().put("action", "accept")
                        .put("content", new JsonObject().put("confirm", true)))
                .put("id", elicitation.getLong("id")));
        JsonObject result = client.waitForResponse(request).getJsonObject("result");
        assertFalse(result.getBoolean("isError"));
        assertEquals("event-loop", result.getJsonArray("content").getJsonObject(0).getString("text"));
        client.disconnect();
    }

    @Test
    public void testConfirmationTimeoutIsAToolError() throws InterruptedException {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build().connect();
        JsonObject request = client.newRequest("tools/call")
                .put("params", new JsonObject().put("name", "reactive"));
        client.sendAndForget(request);
        assertEquals("elicitation/create", client.waitForRequests(1).requests().get(0).getString("method"));
        JsonObject result = client.waitForResponse(request).getJsonObject("result");
        assertNotNull(result);
        assertTrue(result.getBoolean("isError"));
        assertEquals("User confirmation timed out", result.getJsonArray("content").getJsonObject(0).getString("text"));
        client.disconnect();
    }

    private static McpStreamableTestClient statelessClient() {
        return McpAssured.newStreamableClient().setStateless()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build().connect();
    }

    @Test
    public void testClientWithoutElicitationIsRefused() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();

        client.when()
                .toolsCall("delete")
                .withArguments(Map.of("name", "foo"))
                .withAssert(response -> {
                    assertTrue(response.isError());
                    assertEquals("Tool needs user confirmation, but the client does not support elicitation",
                            response.firstContent().asText().text());
                })
                .send()
                .thenAssertResults();

        client.disconnect();
    }

    @Test
    public void testNonDestructiveToolsAreNotConfirmed() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .setClientCapabilities(new ClientCapability(ClientCapability.ELICITATION, Map.of()))
                .build()
                .connect();

        client.when()
                .toolsCall("write", Map.of("name", "foo"), response -> {
                    assertFalse(response.isError());
                    assertEquals("written:foo", response.firstContent().asText().text());
                })
                .toolsCall("read", Map.of("name", "foo"), response -> {
                    assertFalse(response.isError());
                    assertEquals("read:foo", response.firstContent().asText().text());
                })
                .toolsCall("echo", Map.of("name", "foo"), response -> {
                    assertFalse(response.isError());
                    assertEquals("echo:foo", response.firstContent().asText().text());
                })
                .thenAssertResults();

        client.disconnect();
    }

    @Singleton
    public static class MyTools {

        @McpServer(McpServer.DEFAULT)
        @McpServer("secondary")
        @Tool(annotations = @Annotations(destructiveHint = true))
        String delete(String name) {
            return "deleted:" + name;
        }

        @Tool(name = LONG_NAME, annotations = @Annotations(destructiveHint = true))
        String longName(String name) {
            return name;
        }

        @Tool(annotations = @Annotations(title = "Reactive example"))
        Uni<String> reactive() {
            return Uni.createFrom().item(Context.isOnEventLoopThread() ? "event-loop" : "other-thread");
        }

        @McpServer("secondary")
        @ToolGuardrails(input = DestructiveConfirmGuardrail.class)
        @Tool(annotations = @Annotations(destructiveHint = true))
        String explicit(String name) {
            return name;
        }

        @Tool(annotations = @Annotations(destructiveHint = false))
        String write(String name) {
            return "written:" + name;
        }

        @Tool(annotations = @Annotations(readOnlyHint = true, destructiveHint = true))
        String read(String name) {
            return "read:" + name;
        }

        @Tool
        String echo(String name) {
            return "echo:" + name;
        }

    }

}

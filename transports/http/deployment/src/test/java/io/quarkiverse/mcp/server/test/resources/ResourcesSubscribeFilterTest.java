package io.quarkiverse.mcp.server.test.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.FilterContext;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.RequestUri;
import io.quarkiverse.mcp.server.Resource;
import io.quarkiverse.mcp.server.ResourceFilter;
import io.quarkiverse.mcp.server.ResourceManager.ResourceInfo;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.runtime.Messages;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonObject;

public class ResourcesSubscribeFilterTest extends McpServerTest {

    private static final String VISIBLE = "file:///visible.txt";
    private static final String HIDDEN = "file:///hidden.txt";

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyResources.class, HideFilter.class));

    @Test
    public void testSubscribeToHiddenResource() {
        McpStreamableTestClient client = McpAssured.newConnectedStreamableClient();
        client.when()
                .message(Messages.newRequest(1, McpMethod.RESOURCES_SUBSCRIBE.jsonRpcName(),
                        new JsonObject().put("uri", HIDDEN)))
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.RESOURCE_NOT_FOUND, error.code());
                    assertEquals("Resource not found: " + HIDDEN, error.message());
                })
                .send()
                .thenAssertResults();
    }

    @Test
    public void testUnsubscribeFromHiddenResource() {
        McpStreamableTestClient client = McpAssured.newConnectedStreamableClient();
        client.when()
                .message(Messages.newRequest(2, McpMethod.RESOURCES_UNSUBSCRIBE.jsonRpcName(),
                        new JsonObject().put("uri", HIDDEN)))
                .withErrorAssert(error -> {
                    assertEquals(JsonRpcErrorCodes.RESOURCE_NOT_FOUND, error.code());
                    assertEquals("Resource not found: " + HIDDEN, error.message());
                })
                .send()
                .thenAssertResults();
    }

    @Test
    public void testSubscribeAndUnsubscribeVisibleResource() {
        McpStreamableTestClient client = McpAssured.newConnectedStreamableClient();
        client.when()
                .message(Messages.newRequest(3, McpMethod.RESOURCES_SUBSCRIBE.jsonRpcName(),
                        new JsonObject().put("uri", VISIBLE)))
                .withAssert(response -> assertEquals(new JsonObject(), response.getJsonObject("result")))
                .send()
                .message(Messages.newRequest(4, McpMethod.RESOURCES_UNSUBSCRIBE.jsonRpcName(),
                        new JsonObject().put("uri", VISIBLE)))
                .withAssert(response -> assertEquals(new JsonObject(), response.getJsonObject("result")))
                .send()
                .thenAssertResults();
    }

    public static class MyResources {

        @Resource(uri = VISIBLE)
        TextResourceContents visible(RequestUri uri) {
            return TextResourceContents.create(uri.value(), "visible");
        }

        @Resource(uri = HIDDEN)
        TextResourceContents hidden(RequestUri uri) {
            return TextResourceContents.create(uri.value(), "hidden");
        }
    }

    public static class HideFilter implements ResourceFilter {

        @Override
        public boolean test(ResourceInfo resource, FilterContext context) {
            return !resource.uri().equals(HIDDEN);
        }
    }

}

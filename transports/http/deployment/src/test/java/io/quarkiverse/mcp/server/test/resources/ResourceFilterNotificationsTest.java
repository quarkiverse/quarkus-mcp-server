package io.quarkiverse.mcp.server.test.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.FilterContext;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.RequestUri;
import io.quarkiverse.mcp.server.Resource;
import io.quarkiverse.mcp.server.ResourceFilter;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceManager.ResourceInfo;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.runtime.Messages;
import io.quarkiverse.mcp.server.runtime.ResourceSubscriptions;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

public class ResourceFilterNotificationsTest extends McpServerTest {

    private static final String VISIBLE = "file:///visible.txt";
    private static final String HIDDEN = "file:///hidden.txt";

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyResources.class, ToggleFilter.class));

    @Inject
    ResourceManager resourceManager;

    @Inject
    ToggleFilter filter;

    @Inject
    ResourceSubscriptions subscriptions;

    @BeforeEach
    public void resetFilter() {
        filter.hide = false;
    }

    @Test
    public void testStatefulUpdateFilteredAfterVisibilityChange() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setOpenSubsidiarySse(true)
                .build()
                .connect();
        // Wait for the subsidiary SSE debug log notification
        client.waitForNotifications(1);
        subscribe(client, HIDDEN);

        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        assertEquals(2, client.waitForNotifications(2).notifications().size());

        filter.hide = true;
        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        assertNoNotification(client, 2);

        // The subscription is retained; updates resume when the resource becomes visible again.
        filter.hide = false;
        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        List<JsonObject> notifications = client.waitForNotifications(3).notifications();
        assertEquals(HIDDEN, notifications.get(2).getJsonObject("params").getString("uri"));

        client.disconnect();
    }

    @Test
    public void testStatelessUpdateFilteredAfterVisibilityChange() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();
        listen(client, new JsonArray().add(HIDDEN));
        client.waitForNotifications(1);

        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        assertEquals(2, client.waitForNotifications(2).notifications().size());

        filter.hide = true;
        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        assertNoNotification(client, 2);

        client.disconnect();
    }

    @Test
    public void testListenFiltersHiddenResourceSubscriptions() {
        filter.hide = true;
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .build()
                .connect();
        listen(client, new JsonArray().add(VISIBLE).add(HIDDEN));
        List<JsonObject> notifications = client.waitForNotifications(1).notifications();
        JsonObject acknowledged = notifications.get(0)
                .getJsonObject("params")
                .getJsonObject("notifications");
        JsonArray resourceSubscriptions = acknowledged.getJsonArray("resourceSubscriptions");
        assertEquals(List.of(VISIBLE), resourceSubscriptions.getList());

        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        resourceManager.getResource(VISIBLE).sendUpdateAndForget();
        notifications = client.waitForNotifications(2).notifications();
        assertEquals(VISIBLE, notifications.get(1).getJsonObject("params").getString("uri"));

        client.disconnect();
    }

    @Test
    public void testUnsubscribeAfterResourceHiddenRemovesSubscription() {
        McpStreamableTestClient client = McpAssured.newConnectedStreamableClient();
        subscribe(client, HIDDEN);
        assertFalse(subscriptions.subscribers(HIDDEN).isEmpty());

        filter.hide = true;
        client.when()
                .message(Messages.newRequest(2, McpMethod.RESOURCES_UNSUBSCRIBE.jsonRpcName(),
                        new JsonObject().put("uri", HIDDEN)))
                .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.RESOURCE_NOT_FOUND, error.code()))
                .send()
                .thenAssertResults();

        assertTrue(subscriptions.subscribers(HIDDEN).isEmpty());

        filter.hide = false;
        resourceManager.getResource(HIDDEN).sendUpdateAndForget();
        assertNoNotification(client, 0);

        client.disconnect();
    }

    private static JsonObject listen(McpStreamableTestClient client, JsonArray resourceSubscriptions) {
        JsonObject listenRequest = client.newRequest(McpMethod.SUBSCRIPTIONS_LISTEN.jsonRpcName());
        listenRequest.put("params", new JsonObject()
                .put("notifications", new JsonObject().put("resourceSubscriptions", resourceSubscriptions)));
        McpAssured.injectStatelessMeta(listenRequest);
        client.sendAndForget(listenRequest);
        return listenRequest;
    }

    private static void subscribe(McpStreamableTestClient client, String uri) {
        JsonObject subscribe = client.newRequest(McpMethod.RESOURCES_SUBSCRIBE.jsonRpcName())
                .put("params", new JsonObject().put("uri", uri));
        client.sendAndForget(subscribe);
        client.waitForResponse(subscribe);
    }

    private static void assertNoNotification(McpStreamableTestClient client, int expectedCount) {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertEquals(expectedCount, client.snapshot().notifications().size());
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

    @Singleton
    public static class ToggleFilter implements ResourceFilter {

        volatile boolean hide;

        @Override
        public boolean test(ResourceInfo resource, FilterContext context) {
            return !resource.uri().equals(HIDDEN) || !hide;
        }
    }

}

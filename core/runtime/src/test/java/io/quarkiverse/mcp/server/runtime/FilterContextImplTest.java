package io.quarkiverse.mcp.server.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.quarkiverse.mcp.server.InitialRequest;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.MetaKey;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;

public class FilterContextImplTest {

    @Test
    public void testIllegalArguments() {
        assertThrows(NullPointerException.class, () -> FilterContextImpl.of(McpMethod.TOOLS_CALL, new JsonObject(), null));
        // A request without a connection must be rejected
        assertThrows(NullPointerException.class, () -> FilterContextImpl.of(McpMethod.TOOLS_CALL, new JsonObject(),
                new McpRequest() {

                    @Override
                    public String serverName() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public Sender sender() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public SecuritySupport securitySupport() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public JsonObject message() {
                        return new JsonObject();
                    }

                    @Override
                    public ContextSupport contextSupport() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void prepareTracing(McpTracing mcpTracing, McpMethod method, JsonObject message,
                            InitialRequest.Transport transport) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void setTracingErrorResponse(boolean toolError, Integer jsonRpcErrorCode, String errorMessage) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void endTracing(Throwable error) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public McpRequestContext activateRequestContext() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void contextStart() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void contextEnd(Throwable error) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public McpConnectionBase connection() {
                        return null;
                    }

                    @Override
                    public McpProtocolVersion protocolVersion() {
                        throw new UnsupportedOperationException();
                    }

                }));
        assertThrows(NullPointerException.class,
                () -> FilterContextImpl.ofNotification(McpMethod.NOTIFICATIONS_RESOURCES_UPDATED, null, null));
    }

    @Test
    public void testOf() {
        McpConnectionBase connection = testConnection("test-server");
        FilterContextImpl filterContext = FilterContextImpl.of(McpMethod.TOOLS_CALL, new JsonObject(),
                new McpRequest() {

                    // of() must not need anything but the connection
                    @Override
                    public String serverName() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public Sender sender() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public SecuritySupport securitySupport() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public JsonObject message() {
                        return new JsonObject();
                    }

                    @Override
                    public ContextSupport contextSupport() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void prepareTracing(McpTracing mcpTracing, McpMethod method, JsonObject message,
                            InitialRequest.Transport transport) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void setTracingErrorResponse(boolean toolError, Integer jsonRpcErrorCode, String errorMessage) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void endTracing(Throwable error) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public McpRequestContext activateRequestContext() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void contextStart() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void contextEnd(Throwable error) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public McpConnectionBase connection() {
                        return connection;
                    }

                    @Override
                    public McpProtocolVersion protocolVersion() {
                        throw new UnsupportedOperationException();
                    }

                });
        assertEquals(connection, filterContext.connection());
        // The server name is derived from the connection
        assertEquals("test-server", filterContext.serverName());
        assertNull(filterContext.meta().getValue(MetaKey.of("foo")));
    }

    @Test
    public void testOfNotification() {
        McpConnectionBase connection = testConnection("test-server");
        FilterContextImpl filterContext = FilterContextImpl.ofNotification(McpMethod.NOTIFICATIONS_RESOURCES_UPDATED,
                null, connection);
        assertEquals(connection, filterContext.connection());
        assertEquals("test-server", filterContext.serverName());
        assertNull(filterContext.requestId());
        assertNotNull(filterContext.meta());
        assertNull(filterContext.meta().getValue(MetaKey.of("foo")));
    }

    static McpConnectionBase testConnection(String serverName) {
        // The transient constructor path never reads the server config
        return new McpConnectionBase("1", null, serverName, new TrafficListeners(List.of()), true) {

            @Override
            public Future<Void> send(JsonObject message) {
                throw new UnsupportedOperationException();
            }
        };
    }

}

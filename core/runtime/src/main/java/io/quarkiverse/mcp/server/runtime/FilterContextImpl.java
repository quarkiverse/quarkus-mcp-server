package io.quarkiverse.mcp.server.runtime;

import java.util.Objects;

import io.quarkiverse.mcp.server.FilterContext;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.McpMethod;
import io.quarkiverse.mcp.server.Meta;
import io.quarkiverse.mcp.server.RequestId;
import io.vertx.core.json.JsonObject;

final class FilterContextImpl implements FilterContext {

    static FilterContextImpl of(McpMethod method, JsonObject message, McpRequest mcpRequest) {
        Objects.requireNonNull(mcpRequest);
        return new FilterContextImpl(method, message, mcpRequest.connection());
    }

    /**
     * Creates a context for a server-initiated notification, where no request is available.
     */
    static FilterContextImpl ofNotification(McpMethod method, JsonObject message, McpConnectionBase connection) {
        return new FilterContextImpl(method, message, connection);
    }

    final McpMethod method;
    final JsonObject message;
    final McpConnection connection;

    private FilterContextImpl(McpMethod method, JsonObject message, McpConnection connection) {
        this.method = Objects.requireNonNull(method);
        this.message = message;
        this.connection = Objects.requireNonNull(connection);
    }

    @Override
    public McpMethod method() {
        return method;
    }

    @Override
    public McpConnection connection() {
        return connection;
    }

    /**
     * @return the name of the server configuration the connection belongs to
     */
    String serverName() {
        return connection.serverName();
    }

    @Override
    public Meta meta() {
        return message != null ? MetaImpl.from(Messages.getParams(message)) : MetaImpl.from(null);
    }

    @Override
    public RequestId requestId() {
        return message != null ? new RequestId(Messages.getId(message)) : null;
    }

}

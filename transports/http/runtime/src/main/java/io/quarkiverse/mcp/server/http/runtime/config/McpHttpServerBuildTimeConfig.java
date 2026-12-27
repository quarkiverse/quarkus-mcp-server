package io.quarkiverse.mcp.server.http.runtime.config;

import io.smallrye.config.WithDefault;

public interface McpHttpServerBuildTimeConfig {

    /**
     * HTTP transport configuration.
     */
    Http http();

    public interface Http {

        /**
         * Enable HTTP transport.
         */
        @WithDefault("true")
        boolean enabled();

        /**
         * The MCP endpoint (as defined in the specification `2025-03-26`) is exposed at `\{rootPath}`. By default, it's `/mcp`.
         *
         * The SSE endpoint (as defined in the specification `2024-11-05`) is exposed at `\{rootPath}/sse`. By default, it's
         * `/mcp/sse`.
         *
         * @asciidoclet
         */
        @WithDefault("/mcp")
        String rootPath();

        /**
         * The SSE endpoint (as defined in the specification `2024-11-05`) sends a message endpoint as the first event to
         * the client. And the client should use this endpoint for all subsequent requests.
         */
        MessageEndpoint messageEndpoint();

        /**
         * MCP Server Card configuration.
         */
        ServerCard serverCard();

        public interface MessageEndpoint {

            /**
             * If set to true then the query params from the initial HTTP request should be included in the message endpoint.
             */
            @WithDefault("false")
            boolean includeQueryParams();

        }

        public interface ServerCard {

            /**
             * If set to `true` then an MCP Server Card (SEP-2127) is served at `\{rootPath}/server-card`, i.e.
             * `/mcp/server-card` by default.
             *
             * The card is built from the server info and the supported protocol versions. It does not list tools, prompts
             * or resources.
             *
             * @asciidoclet
             */
            @WithDefault("false")
            boolean enabled();

        }

    }

}

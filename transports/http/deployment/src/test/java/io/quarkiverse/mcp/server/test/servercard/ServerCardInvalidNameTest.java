package io.quarkiverse.mcp.server.test.servercard;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkiverse.mcp.server.test.servercard.ServerCardTest.MyTools;
import io.quarkus.runtime.util.ExceptionUtil;
import io.quarkus.test.QuarkusExtensionTest;

public class ServerCardInvalidNameTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class))
            .overrideConfigKey("quarkus.mcp.server.http.server-card.enabled", "true")
            // The server info name is not in reverse-DNS format and no card name is set
            .overrideConfigKey("quarkus.mcp.server.server-info.name", "weather")
            .overrideConfigKey("quarkus.mcp.server.server-info.description", "Forecasts for any city")
            .assertException(t -> {
                Throwable rootCause = ExceptionUtil.getRootCause(t);
                assertTrue(rootCause instanceof IllegalStateException, rootCause.toString());
                assertTrue(rootCause.getMessage().startsWith("Invalid MCP Server Card name [weather]"),
                        rootCause.getMessage());
                assertTrue(rootCause.getMessage().endsWith("set quarkus.mcp.server.http.server-card.name"),
                        rootCause.getMessage());
            });

    @Test
    public void test() {
        fail();
    }

}

package io.quarkiverse.mcp.server.test.servercard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkiverse.mcp.server.test.servercard.ServerCardTest.MyTools;
import io.quarkus.runtime.util.ExceptionUtil;
import io.quarkus.test.QuarkusExtensionTest;

public class ServerCardMissingDescriptionTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class))
            .overrideConfigKey("quarkus.mcp.server.http.server-card.enabled", "true")
            .overrideConfigKey("quarkus.mcp.server.http.server-card.name", "io.github.example/weather")
            .assertException(t -> {
                Throwable rootCause = ExceptionUtil.getRootCause(t);
                assertEquals("The MCP Server Card requires a description; set quarkus.mcp.server.server-info.description",
                        rootCause.getMessage());
            });

    @Test
    public void test() {
        fail();
    }

}

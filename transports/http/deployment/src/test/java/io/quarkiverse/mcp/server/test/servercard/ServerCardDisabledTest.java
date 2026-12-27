package io.quarkiverse.mcp.server.test.servercard;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkiverse.mcp.server.test.servercard.ServerCardTest.MyTools;
import io.quarkus.test.QuarkusExtensionTest;
import io.restassured.RestAssured;

public class ServerCardDisabledTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class))
            .overrideConfigKey("quarkus.mcp.server.server-info.description", "Forecasts for any city");

    @Test
    public void testNoServerCardByDefault() {
        RestAssured.get(testUri.resolve("/mcp/server-card")).then().statusCode(404);
    }

}

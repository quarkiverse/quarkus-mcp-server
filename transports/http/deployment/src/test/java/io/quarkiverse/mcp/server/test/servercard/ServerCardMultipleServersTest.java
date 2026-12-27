package io.quarkiverse.mcp.server.test.servercard;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;

import jakarta.inject.Singleton;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.Implementation;
import io.quarkiverse.mcp.server.InitialResponseInfo;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.restassured.RestAssured;
import io.vertx.core.json.JsonObject;

public class ServerCardMultipleServersTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class, BravoInfo.class))
            .overrideConfigKey("quarkus.mcp.server.http.root-path", "/alpha/mcp")
            .overrideConfigKey("quarkus.mcp.server.bravo.http.root-path", "/bravo/mcp")
            .overrideConfigKey("quarkus.mcp.server.bravo.http.server-card.enabled", "true")
            .overrideConfigKey("quarkus.mcp.server.bravo.http.server-card.name", "io.github.example/bravo")
            .overrideConfigKey("quarkus.mcp.server.bravo.server-info.description", "Bravo from config");

    @Test
    public void testServerCardPerServer() {
        // Not enabled for the default server
        RestAssured.get(testUri.resolve("/alpha/mcp/server-card")).then().statusCode(404);

        JsonObject card = new JsonObject(RestAssured.get(testUri.resolve("/bravo/mcp/server-card"))
                .then()
                .statusCode(200)
                .extract().asString());
        assertEquals("io.github.example/bravo", card.getString("name"));
        // InitialResponseInfo wins over config, as in the initialize response
        assertEquals("3.0.0", card.getString("version"));
        assertEquals("Bravo from a bean", card.getString("description"));
        assertEquals(testUri.getScheme() + "://" + testUri.getAuthority() + "/bravo/mcp",
                card.getJsonArray("remotes").getJsonObject(0).getString("url"));

        McpAssured.newStreamableClient()
                .setMcpPath("/bravo/mcp")
                .build()
                .connect(initResult -> {
                    assertEquals(card.getString("version"), initResult.serverVersion());
                    assertEquals(card.getString("description"), initResult.implementation().description());
                }).disconnect();
    }

    public static class MyTools {

        @Tool
        String alpha() {
            return "alpha";
        }

        @McpServer("bravo")
        @Tool
        String bravo() {
            return "bravo";
        }

    }

    @Singleton
    public static class BravoInfo implements InitialResponseInfo {

        @Override
        public Optional<Implementation> implementation(String serverName) {
            if ("bravo".equals(serverName)) {
                return Optional.of(new Implementation("bravo", "3.0.0", null, List.of(), "Bravo from a bean", null));
            }
            return Optional.empty();
        }

    }

}

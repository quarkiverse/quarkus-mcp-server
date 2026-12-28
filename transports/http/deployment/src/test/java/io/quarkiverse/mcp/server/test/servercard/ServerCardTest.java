package io.quarkiverse.mcp.server.test.servercard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpServerTest;
import io.quarkus.test.QuarkusExtensionTest;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

public class ServerCardTest extends McpServerTest {

    private static final String CARD_MEDIA_TYPE = "application/mcp-server-card+json";

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(MyTools.class))
            .overrideConfigKey("quarkus.mcp.server.http.server-card.enabled", "true")
            .overrideConfigKey("quarkus.mcp.server.http.server-card.name", "io.github.example/weather")
            .overrideConfigKey("quarkus.mcp.server.server-info.name", "weather")
            .overrideConfigKey("quarkus.mcp.server.server-info.version", "2.1.0")
            .overrideConfigKey("quarkus.mcp.server.server-info.title", "Weather")
            .overrideConfigKey("quarkus.mcp.server.server-info.description", "Forecasts for any city")
            .overrideConfigKey("quarkus.mcp.server.server-info.website-url", "https://example.com/weather")
            .overrideConfigKey("quarkus.mcp.server.server-info.icons[0].src", "https://example.com/icon.png")
            .overrideConfigKey("quarkus.mcp.server.server-info.icons[0].mime-type", "image/png")
            .overrideConfigKey("quarkus.mcp.server.server-info.icons[0].sizes[0]", "48x48")
            .overrideConfigKey("quarkus.mcp.server.server-info.icons[0].theme", "dark")
            .overrideConfigKey("quarkus.mcp.server.supported-protocol-versions", "2025-03-26,2025-11-25,2026-07-28");

    @Test
    public void testServerCard() {
        Response response = RestAssured.given()
                .header("Accept", CARD_MEDIA_TYPE)
                .get(cardUri());
        assertEquals(200, response.statusCode());
        assertEquals(CARD_MEDIA_TYPE, response.contentType());
        assertEquals("*", response.header("Access-Control-Allow-Origin"));
        assertEquals("GET", response.header("Access-Control-Allow-Methods"));
        assertEquals("Content-Type, If-None-Match", response.header("Access-Control-Allow-Headers"));
        assertEquals("ETag", response.header("Access-Control-Expose-Headers"));
        assertEquals("public, max-age=3600", response.header("Cache-Control"));
        assertNotNull(response.header("ETag"));

        JsonObject card = new JsonObject(response.asString());
        assertEquals("https://static.modelcontextprotocol.io/schemas/v1/server-card.schema.json", card.getString("$schema"));
        assertEquals("io.github.example/weather", card.getString("name"));
        assertEquals("2.1.0", card.getString("version"));
        assertEquals("Weather", card.getString("title"));
        assertEquals("Forecasts for any city", card.getString("description"));
        assertEquals("https://example.com/weather", card.getString("websiteUrl"));
        JsonObject icon = card.getJsonArray("icons").getJsonObject(0);
        assertEquals("https://example.com/icon.png", icon.getString("src"));
        assertEquals("image/png", icon.getString("mimeType"));
        assertEquals(new JsonArray().add("48x48"), icon.getJsonArray("sizes"));
        assertEquals("dark", icon.getString("theme"));

        JsonArray remotes = card.getJsonArray("remotes");
        assertEquals(1, remotes.size());
        JsonObject remote = remotes.getJsonObject(0);
        assertEquals("streamable-http", remote.getString("type"));
        assertEquals(testUri.getScheme() + "://" + testUri.getAuthority() + "/mcp", remote.getString("url"));
        assertEquals(new JsonArray(List.of("2025-03-26", "2025-11-25", "2026-07-28")),
                remote.getJsonArray("supportedProtocolVersions"));

        // Primitives are not part of the card
        assertFalse(card.containsKey("tools"));
        assertFalse(card.containsKey("prompts"));
        assertFalse(card.containsKey("resources"));

        // The card matches the runtime server info
        McpAssured.newStreamableClient().build().connect(initResult -> {
            assertEquals("weather", initResult.serverName());
            assertEquals(card.getString("version"), initResult.serverVersion());
            assertEquals(card.getString("description"), initResult.implementation().description());
        }).disconnect();
    }

    @Test
    public void testConditionalRequest() {
        String etag = RestAssured.get(cardUri()).then().statusCode(200).extract().header("ETag");
        assertTrue(etag.startsWith("\"") && etag.endsWith("\""));

        RestAssured.given().header("If-None-Match", etag).get(cardUri()).then()
                .statusCode(304)
                .header("ETag", etag);
        RestAssured.given().header("If-None-Match", "\"other\", W/" + etag).get(cardUri()).then()
                .statusCode(304);
        RestAssured.given().header("If-None-Match", "\"other\"").get(cardUri()).then()
                .statusCode(200);
    }

    @Test
    public void testMethods() {
        RestAssured.given()
                .header("Origin", "https://client.example.com")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "If-None-Match")
                .options(cardUri())
                .then()
                .statusCode(204)
                .header("Access-Control-Allow-Origin", "*")
                .header("Access-Control-Allow-Headers", "Content-Type, If-None-Match");
        RestAssured.head(cardUri()).then()
                .statusCode(200)
                .contentType(CARD_MEDIA_TYPE);
        RestAssured.given().body("{}").post(cardUri()).then()
                .statusCode(405)
                .header("Allow", "GET, HEAD, OPTIONS");
    }

    private URI cardUri() {
        return testUri.resolve("/mcp/server-card");
    }

    public static class MyTools {

        @Tool
        String forecast(String city) {
            return "sunny in " + city;
        }

    }

}

package io.quarkiverse.mcp.server.tracing.it;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.opentelemetry.api.OpenTelemetry;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests that a tool runs with the {@code tools/call} server span as its current OpenTelemetry context, so that spans and
 * logs created by the tool are part of the same trace.
 */
@QuarkusTest
@TestProfile(TracingClientWithoutOtelTest.OTelEnabledProfile.class)
class TracingToolContextTest {

    @Inject
    OpenTelemetry openTelemetry;

    @BeforeEach
    void resetSpans() {
        given().delete("/spans").then().statusCode(204);
    }

    @ParameterizedTest
    @ValueSource(strings = { "currentSpan", "currentSpanNonBlocking" })
    void testToolRunsInServerSpan(String toolName) {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setStateless()
                .setTracing(openTelemetry)
                .build()
                .connect();
        AtomicReference<String> current = new AtomicReference<>();
        client.when()
                .toolsCall(toolName, r -> current.set(r.firstContent().asText().text()))
                .thenAssertResults();

        JsonObject serverSpan = awaitServerSpan("tools/call " + toolName);
        assertEquals(serverSpan.getString("traceId") + "/" + serverSpan.getString("spanId"), current.get());
    }

    private JsonObject awaitServerSpan(String name) {
        AtomicReference<JsonObject> holder = new AtomicReference<>();
        await().atMost(5, TimeUnit.SECONDS)
                .pollInterval(100, TimeUnit.MILLISECONDS)
                .until(() -> {
                    JsonArray spans = new JsonArray(given()
                            .get("/spans")
                            .then()
                            .statusCode(200)
                            .extract().asString());
                    for (int i = 0; i < spans.size(); i++) {
                        JsonObject span = spans.getJsonObject(i);
                        if (name.equals(span.getString("name")) && "SERVER".equals(span.getString("kind"))) {
                            holder.set(span);
                            return true;
                        }
                    }
                    return false;
                });
        return holder.get();
    }

}

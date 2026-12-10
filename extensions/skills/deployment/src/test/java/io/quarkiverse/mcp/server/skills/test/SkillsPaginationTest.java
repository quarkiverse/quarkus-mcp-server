package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests the pagination of the {@code skills/list} result.
 */
public class SkillsPaginationTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.page-size", "1")
            .withApplicationRoot(root -> {
                root.addClasses(SkillsTestSupport.class);
                SkillsTestSupport.addSkillFixtures(root);
            });

    @Test
    public void testStreamable() {
        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised)) {

            AtomicReference<String> nextCursor = new AtomicReference<>();
            // First page: a single skill, the entry is complete (the manifest is never split across pages)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonObject result = response.getJsonObject("result");
                        assertNotNull(result);
                        JsonArray skills = result.getJsonArray("skills");
                        assertEquals(1, skills.size());
                        assertEquals("code-review", skills.getJsonObject(0).getJsonObject("frontmatter")
                                .getString("name"));
                        assertEquals(2, skills.getJsonObject(0).getJsonArray("resources").size());
                        nextCursor.set(result.getString("nextCursor"));
                        assertNotNull(nextCursor.get());
                    })
                    .send()
                    .thenAssertResults();

            // Second page: the last skill, no next cursor
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list",
                            new JsonObject().put("cursor", nextCursor.get()), false))
                    .withAssert(response -> {
                        JsonObject result = response.getJsonObject("result");
                        assertNotNull(result);
                        JsonArray skills = result.getJsonArray("skills");
                        assertEquals(1, skills.size());
                        assertEquals("summarize", skills.getJsonObject(0).getJsonObject("frontmatter")
                                .getString("name"));
                        assertNull(result.getString("nextCursor"));
                    })
                    .send()
                    .thenAssertResults();

            // An invalid cursor -> -32602 (Invalid params)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list",
                            new JsonObject().put("cursor", "0000"), false))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code()))
                    .send()
                    .thenAssertResults();
        }
    }

}

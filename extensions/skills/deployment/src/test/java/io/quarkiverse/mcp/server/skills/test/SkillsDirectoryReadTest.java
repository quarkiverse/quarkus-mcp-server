package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests the {@code resources/directory/read} method ({@code directoryRead: true}).
 */
public class SkillsDirectoryReadTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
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

            // The skill root directory -> the SKILL.md file and the references directory
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "resources/directory/read",
                            new JsonObject().put("uri", "skill://code-review"), false))
                    .withAssert(response -> {
                        JsonObject result = response.getJsonObject("result");
                        assertNotNull(result);
                        assertEquals("complete", result.getString("resultType"));
                        assertEquals(300000L, result.getLong("ttlMs"));
                        assertEquals("public", result.getString("cacheScope"));
                        JsonArray resources = result.getJsonArray("resources");
                        assertEquals(2, resources.size());
                        JsonObject skillMd = resources.getJsonObject(0);
                        assertEquals("skill://code-review/SKILL.md", skillMd.getString("uri"));
                        assertEquals("SKILL.md", skillMd.getString("name"));
                        assertEquals("text/markdown", skillMd.getString("mimeType"));
                        JsonObject references = resources.getJsonObject(1);
                        assertEquals("skill://code-review/references", references.getString("uri"));
                        assertEquals("references", references.getString("name"));
                        assertEquals("inode/directory", references.getString("mimeType"));
                    })
                    .send()
                    .thenAssertResults();

            // A subdirectory -> direct children only
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "resources/directory/read",
                            new JsonObject().put("uri", "skill://code-review/references"), false))
                    .withAssert(response -> {
                        JsonArray resources = response.getJsonObject("result").getJsonArray("resources");
                        assertEquals(1, resources.size());
                        assertEquals("skill://code-review/references/checklist.md",
                                resources.getJsonObject(0).getString("uri"));
                        assertEquals("checklist.md", resources.getJsonObject(0).getString("name"));
                        assertEquals("text/markdown", resources.getJsonObject(0).getString("mimeType"));
                    })
                    .send()
                    .thenAssertResults();

            // An unknown directory -> -32602 (Invalid params)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "resources/directory/read",
                            new JsonObject().put("uri", "skill://code-review/nope"), false))
                    .withErrorAssert(error -> {
                        assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code());
                        assertEquals("Invalid directory URI: skill://code-review/nope", error.message());
                    })
                    .send()
                    .thenAssertResults();

            // A file is not a directory -> -32602 (Invalid params)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "resources/directory/read",
                            new JsonObject().put("uri", "skill://code-review/SKILL.md"), false))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code()))
                    .send()
                    .thenAssertResults();

            // An unknown skill -> -32602 (Invalid params)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "resources/directory/read",
                            new JsonObject().put("uri", "skill://unknown"), false))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code()))
                    .send()
                    .thenAssertResults();
        }
    }

}

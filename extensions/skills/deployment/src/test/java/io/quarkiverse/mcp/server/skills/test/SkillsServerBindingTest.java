package io.quarkiverse.mcp.server.skills.test;

import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.CODE_REVIEW_SKILL_MD;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Verifies that classpath skills can be bound to specific server configurations with
 * {@code quarkus.mcp.server."server-name".skills.includes}: a skill listed by a server configuration is served only by
 * the server configurations that list it; a skill that is not listed by any server configuration is served by all of
 * them.
 */
public class SkillsServerBindingTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> {
                root.addClasses(SkillsTestSupport.class);
                SkillsTestSupport.addSkillFixtures(root);
            })
            .overrideConfigKey("quarkus.mcp.server.support-multi-server-bindings", "true")
            .overrideConfigKey("quarkus.mcp.server.http.root-path", "/alpha/mcp")
            .overrideConfigKey("quarkus.mcp.server.bravo.http.root-path", "/bravo/mcp")
            // code-review is listed by bravo -> served by bravo only
            // summarize is listed by the default server configuration -> served by the default server only
            .overrideConfigKey("quarkus.mcp.server.bravo.skills.includes", "code-review")
            .overrideConfigKey("quarkus.mcp.server.skills.includes", "summarize");

    @Test
    public void testDefaultServer() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setMcpPath("/alpha/mcp")
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised);
        try (client) {
            // Only summarize is served by the default server
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(1, skills.size());
                        assertEquals("skill://summarize/SKILL.md", skills.getJsonObject(0).getString("uri"));
                    })
                    .send()
                    // code-review is not served by the default server -> -32602 (Invalid params)
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://code-review/SKILL.md"), false))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code()))
                    .send()
                    .thenAssertResults();

            // The file of code-review is not readable via the default server
            client.when()
                    .resourcesRead("skill://code-review/SKILL.md")
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.RESOURCE_NOT_FOUND, error.code()))
                    .send()
                    .thenAssertResults();

            // Only the file of summarize is visible in resources/list
            client.when()
                    .resourcesList(page -> assertEquals(1, page.resources().size()))
                    .thenAssertResults();
        }
    }

    @Test
    public void testBravoServer() {
        McpStreamableTestClient client = McpAssured.newStreamableClient()
                .setMcpPath("/bravo/mcp")
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised);
        try (client) {
            // Only code-review is served by bravo - summarize is listed by the default server configuration
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(1, skills.size());
                        assertEquals("skill://code-review/SKILL.md", skills.getJsonObject(0).getString("uri"));
                    })
                    .send()
                    // summarize is not served by bravo -> -32602 (Invalid params)
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://summarize/SKILL.md"), false))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code()))
                    .send()
                    .thenAssertResults();

            // The file of code-review is readable via bravo
            client.when()
                    .resourcesRead("skill://code-review/SKILL.md")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents").getJsonObject(0);
                        assertEquals(CODE_REVIEW_SKILL_MD, contents.getString("text"));
                    })
                    .send()
                    .thenAssertResults();
        }
    }

}

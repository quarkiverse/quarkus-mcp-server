package io.quarkiverse.mcp.server.skills.test;

import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.CODE_REVIEW_CHECKLIST;
import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.CODE_REVIEW_SKILL_MD;
import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.sha256;
import static io.quarkiverse.mcp.server.skills.test.SkillsTestSupport.size;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpAssert;
import io.quarkiverse.mcp.server.test.McpAssured.McpTestClient;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Tests {@code skills/list}, {@code skills/get} and reading skill files via {@code resources/read}.
 */
public class SkillsListGetTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> {
                root.addClasses(SkillsTestSupport.class);
                SkillsTestSupport.addSkillFixtures(root);
            });

    @Test
    public void testSse() {
        assertSkills(McpAssured.newSseClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised), false);
    }

    @Test
    public void testStreamable() {
        assertSkills(McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised), false);
    }

    @Test
    public void testStreamableStateless() {
        // In the stateless protocol each request carries the client info/capabilities in _meta
        assertSkills(McpAssured.newStreamableClient()
                .setStateless()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised), true);
    }

    @Test
    public void testMissingClientCapability() {
        // A client that did not declare the skills extension gets -32021 (Missing Required Client Capability)
        try (var client = McpAssured.newConnectedStreamableClient()) {
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, false))
                    .withErrorAssert(error -> {
                        assertEquals(JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY, error.code());
                        assertEquals(
                                "Missing required client capability: io.modelcontextprotocol/skills",
                                error.message());
                    })
                    .send()
                    .thenAssertResults();
        }
    }

    static <A extends McpAssert<A>> void assertSkills(McpTestClient<A, ?> client, boolean stateless) {
        try (client) {
            // skills/list -> both skills, sorted by name, with complete manifests
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/list", null, stateless))
                    .withAssert(response -> {
                        JsonObject result = response.getJsonObject("result");
                        assertNotNull(result);
                        assertEquals("complete", result.getString("resultType"));
                        assertEquals(300000L, result.getLong("ttlMs"));
                        assertEquals("public", result.getString("cacheScope"));
                        JsonArray skills = result.getJsonArray("skills");
                        assertEquals(2, skills.size());
                        JsonObject codeReview = skills.getJsonObject(0);
                        assertEquals("skill://code-review/SKILL.md", codeReview.getString("uri"));
                        JsonObject frontmatter = codeReview.getJsonObject("frontmatter");
                        assertEquals("code-review", frontmatter.getString("name"));
                        assertEquals("Review code using the team's checklist.", frontmatter.getString("description"));
                        // All frontmatter fields are preserved unchanged
                        assertEquals("MIT", frontmatter.getString("license"));
                        JsonArray resources = codeReview.getJsonArray("resources");
                        assertEquals(2, resources.size());
                        JsonObject skillMd = resources.getJsonObject(0);
                        assertEquals("skill://code-review/SKILL.md", skillMd.getString("uri"));
                        assertEquals(sha256(CODE_REVIEW_SKILL_MD), skillMd.getString("digest"));
                        assertEquals(size(CODE_REVIEW_SKILL_MD), skillMd.getInteger("size"));
                        JsonObject checklist = resources.getJsonObject(1);
                        assertEquals("skill://code-review/references/checklist.md", checklist.getString("uri"));
                        assertEquals(sha256(CODE_REVIEW_CHECKLIST), checklist.getString("digest"));
                        assertEquals(size(CODE_REVIEW_CHECKLIST), checklist.getInteger("size"));
                        JsonObject summarize = skills.getJsonObject(1);
                        assertEquals("skill://summarize/SKILL.md", summarize.getString("uri"));
                    })
                    .send()
                    .thenAssertResults();

            // skills/get -> the entry of a single skill
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://code-review/SKILL.md"), stateless))
                    .withAssert(response -> {
                        JsonObject result = response.getJsonObject("result");
                        assertNotNull(result);
                        assertEquals("complete", result.getString("resultType"));
                        JsonObject skill = result.getJsonObject("skill");
                        assertEquals("skill://code-review/SKILL.md", skill.getString("uri"));
                        assertEquals("code-review", skill.getJsonObject("frontmatter").getString("name"));
                        assertEquals(2, skill.getJsonArray("resources").size());
                    })
                    .send()
                    .thenAssertResults();

            // skills/get with an unknown URI -> -32602 (Invalid params)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get",
                            new JsonObject().put("uri", "skill://unknown/SKILL.md"), stateless))
                    .withErrorAssert(error -> {
                        assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code());
                        assertEquals("Skill not found: skill://unknown/SKILL.md", error.message());
                    })
                    .send()
                    .thenAssertResults();

            // skills/get without the uri param -> -32602 (Invalid params)
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/get", new JsonObject(), stateless))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, error.code()))
                    .send()
                    .thenAssertResults();

            // resources/read -> the exact bytes of the SKILL.md
            client.when()
                    .resourcesRead("skill://code-review/SKILL.md")
                    .withRawAssert(response -> {
                        JsonObject result = response.getJsonObject("result");
                        assertNotNull(result);
                        JsonObject contents = result.getJsonArray("contents").getJsonObject(0);
                        assertEquals("skill://code-review/SKILL.md", contents.getString("uri"));
                        assertEquals("text/markdown", contents.getString("mimeType"));
                        assertEquals(CODE_REVIEW_SKILL_MD, contents.getString("text"));
                    })
                    .send()
                    .thenAssertResults();

            // resources/read -> a supporting file
            client.when()
                    .resourcesRead("skill://code-review/references/checklist.md")
                    .withRawAssert(response -> {
                        JsonObject contents = response.getJsonObject("result").getJsonArray("contents")
                                .getJsonObject(0);
                        assertEquals("skill://code-review/references/checklist.md", contents.getString("uri"));
                        assertEquals("text/markdown", contents.getString("mimeType"));
                        assertEquals(CODE_REVIEW_CHECKLIST, contents.getString("text"));
                    })
                    .send()
                    .thenAssertResults();

            // resources/read with an unknown file URI -> -32002 (Resource not found) in stateful mode and
            // -32602 (Invalid params) in stateless mode - both mean "unknown skill file" to the host
            client.when()
                    .resourcesRead("skill://code-review/references/unknown.md")
                    .withErrorAssert(error -> assertEquals(
                            stateless ? JsonRpcErrorCodes.INVALID_PARAMS : JsonRpcErrorCodes.RESOURCE_NOT_FOUND,
                            error.code()))
                    .send()
                    .thenAssertResults();

            // A hidden file and a file found in a hidden directory are not a part of the skill: they are not
            // recorded at build time and so cannot be read
            for (String hidden : List.of("skill://code-review/.env", "skill://code-review/.git/config")) {
                client.when()
                        .resourcesRead(hidden)
                        .withErrorAssert(error -> assertEquals(
                                stateless ? JsonRpcErrorCodes.INVALID_PARAMS : JsonRpcErrorCodes.RESOURCE_NOT_FOUND,
                                error.code()))
                        .send()
                        .thenAssertResults();
            }

            // The skill files are visible in resources/list, with the metadata a client needs to tell the entry
            // point of a skill from a supporting file without understanding the skills extension
            client.when()
                    .resourcesList(page -> {
                        assertEquals(3, page.resources().size());

                        var skillMd = page.findByUri("skill://code-review/SKILL.md");
                        assertEquals("code-review", skillMd.title());
                        assertEquals("Review code using the team's checklist.", skillMd.description());
                        // A classpath resource cannot change, so its size is recorded at build time
                        assertEquals(size(CODE_REVIEW_SKILL_MD), skillMd.size());

                        var checklist = page.findByUri("skill://code-review/references/checklist.md");
                        assertEquals("references/checklist.md", checklist.title());
                        assertEquals("A supporting file of the skill [code-review].", checklist.description());
                        assertEquals(size(CODE_REVIEW_CHECKLIST), checklist.size());
                    })
                    .thenAssertResults();

            // An unknown method is still -32601
            client.when()
                    .message(SkillsTestSupport.newRequest(client, "skills/unknown", null, stateless))
                    .withErrorAssert(error -> assertEquals(JsonRpcErrorCodes.METHOD_NOT_FOUND, error.code()))
                    .send()
                    .thenAssertResults();
        }
    }

}

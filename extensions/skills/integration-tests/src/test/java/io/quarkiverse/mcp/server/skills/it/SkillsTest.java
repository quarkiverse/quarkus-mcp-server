package io.quarkiverse.mcp.server.skills.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.quarkiverse.mcp.server.ClientCapability;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

/**
 * Also executed against the native executable, see {@link SkillsIT}: the files of a classpath skill are loaded as
 * resources and the {@code SKILL.md} is parsed with SnakeYAML at runtime.
 */
@QuarkusTest
@QuarkusTestResource(FsSkillsResource.class)
class SkillsTest {

    @Test
    void testClasspathSkill() {
        try (McpStreamableTestClient client = connect()) {
            client.when()
                    .message(client.newRequest("skills/get").put("params",
                            new JsonObject().put("uri", "skill://greeting/SKILL.md")))
                    .withAssert(response -> {
                        JsonObject skill = response.getJsonObject("result").getJsonObject("skill");
                        JsonObject frontmatter = skill.getJsonObject("frontmatter");
                        assertEquals("greeting", frontmatter.getString("name"));
                        assertEquals("MIT", frontmatter.getString("license"));
                        // A timestamp is served as the string written in the file
                        assertEquals("2024-01-31", frontmatter.getString("released"));
                        JsonObject metadata = frontmatter.getJsonObject("metadata");
                        assertEquals("quarkiverse", metadata.getString("author"));
                        assertEquals(List.of("hello", "world"), metadata.getJsonArray("tags").getList());
                        JsonArray resources = skill.getJsonArray("resources");
                        assertEquals(2, resources.size());
                        assertEquals("skill://greeting/SKILL.md", resources.getJsonObject(0).getString("uri"));
                        assertEquals("skill://greeting/references/phrases.md",
                                resources.getJsonObject(1).getString("uri"));
                        assertFalse(resources.getJsonObject(1).getString("digest").isBlank());
                    })
                    .send()
                    .resourcesRead("skill://greeting/SKILL.md", response -> assertEquals(true,
                            response.contents().get(0).asText().text().startsWith("---\nname: greeting")))
                    .resourcesRead("skill://greeting/references/phrases.md", response -> assertEquals(
                            "# Phrases\n\nHello, Bonjour, Hola.\n", response.contents().get(0).asText().text()))
                    .thenAssertResults();
        }
    }

    @Test
    void testFsSkill() {
        try (McpStreamableTestClient client = connect()) {
            client.when()
                    .message(client.newRequest("skills/list"))
                    .withAssert(response -> {
                        JsonArray skills = response.getJsonObject("result").getJsonArray("skills");
                        assertEquals(List.of("farewell", "greeting"), skills.stream().map(JsonObject.class::cast)
                                .map(skill -> skill.getJsonObject("frontmatter").getString("name")).toList());
                    })
                    .send()
                    .resourcesRead("skill://farewell/phrases.txt", response -> assertEquals(
                            "Goodbye, Au revoir, Adios.\n", response.contents().get(0).asText().text()))
                    .thenAssertResults();
        }
    }

    private static McpStreamableTestClient connect() {
        return McpAssured.newStreamableClient()
                .setClientCapabilities(new ClientCapability("extensions", Map.of(SkillManager.EXTENSION_ID, Map.of())))
                .build()
                .connect();
    }

}

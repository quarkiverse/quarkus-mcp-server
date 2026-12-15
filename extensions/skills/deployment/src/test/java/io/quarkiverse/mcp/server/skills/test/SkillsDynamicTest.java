package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonObject;

/**
 * Tests that the content suppliers of a dynamic skill are invoked on every read, unlike the suppliers of a regular skill.
 */
public class SkillsDynamicTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> root.addClasses(SkillsDynamicTest.class, SkillsTestSupport.class));

    @Inject
    SkillManager skillManager;

    @Test
    public void testDynamicContentChanges() {
        AtomicInteger dynamicCalls = new AtomicInteger();
        AtomicInteger stableCalls = new AtomicInteger();
        register("dynamic-skill", true, () -> bytes("call " + dynamicCalls.incrementAndGet()));
        register("stable-skill", false, () -> bytes("call " + stableCalls.incrementAndGet()));

        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect()) {
            // The content of a dynamic file is generated on every read
            assertRead(client, "skill://dynamic-skill/data.txt", "call 1");
            assertRead(client, "skill://dynamic-skill/data.txt", "call 2");
            assertRead(client, "skill://dynamic-skill/data.txt", "call 3");

            // The supplier of a regular file is invoked once, so that the digest matches the served bytes
            assertRead(client, "skill://stable-skill/data.txt", "call 1");
            assertRead(client, "skill://stable-skill/data.txt", "call 1");
            assertEquals(1, stableCalls.get());
        }
    }

    private void register(String name, boolean dynamic, java.util.function.Supplier<byte[]> content) {
        skillManager.newSkill(name)
                .setSkillMd("""
                        ---
                        name: %s
                        description: A skill.
                        ---

                        # Skill
                        """.formatted(name))
                .addFile("data.txt", content)
                .setDynamicResources(dynamic)
                .register();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void assertRead(McpAssured.McpStreamableTestClient client, String uri, String expected) {
        client.when()
                .resourcesRead(uri)
                .withRawAssert(response -> {
                    JsonObject contents = response.getJsonObject("result").getJsonArray("contents").getJsonObject(0);
                    assertEquals(expected, contents.getString("text"));
                })
                .send()
                .thenAssertResults();
    }

}

package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.core.json.JsonObject;

/**
 * The bytes a client receives must be the bytes the digest was computed from; a SKILL.md may start with a UTF-8 byte
 * order mark but it must be valid UTF-8.
 */
public class SkillsFsEncodingTest extends McpServerTest {

    static final Path FS_ROOT = Path.of("target", "skills-fs-encoding-test");
    static final String INITIALIZED = "skills.fs.encoding.test.initialized";
    static final byte[] LATIN1 = "caf\u00e9 au lait\n".getBytes(StandardCharsets.ISO_8859_1);

    static String skillMd(String name) {
        return "---\nname: " + name + "\ndescription: Skill " + name + ".\n---\n\n# " + name + "\n";
    }

    static {
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(FS_ROOT);
            try {
                SkillsTestSupport.write(FS_ROOT.resolve("legacy/SKILL.md"), skillMd("legacy"));
                Files.write(FS_ROOT.resolve("legacy/notes.txt"), LATIN1);
                // A BOM before the frontmatter
                SkillsTestSupport.write(FS_ROOT.resolve("bom/SKILL.md"), "\uFEFF" + skillMd("bom"));
                // A SKILL.md that is not UTF-8
                SkillsTestSupport.write(FS_ROOT.resolve("latin/SKILL.md"), "");
                Files.write(FS_ROOT.resolve("latin/SKILL.md"),
                        skillMd("latin").replace("Skill", "Sk\u00efll").getBytes(StandardCharsets.ISO_8859_1));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots", SkillsTestSupport.configPath(FS_ROOT))
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class));

    @AfterAll
    static void cleanup() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(FS_ROOT);
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testEncoding() throws Exception {
        ReloadResult result = skillManager.reloadFsSkills();
        assertEquals(Set.of("latin"), result.failed().keySet(), result::toString);
        assertTrue(result.failed().get("latin").contains("UTF-8"), result.failed().get("latin"));

        try (var client = McpAssured.newStreamableClient()
                .setClientCapabilities(SkillsTestSupport.SKILLS_CAPABILITY)
                .build()
                .connect(SkillsTestSupport::assertSkillsAdvertised)) {
            // The BOM skill is served, the BOM is kept
            client.when()
                    .resourcesRead("skill://bom/SKILL.md")
                    .withRawAssert(response -> assertEquals("\uFEFF" + skillMd("bom"), content(response).getString("text")))
                    .send()
                    .thenAssertResults();
            // The Latin-1 file is served as a blob with the original bytes
            client.when()
                    .resourcesRead("skill://legacy/notes.txt")
                    .withRawAssert(response -> assertArrayEquals(LATIN1,
                            Base64.getDecoder().decode(content(response).getString("blob"))))
                    .send()
                    .thenAssertResults();
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(LATIN1);
        assertEquals("sha256:" + HexFormat.of().formatHex(digest),
                skillManager.getSkill("skill://legacy/SKILL.md", io.quarkiverse.mcp.server.McpServer.DEFAULT)
                        .resources().stream().filter(r -> r.uri().endsWith("notes.txt")).findFirst().orElseThrow().digest());
    }

    private static JsonObject content(JsonObject response) {
        return response.getJsonObject("result").getJsonArray("contents").getJsonObject(0);
    }

}

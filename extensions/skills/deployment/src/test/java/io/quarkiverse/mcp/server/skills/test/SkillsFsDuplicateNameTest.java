package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Set;

import jakarta.inject.Inject;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.SkillManager.ReloadResult;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A skill name found in the directories of multiple roots of the same server is served from none of them, regardless of
 * the order of the roots and of the directory that is invalid. The same root spelled in different ways is one root.
 */
public class SkillsFsDuplicateNameTest extends McpServerTest {

    static final Path ROOT_A = Path.of("target", "skills-fs-dup-test", "a");
    static final Path ROOT_B = Path.of("target", "skills-fs-dup-test", "b");

    static final String INITIALIZED = "skills.fs.dup.test.initialized";

    static String skillMd(String name) {
        return "---\nname: " + name + "\ndescription: Skill " + name + ".\n---\n\n# " + name + "\n";
    }

    static {
        if (System.getProperty(INITIALIZED) == null) {
            System.setProperty(INITIALIZED, "true");
            SkillsTestSupport.deleteRecursively(ROOT_A.getParent());
            // valid in both roots
            SkillsTestSupport.write(ROOT_A.resolve("both/SKILL.md"), skillMd("both"));
            SkillsTestSupport.write(ROOT_B.resolve("both/SKILL.md"), skillMd("both"));
            // the first one is invalid
            SkillsTestSupport.write(ROOT_A.resolve("broken-first/notes.md"), "No SKILL.md\n");
            SkillsTestSupport.write(ROOT_B.resolve("broken-first/SKILL.md"), skillMd("broken-first"));
            // only in A, and A is listed twice with different spellings
            SkillsTestSupport.write(ROOT_A.resolve("solo/SKILL.md"), skillMd("solo"));
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.fs.roots",
                    SkillsTestSupport.configPath(ROOT_A) + ",./" + SkillsTestSupport.configPath(ROOT_A) + ","
                            + SkillsTestSupport.configPath(ROOT_B))
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class));

    @AfterAll
    static void cleanup() {
        System.clearProperty(INITIALIZED);
        SkillsTestSupport.deleteRecursively(ROOT_A.getParent());
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testConflictingNamesAreServedFromNoDirectory() {
        ReloadResult result = skillManager.reloadFsSkills();
        assertEquals(Set.of("both", "broken-first"), result.failed().keySet(), () -> result.toString());
        assertTrue(result.failed().get("both").contains("multiple skills root directories"), result.failed().get("both"));
        assertNotNull(skillManager.getSkill("skill://solo/SKILL.md", McpServer.DEFAULT));
        assertNull(skillManager.getSkill("skill://both/SKILL.md", McpServer.DEFAULT));
        assertNull(skillManager.getSkill("skill://broken-first/SKILL.md", McpServer.DEFAULT));
    }

}

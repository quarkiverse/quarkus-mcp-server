package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import jakarta.inject.Inject;

import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A programmatic skill is checked against the size limit when it is registered; the content of a dynamic skill is not
 * known.
 */
public class SkillsProgrammaticLimitTest extends McpServerTest {

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .overrideConfigKey("quarkus.mcp.server.skills.max-size", "1K")
            .withApplicationRoot(root -> root.addClasses(SkillsTestSupport.class))
            .setLogRecordPredicate(r -> r.getLevel().equals(Level.WARNING)
                    && SkillManagerImpl.class.getName().equals(r.getLoggerName()))
            .assertLogRecords(records -> {
                List<String> messages = records.stream().map(SkillsProgrammaticLimitTest::message).toList();
                assertEquals(2, messages.size(), messages::toString);
                assertTrue(messages.stream().anyMatch(m -> m.contains("[bytes-big]")), messages::toString);
                assertTrue(messages.stream().anyMatch(m -> m.contains("[supplier-big]")), messages::toString);
            });

    static String message(LogRecord record) {
        return ((ExtLogRecord) record).getFormattedMessage();
    }

    static String skillMd(String name) {
        return "---\nname: " + name + "\ndescription: Skill " + name + ".\n---\n\n# " + name + "\n";
    }

    @Inject
    SkillManager skillManager;

    @Test
    public void testLimits() {
        byte[] big = new byte[2048];
        skillManager.newSkill("bytes-big").setSkillMd(skillMd("bytes-big")).addFile("big.bin", big).register();
        skillManager.newSkill("supplier-big").setSkillMd(skillMd("supplier-big")).addFile("big.bin", () -> big).register();
        skillManager.newSkill("small").setSkillMd(skillMd("small")).addFile("small.txt", new byte[10]).register();
        // The size of a dynamic skill is not known
        skillManager.newSkill("dynamic-big").setSkillMd(skillMd("dynamic-big")).setDynamicResources(true)
                .addFile("big.bin", () -> big).register();
    }

    @Test
    public void testFailingSupplierPreventsRegistration() {
        assertThrows(IllegalStateException.class, () -> skillManager.newSkill("failing")
                .setSkillMd(skillMd("failing"))
                .addFile("a.txt", () -> {
                    throw new IllegalStateException("boom");
                })
                .register());
        assertNull(skillManager.getSkill("skill://failing/SKILL.md", McpServer.DEFAULT));
    }

    @Test
    public void testArrayIsCopied() {
        byte[] content = { 1, 2, 3 };
        var info = skillManager.newSkill("copied").setSkillMd(skillMd("copied")).addFile("a.bin", content).register();
        content[0] = 99;
        assertEquals(3, info.resources().stream().filter(r -> r.uri().endsWith("a.bin")).findFirst().orElseThrow().size());
        // The digest is the one of the original content
        assertEquals("sha256:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81",
                info.resources().stream().filter(r -> r.uri().endsWith("a.bin")).findFirst().orElseThrow().digest());
        skillManager.removeSkill("skill://copied/SKILL.md", McpServer.DEFAULT);

        // The same applies to a supplier that returns an array it modifies later
        byte[] shared = { 1, 2, 3 };
        var supplied = skillManager.newSkill("copied-supplier").setSkillMd(skillMd("copied-supplier"))
                .addFile("a.bin", () -> shared).register();
        shared[0] = 99;
        assertEquals("sha256:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81",
                supplied.resources().stream().filter(r -> r.uri().endsWith("a.bin")).findFirst().orElseThrow().digest());
        skillManager.removeSkill("skill://copied-supplier/SKILL.md", McpServer.DEFAULT);
    }

}

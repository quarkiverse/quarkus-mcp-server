package io.quarkiverse.mcp.server.skills.test.invalid;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;

import org.jboss.shrinkwrap.api.asset.ByteArrayAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A classpath skill whose {@code SKILL.md} is not valid UTF-8 is reported as an invalid skill, i.e. it fails the build
 * with a validation error and not with an I/O error.
 */
public class SkillInvalidUtf8Test {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClasses(SkillInvalidUtf8Test.class)
                    .addAsResource(new ByteArrayAsset(("---\nname: broken\ndescription: Caf\u00e9.\n---\n")
                            .getBytes(StandardCharsets.ISO_8859_1)), "skills/broken/SKILL.md"))
            .assertException(t -> {
                Throwable cause = t;
                while (cause != null && !(cause instanceof IllegalStateException)) {
                    cause = cause.getCause();
                }
                assertNotNull(cause, t.toString());
                assertTrue(cause.getMessage().contains("The skill [broken]"), cause.getMessage());
                assertTrue(cause.getMessage().contains("must be encoded in UTF-8"), cause.getMessage());
            });

    @Test
    public void test() {
        fail();
    }

}

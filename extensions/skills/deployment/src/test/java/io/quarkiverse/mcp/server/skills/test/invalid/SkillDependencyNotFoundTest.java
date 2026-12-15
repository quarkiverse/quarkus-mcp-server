package io.quarkiverse.mcp.server.skills.test.invalid;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;

/**
 * A dependency listed in {@code quarkus.mcp.server.skills.dependencies} that is not found among the application archives
 * fails the build.
 */
public class SkillDependencyNotFoundTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .withApplicationRoot(root -> root.addClasses(SkillDependencyNotFoundTest.class))
            .overrideConfigKey("quarkus.mcp.server.skills.dependencies", "org.acme:missing")
            .assertException(t -> {
                Throwable cause = t;
                while (cause != null && !(cause instanceof IllegalStateException)) {
                    cause = cause.getCause();
                }
                assertNotNull(cause, t.toString());
                assertTrue(cause.getMessage().contains("[org.acme:missing]"), cause.getMessage());
            });

    @Test
    public void test() {
        fail();
    }

}

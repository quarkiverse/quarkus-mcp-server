package io.quarkiverse.mcp.server.skills.test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.deployment.builditem.ServiceStartBuildItem;
import io.quarkus.deployment.builditem.nativeimage.NativeImageResourceBuildItem;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The files of the classpath skills are loaded as resources at runtime, so they must be registered for a native
 * executable. The hidden files are not a part of a skill and are not registered.
 */
public class SkillsNativeResourcesTest extends McpServerTest {

    // The build chain customizer may be loaded by a different class loader than the test, so the registered resources are
    // passed in a file
    static final Path REGISTERED = Path.of("target", "skills-native-resources-test.txt");

    @RegisterExtension
    static final QuarkusExtensionTest config = defaultConfig()
            .withApplicationRoot(root -> {
                root.addClasses(SkillsNativeResourcesTest.class, SkillsTestSupport.class);
                SkillsTestSupport.addSkillFixtures(root);
            })
            .addBuildChainCustomizer(builder -> builder.addBuildStep(context -> {
                List<String> paths = context.consumeMulti(NativeImageResourceBuildItem.class).stream()
                        .flatMap(item -> item.getResources().stream()).sorted().toList();
                try {
                    Files.createDirectories(REGISTERED.getParent());
                    Files.write(REGISTERED, paths);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                // Makes sure that the step is executed
                context.produce(new ServiceStartBuildItem("skills-native-resources-test"));
            }).consumes(NativeImageResourceBuildItem.class).produces(ServiceStartBuildItem.class).build());

    @Test
    public void testResources() throws IOException {
        List<String> registered = Files.readAllLines(REGISTERED).stream()
                .filter(path -> path.startsWith("skills/")).toList();
        assertEquals(List.of(
                "skills/code-review/SKILL.md",
                "skills/code-review/references/checklist.md",
                "skills/summarize/SKILL.md"), registered);
    }

}

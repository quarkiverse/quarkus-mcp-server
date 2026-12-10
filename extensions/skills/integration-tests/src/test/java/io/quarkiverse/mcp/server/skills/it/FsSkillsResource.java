package io.quarkiverse.mcp.server.skills.it;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;

/**
 * Creates a skill directory and configures it as an fs root. This works for both the JVM and the native executable
 * because the directory exists before the application starts.
 */
public class FsSkillsResource implements QuarkusTestResourceLifecycleManager {

    static final String SKILL_MD = """
            ---
            name: farewell
            description: Say goodbye.
            ---

            # Farewell

            Read `phrases.txt`.
            """;

    private Path root;

    @Override
    public Map<String, String> start() {
        try {
            root = Files.createTempDirectory("skills-it");
            Path skill = Files.createDirectories(root.resolve("farewell"));
            Files.writeString(skill.resolve("SKILL.md"), SKILL_MD, StandardCharsets.UTF_8);
            Files.writeString(skill.resolve("phrases.txt"), "Goodbye, Au revoir, Adios.\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Map.of("quarkus.mcp.server.skills.fs.roots", root.toString().replace('\\', '/'));
    }

    @Override
    public void stop() {
        if (root == null) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException e) {
            // Best effort
        }
    }

}

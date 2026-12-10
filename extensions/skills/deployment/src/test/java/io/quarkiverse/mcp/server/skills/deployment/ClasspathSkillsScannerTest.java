package io.quarkiverse.mcp.server.skills.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.quarkiverse.mcp.server.skills.deployment.ClasspathSkillsScanner.Archive;
import io.quarkiverse.mcp.server.skills.deployment.ClasspathSkillsScanner.Result;

public class ClasspathSkillsScannerTest {

    @TempDir
    Path tmp;

    private Path write(String path, String content) throws IOException {
        Path file = tmp.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    @Test
    public void testRootDirectoriesOfAnArchiveAreMerged() throws IOException {
        // The classes and the resources directory of a project in the dev mode
        Path classes = write("classes/skills/review/SKILL.md", "classes").getParent().getParent().getParent();
        Path resources = write("resources/skills/review/references/checklist.md", "checklist").getParent().getParent()
                .getParent().getParent();
        // A file found in both directories is served from the first one
        write("resources/skills/review/SKILL.md", "resources");

        Result result = ClasspathSkillsScanner.scan(List.of(new Archive("app", List.of(classes, resources))), "skills");

        assertTrue(result.problems().isEmpty(), () -> "Unexpected problems: " + result.problems());
        assertEquals(List.of("SKILL.md", "references/checklist.md"),
                List.copyOf(result.skills().get("review").keySet()));
        assertEquals(classes.resolve("skills/review/SKILL.md"), result.skills().get("review").get("SKILL.md"));
        assertEquals("app", result.sources().get("review"));
    }

    @Test
    public void testSkillFoundInMultipleArchives() throws IOException {
        Path first = write("first/skills/review/SKILL.md", "first").getParent().getParent().getParent();
        Path second = write("second/skills/review/SKILL.md", "second").getParent().getParent().getParent();
        write("second/skills/other/SKILL.md", "other");

        Result result = ClasspathSkillsScanner.scan(
                List.of(new Archive("app", List.of(first)), new Archive("org.acme:lib", List.of(second))), "skills");

        assertEquals(1, result.problems().size(), result.problems()::toString);
        assertTrue(result.problems().get(0).contains("[review] is defined in multiple archives: app and org.acme:lib"),
                result.problems().get(0));
        // The first one is kept, the other skills of the second archive are not affected
        assertEquals(first.resolve("skills/review/SKILL.md"), result.skills().get("review").get("SKILL.md"));
        assertEquals("app", result.sources().get("review"));
        assertEquals("org.acme:lib", result.sources().get("other"));
    }

}

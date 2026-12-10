package io.quarkiverse.mcp.server.skills.deployment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.skills.runtime.SkillFiles;
import io.quarkiverse.mcp.server.skills.runtime.SkillUris;

/**
 * Finds the skills under the skills classpath root of the given archives.
 */
final class ClasspathSkillsScanner {

    private static final Logger LOG = Logger.getLogger(ClasspathSkillsScanner.class);

    private ClasspathSkillsScanner() {
    }

    /**
     * An archive that is scanned. An archive may have several root directories, e.g. the classes and the resources
     * directory of a project in the dev mode.
     *
     * @param description describes the archive in the messages
     * @param rootDirectories the root directories of the archive
     */
    record Archive(String description, List<Path> rootDirectories) {
    }

    /**
     * @param skills the skill name mapped to the sorted relative file paths mapped to the files on disk
     * @param sources the skill name mapped to the description of the archive it was found in
     * @param problems the problems that fail the build
     */
    record Result(Map<String, TreeMap<String, Path>> skills, Map<String, String> sources, List<String> problems) {
    }

    /**
     * Skill files found under the root directories of a single archive are merged, as on the classpath: a path found
     * in multiple root directories is served from the first one. A skill must not be found in multiple archives.
     *
     * @param root the skills classpath root, e.g. {@code skills}
     */
    static Result scan(List<Archive> archives, String root) {
        Map<String, TreeMap<String, Path>> skills = new TreeMap<>();
        Map<String, String> sources = new TreeMap<>();
        List<String> problems = new ArrayList<>();
        for (Archive archive : archives) {
            Map<String, TreeMap<String, Path>> found = new TreeMap<>();
            for (Path rootDir : archive.rootDirectories()) {
                Path skillsRoot = rootDir.resolve(root);
                if (Files.isDirectory(skillsRoot)) {
                    scanSkillsRoot(skillsRoot, root, archive, found, problems);
                }
            }
            for (var entry : found.entrySet()) {
                String name = entry.getKey();
                if (skills.containsKey(name)) {
                    problems.add("The skill [%s] is defined in multiple archives: %s and %s".formatted(name,
                            sources.get(name), archive.description()));
                    continue;
                }
                skills.put(name, entry.getValue());
                sources.put(name, archive.description());
            }
        }
        return new Result(skills, sources, problems);
    }

    private static void scanSkillsRoot(Path skillsRoot, String root, Archive archive,
            Map<String, TreeMap<String, Path>> found, List<String> problems) {
        // A skill only serves the regular files that live inside its own directory: the symbolic links and the hidden
        // files found under the root are not a part of a skill
        SkillFiles.Scan scan;
        try {
            scan = SkillFiles.scan(skillsRoot);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan the skills classpath root: " + skillsRoot, e);
        }
        if (!scan.symbolicLinks().isEmpty()) {
            LOG.warnf("Ignored %s symbolic link(s) found under the skills classpath root %s - a skill only serves the"
                    + " files that live inside its directory: %s", scan.symbolicLinks().size(), skillsRoot,
                    String.join(", ", scan.symbolicLinks()));
        }
        for (var entry : scan.files().entrySet()) {
            String path = entry.getKey();
            int slash = path.indexOf('/');
            if (slash <= 0) {
                LOG.warnf("Ignoring the classpath skill file outside of a skill directory: %s/%s", root, path);
                continue;
            }
            String name = path.substring(0, slash);
            String filePath = path.substring(slash + 1);
            try {
                SkillUris.validatePath(filePath);
            } catch (RuntimeException e) {
                problems.add("The skill [%s] from %s: %s".formatted(name, archive.description(), e.getMessage()));
                continue;
            }
            found.computeIfAbsent(name, k -> new TreeMap<>()).putIfAbsent(filePath, entry.getValue());
        }
    }

}

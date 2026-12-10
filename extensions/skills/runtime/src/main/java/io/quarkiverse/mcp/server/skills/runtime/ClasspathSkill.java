package io.quarkiverse.mcp.server.skills.runtime;

import java.util.List;
import java.util.Set;

/**
 * The metadata of a skill served from the classpath, recorded at build time.
 *
 * @param name the name of the skill; must match the {@code name} field of the frontmatter and the directory name
 * @param files the skill files, always including {@code SKILL.md}
 * @param serverNames the names of the server configurations the skill is bound to; an empty set means that the skill is
 *        bound to all server configurations
 */
public record ClasspathSkill(String name, List<ClasspathFile> files, Set<String> serverNames) {

    /**
     * A file of a skill served from the classpath. A classpath resource cannot change at runtime, so its size is
     * recorded at build time and never needs to be computed again.
     *
     * @param path the path of the file relative to the skill directory
     * @param size the number of bytes of the file
     */
    public record ClasspathFile(String path, long size) {
    }

}

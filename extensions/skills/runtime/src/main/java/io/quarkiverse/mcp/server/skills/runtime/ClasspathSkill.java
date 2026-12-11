package io.quarkiverse.mcp.server.skills.runtime;

import java.util.List;
import java.util.Set;

/**
 * The metadata of a skill served from the classpath, recorded at build time.
 *
 * @param name the name of the skill; must match the {@code name} field of the frontmatter and the directory name
 * @param files the paths of the skill files relative to the skill directory, always including {@code SKILL.md}
 * @param serverNames the names of the server configurations the skill is bound to; an empty set means that the skill is
 *        bound to all server configurations
 */
public record ClasspathSkill(String name, List<String> files, Set<String> serverNames) {
}

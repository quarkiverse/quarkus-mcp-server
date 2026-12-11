package io.quarkiverse.mcp.server.skills;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import io.quarkiverse.mcp.server.McpServer;

/**
 * This manager can be used to obtain metadata of the skills served by this application and to register a new skill
 * programmatically.
 * <p>
 * A skill is a directory containing a {@code SKILL.md} file and optional supporting files, as defined by the
 * <a href="https://agentskills.io/specification">Agent Skills specification</a>. Skills are served to MCP clients over the
 * <a href="https://modelcontextprotocol.io/extensions/skills/overview">{@code io.modelcontextprotocol/skills}</a> extension:
 * clients discover them via {@code skills/list}/{@code skills/get} and read their files via {@code resources/read} under
 * {@code skill://} URIs.
 * <p>
 * Skills may come from three sources:
 * <ul>
 * <li>a classpath root (by default {@code skills/}), scanned and validated at build time,</li>
 * <li>a filesystem directory configured with {@code quarkus.mcp.server.skills.fs-root}, scanned at startup,</li>
 * <li>this manager, at any time during the application lifecycle.</li>
 * </ul>
 */
public interface SkillManager {

    String EXTENSION_ID = "io.modelcontextprotocol/skills";

    /**
     * The name of the {@code SKILL.md} file that every skill must contain.
     */
    String SKILL_MD = "SKILL.md";

    /**
     * @param uri the skill URI, i.e. the URI of the skill's {@code SKILL.md}, e.g. {@code skill://code-review/SKILL.md}
     * @param serverName
     * @return the skill with the given URI bound to the given server, or {@code null}
     * @see McpServer
     */
    SkillInfo getSkill(String uri, String serverName);

    /**
     * @param serverName
     * @return the skills bound to the given server, sorted by name
     * @see McpServer
     */
    List<SkillInfo> listSkills(String serverName);

    /**
     * Removes a skill from the given server configuration. The skill files are no longer served via
     * {@code resources/read} on that server. When the skill is bound to other server configurations, it remains
     * available for them.
     *
     * @param uri the skill URI, i.e. the URI of the skill's {@code SKILL.md}
     * @param serverName
     * @return the removed skill or {@code null} if no such skill existed
     * @see McpServer
     */
    SkillInfo removeSkill(String uri, String serverName);

    /**
     * The name and URI must be unique. A skill with the same name can exist on different servers.
     *
     * @param name the skill name; must match the {@code name} field of the frontmatter of the {@code SKILL.md} set with
     *        {@link SkillDefinition#setSkillMd(String)}
     * @return a new definition builder
     * @see SkillDefinition#register()
     */
    SkillDefinition newSkill(String name);

    /**
     * Skill info.
     */
    interface SkillInfo {

        /**
         * @return the skill name, i.e. the {@code name} field of the frontmatter of the {@code SKILL.md}
         */
        String name();

        /**
         * @return the skill URI, i.e. the URI of the skill's {@code SKILL.md}, e.g. {@code skill://code-review/SKILL.md}
         */
        String uri();

        /**
         * @return all YAML frontmatter fields of the {@code SKILL.md}, unchanged, including {@code name} and
         *         {@code description}
         */
        Map<String, Object> frontmatter();

        /**
         * @return {@code true} if the manifest of this skill is {@code "dynamic"}, i.e. the content is generated and does
         *         not have stable digests
         */
        boolean dynamicResources();

        /**
         * @return the complete file manifest of this skill, i.e. the {@code SKILL.md} and every supporting file with its
         *         URI, SHA-256 digest and byte size; empty if {@link #dynamicResources()} returns {@code true}
         */
        List<SkillResourceInfo> resources();

        /**
         * @return the names of the associated server configurations
         * @see McpServer
         */
        Set<String> serverNames();

    }

    /**
     * An entry of the file manifest of a skill.
     */
    interface SkillResourceInfo {

        /**
         * @return the resource URI of the file, e.g. {@code skill://code-review/SKILL.md}
         */
        String uri();

        /**
         * @return the MIME type of the file
         */
        String mimeType();

        /**
         * @return the SHA-256 digest of the file, in the form {@code sha256:<hex>}, or {@code null} if
         *         {@link SkillInfo#dynamicResources()} returns {@code true}
         */
        String digest();

        /**
         * @return the size of the file in bytes, or {@code -1} if {@link SkillInfo#dynamicResources()} returns
         *         {@code true}
         */
        long size();

    }

    /**
     * {@link SkillInfo} definition.
     * <p>
     * This construct is not thread-safe and should not be reused.
     */
    interface SkillDefinition {

        /**
         * Sets the content of the {@code SKILL.md} file, including the YAML frontmatter. The frontmatter must contain the
         * mandatory {@code name} and {@code description} fields, and {@code name} must match the name passed to
         * {@link SkillManager#newSkill(String)}.
         *
         * @param skillMd (must not be {@code null})
         * @return self
         */
        SkillDefinition setSkillMd(String skillMd);

        /**
         * Adds a supporting file; the MIME type is inferred from the file name extension.
         *
         * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
         * @param content (must not be {@code null})
         * @return self
         */
        SkillDefinition addFile(String path, Supplier<byte[]> content);

        /**
         * Adds a supporting file.
         *
         * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
         * @param mimeType
         * @param content (must not be {@code null})
         * @return self
         */
        SkillDefinition addFile(String path, String mimeType, Supplier<byte[]> content);

        /**
         * The skill is bound to the given server configurations by default.
         *
         * @param serverNames
         * @return self
         * @see McpServer
         */
        SkillDefinition setServerNames(String... serverNames);

        /**
         * By default, the manifest of a skill carries the SHA-256 digest and byte size of each file, computed from the
         * served bytes. A skill with generated content that does not have stable digests must be declared
         * {@code "dynamic"}; clients may decline such skills.
         *
         * @param dynamic
         * @return self
         */
        SkillDefinition setDynamicResources(boolean dynamic);

        /**
         * Registers the resulting info, makes the skill files readable via {@code resources/read} and sends a
         * {@code notifications/resources/list_changed} notification to the clients connected to the affected server(s).
         *
         * @return the info
         * @throws IllegalArgumentException if the skill is invalid or a skill with the same name already exists
         */
        SkillInfo register();

    }

}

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
 * <li>filesystem directories configured with {@code quarkus.mcp.server.skills.fs.roots}, scanned at startup,</li>
 * <li>this manager, at any time during the application lifecycle.</li>
 * </ul>
 * A classpath skill is validated at build time, i.e. an invalid skill fails the build. The content of a filesystem root
 * directory is not under the control of the application: an invalid skill directory found there is skipped and logged,
 * both at startup and during a rescan, so that it does not prevent the server from starting. An application that
 * requires all filesystem skills to be valid can enforce it with {@link #reloadFsSkills()}:
 *
 * <pre>
 * void onStart(&#64;Observes StartupEvent event) {
 *     ReloadResult result = skillManager.reloadFsSkills();
 *     if (!result.failed().isEmpty()) {
 *         throw new IllegalStateException("Invalid skills: " + result.failed());
 *     }
 * }
 * </pre>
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
     * Removes a skill previously added with {@link #newSkill(String)} from the given server configuration only. The
     * skill files are no longer served via {@code resources/read} on that server, and a
     * {@code notifications/resources/list_changed} notification is sent to the clients connected to it. When the skill
     * is bound to other server configurations, it remains available for them.
     * <p>
     * Skills loaded from the classpath and from the filesystem are not affected: a filesystem skill is in sync with the
     * filesystem, so it can only be removed by deleting its directory.
     *
     * @param uri the skill URI, i.e. the URI of the skill's {@code SKILL.md}
     * @param serverName
     * @return the removed skill or {@code null} if no such skill existed
     * @see McpServer
     */
    SkillInfo removeSkill(String uri, String serverName);

    /**
     * The combination of the name and the server must be unique, i.e. a skill with the same name can exist on different
     * servers.
     *
     * @param name the skill name; must match the {@code name} field of the frontmatter of the {@code SKILL.md} set with
     *        {@link SkillDefinition#setSkillMd(String)}
     * @return a new definition builder
     * @see SkillDefinition#register()
     */
    SkillDefinition newSkill(String name);

    /**
     * Rescans the filesystem root directories configured with {@code quarkus.mcp.server.skills.fs.roots} and keeps the
     * skills served in sync with the filesystem:
     * <ul>
     * <li>a skill directory that was added is registered and served,</li>
     * <li>a skill directory that was removed is no longer served,</li>
     * <li>a skill whose set of files, content of a file or {@code SKILL.md} frontmatter changed is re-registered.</li>
     * </ul>
     * Skills loaded from the classpath and skills registered with {@link #newSkill(String)} are never affected, even if
     * a directory with the same name appears under a root directory. A skill found under a root directory cannot be
     * removed with {@link #removeSkill(String, String)}.
     * <p>
     * A single {@code notifications/resources/list_changed} notification is sent to the clients of each affected server
     * configuration, and only if something actually changed. A change of the content of a file is detected from the
     * attributes of the file (size, modification time, change time and file key); the content is not read. The content
     * is always read when the client calls {@code resources/read}, so a client reads the current bytes even before a
     * rescan, but only a rescan refreshes the size listed by {@code resources/list} and notifies the clients.
     * <p>
     * A skill directory that fails validation is skipped and logged; the skill keeps the state it had before the
     * rescan, and the other skills are still updated.
     * <p>
     * This method reads from the filesystem and blocks. It must not be called on the Vert.x event loop; use
     * {@code quarkus.mcp.server.skills.fs.scan-interval} to have it invoked periodically on a worker thread instead.
     *
     * @return the skills that changed
     * @throws IllegalStateException if a root directory does not exist or cannot be read
     */
    ReloadResult reloadFsSkills();

    /**
     * The outcome of {@link SkillManager#reloadFsSkills()}. All lists contain skill names and are sorted.
     *
     * @param added the skills that are served now but were not before
     * @param updated the skills whose set of files, content of a file or {@code SKILL.md} frontmatter changed
     * @param removed the skills that were served before but are not anymore
     * @param failed the skill names that could not be loaded, mapped to the reason; these keep their previous state
     */
    record ReloadResult(List<String> added, List<String> updated, List<String> removed, Map<String, String> failed) {

        /**
         * @return {@code true} if the rescan changed the skills served
         */
        public boolean isChanged() {
            return !added.isEmpty() || !updated.isEmpty() || !removed.isEmpty();
        }

    }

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
         * Adds a supporting file with a fixed content; the MIME type is inferred from the file name extension.
         * <p>
         * The array must not be modified until {@link SkillDefinition#register()} returns. The content of a regular skill
         * is copied at that point, so later changes to the array do not affect the skill.
         *
         * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
         * @param content (must not be {@code null})
         * @return self
         */
        default SkillDefinition addFile(String path, byte[] content) {
            return addFile(path, null, content);
        }

        /**
         * Adds a supporting file with a fixed content.
         * <p>
         * The array must not be modified until {@link SkillDefinition#register()} returns. The content of a regular skill
         * is copied at that point, so later changes to the array do not affect the skill. The array of a
         * {@link #setDynamicResources(boolean) dynamic} skill is served as is.
         *
         * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
         * @param mimeType the MIME type; if {@code null} it is inferred from the file name extension
         * @param content (must not be {@code null})
         * @return self
         */
        default SkillDefinition addFile(String path, String mimeType, byte[] content) {
            if (content == null) {
                throw new NullPointerException("The content of a skill file must not be null");
            }
            return addFile(path, mimeType, () -> content);
        }

        /**
         * Adds a supporting file; the MIME type is inferred from the file name extension.
         * <p>
         * The supplier is invoked once, during {@link SkillDefinition#register()}, and a copy of the result is retained -
         * unless the
         * skill is {@link #setDynamicResources(boolean) dynamic}: then the supplier is invoked on every
         * {@code resources/read} and the result is not retained. Prefer {@link #addFile(String, byte[])} if the content is
         * already available.
         *
         * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
         * @param content (must not be {@code null})
         * @return self
         */
        SkillDefinition addFile(String path, Supplier<byte[]> content);

        /**
         * Adds a supporting file. See {@link #addFile(String, Supplier)} for when the supplier is invoked.
         *
         * @param path the path relative to the skill root directory, e.g. {@code references/checklist.md}
         * @param mimeType the MIME type; if {@code null} it is inferred from the file name extension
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
         * <p>
         * The content suppliers of a dynamic skill are invoked on every {@code resources/read} and the result is not
         * retained, so they must be thread-safe. The {@code SKILL.md} content, and thus the frontmatter, is fixed at
         * registration.
         *
         * @param dynamic
         * @return self
         */
        SkillDefinition setDynamicResources(boolean dynamic);

        /**
         * Registers the resulting info, makes the skill files readable via {@code resources/read} and sends a
         * {@code notifications/resources/list_changed} notification to the clients connected to the affected server(s).
         * <p>
         * The content suppliers of a regular (not dynamic) skill are invoked at this point, so that the size of the skill
         * is known and the skill can be checked against the recommended limits. If a supplier fails, the skill is not
         * registered. The content suppliers of a dynamic skill are not invoked; only the number of files is checked.
         *
         * @return the info
         * @throws IllegalArgumentException if the skill is invalid or a skill with the same name already exists for one of the
         *         servers
         */
        SkillInfo register();

    }

}

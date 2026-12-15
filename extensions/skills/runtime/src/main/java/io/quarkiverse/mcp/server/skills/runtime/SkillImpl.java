package io.quarkiverse.mcp.server.skills.runtime;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import io.quarkiverse.mcp.server.skills.SkillManager;

/**
 * A skill served by this application.
 */
final class SkillImpl implements SkillManager.SkillInfo {

    private final String name;
    private final Origin origin;
    private final Map<String, Object> frontmatter;
    private final boolean dynamicResources;
    private final NavigableMap<String, SkillFile> files;
    private final Set<String> serverNames;

    /**
     * Where a skill came from. Only {@link #FS} skills are affected by {@link SkillManager#reloadFsSkills()}.
     */
    enum Origin {

        /**
         * Found under the skills classpath root and recorded at build time.
         */
        CLASSPATH,

        /**
         * Found under one of the {@code fs.roots} directories.
         */
        FS,

        /**
         * Registered with {@link SkillManager#newSkill(String)}.
         */
        PROGRAMMATIC

    }

    /**
     * An entry of a {@code resources/directory/read} result: a direct child of a skill directory.
     *
     * @param uri the URI of the child; directory URIs have no trailing slash
     * @param name the last segment of the child path
     * @param directory {@code true} if the child is a directory ({@code inode/directory})
     * @param mimeType the MIME type; {@code inode/directory} for directories
     */
    record DirectoryEntry(String uri, String name, boolean directory, String mimeType) {
    }

    SkillImpl(String name, Origin origin, Map<String, Object> frontmatter, boolean dynamicResources,
            Map<String, SkillFile> files, Set<String> serverNames) {
        this.name = Objects.requireNonNull(name);
        this.origin = Objects.requireNonNull(origin);
        // Already deeply unmodifiable and ordered, see SkillMdParser
        this.frontmatter = Collections.unmodifiableMap(frontmatter);
        this.dynamicResources = dynamicResources;
        this.files = new TreeMap<>(files);
        this.serverNames = ConcurrentHashMap.newKeySet();
        this.serverNames.addAll(serverNames);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String uri() {
        return SkillUris.fileUri(name, SkillManager.SKILL_MD);
    }

    @Override
    public Map<String, Object> frontmatter() {
        return frontmatter;
    }

    @Override
    public boolean dynamicResources() {
        return dynamicResources;
    }

    @Override
    public List<SkillManager.SkillResourceInfo> resources() {
        return List.copyOf(files.values());
    }

    @Override
    public Set<String> serverNames() {
        return Set.copyOf(serverNames);
    }

    NavigableMap<String, SkillFile> files() {
        return files;
    }

    Origin origin() {
        return origin;
    }

    /**
     * Removes the given server from the bindings of this skill.
     *
     * @return {@code true} if the skill is still bound to at least one server
     */
    boolean removeServer(String serverName) {
        serverNames.remove(serverName);
        return !serverNames.isEmpty();
    }

    /**
     * Lists the direct children of the given directory of this skill, sorted by name.
     *
     * @param directory the directory path relative to the skill root; empty for the skill root directory
     * @return the sorted children, or {@code null} if the directory does not exist
     */
    List<DirectoryEntry> listDirectory(String directory) {
        String prefix = directory.isEmpty() ? "" : directory + "/";
        // Sorted by name; names are unique among the children of a directory
        TreeMap<String, DirectoryEntry> children = new TreeMap<>();
        for (String path : files.keySet()) {
            if (!path.startsWith(prefix)) {
                continue;
            }
            String rest = path.substring(prefix.length());
            int slash = rest.indexOf('/');
            if (slash < 0) {
                // A direct child file
                children.put(rest, new DirectoryEntry(SkillUris.fileUri(name, path), rest, false,
                        files.get(path).mimeType()));
            } else {
                // A file in a child directory
                String dirName = rest.substring(0, slash);
                children.putIfAbsent(dirName,
                        new DirectoryEntry(SkillUris.directoryUri(name, prefix + dirName), dirName, true,
                                "inode/directory"));
            }
        }
        // A directory exists if and only if it contains at least one file, i.e. it has at least one direct child
        return children.isEmpty() ? null : List.copyOf(children.values());
    }

}

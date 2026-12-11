package io.quarkiverse.mcp.server.skills.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;

import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.BlobResourceContents;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.ClasspathByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.FsByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.SuppliedByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillMdParser.ParsedSkillMd;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServersRuntimeConfig;
import io.quarkus.runtime.StartupEvent;

/**
 * Manages the skills served by this application.
 * <p>
 * Skills may come from the classpath (recorded at build time), from filesystem directories configured with
 * {@code quarkus.mcp.server.skills.fs-roots} (scanned at startup) or from the {@link SkillManager} API. Every file of
 * every skill is registered as a programmatic resource, so that clients can read it via {@code resources/read}.
 */
@Singleton
public class SkillManagerImpl implements SkillManager {

    private static final Logger LOG = Logger.getLogger(SkillManagerImpl.class);

    private final ResourceManager resourceManager;
    private final McpSkillsServersRuntimeConfig config;
    private final Instance<ClasspathSkillsMetadata> classpathMetadata;

    private final ConcurrentMap<String, SkillImpl> skills;
    private final AtomicBoolean initialized;

    SkillManagerImpl(ResourceManager resourceManager, McpSkillsServersRuntimeConfig config,
            Instance<ClasspathSkillsMetadata> classpathMetadata) {
        this.resourceManager = resourceManager;
        this.config = config;
        this.classpathMetadata = classpathMetadata;
        this.skills = new ConcurrentHashMap<>();
        this.initialized = new AtomicBoolean();
    }

    void onStart(@Observes StartupEvent event) {
        initialize();
    }

    @Override
    public SkillInfo getSkill(String uri, String serverName) {
        checkInitialized();
        String name = SkillUris.skillNameOf(uri);
        if (name == null) {
            return null;
        }
        SkillImpl skill = skills.get(name);
        return skill != null && skill.serverNames().contains(serverName) ? skill : null;
    }

    @Override
    public List<SkillInfo> listSkills(String serverName) {
        checkInitialized();
        return skills.values().stream()
                .filter(skill -> skill.serverNames().contains(serverName))
                .sorted(Comparator.comparing(SkillInfo::name))
                .map(skill -> (SkillInfo) skill)
                .toList();
    }

    @Override
    public SkillInfo removeSkill(String uri, String serverName) {
        checkInitialized();
        String name = SkillUris.skillNameOf(uri);
        if (name == null) {
            return null;
        }
        SkillImpl skill = skills.get(name);
        if (skill == null || !skill.serverNames().contains(serverName)) {
            return null;
        }
        for (SkillFile file : skill.files().values()) {
            resourceManager.removeResource(file.uri(), serverName);
        }
        if (!skill.removeServer(serverName)) {
            skills.remove(name, skill);
        }
        return skill;
    }

    @Override
    public SkillDefinition newSkill(String name) {
        SkillMdParser.validateName(name);
        return new SkillDefinitionImpl(name);
    }

    SkillImpl findSkill(String name) {
        checkInitialized();
        return skills.get(name);
    }

    private synchronized void initialize() {
        if (initialized.compareAndSet(false, true)) {
            initClasspathSkills();
            initFsSkills();
            LOG.debugf("Initialized %s skill(s)", skills.size());
        }
    }

    private void checkInitialized() {
        if (!initialized.get()) {
            initialize();
        }
    }

    private void initClasspathSkills() {
        if (classpathMetadata.isUnsatisfied()) {
            return;
        }
        ClasspathSkillsMetadata metadata = classpathMetadata.get();
        if (metadata.skills().isEmpty()) {
            return;
        }
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = SkillManagerImpl.class.getClassLoader();
        }
        String root = metadata.root();
        for (ClasspathSkill classpathSkill : metadata.skills()) {
            String name = classpathSkill.name();
            Map<String, SkillFile> files = new TreeMap<>();
            for (String file : classpathSkill.files()) {
                files.put(file, SkillFile.of(name, file, mimeTypeOf(file), false,
                        new ClasspathByteLoader(classLoader, root + "/" + name + "/" + file)));
            }
            // An empty set of server names means that the skill is bound to all server configurations
            Set<String> servers = classpathSkill.serverNames().isEmpty() ? allServers() : classpathSkill.serverNames();
            registerSkill(name, files, servers, false, false);
        }
    }

    private void initFsSkills() {
        // Root directory -> the servers that serve it. A directory shared by multiple server configurations is
        // registered only once - each of its skills is served by all of them.
        Map<Path, Set<String>> serversByRoot = new TreeMap<>();
        for (var entry : config.servers().entrySet()) {
            Optional<List<Path>> fsRoots = entry.getValue().skills().fsRoots();
            if (fsRoots.isPresent()) {
                for (Path root : fsRoots.get()) {
                    serversByRoot.computeIfAbsent(root, rootKey -> new TreeSet<>()).add(entry.getKey());
                }
            }
        }
        // Skill name -> the root directory it was found in; used to detect a skill directory found in multiple roots
        Map<String, Path> skillDirs = new TreeMap<>();
        for (var entry : serversByRoot.entrySet()) {
            scanFsRoot(entry.getKey(), entry.getValue(), skillDirs);
        }
    }

    private void scanFsRoot(Path root, Set<String> serverNames, Map<String, Path> skillDirs) {
        if (!Files.isDirectory(root)) {
            throw new IllegalStateException("The skills fs-root does not exist or is not a directory: " + root);
        }
        try (Stream<Path> entries = Files.list(root)) {
            List<Path> dirs = entries.sorted().toList();
            for (Path skillDir : dirs) {
                if (!Files.isDirectory(skillDir)) {
                    LOG.warnf("Ignoring the file outside of a skill directory: %s", skillDir);
                    continue;
                }
                scanFsSkill(skillDir, serverNames, skillDirs);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan the skills fs-root: " + root, e);
        }
    }

    private void scanFsSkill(Path skillDir, Set<String> serverNames, Map<String, Path> skillDirs) {
        String name = skillDir.getFileName().toString();
        Path foundIn = skillDirs.putIfAbsent(name, skillDir);
        if (foundIn != null && !foundIn.equals(skillDir)) {
            throw new IllegalStateException(
                    "The skill directory [%s] must not be found in multiple skills root directories: %s and %s"
                            .formatted(skillDir, foundIn, skillDir));
        }
        Map<String, SkillFile> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(skillDir)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                // Normalize the separators so that the paths are portable
                String path = skillDir.relativize(file).toString().replace('\\', '/');
                SkillUris.validatePath(path);
                files.put(path, SkillFile.of(name, path, mimeTypeOf(path), false, new FsByteLoader(file)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan the skill directory: " + skillDir, e);
        }
        registerSkill(name, files, serverNames, false, false);
    }

    private Set<String> allServers() {
        return Set.copyOf(config.servers().keySet());
    }

    /**
     * Registers a skill: parses and validates its {@code SKILL.md}, adds it to the registry and registers its files as
     * resources.
     */
    private SkillImpl registerSkill(String name, Map<String, SkillFile> files, Set<String> serverNames,
            boolean dynamicResources, boolean notify) {
        SkillFile skillMd = files.get(SKILL_MD);
        if (skillMd == null) {
            throw new IllegalStateException("The skill [%s] does not contain a %s file".formatted(name, SKILL_MD));
        }
        ParsedSkillMd parsed = SkillMdParser.parse(name, new String(skillMd.load(), StandardCharsets.UTF_8));
        SkillImpl skill = new SkillImpl(name, parsed.frontmatter(), dynamicResources, files, serverNames);
        if (skills.putIfAbsent(name, skill) != null) {
            throw new IllegalStateException("A skill with the name [%s] is already registered".formatted(name));
        }
        try {
            registerResources(skill);
        } catch (RuntimeException e) {
            // Roll back the registration: the map may contain a half-registered skill otherwise
            skills.remove(name, skill);
            throw e;
        }
        if (notify) {
            resourceManager.notifyListChanged(connection -> skill.serverNames().contains(connection.serverName()));
        }
        LOG.debugf("Registered the skill [%s] for the servers %s", name, serverNames);
        return skill;
    }

    private void registerResources(SkillImpl skill) {
        String description = Objects.toString(skill.frontmatter().get("description"), skill.name());
        for (SkillFile file : skill.files().values()) {
            resourceManager.newResource(skill.name() + "/" + file.path())
                    .setDescription(description)
                    .setUri(file.uri())
                    .setMimeType(file.mimeType())
                    .setServerNames(skill.serverNames().toArray(new String[0]))
                    .setNotifyListChanged(false)
                    .setHandler(args -> read(file))
                    .register();
        }
    }

    private static ResourceResponse read(SkillFile file) {
        byte[] bytes = file.load();
        if (MimeTypes.isTextual(file.mimeType())) {
            return new ResourceResponse(
                    new TextResourceContents(file.uri(), new String(bytes, StandardCharsets.UTF_8), file.mimeType()));
        }
        return new ResourceResponse(
                new BlobResourceContents(file.uri(), Base64.getEncoder().encodeToString(bytes), file.mimeType()));
    }

    private static String mimeTypeOf(String path) {
        return SKILL_MD.equals(path) ? "text/markdown" : MimeTypes.of(path);
    }

    class SkillDefinitionImpl implements SkillManager.SkillDefinition {

        private final String name;
        private String skillMd;
        // File path -> (mime type, content supplier)
        private final Map<String, FileEntry> files = new TreeMap<>();
        private String[] serverNames;
        private boolean dynamicResources;

        private record FileEntry(String mimeType, Supplier<byte[]> content) {
        }

        SkillDefinitionImpl(String name) {
            this.name = name;
        }

        @Override
        public SkillDefinition setSkillMd(String skillMd) {
            this.skillMd = Objects.requireNonNull(skillMd);
            return this;
        }

        @Override
        public SkillDefinition addFile(String path, Supplier<byte[]> content) {
            return addFile(path, null, content);
        }

        @Override
        public SkillDefinition addFile(String path, String mimeType, Supplier<byte[]> content) {
            SkillUris.validatePath(path);
            if (SKILL_MD.equals(path)) {
                throw new IllegalArgumentException(
                        "The path of a supporting file must not be %s - use setSkillMd() instead".formatted(SKILL_MD));
            }
            if (files.putIfAbsent(path, new FileEntry(mimeType, content)) != null) {
                throw new IllegalArgumentException("A file with the path [%s] is already added".formatted(path));
            }
            return this;
        }

        @Override
        public SkillDefinition setServerNames(String... serverNames) {
            this.serverNames = Objects.requireNonNull(serverNames);
            return this;
        }

        @Override
        public SkillDefinition setDynamicResources(boolean dynamic) {
            this.dynamicResources = dynamic;
            return this;
        }

        @Override
        public SkillInfo register() {
            if (skillMd == null) {
                throw new IllegalArgumentException(
                        "The content of the %s file must be set with setSkillMd()".formatted(SKILL_MD));
            }
            checkInitialized();
            Map<String, SkillFile> skillFiles = new TreeMap<>();
            skillFiles.put(SKILL_MD, SkillFile.of(name, SKILL_MD, "text/markdown", dynamicResources,
                    new SuppliedByteLoader(() -> skillMd.getBytes(StandardCharsets.UTF_8))));
            for (var entry : files.entrySet()) {
                String mimeType = entry.getValue().mimeType() != null ? entry.getValue().mimeType()
                        : MimeTypes.of(entry.getKey());
                skillFiles.put(entry.getKey(), SkillFile.of(name, entry.getKey(), mimeType, dynamicResources,
                        new SuppliedByteLoader(entry.getValue().content())));
            }
            Set<String> servers = serverNames == null || containsAll(serverNames)
                    ? allServers()
                    : Set.of(serverNames);
            return registerSkill(name, skillFiles, servers, dynamicResources, true);
        }

        private static boolean containsAll(String[] serverNames) {
            for (String serverName : serverNames) {
                if (McpServer.ALL.equals(serverName)) {
                    return true;
                }
            }
            return false;
        }

    }

}

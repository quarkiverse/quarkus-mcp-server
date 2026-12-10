package io.quarkiverse.mcp.server.skills.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.BlobResourceContents;
import io.quarkiverse.mcp.server.McpServer;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceManager.ResourceDefinition;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.runtime.McpMetadata;
import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.ClasspathSkill.ClasspathFile;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.ClasspathByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.FsByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillFile.SuppliedByteLoader;
import io.quarkiverse.mcp.server.skills.runtime.SkillImpl.Origin;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsBuildTimeConfig;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServerRuntimeConfig;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServersRuntimeConfig;
import io.quarkus.runtime.Startup;
import io.vertx.core.Vertx;

/**
 * Manages the skills served by this application.
 * <p>
 * Skills may come from the classpath (recorded at build time), from filesystem directories configured with
 * {@code quarkus.mcp.server.skills.fs.roots} (scanned at startup) or from the {@link SkillManager} API. Every file of
 * every skill is registered as a programmatic resource, so that clients can read it via {@code resources/read}.
 * <p>
 * The filesystem root directories can be rescanned at any time with {@link #reloadFsSkills()}, either explicitly or
 * periodically when {@code quarkus.mcp.server.skills.fs.scan-interval} is set.
 */
@Singleton
public class SkillManagerImpl implements SkillManager {

    private static final Logger LOG = Logger.getLogger(SkillManagerImpl.class);

    private record SkillKey(String name, String serverName) {
    }

    private final ResourceManager resourceManager;
    private final McpMetadata metadata;
    private final McpSkillsServersRuntimeConfig config;
    private final McpSkillsBuildTimeConfig buildTimeConfig;
    private final Instance<ClasspathSkillsMetadata> classpathMetadata;
    private final Vertx vertx;

    // A skill name must be unique per server, a skill bound to multiple servers is stored under a key for each of them
    private final ConcurrentMap<SkillKey, SkillImpl> skills;
    private final AtomicBoolean initialized;
    // The failure that aborted the initialization, if any; it is rethrown to every subsequent caller
    private volatile RuntimeException initFailure;
    // true while a periodic rescan is running; a tick that finds a rescan in progress is skipped
    private final AtomicBoolean scanInProgress;
    // The failures of the last scan of the fs roots, by skill name; only accessed by syncFsSkills() under the lock
    private Map<String, String> reportedFailures = Map.of();
    // -1 if the fs roots are not rescanned periodically
    private volatile long scanTimerId = -1;

    SkillManagerImpl(ResourceManager resourceManager, McpMetadata metadata, McpSkillsServersRuntimeConfig config,
            McpSkillsBuildTimeConfig buildTimeConfig, Instance<ClasspathSkillsMetadata> classpathMetadata,
            Vertx vertx) {
        this.resourceManager = resourceManager;
        this.metadata = metadata;
        this.config = config;
        this.buildTimeConfig = buildTimeConfig;
        this.classpathMetadata = classpathMetadata;
        this.vertx = vertx;
        this.skills = new ConcurrentHashMap<>();
        this.initialized = new AtomicBoolean();
        this.scanInProgress = new AtomicBoolean();
    }

    @Startup
    void onStart() {
        initialize();
        startPeriodicScan();
    }

    @PreDestroy
    void destroy() {
        if (scanTimerId != -1) {
            vertx.cancelTimer(scanTimerId);
        }
    }

    @Override
    public SkillInfo getSkill(String uri, String serverName) {
        checkInitialized();
        String name = SkillUris.skillNameOf(uri);
        if (name == null) {
            return null;
        }
        return skills.get(new SkillKey(name, serverName));
    }

    @Override
    public List<SkillInfo> listSkills(String serverName) {
        checkInitialized();
        return skills.entrySet().stream()
                .filter(entry -> entry.getKey().serverName().equals(serverName))
                .map(Map.Entry::getValue)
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
        SkillImpl skill = skills.get(new SkillKey(name, serverName));
        // Only the skills added with newSkill() can be removed, a rescan is in charge of the skills found on the
        // filesystem and the skills found on the classpath are fixed
        if (skill == null || skill.origin() != Origin.PROGRAMMATIC) {
            return null;
        }
        for (SkillFile file : skill.files().values()) {
            resourceManager.removeResource(file.uri(), serverName);
        }
        skills.remove(new SkillKey(name, serverName), skill);
        skill.removeServer(serverName);
        // The resources are registered without the list_changed notification
        resourceManager.notifyListChanged(connection -> serverName.equals(connection.serverName()));
        return skill;
    }

    @Override
    public SkillDefinition newSkill(String name) {
        SkillMdParser.validateName(name);
        return new SkillDefinitionImpl(name);
    }

    SkillImpl findSkill(String name, String serverName) {
        checkInitialized();
        return skills.get(new SkillKey(name, serverName));
    }

    /**
     * @return the distinct skills; a skill bound to multiple servers is stored under multiple keys
     */
    private Set<SkillImpl> distinctSkills() {
        Set<SkillImpl> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        distinct.addAll(skills.values());
        return distinct;
    }

    /**
     * Reserves the name of the skill for each server the skill is bound to.
     *
     * @throws IllegalArgumentException if a skill with the same name is already registered for one of the servers; no
     *         server stays reserved in that case
     */
    private void bind(SkillImpl skill) {
        List<SkillKey> reserved = new ArrayList<>();
        for (String serverName : skill.serverNames()) {
            SkillKey key = new SkillKey(skill.name(), serverName);
            if (skills.putIfAbsent(key, skill) != null) {
                reserved.forEach(reservedKey -> skills.remove(reservedKey, skill));
                throw new IllegalArgumentException("A skill with the name [%s] is already registered for the server [%s]"
                        .formatted(skill.name(), serverName));
            }
            reserved.add(key);
        }
    }

    private void unbind(SkillImpl skill) {
        for (String serverName : skill.serverNames()) {
            skills.remove(new SkillKey(skill.name(), serverName), skill);
        }
    }

    /**
     * Makes the skill available: reserves its name and registers its files as resources. Nothing stays registered if this
     * method fails.
     */
    private void activate(SkillImpl skill) {
        bind(skill);
        try {
            registerResources(skill);
        } catch (RuntimeException e) {
            // The resources registered so far were already removed; the name must be released as well
            unbind(skill);
            throw e;
        }
    }

    private synchronized void initialize() {
        if (initialized.get()) {
            return;
        }
        if (initFailure != null) {
            // The registry is half-initialized and cannot be built again; every caller must see the original failure
            // instead of an incomplete list of skills
            throw initFailure;
        }
        try {
            initClasspathSkills();
            initFsSkills();
        } catch (RuntimeException e) {
            initFailure = e;
            throw e;
        }
        initialized.set(true);
        LOG.debugf("Initialized %s skill(s)", distinctSkills().size());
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
            for (ClasspathFile file : classpathSkill.files()) {
                files.put(file.path(), SkillFile.of(name, file.path(), mimeTypeOf(file.path()), false,
                        new ClasspathByteLoader(classLoader, root + "/" + name + "/" + file.path(), file.size())));
            }
            // An empty set of server names means that the skill is bound to all server configurations
            Set<String> servers = classpathSkill.serverNames().isEmpty() ? allServers() : classpathSkill.serverNames();
            registerSkill(name, Origin.CLASSPATH, files, servers, false, false);
        }
    }

    /**
     * Registers the skills found under the fs root directories. An invalid skill is skipped and reported, exactly as
     * it would be during a rescan: the content of the root directories is data that the server does not control, and
     * a single broken skill directory must not prevent the server from starting.
     * <p>
     * A root directory that does not exist is a configuration error and is still fatal.
     */
    private void initFsSkills() {
        // The very same code path as a rescan: at this point the registry only holds the classpath skills, so every
        // skill directory found is an addition
        syncFsSkills(true, false);
    }

    /**
     * Logs the problems of a skill found under an fs root directory: the limits it exceeds and the files that are not
     * served. The skill itself is served.
     */
    private void checkScanned(ScannedSkill scanned) {
        checkLimits(scanned.name(), scanned.files().size(), scanned.totalBytes());
        if (!scanned.symbolicLinks().isEmpty()) {
            LOG.warnf("Ignored %s symbolic link(s) found in the directory of the skill [%s] - a skill only serves the"
                    + " files that live inside its directory: %s", scanned.symbolicLinks().size(), scanned.name(),
                    String.join(", ", scanned.symbolicLinks()));
        }
    }

    /**
     * Logs a warning if the skill exceeds the limits recommended by the Skills extension. The skill is still served.
     *
     * @param totalBytes the total size of the files, or {@link SkillLimits#UNKNOWN_SIZE} if it is not known
     */
    private void checkLimits(String name, int fileCount, long totalBytes) {
        String message = SkillLimits.exceeded(name, fileCount, totalBytes, buildTimeConfig.maxFiles(),
                buildTimeConfig.maxSize().asLongValue());
        if (message != null) {
            LOG.warn(message);
        }
    }

    /**
     * A skill directory found under one of the fs root directories. The files are not read yet; the total size is
     * obtained from the file attributes.
     *
     * @param dir the real path of the skill directory
     * @param symbolicLinks the paths of the symbolic links that are not served
     */
    private record ScannedSkill(String name, Path dir, Map<String, SkillFile> files, Set<String> serverNames,
            long totalBytes, List<String> symbolicLinks) {
    }

    /**
     * The outcome of a scan of all fs root directories.
     *
     * @param skills the skill directories found
     * @param failures the skill directories that cannot be served, by skill name, mapped to the reason
     */
    private record FsScan(List<ScannedSkill> skills, Map<String, String> failures) {
    }

    /**
     * @return the fs root directories mapped to the servers that serve them. A directory shared by multiple server
     *         configurations is scanned only once - each of its skills is served by all of them.
     */
    private Map<Path, Set<String>> serversByRoot() {
        Map<Path, Set<String>> serversByRoot = new TreeMap<>();
        for (var entry : config.servers().entrySet()) {
            Optional<List<Path>> roots = entry.getValue().skills().fs().roots();
            if (roots.isPresent()) {
                for (Path root : roots.get()) {
                    // "skills" and "./skills" are the same root directory
                    Path normalized = root.toAbsolutePath().normalize();
                    serversByRoot.computeIfAbsent(normalized, rootKey -> new TreeSet<>()).add(entry.getKey());
                }
            }
        }
        return serversByRoot;
    }

    /**
     * Scans all fs root directories. Only the directory structure is read; the content of a file is read when it is
     * served, and the {@code SKILL.md} is parsed when the skill is registered.
     *
     * @throws IllegalStateException if a root directory does not exist or cannot be read
     */
    private FsScan scanFsRoots() {
        List<ScannedSkill> scanned = new ArrayList<>();
        Map<String, String> failures = new TreeMap<>();
        // The directories that claim a skill name for a server, including the directories that cannot be served
        Map<SkillKey, Set<Path>> claims = new TreeMap<>(
                Comparator.comparing(SkillKey::name).thenComparing(SkillKey::serverName));
        for (var entry : serversByRoot().entrySet()) {
            Path root = entry.getKey();
            Set<String> serverNames = entry.getValue();
            if (!Files.isDirectory(root)) {
                throw new IllegalStateException("The skills fs root does not exist or is not a directory: " + root);
            }
            try (Stream<Path> entries = Files.list(root)) {
                for (Path skillDir : entries.sorted().toList()) {
                    if (!Files.isDirectory(skillDir)) {
                        LOG.warnf("Ignoring the file outside of a skill directory: %s", skillDir);
                        continue;
                    }
                    scanFsSkill(skillDir, serverNames, scanned, failures, claims);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to scan the skills fs root: " + root, e);
            }
        }
        return new FsScan(resolveConflicts(scanned, failures, claims), failures);
    }

    /**
     * A skill name must be unique per server. If multiple directories claim the same name for a server, none of them is
     * served by this server, regardless of the order of the root directories and of the directories that failed to
     * scan.
     */
    private static List<ScannedSkill> resolveConflicts(List<ScannedSkill> scanned, Map<String, String> failures,
            Map<SkillKey, Set<Path>> claims) {
        Map<String, Set<String>> conflictedServers = new TreeMap<>();
        for (var claim : claims.entrySet()) {
            Set<Path> dirs = claim.getValue();
            if (dirs.size() > 1) {
                SkillKey key = claim.getKey();
                conflictedServers.computeIfAbsent(key.name(), n -> new TreeSet<>()).add(key.serverName());
                failures.put(key.name(), ("the skill directory must not be found in multiple skills root directories for"
                        + " the same server [%s]: %s").formatted(key.serverName(),
                                dirs.stream().map(Path::toString).sorted().collect(Collectors.joining(", "))));
            }
        }
        if (conflictedServers.isEmpty()) {
            return scanned;
        }
        List<ScannedSkill> result = new ArrayList<>();
        for (ScannedSkill skill : scanned) {
            Set<String> conflicted = conflictedServers.getOrDefault(skill.name(), Set.of());
            if (conflicted.isEmpty()) {
                result.add(skill);
                continue;
            }
            Set<String> servers = new TreeSet<>(skill.serverNames());
            servers.removeAll(conflicted);
            if (!servers.isEmpty()) {
                result.add(new ScannedSkill(skill.name(), skill.dir(), skill.files(), servers, skill.totalBytes(),
                        skill.symbolicLinks()));
            }
        }
        return result;
    }

    private void scanFsSkill(Path skillDir, Set<String> rootServerNames, List<ScannedSkill> scanned,
            Map<String, String> failures, Map<SkillKey, Set<Path>> claims) {
        String name = skillDir.getFileName().toString();
        if (!SkillMdParser.isValidName(name)) {
            // The name of the directory is the name of the skill, i.e. a directory that cannot be a skill is not a
            // broken skill but something else entirely, such as .git or node_modules
            LOG.debugf("Ignoring the directory that cannot be a skill directory: %s", skillDir);
            return;
        }
        Path realDir;
        try {
            // The skill directory itself may be a symbolic link: composing a root directory from skills that live
            // elsewhere is the choice of whoever configures the root directory. The links found _inside_ a skill are
            // never followed though, so the walk must start from the real directory.
            realDir = skillDir.toRealPath();
        } catch (IOException e) {
            claim(claims, name, rootServerNames, skillDir.toAbsolutePath().normalize());
            failures.put(name, "unable to resolve the skill directory " + skillDir + ": " + e);
            return;
        }
        // The name of a skill must be unique per server: a directory with the same name found under a root directory of
        // another server is a different skill. The conflicts are resolved when all roots are scanned.
        claim(claims, name, rootServerNames, realDir);
        Set<String> serverNames = new TreeSet<>(rootServerNames);
        ScannedSkill sameDir = null;
        for (ScannedSkill other : scanned) {
            if (other.name().equals(name) && other.dir().equals(realDir)) {
                sameDir = other;
                break;
            }
        }
        if (sameDir != null) {
            // The very same directory found under multiple root directories is served by all their servers
            scanned.remove(sameDir);
            serverNames.addAll(sameDir.serverNames());
            scanned.add(new ScannedSkill(name, realDir, sameDir.files(), serverNames, sameDir.totalBytes(),
                    sameDir.symbolicLinks()));
            return;
        }
        SkillFiles.Scan scan;
        try {
            scan = SkillFiles.scan(realDir);
        } catch (IOException e) {
            failures.put(name, "unable to scan the skill directory " + realDir + ": " + e);
            return;
        }
        Map<String, SkillFile> files = new TreeMap<>();
        try {
            for (var file : scan.files().entrySet()) {
                String path = file.getKey();
                SkillUris.validatePath(path);
                files.put(path, SkillFile.of(name, path, mimeTypeOf(path), false, new FsByteLoader(file.getValue())));
            }
        } catch (RuntimeException e) {
            failures.put(name, reason(e));
            return;
        }
        scanned.add(new ScannedSkill(name, realDir, files, serverNames, scan.totalBytes(), scan.symbolicLinks()));
    }

    private static void claim(Map<SkillKey, Set<Path>> claims, String name, Set<String> serverNames, Path dir) {
        for (String serverName : serverNames) {
            claims.computeIfAbsent(new SkillKey(name, serverName), k -> new TreeSet<>()).add(dir);
        }
    }

    private static List<String> formatFailures(Map<String, String> failures) {
        return failures.entrySet().stream().map(e -> "The skill [%s]: %s".formatted(e.getKey(), e.getValue())).toList();
    }

    /**
     * Logs the skill directories that cannot be served. If {@code deduplicate} is set, a failure that was already
     * reported by the previous scan with the very same reason is only logged at the debug level.
     */
    private void warnSkipped(String context, Map<String, String> failures, boolean deduplicate) {
        Map<String, String> toReport = new TreeMap<>(failures);
        if (deduplicate) {
            toReport.entrySet().removeIf(e -> e.getValue().equals(reportedFailures.get(e.getKey())));
            if (toReport.size() < failures.size()) {
                LOG.debugf("%s invalid skill(s) %s still invalid: %s", failures.size() - toReport.size(), context,
                        failures.keySet().stream().filter(name -> !toReport.containsKey(name)).toList());
            }
        }
        reportedFailures = Map.copyOf(failures);
        if (toReport.isEmpty()) {
            return;
        }
        LOG.warnf("Skipped %s invalid skill(s) %s:%n - %s", toReport.size(), context,
                String.join("\n - ", formatFailures(toReport)));
    }

    @Override
    public synchronized ReloadResult reloadFsSkills() {
        checkInitialized();
        return syncFsSkills(false, false);
    }

    /**
     * A rescan that does not repeat the warnings about the skills that are still invalid.
     */
    private synchronized ReloadResult rescanFsSkills() {
        checkInitialized();
        return syncFsSkills(false, true);
    }

    /**
     * Brings the registered fs skills in sync with the content of the fs root directories. An invalid skill directory
     * is skipped and reported; the skill keeps the state it had before, if any.
     *
     * @param startup {@code true} during the initialization, when no client can be connected yet
     * @param deduplicate {@code true} if the failures that were already reported by the previous scan are not logged
     *        again
     */
    private ReloadResult syncFsSkills(boolean startup, boolean deduplicate) {
        FsScan scan = scanFsRoots();
        Map<String, String> failures = new TreeMap<>(scan.failures());
        List<String> added = new ArrayList<>();
        List<String> updated = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        // The servers whose effective resource list changed
        Set<String> affectedServers = new TreeSet<>();

        // The (name, server) pairs found on the filesystem
        Set<SkillKey> covered = new LinkedHashSet<>();
        for (ScannedSkill scanned : scan.skills()) {
            String name = scanned.name();
            Set<String> serverNames = new TreeSet<>(scanned.serverNames());
            for (String serverName : scanned.serverNames()) {
                SkillImpl owner = skills.get(new SkillKey(name, serverName));
                if (owner != null && owner.origin() != Origin.FS) {
                    // A classpath or programmatic skill owns the name on this server; the directory is ignored
                    failures.put(name, "a skill with this name is already registered from %s for the server [%s]"
                            .formatted(owner.origin(), serverName));
                    serverNames.remove(serverName);
                }
            }
            serverNames.forEach(serverName -> covered.add(new SkillKey(name, serverName)));
            if (serverNames.isEmpty()) {
                continue;
            }
            SkillImpl candidate;
            try {
                // Validates the skill before anything is mutated, so a broken skill keeps its previous state
                candidate = buildSkill(name, Origin.FS, scanned.files(), serverNames, false);
            } catch (RuntimeException e) {
                failures.put(name, reason(e));
                continue;
            }
            // The skills currently registered for the servers; normally there is at most one
            Set<SkillImpl> existing = Collections.newSetFromMap(new IdentityHashMap<>());
            for (String serverName : serverNames) {
                SkillImpl current = skills.get(new SkillKey(name, serverName));
                if (current != null) {
                    existing.add(current);
                }
            }
            try {
                if (existing.isEmpty()) {
                    activate(candidate);
                    added.add(name);
                    affectedServers.addAll(candidate.serverNames());
                    // Only checked when the skill changes, so that a periodic rescan does not repeat the warnings
                    checkScanned(scanned);
                } else if (!isUnchanged(existing, candidate)) {
                    // The set of files, the content of a file, the frontmatter or the servers changed; the resources must
                    // be registered anew: the size of a resource is set when it is registered and the digests are
                    // computed again.
                    replaceSkills(existing, candidate);
                    updated.add(name);
                    affectedServers.addAll(candidate.serverNames());
                    existing.forEach(current -> affectedServers.addAll(current.serverNames()));
                    checkScanned(scanned);
                }
            } catch (RuntimeException e) {
                String reason = reason(e);
                if (deduplicate && reason.equals(reportedFailures.get(name))) {
                    LOG.debugf(e, "Still unable to register the skill [%s] found under the skills fs roots", name);
                } else {
                    LOG.errorf(e, "Unable to register the skill [%s] found under the skills fs roots", name);
                }
                failures.put(name, reason);
            }
        }

        for (SkillImpl current : distinctSkills()) {
            if (current.origin() == Origin.FS && !failures.containsKey(current.name())
                    && current.serverNames().stream()
                            .noneMatch(serverName -> covered.contains(new SkillKey(current.name(), serverName)))) {
                unregisterResources(current);
                unbind(current);
                removed.add(current.name());
                affectedServers.addAll(current.serverNames());
            }
        }

        warnSkipped(startup ? "found under the skills fs roots" : "while rescanning the skills fs roots", failures,
                deduplicate);
        if (!affectedServers.isEmpty() && !startup) {
            // No client can be connected during the initialization, so there is nothing to notify
            LOG.debugf("Rescanned the skills fs roots: +%s ~%s -%s", added, updated, removed);
            resourceManager.notifyListChanged(connection -> affectedServers.contains(connection.serverName()));
        }
        return new ReloadResult(List.copyOf(added), List.copyOf(updated), List.copyOf(removed), Map.copyOf(failures));
    }

    private void startPeriodicScan() {
        OptionalLong interval = scanIntervalMs(config);
        if (interval.isEmpty()) {
            return;
        }
        if (serversByRoot().isEmpty()) {
            LOG.warnf("The skills fs scan interval is set but no fs root directory is configured");
            return;
        }
        LOG.debugf("The skills fs roots are rescanned every %s ms", interval.getAsLong());
        scanTimerId = vertx.setPeriodic(interval.getAsLong(), id -> scanPeriodically());
    }

    private void scanPeriodically() {
        if (!scanInProgress.compareAndSet(false, true)) {
            LOG.debug("Skipping a rescan of the skills fs roots: the previous rescan is still running");
            return;
        }
        // The scan reads from the filesystem and must not run on the event loop
        vertx.executeBlocking(() -> {
            try {
                rescanFsSkills();
            } catch (RuntimeException e) {
                LOG.error("Unable to rescan the skills fs roots", e);
            } finally {
                scanInProgress.set(false);
            }
            return null;
        });
    }

    /**
     * @return the shortest scan interval of all server configurations, or empty if no server configuration enables the
     *         periodic rescan
     */
    static OptionalLong scanIntervalMs(McpSkillsServersRuntimeConfig config) {
        long interval = Long.MAX_VALUE;
        for (McpSkillsServerRuntimeConfig serverConfig : config.servers().values()) {
            Optional<Duration> scanInterval = serverConfig.skills().fs().scanInterval();
            if (scanInterval.isPresent() && !scanInterval.get().isZero() && !scanInterval.get().isNegative()) {
                interval = Math.min(interval, scanInterval.get().toMillis());
            }
        }
        // A Vert.x periodic timer requires a delay of at least one millisecond
        return interval == Long.MAX_VALUE ? OptionalLong.empty() : OptionalLong.of(Math.max(1, interval));
    }

    /**
     * @return the names of all the servers known at build time, i.e. the default server and the servers declared by the
     *         transports. Not the keys of the skills configuration: a server that has no {@code skills} configuration
     *         entry is not one of them, but it is still a server that serves the skills bound to all servers.
     */
    private Set<String> allServers() {
        return Set.copyOf(metadata.serverNames());
    }

    /**
     * Parses and validates the {@code SKILL.md} of a skill and builds it. Nothing is registered, so a skill that fails
     * validation leaves no trace.
     */
    private SkillImpl buildSkill(String name, Origin origin, Map<String, SkillFile> files, Set<String> serverNames,
            boolean dynamicResources) {
        SkillFile skillMd = files.get(SKILL_MD);
        if (skillMd == null) {
            // The reason is reported as the value of a map keyed by the skill name, so it must not repeat the name
            throw new IllegalStateException("the skill does not contain a %s file".formatted(SKILL_MD));
        }
        Map<String, Object> frontmatter = SkillMdParser.parse(name, SkillMdParser.decodeUtf8(skillMd.load()));
        return new SkillImpl(name, origin, frontmatter, dynamicResources, files, serverNames);
    }

    /**
     * Registers a skill: parses and validates its {@code SKILL.md}, adds it to the registry and registers its files as
     * resources.
     */
    private SkillImpl registerSkill(String name, Origin origin, Map<String, SkillFile> files, Set<String> serverNames,
            boolean dynamicResources, boolean notify) {
        SkillImpl skill = buildSkill(name, origin, files, serverNames, dynamicResources);
        activate(skill);
        if (notify) {
            resourceManager.notifyListChanged(connection -> skill.serverNames().contains(connection.serverName()));
        }
        LOG.debugf("Registered the skill [%s] for the servers %s", name, serverNames);
        return skill;
    }

    /**
     * Registers the files of the skill as resources. If the registration of a file fails, the files registered so far are
     * unregistered, i.e. either all the files are registered or none is. Only the files registered by this method are
     * removed: the failure is likely caused by a resource of someone else that must not be touched.
     */
    private void registerResources(SkillImpl skill) {
        List<SkillFile> registered = new ArrayList<>();
        try {
            doRegisterResources(skill, registered);
        } catch (RuntimeException e) {
            for (SkillFile file : registered) {
                removeResources(file, skill);
            }
            throw e;
        }
    }

    private void doRegisterResources(SkillImpl skill, List<SkillFile> registered) {
        String skillDescription = Objects.toString(skill.frontmatter().get("description"), skill.name());
        for (SkillFile file : skill.files().values()) {
            boolean isSkillMd = SKILL_MD.equals(file.path());
            // The description of the skill describes the SKILL.md, not every file of the skill: a client that
            // browses resources/list must be able to tell the entry point from a supporting file
            ResourceDefinition definition = resourceManager.newResource(skill.name() + "/" + file.path())
                    .setTitle(isSkillMd ? skill.name() : file.path())
                    .setDescription(isSkillMd ? skillDescription
                            : "A supporting file of the skill [%s].".formatted(skill.name()))
                    .setUri(file.uri())
                    .setMimeType(file.mimeType())
                    .setServerNames(skill.serverNames().toArray(new String[0]))
                    .setNotifyListChanged(false)
                    .setHandler(args -> read(file));
            long size = file.sizeHint();
            if (size >= 0 && size <= Integer.MAX_VALUE) {
                definition.setSize((int) size);
            }
            definition.register();
            registered.add(file);
        }
    }

    private static boolean isUnchanged(Set<SkillImpl> existing, SkillImpl candidate) {
        if (existing.size() != 1) {
            return false;
        }
        SkillImpl current = existing.iterator().next();
        if (!current.files().keySet().equals(candidate.files().keySet())
                || !current.frontmatter().equals(candidate.frontmatter())
                || !current.serverNames().equals(candidate.serverNames())) {
            return false;
        }
        // The content of a file changed; its digest and size must be refreshed and the clients must be notified
        for (var entry : current.files().entrySet()) {
            if (!Objects.equals(entry.getValue().registeredFingerprint(),
                    candidate.files().get(entry.getKey()).registeredFingerprint())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Replaces the current skills with the candidate. The URIs are the same, so the resources of the current skills must
     * be removed first. If the registration of the candidate fails, the current skills are restored and the exception is
     * rethrown, i.e. the skills keep the state they had before.
     */
    private void replaceSkills(Set<SkillImpl> currents, SkillImpl candidate) {
        // The digests of the files that did not change are not computed again
        for (SkillImpl current : currents) {
            for (var file : candidate.files().entrySet()) {
                SkillFile previous = current.files().get(file.getKey());
                if (previous != null) {
                    file.getValue().adoptManifestFrom(previous);
                }
            }
        }
        for (SkillImpl current : currents) {
            unregisterResources(current);
            unbind(current);
        }
        try {
            activate(candidate);
        } catch (RuntimeException e) {
            for (SkillImpl current : currents) {
                try {
                    activate(current);
                } catch (RuntimeException restoreFailure) {
                    // Nothing of the skill stays registered; do not serve a skill that has no resources
                    LOG.errorf(restoreFailure, "Unable to restore the skill [%s]", current.name());
                    e.addSuppressed(restoreFailure);
                }
            }
            throw e;
        }
    }

    private void unregisterResources(SkillImpl skill) {
        for (SkillFile file : skill.files().values()) {
            removeResources(file, skill);
        }
    }

    private void removeResources(SkillFile file, SkillImpl skill) {
        for (String serverName : skill.serverNames()) {
            resourceManager.removeResource(file.uri(), serverName);
        }
    }

    private static ResourceResponse read(SkillFile file) {
        byte[] bytes = file.load();
        if (MimeTypes.isTextual(file.mimeType())) {
            // The client must receive the bytes the digest was computed from: a file that is not valid UTF-8 cannot be
            // served as text without replacing the malformed bytes
            String text = SkillMdParser.tryDecodeUtf8(bytes);
            if (text != null) {
                return new ResourceResponse(new TextResourceContents(file.uri(), text, file.mimeType()));
            }
            LOG.debugf("Serving the textual file %s as a blob: it is not valid UTF-8", file.uri());
        }
        return new ResourceResponse(
                new BlobResourceContents(file.uri(), Base64.getEncoder().encodeToString(bytes), file.mimeType()));
    }

    private static String reason(RuntimeException e) {
        // An exception such as NullPointerException may not have a message
        return e.getMessage() != null ? e.getMessage() : e.toString();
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
                    new SuppliedByteLoader(() -> skillMd.getBytes(StandardCharsets.UTF_8), !dynamicResources)));
            for (var entry : files.entrySet()) {
                String mimeType = entry.getValue().mimeType() != null ? entry.getValue().mimeType()
                        : MimeTypes.of(entry.getKey());
                skillFiles.put(entry.getKey(), SkillFile.of(name, entry.getKey(), mimeType, dynamicResources,
                        new SuppliedByteLoader(entry.getValue().content(), !dynamicResources)));
            }
            // The content of a regular skill is retained, so it is loaded now: the size of the skill is checked, and a
            // supplier that fails prevents the registration. A dynamic skill is generated on every read.
            long totalBytes = 0;
            if (!dynamicResources) {
                for (SkillFile file : skillFiles.values()) {
                    totalBytes += file.load().length;
                }
            } else {
                totalBytes = SkillLimits.UNKNOWN_SIZE;
            }
            Set<String> servers = serverNames == null || containsAll(serverNames)
                    ? allServers()
                    : Set.of(serverNames);
            SkillInfo registered = registerSkill(name, Origin.PROGRAMMATIC, skillFiles, servers, dynamicResources,
                    true);
            checkLimits(name, skillFiles.size(), totalBytes);
            return registered;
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

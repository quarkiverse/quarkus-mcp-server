package io.quarkiverse.mcp.server.skills.deployment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.ClasspathSkill;
import io.quarkiverse.mcp.server.skills.runtime.ClasspathSkill.ClasspathFile;
import io.quarkiverse.mcp.server.skills.runtime.ClasspathSkillsMetadata;
import io.quarkiverse.mcp.server.skills.runtime.SkillLimits;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkiverse.mcp.server.skills.runtime.SkillMdParser;
import io.quarkiverse.mcp.server.skills.runtime.SkillsExtension;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsBuildTimeConfig;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServersBuildTimeConfig;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.deployment.ApplicationArchive;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.ApplicationArchivesBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.nativeimage.NativeImageResourceBuildItem;
import io.quarkus.gizmo2.Const;
import io.quarkus.gizmo2.Expr;
import io.quarkus.gizmo2.creator.BlockCreator;
import io.quarkus.gizmo2.creator.ClassCreator;
import io.quarkus.gizmo2.desc.MethodDesc;
import io.quarkus.maven.dependency.ArtifactKey;

/**
 * Scans the classpath for skills, validates them and generates the bytecode that builds the runtime metadata.
 * <p>
 * The file list of the classpath skills must be recorded at build time - a jar on the classpath cannot be walked at
 * runtime.
 * <p>
 * The bytecode is generated into the creator of the synthetic {@link ClasspathSkillsMetadata} bean, with one method per
 * skill. The bytecode of a single method is limited in size and a skill contributes a constant per file; one method per
 * skill keeps that limit out of reach for any realistic number of skills and files.
 */
class McpSkillsProcessor {

    private static final Logger LOG = Logger.getLogger(McpSkillsProcessor.class);

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem("mcp-server-skills");
    }

    @BuildStep
    void registerBeans(BuildProducer<AdditionalBeanBuildItem> additionalBeans) {
        additionalBeans.produce(AdditionalBeanBuildItem.builder()
                .setUnremovable()
                .addBeanClasses(SkillManagerImpl.class, SkillsExtension.class)
                .build());
    }

    @BuildStep
    void generateClasspathSkillsMetadata(McpSkillsBuildTimeConfig config,
            McpSkillsServersBuildTimeConfig serversConfig,
            ApplicationArchivesBuildItem applicationArchives,
            BuildProducer<ValidationErrorBuildItem> errors,
            BuildProducer<NativeImageResourceBuildItem> nativeImageResources,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {

        String root = config.root();
        // Server name -> the names of the classpath skills it includes
        Map<String, Set<String>> includes = new TreeMap<>();
        List<String> problems = new ArrayList<>();

        // Only the application itself is scanned, and the dependencies that are listed in the configuration: a
        // directory with the same name in an unrelated dependency must not be mistaken for the skills of the application
        List<ClasspathSkillsScanner.Archive> archives = new ArrayList<>();
        archives.add(archive("the application", applicationArchives.getRootArchive()));
        Set<String> dependencies = config.dependencies().orElse(Set.of());
        Set<String> notFound = new TreeSet<>(dependencies);
        for (ApplicationArchive archive : applicationArchives.getApplicationArchives()) {
            ArtifactKey key = archive.getKey();
            if (key != null && (dependencies.contains(key.getGroupId() + ":" + key.getArtifactId()))) {
                notFound.remove(key.getGroupId() + ":" + key.getArtifactId());
                archives.add(archive(key.toGacString(), archive));
            }
        }
        for (String dependency : notFound) {
            problems.add(("The dependency [%s] is listed in quarkus.mcp.server.skills.dependencies but is not found among"
                    + " the application archives - the dependency must be indexed, e.g. with a Jandex index or"
                    + " quarkus.index-dependency").formatted(dependency));
        }

        ClasspathSkillsScanner.Result scanned = ClasspathSkillsScanner.scan(archives, root);
        // Skill name -> (sorted relative file paths -> file on disk)
        Map<String, TreeMap<String, Path>> skills = scanned.skills();
        // Skill name -> the archive it was found in
        Map<String, String> skillRoots = scanned.sources();
        problems.addAll(scanned.problems());

        // Collect the includes lists
        for (var entry : serversConfig.servers().entrySet()) {
            Optional<Set<String>> serverIncludes = entry.getValue().skills().includes();
            if (serverIncludes.isPresent() && !serverIncludes.get().isEmpty()) {
                includes.put(entry.getKey(), serverIncludes.get());
            }
        }

        // Validate each skill: the SKILL.md must be present and its frontmatter must be valid
        for (var entry : skills.entrySet()) {
            String name = entry.getKey();
            Path skillMd = entry.getValue().get(SkillManager.SKILL_MD);
            if (skillMd == null) {
                problems.add("The skill [%s] does not contain a %s file".formatted(name, SkillManager.SKILL_MD));
                continue;
            }
            try {
                SkillMdParser.parse(name, SkillMdParser.decodeUtf8(Files.readAllBytes(skillMd)));
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to read " + skillMd, e);
            } catch (RuntimeException e) {
                problems.add("The skill [%s] from %s: %s".formatted(name, skillRoots.get(name), e.getMessage()));
                continue;
            }
            // Exceeding a limit recommended by the Skills extension is reported but does not fail the build
            String exceeded = SkillLimits.exceeded(name, entry.getValue().size(), totalSize(entry.getValue()),
                    config.maxFiles(), config.maxSize().asLongValue());
            if (exceeded != null) {
                LOG.warn(exceeded);
            }
        }

        // A listed skill that is not found under the skills classpath root is a build failure
        for (var entry : includes.entrySet()) {
            for (String included : entry.getValue()) {
                if (!skills.containsKey(included)) {
                    problems.add(
                            "The server configuration [%s] includes the skill [%s] but no such skill is found under the skills classpath root [%s]"
                                    .formatted(entry.getKey(), included, root));
                }
            }
        }

        if (!problems.isEmpty()) {
            errors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                    "Found %s invalid skill(s):\n - ".formatted(problems.size()) + String.join("\n - ", problems))));
            return;
        }

        // Resolve the server bindings: a skill listed by at least one server is bound to the servers that list it,
        // a skill that is not listed by any server is bound to all server configurations
        Map<String, Set<String>> serversBySkill = new TreeMap<>();
        for (var entry : includes.entrySet()) {
            for (String included : entry.getValue()) {
                serversBySkill.computeIfAbsent(included, name -> new TreeSet<>()).add(entry.getKey());
            }
        }

        LOG.debugf("Found %s classpath skill(s): %s", skills.size(), skills.keySet());

        // The files of a classpath skill are loaded as resources at runtime, i.e. they must be a part of a native
        // executable. See also SkillManagerImpl#initClasspathSkills()
        for (var entry : skills.entrySet()) {
            for (String file : entry.getValue().keySet()) {
                nativeImageResources.produce(new NativeImageResourceBuildItem(root + "/" + entry.getKey() + "/" + file));
            }
        }

        // The metadata instance is built by the bytecode generated into the creator of the synthetic bean
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(ClasspathSkillsMetadata.class)
                .scope(Singleton.class)
                .creator(cg -> {
                    // Each skill is built by a separate method; a single method that inlines all skills would hit
                    // the size limit on the bytecode of a method much sooner - see the class javadoc
                    ClassCreator beanClass = cg.beanClass();
                    List<MethodDesc> skillMethods = new ArrayList<>(skills.size());
                    int index = 0;
                    for (var entry : skills.entrySet()) {
                        String name = entry.getKey();
                        Map<String, Path> skillFiles = entry.getValue();
                        // An empty set of server names means that the skill is bound to all server configurations
                        Set<String> servers = serversBySkill.getOrDefault(name, Set.of());
                        skillMethods.add(beanClass.staticMethod("createClasspathSkill$" + index++, mc -> {
                            mc.private_();
                            mc.returning(ClasspathSkill.class);
                            mc.body(bc -> {
                                // The size of a classpath resource is recorded at build time; it cannot change at runtime
                                List<Expr> files = new ArrayList<>(skillFiles.size());
                                for (var file : skillFiles.entrySet()) {
                                    files.add(bc.new_(ClasspathFile.class,
                                            List.of(Const.of(file.getKey()), Const.of(sizeOf(file.getValue())))));
                                }
                                // return new ClasspathSkill(name, files, serverNames)
                                bc.return_(bc.new_(ClasspathSkill.class, List.of(Const.of(name), bc.listOf(files),
                                        bc.setOf(servers.stream().map(Const::of).toList()))));
                            });
                        }));
                    }
                    BlockCreator bc = cg.createMethod();
                    // return new ClasspathSkillsMetadata(root, List.of(createClasspathSkill$0(), ...))
                    bc.return_(bc.new_(ClasspathSkillsMetadata.class,
                            List.of(Const.of(root), bc.listOf(skillMethods, bc::invokeStatic))));
                })
                .done());
    }

    /**
     * @return the total size of the given files, read from the file attributes
     */
    private static long totalSize(Map<String, Path> files) {
        long total = 0;
        for (Path file : files.values()) {
            total += sizeOf(file);
        }
        return total;
    }

    /**
     * @return the size of the given file, read from the file attributes
     */
    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the size of " + file, e);
        }
    }

    private static ClasspathSkillsScanner.Archive archive(String description, ApplicationArchive archive) {
        return new ClasspathSkillsScanner.Archive(description, List.copyOf(archive.getRootDirectories().stream().toList()));
    }

}

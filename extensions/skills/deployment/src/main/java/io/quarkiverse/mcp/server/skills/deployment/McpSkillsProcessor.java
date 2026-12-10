package io.quarkiverse.mcp.server.skills.deployment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import io.quarkiverse.mcp.server.skills.SkillManager;
import io.quarkiverse.mcp.server.skills.runtime.ClasspathSkill;
import io.quarkiverse.mcp.server.skills.runtime.ClasspathSkillsMetadata;
import io.quarkiverse.mcp.server.skills.runtime.SkillManagerImpl;
import io.quarkiverse.mcp.server.skills.runtime.SkillMdParser;
import io.quarkiverse.mcp.server.skills.runtime.SkillUris;
import io.quarkiverse.mcp.server.skills.runtime.SkillsExtension;
import io.quarkiverse.mcp.server.skills.runtime.SkillsRecorder;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsBuildTimeConfig;
import io.quarkiverse.mcp.server.skills.runtime.config.McpSkillsServersBuildTimeConfig;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.deployment.ApplicationArchive;
import io.quarkus.deployment.GeneratedClassGizmo2Adaptor;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.ApplicationArchivesBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.GeneratedClassBuildItem;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.recording.RecorderContext;
import io.quarkus.gizmo2.ClassOutput;
import io.quarkus.gizmo2.Const;
import io.quarkus.gizmo2.Expr;
import io.quarkus.gizmo2.Gizmo;
import io.quarkus.gizmo2.LocalVar;
import io.quarkus.gizmo2.desc.Descs.MD_Collection;

/**
 * Scans the classpath for skills, validates them and generates the runtime metadata.
 * <p>
 * The file list of the classpath skills must be recorded at build time - a jar on the classpath cannot be walked at
 * runtime.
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

    @Record(ExecutionTime.RUNTIME_INIT)
    @BuildStep
    void generateClasspathSkillsMetadata(SkillsRecorder recorder,
            McpSkillsBuildTimeConfig config,
            McpSkillsServersBuildTimeConfig serversConfig,
            ApplicationArchivesBuildItem applicationArchives,
            BuildProducer<ValidationErrorBuildItem> errors,
            BuildProducer<GeneratedClassBuildItem> generatedClasses,
            BuildProducer<GeneratedResourceBuildItem> generatedResources,
            RecorderContext recorderContext,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {

        String root = config.root();
        // Skill name -> (sorted relative file paths -> file on disk)
        Map<String, TreeMap<String, Path>> skills = new TreeMap<>();
        // Skill name -> the skills root directory it was first found in
        Map<String, Path> skillRoots = new TreeMap<>();
        // Server name -> the names of the classpath skills it includes
        Map<String, Set<String>> includes = new TreeMap<>();
        List<String> problems = new ArrayList<>();

        for (ApplicationArchive archive : applicationArchives.getAllArchives()) {
            for (Path rootDir : archive.getRootDirectories()) {
                Path skillsRoot = rootDir.resolve(root);
                if (!Files.isDirectory(skillsRoot)) {
                    continue;
                }
                scanSkillsRoot(skillsRoot, root, skills, skillRoots, problems);
            }
        }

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
                SkillMdParser.parse(name, Files.readString(skillMd, StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to read " + skillMd, e);
            } catch (RuntimeException e) {
                problems.add("The skill [%s] from %s: %s".formatted(name, skillRoots.get(name), e.getMessage()));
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

        // The generated impl must be considered an application class
        ClassOutput classOutput = new GeneratedClassGizmo2Adaptor(generatedClasses, generatedResources, true);
        Gizmo gizmo = Gizmo.create(classOutput)
                .withDebugInfo(false)
                .withParameters(false);
        String metadataClassName = "io.quarkiverse.mcp.server.skills.runtime.ClasspathSkillsMetadata_Impl";
        gizmo.class_(metadataClassName, cc -> {
            cc.implements_(ClasspathSkillsMetadata.class);
            cc.defaultConstructor();

            // ClasspathSkillsMetadata.root()
            cc.method("root", mc -> {
                mc.returning(String.class);
                mc.body(bc -> bc.return_(Const.of(root)));
            });

            // ClasspathSkillsMetadata.skills()
            cc.method("skills", mc -> {
                mc.returning(List.class);
                mc.body(bc -> {
                    LocalVar ret = bc.localVar("ret", bc.new_(ArrayList.class));
                    for (var entry : skills.entrySet()) {
                        String name = entry.getKey();
                        Expr files = bc.listOf(entry.getValue().keySet().stream().map(Const::of).toList());
                        Set<String> servers = serversBySkill.getOrDefault(name, Set.of());
                        // An empty set of server names means that the skill is bound to all server configurations
                        Expr serverNames = bc.setOf(servers.stream().map(Const::of).toList());
                        // ret.add(new ClasspathSkill(name, files, serverNames))
                        bc.invokeInterface(MD_Collection.add, ret,
                                bc.new_(ClasspathSkill.class, List.of(Const.of(name), files, serverNames)));
                    }
                    bc.return_(ret);
                });
            });
        });

        syntheticBeans.produce(SyntheticBeanBuildItem.configure(ClasspathSkillsMetadata.class)
                .scope(Singleton.class)
                .setRuntimeInit()
                .runtimeValue(recorderContext.newInstance(metadataClassName))
                .done());
    }

    private void scanSkillsRoot(Path skillsRoot, String root, Map<String, TreeMap<String, Path>> skills,
            Map<String, Path> skillRoots, List<String> problems) {
        try (Stream<Path> walk = Files.walk(skillsRoot)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                // Normalize the separators so that the paths are portable
                String path = skillsRoot.relativize(file).toString().replace('\\', '/');
                int slash = path.indexOf('/');
                if (slash <= 0) {
                    LOG.warnf("Ignoring the classpath skill file outside of a skill directory: %s/%s", root, path);
                    continue;
                }
                String name = path.substring(0, slash);
                try {
                    SkillUris.validatePath(path.substring(slash + 1));
                } catch (RuntimeException e) {
                    problems.add("The skill [%s] from %s: %s".formatted(name, skillsRoot, e.getMessage()));
                    continue;
                }
                if (!skillRoots.containsKey(name)) {
                    skillRoots.put(name, skillsRoot);
                } else if (!skillRoots.get(name).equals(skillsRoot)) {
                    problems.add("The skill [%s] is defined in multiple skills roots: %s and %s".formatted(name,
                            skillRoots.get(name), skillsRoot));
                    continue;
                }
                skills.computeIfAbsent(name, k -> new TreeMap<>())
                        .put(path.substring(slash + 1), file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan the skills classpath root: " + skillsRoot, e);
        }
    }

}

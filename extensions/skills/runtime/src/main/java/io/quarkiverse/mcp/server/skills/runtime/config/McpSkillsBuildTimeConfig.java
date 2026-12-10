package io.quarkiverse.mcp.server.skills.runtime.config;

import java.util.Optional;
import java.util.Set;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.quarkus.runtime.configuration.MemorySize;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "quarkus.mcp.server.skills")
@ConfigRoot(phase = ConfigPhase.BUILD_AND_RUN_TIME_FIXED)
public interface McpSkillsBuildTimeConfig {

    /**
     * The classpath root of the skills served from the classpath. Each subdirectory must be a skill, i.e. contain a
     * {@code SKILL.md} file. The root is scanned and validated at build time.
     */
    @WithDefault("skills")
    String root();

    /**
     * The dependencies whose skills are served from the classpath, in the form {@code groupId:artifactId}. By default,
     * only the skills of the application itself are served: a dependency may contain a directory with the same name as
     * the skills classpath root that has nothing to do with skills. A listed dependency must be indexed, e.g. with a
     * Jandex index or {@code quarkus.index-dependency}; otherwise, the build fails.
     */
    Optional<Set<String>> dependencies();

    /**
     * The maximum number of files of a single skill, including the {@code SKILL.md}.
     * <p>
     * The Skills extension specifies that a server should not exceed 512 files per skill, but also that a client may
     * support larger skills. Therefore, a skill that exceeds this limit is still served; only a warning is logged.
     * Classpath skills are checked at build time, filesystem skills when a root directory is scanned and
     * programmatically registered skills when they are registered. Set to {@code 0} to disable the check.
     */
    @WithDefault("512")
    int maxFiles();

    /**
     * The maximum total size of the files of a single skill, including the {@code SKILL.md}.
     * <p>
     * The Skills extension specifies that a server should not exceed 16 MiB per skill, but also that a client may
     * support larger skills. Therefore, a skill that exceeds this limit is still served; only a warning is logged.
     * Classpath skills are checked at build time and filesystem skills when a root directory is scanned, in both cases
     * without reading the content of the files. A programmatically registered skill is checked when it is registered,
     * after its content suppliers are invoked. The total size of a dynamic skill is not known, so it is not checked.
     * Set to {@code 0} to disable the check.
     */
    @WithDefault("16M")
    MemorySize maxSize();

}

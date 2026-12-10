package io.quarkiverse.mcp.server.skills.runtime.config;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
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

}

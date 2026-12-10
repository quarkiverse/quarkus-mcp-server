package io.quarkiverse.mcp.server.skills.runtime.config;

import java.util.Map;

import io.quarkiverse.mcp.server.McpServer;
import io.quarkus.runtime.annotations.ConfigDocMapKey;
import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithParentName;
import io.smallrye.config.WithUnnamedKey;

@ConfigRoot(phase = ConfigPhase.BUILD_AND_RUN_TIME_FIXED)
@ConfigMapping(prefix = "quarkus.mcp.server")
public interface McpSkillsServersBuildTimeConfig {

    /**
     * Skills server configurations.
     * <p>
     * The values of the default server configuration are not inherited by named server configurations, because the
     * {@code includes} list binds the listed skills to the given server configuration only.
     */
    @ConfigDocMapKey("server-name")
    @WithParentName
    @WithUnnamedKey(McpServer.DEFAULT)
    Map<String, McpSkillsServerBuildTimeConfig> servers();

}

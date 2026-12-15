package io.quarkiverse.mcp.server.skills.runtime.config;

import java.util.Optional;
import java.util.Set;

public interface McpSkillsServerBuildTimeConfig {

    /**
     * Skills config.
     */
    Skills skills();

    interface Skills {

        /**
         * The names of the classpath skills that are bound to this server configuration. A classpath skill listed here
         * is served only by the server configurations that list it; a classpath skill that is not listed by any server
         * configuration is served by all of them. A listed skill that is not found under the skills classpath root is a
         * build failure. Filesystem skills (configured with {@code fs.roots}) and programmatically registered skills are
         * not affected.
         */
        Optional<Set<String>> includes();

    }

}

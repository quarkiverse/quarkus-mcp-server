package io.quarkiverse.mcp.server.skills.runtime;

import java.nio.ByteBuffer;
import java.util.Base64;

import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpException;

/**
 * An opaque cursor of a paginated skills result: the index of the first entry of the next page.
 */
final class SkillsCursor {

    private SkillsCursor() {
    }

    static String encode(int index) {
        if (index < 0) {
            throw new IllegalArgumentException("Index must not be negative");
        }
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(ByteBuffer.allocate(4).putInt(index).array());
    }

    /**
     * @return the decoded index
     * @throws McpException with the code {@code -32602} (Invalid params) if the cursor is not valid
     */
    static int decode(String value) {
        int index;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            if (bytes.length != 4) {
                throw new IllegalArgumentException("Unexpected length");
            }
            index = ByteBuffer.wrap(bytes).getInt();
        } catch (IllegalArgumentException e) {
            throw invalid(value);
        }
        if (index < 0) {
            throw invalid(value);
        }
        return index;
    }

    private static McpException invalid(String value) {
        return new McpException("Invalid cursor detected: " + value, JsonRpcErrorCodes.INVALID_PARAMS);
    }

}

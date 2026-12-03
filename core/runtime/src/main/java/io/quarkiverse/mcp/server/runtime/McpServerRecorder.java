package io.quarkiverse.mcp.server.runtime;

import java.util.function.Function;

import io.quarkiverse.mcp.server.DestructiveConfirmGuardrail;
import io.quarkus.arc.SyntheticCreationalContext;
import io.quarkus.runtime.annotations.Recorder;

@Recorder
public class McpServerRecorder {

    public Function<SyntheticCreationalContext<DestructiveConfirmGuardrail>, DestructiveConfirmGuardrail> createDestructiveConfirmGuardrail() {
        return new Function<SyntheticCreationalContext<DestructiveConfirmGuardrail>, DestructiveConfirmGuardrail>() {

            @Override
            public DestructiveConfirmGuardrail apply(
                    SyntheticCreationalContext<DestructiveConfirmGuardrail> context) {
                return new DestructiveConfirmGuardrail();
            }
        };
    }

}

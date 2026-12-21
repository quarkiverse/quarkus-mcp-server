package io.quarkiverse.mcp.conformance;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.quarkiverse.mcp.server.AudioContent;
import io.quarkiverse.mcp.server.BlobResourceContents;
import io.quarkiverse.mcp.server.CompletePrompt;
import io.quarkiverse.mcp.server.Elicitation;
import io.quarkiverse.mcp.server.ElicitationRequest;
import io.quarkiverse.mcp.server.ElicitationResponse;
import io.quarkiverse.mcp.server.EmbeddedResource;
import io.quarkiverse.mcp.server.ImageContent;
import io.quarkiverse.mcp.server.InputResponses;
import io.quarkiverse.mcp.server.JsonRpcErrorCodes;
import io.quarkiverse.mcp.server.McpException;
import io.quarkiverse.mcp.server.McpLog;
import io.quarkiverse.mcp.server.Progress;
import io.quarkiverse.mcp.server.ProgressTracker;
import io.quarkiverse.mcp.server.Prompt;
import io.quarkiverse.mcp.server.PromptArg;
import io.quarkiverse.mcp.server.PromptManager;
import io.quarkiverse.mcp.server.PromptMessage;
import io.quarkiverse.mcp.server.PromptResponse;
import io.quarkiverse.mcp.server.RequestUri;
import io.quarkiverse.mcp.server.Resource;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.ResourceTemplate;
import io.quarkiverse.mcp.server.Root;
import io.quarkiverse.mcp.server.Roots;
import io.quarkiverse.mcp.server.Sampling;
import io.quarkiverse.mcp.server.SamplingMessage;
import io.quarkiverse.mcp.server.SamplingRequest;
import io.quarkiverse.mcp.server.SamplingResponse;
import io.quarkiverse.mcp.server.TextContent;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkiverse.mcp.server.ToolManager;
import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkus.runtime.Startup;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.mutiny.Uni;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;

/**
 * MCP Conformance Test Server
 */
public class ConformanceServer {

    @Inject
    ResourceManager resourceManager;

    @Inject
    ToolManager toolManager;

    @Inject
    PromptManager promptManager;

    @Inject
    ScheduledExecutorService executorService;

    // Sample base64 encoded 1x1 red PNG pixel for testing
    private static final String TEST_IMAGE_BASE64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==";

    // Sample base64 encoded minimal WAV file for testing
    private static final String TEST_AUDIO_BASE64 = "UklGRiYAAABXQVZFZm10IBAAAAABAAEAQB8AAAB9AAACABAAZGF0YQIAAAA=";

    // Secret used to HMAC-sign the requestState of the MRTR tampered-state diagnostic tool
    private static final String MRTR_STATE_SECRET = "conformance-mrtr-state-secret";

    private final AtomicInteger watchedResourceCounter = new AtomicInteger();

    private static String signMrtrState(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(MRTR_STATE_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
            return payload + "." + signature;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean isValidMrtrState(String state) {
        int lastDot = state.lastIndexOf('.');
        if (lastDot < 0) {
            return false;
        }
        return state.equals(signMrtrState(state.substring(0, lastDot)));
    }

    // ===== COMPLETION =====

    @CompletePrompt("test_prompt_with_arguments")
    List<String> complete(String arg1) {
        if (arg1 != null) {
            return List.of();
        }
        throw new IllegalStateException();
    }

    // ===== TOOLS =====

    @Tool(description = "Tests simple text content response")
    TextContent test_simple_text() {
        return new TextContent("This is a simple text response for testing.");
    }

    @Tool(description = "Tests image content response")
    ImageContent test_image_content() {
        return new ImageContent(TEST_IMAGE_BASE64, "image/png");
    }

    @Tool(description = "Tests audio content response")
    AudioContent test_audio_content() {
        return new AudioContent(TEST_AUDIO_BASE64, "audio/wav");
    }

    @Tool(description = "Tests embedded resource content response")
    EmbeddedResource test_embedded_resource() {
        return new EmbeddedResource(
                new TextResourceContents("test://embedded-resource", "This is an embedded resource content.", "text/plain"));
    }

    @Tool(description = "Tests response with multiple content types (text, image, resource)")
    ToolResponse test_multiple_content_types() {
        return ToolResponse.success(List.of(
                new TextContent("Multiple content types test:"),
                new ImageContent(TEST_IMAGE_BASE64, "image/png"),
                new EmbeddedResource(
                        new TextResourceContents("test://mixed-content-resource", "{\"test\":\"data\",\"value\":123}",
                                "application/json"))));
    }

    @Tool(description = "Tests tool that emits log messages during execution")
    Uni<TextContent> test_tool_with_logging(McpLog log) {
        return Uni.createFrom().item(() -> {
            log.info("Tool execution started");
            return null;
        })
                .onItem().delayIt().by(Duration.ofMillis(50))
                .onItem().invoke(() -> log.info("Tool processing data"))
                .onItem().delayIt().by(Duration.ofMillis(50))
                .onItem().invoke(() -> log.info("Tool execution completed"))
                .onItem().transform(v -> new TextContent("Tool with logging executed successfully"));
    }

    @Tool(description = "Tests tool that reports progress notifications")
    Uni<TextContent> test_tool_with_progress(Progress progress) {
        if (progress.token().isEmpty()) {
            return Uni.createFrom().item(new TextContent("No progress token provided"));
        }

        ProgressTracker tracker = progress.trackerBuilder()
                .setTotal(100)
                .setMessageBuilder(val -> "Completed step " + val + " of 100")
                .build();

        return tracker.advance(BigDecimal.ZERO)
                .onItem().delayIt().by(Duration.ofMillis(50))
                .chain(() -> tracker.advance(new BigDecimal(50)))
                .onItem().delayIt().by(Duration.ofMillis(50))
                .chain(() -> tracker.advance(new BigDecimal(50)))
                .onItem().transform(v -> new TextContent(progress.token().get().asString()));
    }

    @Tool(description = "Tests error response handling")
    TextContent test_error_handling() {
        throw new ToolCallException("This tool intentionally returns an error for testing");
    }

    @Tool(description = "Tests server-initiated sampling (LLM completion request)")
    Uni<TextContent> test_sampling(
            @ToolArg(description = "The prompt to send to the LLM") String prompt,
            Sampling sampling) {
        if (!sampling.isSupported()) {
            return Uni.createFrom().item(new TextContent("Sampling not supported or error: Client does not support sampling"));
        }

        return sampling.requestBuilder()
                .addMessage(SamplingMessage.withUserRole(prompt))
                .setMaxTokens(100)
                .build()
                .send()
                .map(response -> {
                    String modelResponse = "No response";
                    if (response.content() != null && response.content() instanceof TextContent textContent) {
                        modelResponse = textContent.text();
                    }
                    return new TextContent("LLM response: " + modelResponse);
                })
                .onFailure().recoverWithItem(err -> new TextContent("Sampling not supported or error: " + err.getMessage()));
    }

    @Tool(description = "Tests server-initiated elicitation (user input request)")
    Uni<TextContent> test_elicitation(
            @ToolArg(description = "The message to show the user") String message,
            Elicitation elicitation) {
        if (!elicitation.isFormModeSupported()) {
            return Uni.createFrom()
                    .item(new TextContent("Elicitation not supported or error: Client does not support elicitation"));
        }

        return elicitation.requestBuilder()
                .setMessage(message)
                .addSchemaProperty("response",
                        new ElicitationRequest.StringSchema(null, "User's response", null, null, null, true))
                .build()
                .send()
                .map(response -> {
                    String text = "User response: action=" + response.action() + ", content="
                            + new JsonObject(response.content().asMap()).encode();
                    return new TextContent(text);
                })
                .onFailure().recoverWithItem(err -> new TextContent("Elicitation not supported or error: " + err.getMessage()));
    }

    @Tool(description = "Tests elicitation with default values per SEP-1034")
    Uni<TextContent> test_elicitation_sep1034_defaults(Elicitation elicitation) {
        if (!elicitation.isFormModeSupported()) {
            return Uni.createFrom().item(new TextContent("Elicitation not supported"));
        }

        return elicitation.requestBuilder()
                .setMessage("Please review and update the form fields with defaults")
                .addSchemaProperty("name",
                        new ElicitationRequest.StringSchema(null, "User name", null, null, null, false, "John Doe"))
                .addSchemaProperty("age",
                        new ElicitationRequest.IntegerSchema(null, "User age", null, null, false, 30))
                .addSchemaProperty("score",
                        new ElicitationRequest.NumberSchema(null, "User score", null, null, false, 95.5))
                .addSchemaProperty("status",
                        new ElicitationRequest.EnumSchema(null, "User status", List.of("active", "inactive", "pending"), null,
                                false, "active"))
                .addSchemaProperty("verified",
                        new ElicitationRequest.BooleanSchema(null, "Verification status", true, false))
                .build()
                .send()
                .map(response -> {
                    String text = "Elicitation completed: action=" + response.action() + ", content="
                            + new JsonObject(response.content().asMap()).encode();
                    return new TextContent(text);

                })
                .onFailure().recoverWithItem(err -> new TextContent("Elicitation not supported or error: " + err.getMessage()));
    }

    @Tool(description = "Test elicitation with enum schema improvements (SEP-1330)")
    Uni<TextContent> test_elicitation_sep1330_enums(Elicitation elicitation) {
        if (!elicitation.isFormModeSupported()) {
            return Uni.createFrom().item(new TextContent("Elicitation not supported"));
        }

        return elicitation.requestBuilder()
                .setMessage("Please review and update the form fields with defaults")
                .addSchemaProperty("untitledSingle",
                        new ElicitationRequest.SingleSelectEnumSchema(null, "Select one option",
                                List.of("option1", "option2", "option3"), null, false, null))
                .addSchemaProperty("titledSingle",
                        new ElicitationRequest.SingleSelectEnumSchema(null, "Select one option with titles",
                                List.of("value1", "value2", "value3"), List.of("First Option", "Second Option", "Third Option"),
                                false, null))
                .addSchemaProperty("legacyEnum", new ElicitationRequest.EnumSchema(null, "Select one option (legacy)",
                        List.of("opt1", "opt2", "opt3"), List.of("Option One", "Option Two", "Option Three"), false))
                .addSchemaProperty("untitledMulti",
                        new ElicitationRequest.MultiSelectEnumSchema(null, "Select multiple options",
                                List.of("option1", "option2", "option3"), null, 1, 3, false, null))
                .addSchemaProperty("titledMulti",
                        new ElicitationRequest.MultiSelectEnumSchema(null, "Select multiple options with titles",
                                List.of("value1", "value2", "value3"), List.of("First Choice", "Second Choice", "Third Choice"),
                                1, 3, false, null))
                .build()
                .send()
                .map(response -> {
                    String text = "Elicitation completed: action=" + response.action() + ", content="
                            + new JsonObject(response.content().asMap()).encode();
                    return new TextContent(text);

                })
                .onFailure().recoverWithItem(err -> new TextContent("Elicitation not supported or error: " + err.getMessage()));
    }

    // ===== SEP-2322: InputRequiredResult (MRTR) =====

    @Tool(description = "Tests the ephemeral InputRequiredResult flow with a single elicitation input request (SEP-2322)")
    String test_input_required_result_elicitation(Elicitation elicitation) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("user_name")) {
            ElicitationResponse response = inputResponses.getElicitationResponse("user_name");
            return "Hello, " + response.content().getString("name") + "!";
        }

        ElicitationRequest request = elicitation.requestBuilder()
                .setMessage("What is your name?")
                .addSchemaProperty("name", new ElicitationRequest.StringSchema(true))
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("user_name", request)
                .build();
    }

    @Tool(description = "Tests the ephemeral InputRequiredResult flow with a single sampling input request (SEP-2322)")
    String test_input_required_result_sampling(Sampling sampling) {
        InputResponses inputResponses = sampling.inputResponses();
        if (inputResponses.has("capital_question")) {
            SamplingResponse response = inputResponses.getSamplingResponse("capital_question");
            return "LLM response: " + response.content().asText().text();
        }

        SamplingRequest request = sampling.requestBuilder()
                .addMessage(SamplingMessage.withUserRole("What is the capital of France?"))
                .setMaxTokens(100)
                .build();
        throw sampling.inputRequired()
                .addSamplingRequest("capital_question", request)
                .build();
    }

    @Tool(description = "Tests the ephemeral InputRequiredResult flow with a single roots/list input request (SEP-2322)")
    String test_input_required_result_list_roots(Roots roots) {
        InputResponses inputResponses = roots.inputResponses();
        if (inputResponses.has("client_roots")) {
            List<Root> rootList = inputResponses.getRootsResponse("client_roots");
            String names = rootList.stream().map(Root::name).reduce((a, b) -> a + ", " + b).orElse("");
            return "Roots: " + names;
        }

        throw roots.inputRequired()
                .addRootsRequest("client_roots")
                .build();
    }

    @Tool(description = "Tests that requestState is correctly round-tripped in the ephemeral InputRequiredResult flow (SEP-2322)")
    String test_input_required_result_request_state(Elicitation elicitation) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("confirm")) {
            if (!"confirm-state".equals(elicitation.requestState())) {
                throw new McpException("Unexpected requestState", JsonRpcErrorCodes.INVALID_PARAMS);
            }
            return "state-ok";
        }

        ElicitationRequest request = elicitation.requestBuilder()
                .setMessage("Please confirm")
                .addSchemaProperty("ok", new ElicitationRequest.BooleanSchema(true))
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("confirm", request)
                .setRequestState("confirm-state")
                .build();
    }

    @Tool(description = "Tests multiple input requests (elicitation, sampling, roots/list) in a single InputRequiredResult (SEP-2322)")
    String test_input_required_result_multiple_inputs(Elicitation elicitation, Sampling sampling) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("user_name") && inputResponses.has("greeting") && inputResponses.has("client_roots")) {
            return "All inputs received";
        }

        ElicitationRequest elicitationRequest = elicitation.requestBuilder()
                .setMessage("What is your name?")
                .addSchemaProperty("name", new ElicitationRequest.StringSchema(true))
                .build();
        SamplingRequest samplingRequest = sampling.requestBuilder()
                .addMessage(SamplingMessage.withUserRole("Generate a greeting"))
                .setMaxTokens(50)
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("user_name", elicitationRequest)
                .addSamplingRequest("greeting", samplingRequest)
                .addRootsRequest("client_roots")
                .setRequestState("multiple-inputs-state")
                .build();
    }

    @Tool(description = "Tests a multi-round ephemeral InputRequiredResult flow with evolving requestState (SEP-2322)")
    String test_input_required_result_multi_round(Elicitation elicitation) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("step2")) {
            return "Multi-round complete";
        }
        if (inputResponses.has("step1")) {
            ElicitationRequest request = elicitation.requestBuilder()
                    .setMessage("Step 2: What is your favorite color?")
                    .addSchemaProperty("color", new ElicitationRequest.StringSchema(true))
                    .build();
            throw elicitation.inputRequired()
                    .addElicitationRequest("step2", request)
                    .setRequestState("state-round-2")
                    .build();
        }

        ElicitationRequest request = elicitation.requestBuilder()
                .setMessage("Step 1: What is your name?")
                .addSchemaProperty("name", new ElicitationRequest.StringSchema(true))
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("step1", request)
                .setRequestState("state-round-1")
                .build();
    }

    @Tool(description = "Tests that the server rejects a tampered (integrity-protected) requestState (SEP-2322)")
    String test_input_required_result_tampered_state(Elicitation elicitation) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("confirm")) {
            String state = elicitation.requestState();
            if (state == null || !isValidMrtrState(state)) {
                throw new McpException("Tampered or invalid requestState", JsonRpcErrorCodes.INVALID_PARAMS);
            }
            return "confirmed";
        }

        ElicitationRequest request = elicitation.requestBuilder()
                .setMessage("Please confirm")
                .addSchemaProperty("ok", new ElicitationRequest.BooleanSchema(true))
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("confirm", request)
                .setRequestState(signMrtrState("tampered-state-check"))
                .build();
    }

    @Tool(description = "Tests that inputRequests are only included for capabilities the client declared (SEP-2322)")
    String test_input_required_result_capabilities(Elicitation elicitation, Sampling sampling, Roots roots) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (!inputResponses.isEmpty()) {
            return "Capabilities acknowledged";
        }

        var builder = elicitation.inputRequired();
        boolean any = false;
        if (sampling.isSupported()) {
            SamplingRequest request = sampling.requestBuilder()
                    .addMessage(SamplingMessage.withUserRole("Hello"))
                    .setMaxTokens(10)
                    .build();
            builder.addSamplingRequest("capability_sampling", request);
            any = true;
        }
        if (elicitation.isFormModeSupported()) {
            ElicitationRequest request = elicitation.requestBuilder()
                    .setMessage("What is your name?")
                    .addSchemaProperty("name", new ElicitationRequest.StringSchema(true))
                    .build();
            builder.addElicitationRequest("user_name", request);
            any = true;
        }
        if (roots.isSupported()) {
            builder.addRootsRequest("client_roots");
            any = true;
        }
        if (!any) {
            throw new McpException("Client does not declare any capability this tool can use", JsonRpcErrorCodes.INVALID_PARAMS);
        }
        throw builder.build();
    }

    // ===== SEP-2575: Stateless server diagnostics =====

    @Tool(description = "Diagnostic tool requiring the sampling capability, used to verify MissingRequiredClientCapabilityError (SEP-2575)")
    String test_missing_capability(Sampling sampling) {
        sampling.requestBuilder();
        return "unreachable";
    }

    @Tool(description = "Diagnostic tool verifying that a stateless tools/call response stream never contains an independent request, only InputRequiredResult envelopes (SEP-2575)")
    String test_streaming_elicitation(Elicitation elicitation) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("streaming_input")) {
            return "Streaming input received";
        }

        ElicitationRequest request = elicitation.requestBuilder()
                .setMessage("Please provide streaming input")
                .addSchemaProperty("value", new ElicitationRequest.StringSchema(true))
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("streaming_input", request)
                .build();
    }

    @Tool(description = "Diagnostic tool that logs a message, used to verify no log notification is sent without a client-provided logLevel (SEP-2575)")
    TextContent test_logging_tool(McpLog log) {
        log.info("Diagnostic log message");
        return new TextContent("Logging tool executed");
    }

    // ===== RESOURCES =====

    @Resource(uri = "test://static-text", title = "Static Text Resource", description = "A static text resource for testing", mimeType = "text/plain")
    String static_text(RequestUri uri) {
        return "This is the content of the static text resource.";
    }

    @Resource(uri = "test://static-binary", title = "Static Binary Resource", description = "A static binary resource (image) for testing", mimeType = "image/png")
    BlobResourceContents static_binary(RequestUri uri) {
        return new BlobResourceContents(uri.value(), TEST_IMAGE_BASE64, "image/png");
    }

    @ResourceTemplate(uriTemplate = "test://template/{id}/data", title = "Resource Template", description = "A resource template with parameter substitution", mimeType = "application/json")
    TextResourceContents template(String id, RequestUri uri) {
        String json = String.format("{\"id\":\"%s\",\"templateTest\":true,\"data\":\"Data for ID: %s\"}", id, id);
        return TextResourceContents.create(uri.value(), json);
    }

    @Resource(uri = "test://watched-resource", title = "Watched Resource", description = "A resource that auto-updates every 3 seconds", mimeType = "text/plain")
    TextResourceContents watched_resource(RequestUri uri) {
        return TextResourceContents.create(uri.value(), "Watched resource content: " + watchedResourceCounter.get());
    }

    // Update watched resource every 3 seconds
    @Scheduled(every = "3s")
    void updateWatchedResource() {
        watchedResourceCounter.incrementAndGet();
        ResourceManager.ResourceInfo resource = resourceManager.getResource("test://watched-resource");
        if (resource != null) {
            resource.sendUpdateAndForget();
        }
    }

    // ===== PROMPTS =====

    @Prompt(title = "Simple Test Prompt", description = "A simple prompt without arguments")
    PromptMessage test_simple_prompt() {
        return PromptMessage.withUserRole(new TextContent("This is a simple prompt for testing."));
    }

    @Prompt(title = "Prompt With Arguments", description = "A prompt with required arguments")
    PromptMessage test_prompt_with_arguments(
            @PromptArg(description = "First test argument") String arg1,
            @PromptArg(description = "Second test argument") String arg2) {
        return PromptMessage.withUserRole(
                new TextContent("Prompt with arguments: arg1='" + arg1 + "', arg2='" + arg2 + "'"));
    }

    @Prompt(title = "Prompt With Embedded Resource", description = "A prompt that includes an embedded resource")
    List<PromptMessage> test_prompt_with_embedded_resource(
            @PromptArg(description = "URI of the resource to embed") String resourceUri) {
        return List.of(
                PromptMessage.withUserRole(
                        new EmbeddedResource(new TextResourceContents(resourceUri,
                                "Embedded resource content for testing.", "text/plain"))),
                PromptMessage.withUserRole(new TextContent("Please process the embedded resource above.")));
    }

    @Prompt(title = "Input Required Result Prompt", description = "Tests InputRequiredResult on a non-tool request (prompts/get), SEP-2322")
    PromptMessage test_input_required_result_prompt(Elicitation elicitation) {
        InputResponses inputResponses = elicitation.inputResponses();
        if (inputResponses.has("user_context")) {
            ElicitationResponse response = inputResponses.getElicitationResponse("user_context");
            return PromptMessage.withUserRole(new TextContent("Context: " + response.content().getString("context")));
        }

        ElicitationRequest request = elicitation.requestBuilder()
                .setMessage("What context should the prompt use?")
                .addSchemaProperty("context", new ElicitationRequest.StringSchema(true))
                .build();
        throw elicitation.inputRequired()
                .addElicitationRequest("user_context", request)
                .build();
    }

    @Prompt(title = "Prompt With Image", description = "A prompt that includes image content")
    List<PromptMessage> test_prompt_with_image() {
        return List.of(
                PromptMessage.withUserRole(new ImageContent(TEST_IMAGE_BASE64, "image/png")),
                PromptMessage.withUserRole(new TextContent("Please analyze the image above.")));
    }

    // Register dynamic tools, resources, and prompts after 2 seconds
    @Startup
    void registerDynamicFeatures() {
        executorService.schedule(() -> {
            // Register dynamic tool
            toolManager.newTool("test_dynamic_tool")
                    .setDescription("A tool that was dynamically added after server startup")
                    .setHandler(args -> ToolResponse
                            .success(new TextContent("This tool was added dynamically 2 seconds after startup")))
                    .register();

            // Register dynamic resource
            resourceManager.newResource("test_dynamic_resource")
                    .setUri("test://dynamic-resource")
                    .setTitle("Dynamic Resource")
                    .setDescription("A resource that was dynamically added after server startup")
                    .setMimeType("text/plain")
                    .setHandler(args -> new ResourceResponse(List.of(
                            TextResourceContents.create(args.requestUri().value(),
                                    "This resource was added dynamically 2 seconds after startup"))))
                    .register();

            // Register dynamic prompt
            promptManager.newPrompt("test_dynamic_prompt")
                    .setTitle("Dynamic Prompt")
                    .setDescription("A prompt that was dynamically added after server startup")
                    .setHandler(args -> PromptResponse.withMessages(PromptMessage.withUserRole(
                            new TextContent("This prompt was added dynamically 2 seconds after startup"))))
                    .register();
        }, 2, TimeUnit.SECONDS);
    }
}

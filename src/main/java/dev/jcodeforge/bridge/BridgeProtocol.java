package dev.jcodeforge.bridge;

/**
 * Wire protocol type names for the NDJSON Bridge. Kept in one place so the
 * Swift client and the Java contract tests reference identical strings.
 */
public final class BridgeProtocol {
    public static final String PROTOCOL_VERSION = "1";

    private BridgeProtocol() {
    }

    // Requests (Swift -> Java)
    public static final String REQ_INITIALIZE = "initialize";
    public static final String REQ_PROJECT_OPEN = "project.open";
    public static final String REQ_PROJECT_CLOSE = "project.close";
    public static final String REQ_SESSION_CREATE = "session.create";
    public static final String REQ_SESSION_LIST = "session.list";
    public static final String REQ_SESSION_RESUME = "session.resume";
    public static final String REQ_SESSION_CLOSE = "session.close";
    public static final String REQ_SESSION_DELETE = "session.delete";
    public static final String REQ_SESSION_CANCEL = "session.cancel";
    public static final String REQ_SESSION_RETRY = "session.retry";
    public static final String REQ_SESSION_CLEAR = "session.clear";
    public static final String REQ_PROMPT_SUBMIT = "prompt.submit";
    public static final String REQ_PROMPT_STEER = "prompt.steer";
    public static final String REQ_PROMPT_ENQUEUE = "prompt.enqueue";
    public static final String REQ_PROMPT_QUEUE_UPDATE = "prompt.queue.update";
    public static final String REQ_PROMPT_QUEUE_REMOVE = "prompt.queue.remove";
    public static final String REQ_PROMPT_QUEUE_MOVE = "prompt.queue.move";
    public static final String REQ_PROMPT_QUEUE_RESUME = "prompt.queue.resume";
    public static final String REQ_PERMISSION_RESPOND = "permission.respond";
    public static final String REQ_MODEL_LIST = "model.list";
    public static final String REQ_MODEL_SELECT = "model.select";
    public static final String REQ_REASONING_SET = "reasoning.set";
    public static final String REQ_THINKING_SET = "thinking.set";
    public static final String REQ_PERMISSION_MODE_SET = "permission.mode.set";
    public static final String REQ_DIFF_SNAPSHOT = "diff.snapshot";
    public static final String REQ_RUNTIME_DIAGNOSE = "runtime.diagnose";
    public static final String REQ_PROJECT_FILES_LIST = "project.files.list";

    // Events (Java -> Swift)
    public static final String EV_RESULT = "result";
    public static final String EV_ERROR = "error";
    public static final String EV_INITIALIZED = "initialized";
    public static final String EV_SESSION_STATE_CHANGED = "session.state.changed";
    public static final String EV_STREAM_TEXT_DELTA = "stream.text.delta";
    public static final String EV_STREAM_THINKING_DELTA = "stream.thinking.delta";
    public static final String EV_ASSISTANT_MESSAGE_COMPLETED = "assistant.message.completed";
    public static final String EV_TOOL_REQUESTED = "tool.requested";
    public static final String EV_TOOL_STARTED = "tool.started";
    public static final String EV_TOOL_OUTPUT = "tool.output";
    public static final String EV_TOOL_COMPLETED = "tool.completed";
    public static final String EV_PERMISSION_REQUESTED = "permission.requested";
    public static final String EV_PERMISSION_RESOLVED = "permission.resolved";
    public static final String EV_FILE_CHANGED = "file.changed";
    public static final String EV_DIFF_CHANGED = "diff.changed";
    public static final String EV_USAGE_UPDATED = "usage.updated";
    public static final String EV_PROMPT_STEER_APPLIED = "prompt.steer.applied";
    public static final String EV_PROMPT_QUEUE_CHANGED = "prompt.queue.changed";
    public static final String EV_PROMPT_DEQUEUED = "prompt.dequeued";

    // Payload field names shared across messages
    public static final String FIELD_PROVIDER = "provider";
    public static final String FIELD_BASE_URL = "baseUrl";
    public static final String FIELD_AUTH_MODE = "authMode";
    public static final String FIELD_API_VERSION = "apiVersion";
    public static final String FIELD_API_KEY = "apiKey";
    public static final String FIELD_MODEL = "model";
    public static final String FIELD_REASONING = "reasoningEffort";
    public static final String FIELD_THINKING_VISIBLE = "thinkingVisible";
    public static final String FIELD_PERMISSION_MODE = "permissionMode";
    public static final String FIELD_MAX_TURNS = "maxTurns";
    public static final String FIELD_MAX_TOKENS = "maxTokens";
    public static final String FIELD_WORKSPACE = "workspace";
    public static final String FIELD_SESSION_ID = "sessionId";
    public static final String FIELD_PROJECT_ID = "projectId";
    public static final String FIELD_TEXT = "text";
    public static final String FIELD_PROMPT_ID = "promptId";
    public static final String FIELD_INDEX = "index";
    public static final String FIELD_DELTA = "delta";
    public static final String FIELD_PERMISSION_ID = "permissionId";
    public static final String FIELD_RESPONSE = "response";
    public static final String FIELD_STATE = "state";
    public static final String FIELD_IN_USE = "inUse";
}

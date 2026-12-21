package dev.arch.gboardairewrite;

/**
 * Holds dynamically fingerprinted Gboard class, method, and field bindings.
 *
 * <p>Default values match Gboard 18.8.3.1022711984-release-arm64-v8a. At patch time,
 * {@code AiRewritePatch} rewrites {@code <clinit>} with exact resolved symbols.</p>
 */
public final class AiRewriteDynamicConfig {
    public static String GENAI_GRPC_CLIENT_CLASS = "oso";
    public static String GENAI_CLIENT_PROMPT_METHOD = "c";

    public static String METRICS_SINGLETON_CLASS = "qht";
    public static String METRICS_SINGLETON_METHOD = "b";

    public static String GENAI_MESSAGE_CLASS = "url";
    public static String GENAI_MESSAGE_TEXT_FACTORY = "e";

    public static String IMMUTABLE_LIST_CLASS = "wyx";
    public static String IMMUTABLE_LIST_OF_METHOD = "q";

    public static String RESPONSE_CLASS = "ovv";
    public static String RESPONSE_TEXT_FIELD = "b";
    public static String RESPONSE_STATUS_FIELD = "h";

    public static String NATIVE_PROMPTER_CLASS =
            "com.google.android.libraries.inputmethod.genai.conversational.ConversationalRewritePrompterImpl";
    public static String NATIVE_PARSE_DRAFTS_METHOD = "nativeParseResponseDrafts";

    private AiRewriteDynamicConfig() {
    }
}

#include "generate-request.hpp"
#include "engine.hpp"

// Reads NativeGenerateRequest by field name; the Kotlin class owns the names and signatures.
static jfieldID field(JNIEnv *env, jobject object, const char *name, const char *signature) {
    const jfieldID id = env->GetFieldID(env->GetObjectClass(object), name, signature);
    // A failed lookup leaves a Java NoSuchFieldError pending; clear it so only the C++ error reaches Kotlin.
    if (!id) { env->ExceptionClear(); throw std::runtime_error("Generation request field missing"); }
    return id;
}

static std::string bytes_field(JNIEnv *env, jobject object, const char *name) {
    auto value = static_cast<jbyteArray>(env->GetObjectField(object, field(env, object, name, "[B")));
    if (!value) return std::string();
    std::string text = bytes(env, value);
    env->DeleteLocalRef(value);
    return text;
}

GenerateRequest read_generate_request(JNIEnv *env, jobject object) {
    if (!object) throw std::runtime_error("Generation request missing");
    const auto integer = [&](const char *name) { return env->GetIntField(object, field(env, object, name, "I")); };
    const auto number = [&](const char *name) { return env->GetFloatField(object, field(env, object, name, "F")); };
    GenerateRequest request;
    request.maximum_tokens = integer("maximumTokens");
    request.temperature = number("temperature");
    request.top_p = number("topP");
    request.tools = bytes_field(env, object, "tools");
    request.thinking = env->GetBooleanField(object, field(env, object, "thinking", "Z"));
    request.prefill_only = env->GetBooleanField(object, field(env, object, "prefillOnly", "Z"));
    request.seed = env->GetLongField(object, field(env, object, "seed", "J"));
    auto &options = request.sampling;
    options.top_k = integer("topK");
    options.min_p = number("minP");
    options.repeat_penalty = number("repeatPenalty");
    options.repeat_last_n = integer("repeatLastN");
    options.reasoning_budget = integer("reasoningBudget");
    options.cache_owner = bytes_field(env, object, "cacheOwner");
    options.visual_format = integer("visualFormat");
    options.structured_grammar = bytes_field(env, object, "structuredGrammar");
    options.blocked_tool_opening = bytes_field(env, object, "toolCallOpening");
    options.presence_penalty = number("presencePenalty");
    options.frequency_penalty = number("frequencyPenalty");
    options.dry_multiplier = number("dryMultiplier");
    options.dry_base = number("dryBase");
    options.dry_allowed_length = integer("dryAllowedLength");
    options.dry_penalty_last_n = integer("dryPenaltyLastN");
    options.dry_sequence_breakers = split_breakers(bytes_field(env, object, "dryBreakers"));
    return request;
}

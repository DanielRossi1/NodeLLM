#pragma once
#include "engine.hpp"
#include <stdexcept>
#include <utility>

// History (64) + system message + reply to a pending question; mirrors PromptMessageLimit.NATIVE in core.
inline constexpr jsize kMaxPromptMessages = 66;

inline std::pair<std::vector<std::string>, std::vector<std::string>>
read_messages(JNIEnv *env, jobjectArray roles, jobjectArray contents) {
    const auto count = env->GetArrayLength(roles);
    if (count != env->GetArrayLength(contents) || count < 1 || count > kMaxPromptMessages)
        throw std::runtime_error("Invalid messages");
    std::vector<std::string> role_values, content_values;
    for (jsize index = 0; index < count; ++index) {
        auto role = static_cast<jbyteArray>(env->GetObjectArrayElement(roles, index));
        auto content = static_cast<jbyteArray>(env->GetObjectArrayElement(contents, index));
        role_values.push_back(bytes(env, role)); content_values.push_back(bytes(env, content));
        env->DeleteLocalRef(role); env->DeleteLocalRef(content);
    }
    return {std::move(role_values), std::move(content_values)};
}


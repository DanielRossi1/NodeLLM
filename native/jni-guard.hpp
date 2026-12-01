#pragma once
#include "engine.hpp"

// Every JNI entry point ends with one of these: a C++ failure, of any type, becomes a Java IllegalStateException
// and the entry returns its fallback. Nothing may unwind into the JVM, where it would end the process.
inline constexpr const char *kUnexpectedNativeFailure = "Native runtime failed unexpectedly.";

#define JNI_CATCH(env, fallback)                                                                 \
    catch (const std::exception &error) { fail(env, error.what()); return fallback; }             \
    catch (...) { fail(env, kUnexpectedNativeFailure); return fallback; }

#define JNI_CATCH_VOID(env)                                                                      \
    catch (const std::exception &error) { fail(env, error.what()); }                              \
    catch (...) { fail(env, kUnexpectedNativeFailure); }

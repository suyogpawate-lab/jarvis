#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <cstdlib>
#include <string>
#include <stdexcept>
#include <vector>

#include "node.h"

namespace {
constexpr char kTag[] = "JARVIS-NODE";

std::string read_string(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        throw std::runtime_error("Missing Node runtime argument.");
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        throw std::runtime_error("Could not read Node runtime argument.");
    }
    std::string copy(chars);
    env->ReleaseStringUTFChars(value, chars);
    return copy;
}
}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_example_whatsapp_EmbeddedBaileysRuntime_startNodeNative(
    JNIEnv* env,
    jobject /* instance */,
    jobjectArray arguments,
    jstring working_directory,
    jstring log_path,
    jstring bridge_token) {
    try {
        const jsize argc = env->GetArrayLength(arguments);
        if (argc < 2) {
            throw std::invalid_argument("Node requires an executable name and script path.");
        }

        const std::string cwd = read_string(env, working_directory);
        const std::string logs = read_string(env, log_path);
        const std::string token = read_string(env, bridge_token);
        if (chdir(cwd.c_str()) != 0) {
            throw std::runtime_error("Could not enter private WhatsApp runtime directory.");
        }
        setenv("HOME", cwd.c_str(), 1);
        setenv("NODE_ENV", "production", 1);
        setenv("JARVIS_BAILEYS_TOKEN", token.c_str(), 1);

        std::vector<std::string> values;
        values.reserve(static_cast<size_t>(argc));
        for (jsize i = 0; i < argc; ++i) {
            auto item = static_cast<jstring>(env->GetObjectArrayElement(arguments, i));
            values.push_back(read_string(env, item));
            env->DeleteLocalRef(item);
        }

        std::vector<char*> argv;
        argv.reserve(values.size() + 1);
        for (auto& value : values) argv.push_back(value.data());
        argv.push_back(nullptr);

        __android_log_print(ANDROID_LOG_INFO, kTag, "Starting embedded Node from %s", cwd.c_str());
        const int result = node::Start(argc, argv.data());
        __android_log_print(ANDROID_LOG_WARN, kTag, "Embedded Node returned %d (log path %s)",
                            result, logs.c_str());
        return result;
    } catch (const std::exception& error) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s", error.what());
        jclass exception = env->FindClass("java/lang/IllegalStateException");
        if (exception != nullptr) env->ThrowNew(exception, error.what());
        return -1;
    }
}

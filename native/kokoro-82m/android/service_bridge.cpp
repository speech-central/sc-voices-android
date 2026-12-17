// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#include <jni.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <string>
#include <vector>

int kokoro_service_main(int argc, char** argv);
static std::string text(JNIEnv* env, jstring value) {
    if (!value) throw std::runtime_error("Missing JNI string");
    const char* raw = env->GetStringUTFChars(value, nullptr);
    if (!raw) throw std::runtime_error("JNI string allocation failed");
    std::string result(raw);
    env->ReleaseStringUTFChars(value, raw);
    return result;
}
static std::vector<std::string> strings(JNIEnv* env, jobjectArray values) {
    if (!values) throw std::runtime_error("Missing JNI array");
    const auto count = env->GetArrayLength(values);
    if (count > 32) throw std::runtime_error("Too many arguments");
    std::vector<std::string> result;
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(values, i));
        result.push_back(text(env, item));
        env->DeleteLocalRef(item);
    }
    return result;
}
extern "C" JNIEXPORT jint JNICALL
Java_com_labsii_voices_runner_KokoroInferenceService_nativeRun(
    JNIEnv* env, jobject, jint input, jint output, jint errors,
    jstring directory, jobjectArray arguments, jobjectArray environment) {
    // This entry point is called once, exclusively in :kokoro_inference.
    if (input <= 2 || output <= 2 || errors <= 2) return 70;
    if (dup2(errors, STDERR_FILENO) < 0 || dup2(input, STDIN_FILENO) < 0 || dup2(output, STDOUT_FILENO) < 0) return 70;
    setvbuf(stderr, nullptr, _IONBF, 0);
    try {
        const auto dir = text(env, directory);
        if (chdir(dir.c_str()) != 0) throw std::runtime_error("Runtime directory is unavailable");
        for (const auto& setting : strings(env, environment)) {
            const auto split = setting.find('=');
            if (split == std::string::npos || setting.rfind("NNOPT_", 0) != 0)
                throw std::runtime_error("Invalid runtime environment key");
            if (setenv(setting.substr(0, split).c_str(), setting.substr(split + 1).c_str(), 1) != 0)
                throw std::runtime_error("Could not set runtime option");
        }
        if (const char* diag = std::getenv("NNOPT_DIAGNOSTICS"); diag && diag[0] == '1') {
            fprintf(stderr, "KOKORO_HOST mode=android_service pid=%d environment=android_default\n", getpid());
        }
        auto args = strings(env, arguments);
        args.insert(args.begin(), "kokoro_service");
        std::vector<char*> argv;
        for (auto& arg : args) argv.push_back(arg.data());
        argv.push_back(nullptr);
        return kokoro_service_main(static_cast<int>(args.size()), argv.data());
    } catch (const std::exception& failure) {
        fprintf(stderr, "ERROR: Android service bridge: %s\n", failure.what());
        return 73;
    } catch (...) {
        fprintf(stderr, "ERROR: Android service bridge: unknown exception\n");
        return 73;
    }
}

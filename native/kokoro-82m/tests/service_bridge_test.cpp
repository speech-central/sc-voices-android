// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#include <jni.h>
#include <unistd.h>
#include <sys/wait.h>
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>
extern "C" jint Java_com_labsii_voices_runner_KokoroInferenceService_nativeRun(
    JNIEnv*, jobject, jint, jint, jint, jstring, jobjectArray, jobjectArray);
static bool throw_inference;
int kokoro_service_main(int argc, char** argv) {
    if (throw_inference) throw std::runtime_error("fixture inference failure");
    assert(argc == 6 && argv[argc] == nullptr);
    assert(std::string(argv[1]) == "--serve-stream");
    assert(std::string(argv[5]) == "voice.bin");
    assert(std::string(getenv("NNOPT_RECORD")) == "0");
    char input[4] = {};
    assert(read(0, input, 3) == 3 && std::string(input) == "SAY");
    assert(write(1, "PCM", 3) == 3);
    fprintf(stderr, "ready. protocol=3 build=fixture\n");
    return 0;
}
static const char* chars(JNIEnv*, jstring value, jboolean*) { return reinterpret_cast<const char*>(value); }
static void release(JNIEnv*, jstring, const char*) {}
static jsize length(JNIEnv*, jarray value) { return static_cast<jsize>(reinterpret_cast<std::vector<std::string>*>(value)->size()); }
static jobject element(JNIEnv*, jobjectArray value, jsize index) {
    return reinterpret_cast<jobject>(const_cast<char*>(reinterpret_cast<std::vector<std::string>*>(value)->at(index).c_str()));
}
static void delete_ref(JNIEnv*, jobject) {}
static FILE* temporary() {
    const char* base = getenv("TMPDIR");
    std::string path = std::string(base ? base : "/tmp") + "/bridge-XXXXXX";
    const int fd = mkstemp(path.data());
    if (fd < 0) return nullptr;
    unlink(path.c_str());
    return fdopen(fd, "w+b");
}
int main() {
    JNINativeInterface table {};
    table.GetStringUTFChars = chars; table.ReleaseStringUTFChars = release;
    table.GetArrayLength = length; table.GetObjectArrayElement = element; table.DeleteLocalRef = delete_ref;
    JNIEnv env {&table};
    for (int scenario = 0; scenario < 5; ++scenario) {
        FILE* in = temporary(); FILE* out = temporary(); FILE* err = temporary();
        assert(in && out && err);
        fwrite("SAY", 1, 3, in); fflush(in); rewind(in);
        const pid_t pid = fork(); assert(pid >= 0);
        if (pid == 0) {
            std::vector<std::string> args {"--serve-stream", "--voice", "en-us", "--voicepack", "voice.bin"};
            std::vector<std::string> vars {scenario == 2 ? "LD_LIBRARY_PATH=invalid" : "NNOPT_RECORD=0"};
            throw_inference = scenario == 3;
            const char* directory = scenario == 1 ? "/does-not-exist-kokoro-fixture" : ".";
            const int result = Java_com_labsii_voices_runner_KokoroInferenceService_nativeRun(
                &env, nullptr, scenario == 4 ? 0 : fileno(in), fileno(out), fileno(err),
                reinterpret_cast<jstring>(const_cast<char*>(directory)),
                reinterpret_cast<jobjectArray>(&args), reinterpret_cast<jobjectArray>(&vars));
            _exit(result);
        }
        int status = 0; assert(waitpid(pid, &status, 0) == pid && WIFEXITED(status));
        assert(WEXITSTATUS(status) == (scenario == 0 ? 0 : scenario == 4 ? 70 : 73));
        if (scenario == 0) {
            rewind(out); char pcm[4] = {}; assert(fread(pcm, 1, 3, out) == 3 && std::string(pcm) == "PCM");
        }
        fclose(in); fclose(out); fclose(err);
    }
    puts("PASS JNI bridge: pipes, args, environment, invalid directory, exception, invalid descriptors");
}

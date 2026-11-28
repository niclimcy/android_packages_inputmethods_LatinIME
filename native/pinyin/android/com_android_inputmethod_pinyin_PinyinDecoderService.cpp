// Copyright (C) 2026 The LineageOS Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

#include <jni.h>

#include <string>

#include "../hmm/decoder.h"

namespace {

pinyin_hmm::Decoder gDecoder;
const std::vector<pinyin_hmm::Candidate>* gResult = nullptr;

jboolean nativeOpen(JNIEnv* env, jclass, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    bool ok = gDecoder.Open(p);
    env->ReleaseStringUTFChars(path, p);
    return ok;
}

void nativeClose(JNIEnv*, jclass) {
    gResult = nullptr;
    gDecoder.Close();
}

jint nativeSearch(JNIEnv* env, jclass, jbyteArray pinyin, jint len, jstring context) {
    gResult = nullptr;
    if (!gDecoder.IsOpen()) return 0;
    jbyte* buf = env->GetByteArrayElements(pinyin, nullptr);
    jsize ctx_len = env->GetStringLength(context);
    const jchar* ctx = env->GetStringChars(context, nullptr);
    gResult = &gDecoder.Decode(reinterpret_cast<const char*>(buf), len,
                               std::u16string(reinterpret_cast<const char16_t*>(ctx), ctx_len));
    env->ReleaseStringChars(context, ctx);
    env->ReleaseByteArrayElements(pinyin, buf, JNI_ABORT);
    return gResult->size();
}

jstring nativeGetCandidate(JNIEnv* env, jclass, jint i) {
    if (!gResult || i < 0 || i >= (jint)gResult->size()) return nullptr;
    const std::u16string& t = (*gResult)[i].text;
    return env->NewString(reinterpret_cast<const jchar*>(t.data()), t.size());
}

jint nativeGetConsumed(JNIEnv*, jclass, jint i) {
    if (!gResult || i < 0 || i >= (jint)gResult->size()) return 0;
    return (*gResult)[i].consumed;
}

const JNINativeMethod kMethods[] = {
    {"nativeOpen", "(Ljava/lang/String;)Z", (void*)nativeOpen},
    {"nativeClose", "()V", (void*)nativeClose},
    {"nativeSearch", "([BILjava/lang/String;)I", (void*)nativeSearch},
    {"nativeGetCandidate", "(I)Ljava/lang/String;", (void*)nativeGetCandidate},
    {"nativeGetConsumed", "(I)I", (void*)nativeGetConsumed},
};

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_4) != JNI_OK) return -1;
    jclass clazz = env->FindClass("com/android/inputmethod/pinyin/PinyinDecoderService");
    if (!clazz || env->RegisterNatives(clazz, kMethods, sizeof(kMethods) / sizeof(kMethods[0])) < 0)
        return -1;
    return JNI_VERSION_1_4;
}

/* JNI bridge to tinyasr (https://github.com/dkaraush/tinyasr) for the app's
 * on-device, offline Persian speech recognition.
 *
 *   nativeLoad(asrBytes, vadBytes)        -> model handle (0 / exception on failure)
 *   nativeTranscribe(handle, lang, pcm[]) -> newline separated JSON piece arrays
 *   nativeFree(handle)
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"

static void throw_runtime(JNIEnv *env, const char *message) {
    jclass ex = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (ex) (*env)->ThrowNew(env, ex, message && message[0] ? message : "tinyasr error");
}

JNIEXPORT jlong JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeLoad(JNIEnv *env, jclass cls, jbyteArray asr, jbyteArray vad) {
    (void)cls;
    jsize asr_len = (*env)->GetArrayLength(env, asr);
    jsize vad_len = (*env)->GetArrayLength(env, vad);
    uint8_t *asr_buf = (uint8_t *)malloc((size_t)asr_len);
    uint8_t *vad_buf = (uint8_t *)malloc((size_t)vad_len);
    if (!asr_buf || !vad_buf) {
        free(asr_buf);
        free(vad_buf);
        throw_runtime(env, "out of memory loading the speech model");
        return 0;
    }
    (*env)->GetByteArrayRegion(env, asr, 0, asr_len, (jbyte *)asr_buf);
    (*env)->GetByteArrayRegion(env, vad, 0, vad_len, (jbyte *)vad_buf);
    char err[512] = {0};
    tinyasr_models *m = tinyasr_load(asr_buf, (size_t)asr_len, vad_buf, (size_t)vad_len, err, sizeof err);
    free(asr_buf);
    free(vad_buf);
    if (!m) {
        throw_runtime(env, err);
        return 0;
    }
    tinyasr_set_threads(m, 4);
    return (jlong)(intptr_t)m;
}

JNIEXPORT jstring JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeTranscribe(
    JNIEnv *env, jclass cls, jlong handle, jstring jlang, jfloatArray pcm) {
    (void)cls;
    tinyasr_models *m = (tinyasr_models *)(intptr_t)handle;
    if (!m) {
        throw_runtime(env, "speech model is not loaded");
        return NULL;
    }
    jsize n = (*env)->GetArrayLength(env, pcm);
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!samples) {
        throw_runtime(env, "out of memory for the audio buffer");
        return NULL;
    }
    const char *lang = (*env)->GetStringUTFChars(env, jlang, NULL);
    char err[512] = {0};
    tinyasr_file *f = tinyasr_file_new(m, lang, 0, err, sizeof err);
    if (lang) (*env)->ReleaseStringUTFChars(env, jlang, lang);
    if (!f) {
        (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
        throw_runtime(env, err);
        return NULL;
    }
    tinyasr_file_push(f, samples, (size_t)n);
    tinyasr_file_finish(f);

    size_t cap = 256, len = 0;
    char *out = (char *)malloc(cap);
    if (!out) {
        tinyasr_file_free(f);
        (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
        throw_runtime(env, "out of memory for the transcript");
        return NULL;
    }
    out[0] = '\0';
    const char *piece;
    while ((piece = tinyasr_file_next(f)) != NULL) {
        size_t plen = strlen(piece);
        if (len + plen + 2 > cap) {
            size_t next = (len + plen + 2) * 2;
            char *grown = (char *)realloc(out, next);
            if (!grown) break;
            out = grown;
            cap = next;
        }
        memcpy(out + len, piece, plen);
        len += plen;
        out[len++] = '\n';
        out[len] = '\0';
    }
    tinyasr_file_free(f);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    jstring result = (*env)->NewStringUTF(env, out);
    free(out);
    return result;
}

/* ---- live (streaming) sessions for real-time voice typing ---- */

JNIEXPORT jlong JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeSessionNew(JNIEnv *env, jclass cls, jlong handle, jstring jlang) {
    (void)cls;
    tinyasr_models *m = (tinyasr_models *)(intptr_t)handle;
    if (!m) {
        throw_runtime(env, "speech model is not loaded");
        return 0;
    }
    const char *lang = (*env)->GetStringUTFChars(env, jlang, NULL);
    char err[512] = {0};
    tinyasr_session *s = tinyasr_session_new(m, lang, NULL, 0, 0, err, sizeof err);
    if (lang) (*env)->ReleaseStringUTFChars(env, jlang, lang);
    if (!s) {
        throw_runtime(env, err);
        return 0;
    }
    return (jlong)(intptr_t)s;
}

JNIEXPORT jstring JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeSessionPush(JNIEnv *env, jclass cls, jlong session, jfloatArray pcm) {
    (void)cls;
    tinyasr_session *s = (tinyasr_session *)(intptr_t)session;
    if (!s) return NULL;
    jsize n = (*env)->GetArrayLength(env, pcm);
    if (n <= 0) return NULL;
    float *samples = (float *)malloc((size_t)n * sizeof(float));
    if (!samples) return NULL;
    (*env)->GetFloatArrayRegion(env, pcm, 0, n, samples);
    const char *events = tinyasr_session_push(s, samples, (size_t)n);
    free(samples);
    if (!events) return NULL;
    return (*env)->NewStringUTF(env, events);
}

JNIEXPORT jstring JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeSessionFinish(JNIEnv *env, jclass cls, jlong session) {
    (void)cls;
    tinyasr_session *s = (tinyasr_session *)(intptr_t)session;
    if (!s) return NULL;
    const char *events = tinyasr_session_finish(s);
    if (!events) return NULL;
    return (*env)->NewStringUTF(env, events);
}

JNIEXPORT void JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeSessionFree(JNIEnv *env, jclass cls, jlong session) {
    (void)env;
    (void)cls;
    tinyasr_session *s = (tinyasr_session *)(intptr_t)session;
    if (s) tinyasr_session_free(s);
}

JNIEXPORT void JNICALL
Java_ir_wkb_bridge_core_TinyAsr_nativeFree(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    tinyasr_models *m = (tinyasr_models *)(intptr_t)handle;
    if (m) tinyasr_free(m);
}

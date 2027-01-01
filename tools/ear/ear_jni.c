/* The door from Kotlin (voice/Ear.kt) to ear.c. */
#include "ear.h"
#include <jni.h>

#define E(h) ((Ear *) (intptr_t) (h))
#define NAME(f) Java_com_abdllh_aura_voice_Ear_##f

JNIEXPORT jlong JNICALL NAME(make)(JNIEnv *env, jclass c, jbyteArray file) {
    (void) c;
    const jsize n = (*env)->GetArrayLength(env, file);
    jbyte *b = (*env)->GetByteArrayElements(env, file, NULL);
    if (!b) return 0;
    Ear *e = ear_make((const uint8_t *) b, n);
    (*env)->ReleaseByteArrayElements(env, file, b, JNI_ABORT);
    return (jlong) (intptr_t) e;
}

JNIEXPORT void JNICALL NAME(free)(JNIEnv *env, jclass c, jlong h) { (void) env; (void) c; ear_free(E(h)); }

JNIEXPORT jint JNICALL NAME(outs)(JNIEnv *env, jclass c, jlong h) { (void) env; (void) c; return ear_outs(E(h)); }

JNIEXPORT void JNICALL NAME(reset)(JNIEnv *env, jclass c, jlong h) { (void) env; (void) c; ear_reset(E(h)); }

JNIEXPORT jint JNICALL NAME(feed)(JNIEnv *env, jclass c, jlong h, jshortArray pcm, jint n, jfloatArray out) {
    (void) c;
    const jsize len = (*env)->GetArrayLength(env, pcm), room = (*env)->GetArrayLength(env, out);
    if (n > len) n = len;
    jshort *x = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!x) return 0;
    jfloat *o = (*env)->GetFloatArrayElements(env, out, NULL);
    jint k = 0;
    if (o) {
        k = ear_feed(E(h), x, n, o, room / ear_outs(E(h)));
        (*env)->ReleaseFloatArrayElements(env, out, o, 0);
    }
    (*env)->ReleaseShortArrayElements(env, pcm, x, JNI_ABORT);
    return k;
}

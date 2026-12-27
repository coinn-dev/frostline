/* The two native parts of Frostline's voice: RNNoise (takes noise out) and Opus (packs speech small). */
#include <jni.h>
#include <stdlib.h>
#include "rnnoise.h"
#include "opus.h"

#define FN(ret, name) JNIEXPORT ret JNICALL Java_com_frostline_radio_VoiceLib_##name
#define F 480                 /* 10 ms at 48 kHz */
#define LATE 960              /* RNNoise answers 20 ms late; the untouched sound must wait for it */

typedef struct { DenoiseState *s; float dry[LATE + F]; } Clean;

static short clip(float v) { return v > 32767 ? 32767 : v < -32768 ? -32768 : (short) (v < 0 ? v - .5f : v + .5f); }

FN(jlong, cleanNew)(JNIEnv *e, jclass c) {
    (void) e; (void) c;
    Clean *k = calloc(1, sizeof *k);
    if (k && !(k->s = rnnoise_create(NULL))) { free(k); k = NULL; }
    return (jlong) (intptr_t) k;
}
FN(void, cleanFree)(JNIEnv *e, jclass c, jlong h) {
    (void) e; (void) c;
    Clean *k = (Clean *) (intptr_t) h;
    if (k) { rnnoise_destroy(k->s); free(k); }
}
/* keep: how much of the untouched sound stays. Returns how likely this is speech, 0 to 1. */
FN(jfloat, clean)(JNIEnv *e, jclass c, jlong h, jshortArray pcm, jfloat keep) {
    (void) c;
    Clean *k = (Clean *) (intptr_t) h;
    short p[F];
    float in[F], out[F];
    if (!k || (*e)->GetArrayLength(e, pcm) < F) return 0;
    (*e)->GetShortArrayRegion(e, pcm, 0, F, p);
    for (int i = 0; i < F; i++) k->dry[LATE + i] = in[i] = p[i];
    float speech = rnnoise_process_frame(k->s, out, in);
    for (int i = 0; i < F; i++) p[i] = clip(out[i] * (1 - keep) + k->dry[i] * keep);
    for (int i = 0; i < LATE; i++) k->dry[i] = k->dry[i + F];
    (*e)->SetShortArrayRegion(e, pcm, 0, F, p);
    return speech;
}

FN(jlong, encoderNew)(JNIEnv *e, jclass c, jint bits) {
    (void) e; (void) c;
    int err = 0;
    OpusEncoder *o = opus_encoder_create(16000, 1, OPUS_APPLICATION_VOIP, &err);
    if (err != OPUS_OK) return 0;
    opus_encoder_ctl(o, OPUS_SET_BITRATE(bits));
    opus_encoder_ctl(o, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_encoder_ctl(o, OPUS_SET_COMPLEXITY(5));
    opus_encoder_ctl(o, OPUS_SET_DTX(1));
    return (jlong) (intptr_t) o;
}
FN(void, encoderFree)(JNIEnv *e, jclass c, jlong h) { (void) e; (void) c; if (h) opus_encoder_destroy((OpusEncoder *) (intptr_t) h); }
FN(jint, encode)(JNIEnv *e, jclass c, jlong h, jshortArray pcm, jint n, jbyteArray out, jint at) {
    (void) c;
    short p[960];
    unsigned char b[400];
    if (!h || n > 960 || n > (*e)->GetArrayLength(e, pcm)) return -1;
    (*e)->GetShortArrayRegion(e, pcm, 0, n, p);
    int len = opus_encode((OpusEncoder *) (intptr_t) h, p, n, b, sizeof b);
    if (len < 0 || at + len > (*e)->GetArrayLength(e, out)) return -1;
    (*e)->SetByteArrayRegion(e, out, at, len, (jbyte *) b);
    return len;
}

FN(jlong, decoderNew)(JNIEnv *e, jclass c) {
    (void) e; (void) c;
    int err = 0;
    OpusDecoder *o = opus_decoder_create(16000, 1, &err);
    return err == OPUS_OK ? (jlong) (intptr_t) o : 0;
}
FN(void, decoderFree)(JNIEnv *e, jclass c, jlong h) { (void) e; (void) c; if (h) opus_decoder_destroy((OpusDecoder *) (intptr_t) h); }
/* len 0: that packet was lost, make up something plausible. */
FN(jint, decode)(JNIEnv *e, jclass c, jlong h, jbyteArray in, jint at, jint len, jshortArray out) {
    (void) c;
    short p[1920];
    unsigned char b[400];
    int room = (*e)->GetArrayLength(e, out);
    if (!h || len < 0 || len > (int) sizeof b || (len > 0 && at + len > (*e)->GetArrayLength(e, in))) return -1;
    if (len > 0) (*e)->GetByteArrayRegion(e, in, at, len, (jbyte *) b);
    int n = opus_decode((OpusDecoder *) (intptr_t) h, len ? b : NULL, len, p, len ? (room < 1920 ? room : 1920) : 640, 0);
    if (n < 0 || n > room) return -1;
    (*e)->SetShortArrayRegion(e, out, 0, n, p);
    return n;
}

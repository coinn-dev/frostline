/*
 * Throws broken voice packets at the sound decoder, with memory-error detectors on. From this folder, with clang and CMake:
 *   S="-fsanitize=address,undefined,fuzzer-no-link -fno-sanitize=shift,signed-integer-overflow"
 *   cmake -S ../../native/opus -B /tmp/opus -DCMAKE_C_COMPILER=clang -DCMAKE_BUILD_TYPE=RelWithDebInfo -DCMAKE_C_FLAGS="$S"
 *   cmake --build /tmp/opus --target opus
 *   clang -g -O1 -I../../native/opus/include -fsanitize=address,undefined,fuzzer -fno-sanitize=shift,signed-integer-overflow decoder.c /tmp/opus/libopus.a -lm -o /tmp/fz
 *   mkdir -p /tmp/corpus && /tmp/fz /tmp/corpus -max_len=3000
 */
/* The same steps as decode() in voice.c, on one decoder through a whole call, as an attacker with the group code could feed it. */
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "opus.h"
int LLVMFuzzerTestOneInput(const uint8_t *d, size_t n) {
  int err; OpusDecoder *o = opus_decoder_create(16000, 1, &err); if (!o) return 0;
  size_t i = 0;
  while (i < n) {
    int len = d[i++]; if (len == 255 && i < n) len += d[i++]; if ((size_t) len > n - i) len = n - i; if (len > 400) len = 400;
    unsigned char *b = malloc(len ? len : 1); short *p = malloc(1920 * sizeof *p);
    memcpy(b, d + i, len); i += len;
    int k = opus_decode(o, len ? b : NULL, len, p, len ? 1920 : 640, 0);
    if (k > 1920) abort();
    volatile short x = 0; for (int j = 0; j < k; j++) x ^= p[j];
    free(b); free(p);
  }
  opus_decoder_destroy(o); return 0; }

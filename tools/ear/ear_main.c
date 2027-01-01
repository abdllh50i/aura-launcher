/* ear_main <network> <raw 16 kHz 16-bit mono> [answers out]: the whole sound through the ear in the service's own pieces of 640 samples; its time on standard output. */
#include "ear.h"
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

static void *load(const char *path, long *n) {
    FILE *f = fopen(path, "rb");
    if (!f) { perror(path); exit(1); }
    fseek(f, 0, SEEK_END); *n = ftell(f); rewind(f);
    void *b = malloc(*n + 1);
    if (fread(b, 1, *n, f) != (size_t) *n) exit(1);
    fclose(f);
    return b;
}

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    long a, b;
    uint8_t *net = load(argv[1], &a);
    int16_t *x = load(argv[2], &b);
    const long n = b / 2;
    Ear *e = ear_make(net, (int) a);
    if (!e) { puts("not a network"); return 1; }
    FILE *o = argc > 3 ? fopen(argv[3], "wb") : NULL;
    float *row = malloc(4 * ear_outs(e) * sizeof(float));
    struct timespec s, t;
    long rows = 0;
    clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &s);
    for (long i = 0; i < n; i += 640) {
        const int k = ear_feed(e, x + i, n - i < 640 ? (int) (n - i) : 640, row, 4);
        if (o && k) fwrite(row, sizeof(float), (size_t) k * ear_outs(e), o);
        rows += k;
    }
    clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &t);
    const double ms = (t.tv_sec - s.tv_sec) * 1e3 + (t.tv_nsec - s.tv_nsec) / 1e6, sec = n / 16000.0;
    printf("%.1f s of sound, %ld answers of %d, %.0f ms of work, %.2f %% of a core\n", sec, rows, ear_outs(e), ms, ms / sec / 10);
    if (o) fclose(o);
    ear_free(e);
    return 0;
}

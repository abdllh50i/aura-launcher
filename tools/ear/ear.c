/*
 * The assistant's ear: a small convolutional network run over the microphone's sound as it comes, one answer every 80 ms.
 *
 * 16 kHz samples become 32 mel bands every 10 ms; those go through a chain of convolutions (the pre-trained speech embedding, Google's speech_embedding, Apache-2.0) to 96 numbers every 80 ms, and
 * these through small heads of our own: is that the name, which request is it. Several heads may answer at one place: what they say is added up (each has its share of it in its last weights already).
 * Time is never padded in the network, so every layer keeps only its last few frames and nothing is worked out twice: close to a hundred million multiply-adds a second. The file says what the layers are;
 * nothing here knows the words.
 *
 * Built by build.sh into jniLibs (ear_jni.c is the door to Kotlin); ear_main.c is the same code over a raw sound file.
 */
#include "ear.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

#define FFT 512
#define HOP 160
#define BINS (FFT / 2 + 1)
#define MELS 32
#define MAX_CHAINS 32
#define MAX_LAYERS 32
#define MAX_TAPS 8
#define SILENT (-30.0f)

enum { CONV = 0, POOL = 1 };
enum { LINEAR = 0, LEAKY = 1, RELU = 2 };

typedef struct {
    int type, act, kt, kf, dil, cin, cout;
    int fin, fout;       /* bands that come in and go out */
    int span, at, seen;  /* frames kept, the next one's place, how many have come */
    float *w, *b;        /* w[time][band][in][out] */
    float *ring, *out;
} Layer;

typedef struct { int n; Layer l[MAX_LAYERS]; } Chain;

struct Ear {
    int chains, outs;
    Chain c[MAX_CHAINS];            /* the first is the embedding, the others its heads */
    int first[MAX_CHAINS];          /* where a head's answers start in a step's row */
    int adds[MAX_CHAINS];           /* an earlier head answers there too */
    float window[FFT], cs[FFT / 2], sn[FFT / 2];
    int rev[FFT], lo[MELS], len[MELS];
    float *bank[MELS];
    float floor, slope;
    float pcm[FFT]; int have;       /* the samples of the next frame so far */
    float *row; int stepped;        /* this step's answers, and that there is one */
};

/* ---------------------------------------------------------------------------------------------- the network */
static void conv(const Layer *l, const float *const *frames, float fl, float slope) {
    const int ci = l->cin, co = l->cout, kt = l->kt, kf = l->kf, pad = kf / 2;
    for (int f = 0; f < l->fout; f++) {
        float *restrict y = l->out + f * co;
        memcpy(y, l->b, co * sizeof(float));
        for (int t = 0; t < kt; t++) for (int k = 0; k < kf; k++) {
            const int g = f + k - pad;
            if (g < 0 || g >= l->fin) continue;
            const float *restrict x = frames[t] + g * ci;
            const float *restrict w = l->w + (size_t) (t * kf + k) * ci * co;
            int i = 0;
            for (; i + 4 <= ci; i += 4, w += 4 * co) {
                const float a = x[i], b = x[i + 1], c = x[i + 2], d = x[i + 3];
                const float *restrict w1 = w + co, *restrict w2 = w + 2 * co, *restrict w3 = w + 3 * co;
                for (int o = 0; o < co; o++) y[o] += a * w[o] + b * w1[o] + c * w2[o] + d * w3[o];
            }
            for (; i < ci; i++, w += co) {
                const float a = x[i];
                for (int o = 0; o < co; o++) y[o] += a * w[o];
            }
        }
        if (l->act == LEAKY) for (int o = 0; o < co; o++) { const float v = y[o]; float u = v * slope; u = u < fl ? fl : u; y[o] = v > 0 ? v : u; }
        else if (l->act == RELU) for (int o = 0; o < co; o++) y[o] = y[o] > 0 ? y[o] : 0;
    }
}

/* One frame into layer i of a chain, and on as far as it goes. */
static void push(Ear *e, int chain, int i, const float *x) {
    Chain *c = &e->c[chain];
    if (i == c->n) {
        if (chain == 0) {
            e->stepped = 1;
            for (int h = 1; h < e->chains; h++) push(e, h, 0, x);
        } else {
            float *y = e->row + e->first[chain];
            for (int o = 0; o < c->l[c->n - 1].cout; o++) y[o] = e->adds[chain] ? y[o] + x[o] : x[o];
        }
        return;
    }
    Layer *l = &c->l[i];
    const int size = l->fin * l->cin;
    if (l->type == POOL) {
        const int ch = l->cin, two = l->kf;
        for (int f = 0; f < l->fout; f++) for (int o = 0; o < ch; o++) {
            float v = x[two * f * ch + o];
            for (int k = 1; k < two; k++) { const float u = x[(two * f + k) * ch + o]; if (u > v) v = u; }
            float *y = &l->out[f * ch + o];
            if (l->seen == 0 || v > *y) *y = v;
        }
        if (++l->seen == l->kt) { l->seen = 0; push(e, chain, i + 1, l->out); }
        return;
    }
    memcpy(l->ring + (size_t) l->at * size, x, size * sizeof(float));
    l->at = (l->at + 1) % l->span;
    if (l->seen < l->span) l->seen++;
    if (l->seen < l->span) return;
    const float *frames[MAX_TAPS];
    for (int t = 0; t < l->kt; t++) frames[t] = l->ring + (size_t) ((l->at + t * l->dil) % l->span) * size;
    conv(l, frames, e->floor, e->slope);
    push(e, chain, i + 1, l->out);
}

/* ---------------------------------------------------------------------------------------------- the front end */
static void frame(Ear *e) {
    float re[FFT], im[FFT], mel[MELS];
    for (int i = 0; i < FFT; i++) re[e->rev[i]] = e->pcm[i] * e->window[i];
    memset(im, 0, sizeof im);
    for (int n = 2; n <= FFT; n <<= 1) {
        const int h = n / 2, s = FFT / n;
        for (int a = 0; a < FFT; a += n) for (int k = 0; k < h; k++) {
            const float c = e->cs[k * s], d = e->sn[k * s];
            const float r = re[a + k + h] * c - im[a + k + h] * d, q = re[a + k + h] * d + im[a + k + h] * c;
            re[a + k + h] = re[a + k] - r; im[a + k + h] = im[a + k] - q;
            re[a + k] += r; im[a + k] += q;
        }
    }
    for (int i = 0; i < BINS; i++) re[i] = re[i] * re[i] + im[i] * im[i];
    for (int m = 0; m < MELS; m++) {
        float p = 0;
        for (int i = 0; i < e->len[m]; i++) p += re[e->lo[m] + i] * e->bank[m][i];
        mel[m] = log10f(p > 1e-10f ? p : 1e-10f) + 2;
    }
    push(e, 0, 0, mel);
}

int ear_feed(Ear *e, const int16_t *x, int n, float *out, int rows) {
    int got = 0;
    while (n > 0) {
        int k = FFT - e->have;
        if (k > n) k = n;
        for (int i = 0; i < k; i++) e->pcm[e->have + i] = x[i];
        e->have += k; x += k; n -= k;
        if (e->have < FFT) break;
        e->stepped = 0;
        for (int i = 0; i < e->outs; i++) e->row[i] = SILENT; /* (a head that has not heard enough yet) */
        frame(e);
        if (e->stepped && got < rows) memcpy(out + (size_t) got++ * e->outs, e->row, e->outs * sizeof(float));
        memmove(e->pcm, e->pcm + HOP, (FFT - HOP) * sizeof(float));
        e->have = FFT - HOP;
    }
    return got;
}

void ear_reset(Ear *e) {
    for (int c = 0; c < e->chains; c++) for (int i = 0; i < e->c[c].n; i++) { Layer *l = &e->c[c].l[i]; l->at = 0; l->seen = 0; }
    e->have = 0;
}

int ear_outs(const Ear *e) { return e->outs; }

/* ---------------------------------------------------------------------------------------------- the file */
typedef struct { const uint8_t *p, *end; int bad; } In;

static int32_t i32(In *r) {
    if (r->end - r->p < 4) { r->bad = 1; return 0; }
    int32_t v; memcpy(&v, r->p, 4); r->p += 4;
    return v;
}

static float f32(In *r) { union { int32_t i; float f; } u; u.i = i32(r); return u.f; }

static float half(uint16_t h) {
    union { uint32_t i; float f; } u;
    const uint32_t s = (uint32_t) (h & 0x8000) << 16, x = (h >> 10) & 31, m = h & 1023;
    if (x == 0) { u.f = (float) m * (1.0f / 16777216.0f); u.i |= s; } else u.i = s | (x + 112) << 23 | m << 13;
    return u.f;
}

static float *halves(In *r, int n) {
    if (n < 0 || r->end - r->p < (ptrdiff_t) n * 2) { r->bad = 1; return NULL; }
    float *v = malloc((n ? n : 1) * sizeof(float));
    for (int i = 0; v && i < n; i++) { uint16_t h; memcpy(&h, r->p + 2 * i, 2); v[i] = half(h); }
    r->p += (size_t) n * 2;
    return v;
}

void ear_free(Ear *e) {
    if (!e) return;
    for (int c = 0; c < MAX_CHAINS; c++) for (int i = 0; i < MAX_LAYERS; i++) { Layer *l = &e->c[c].l[i]; free(l->w); free(l->b); free(l->ring); free(l->out); }
    for (int m = 0; m < MELS; m++) free(e->bank[m]);
    free(e->row);
    free(e);
}

Ear *ear_make(const uint8_t *file, int size) {
    In r = { file, file + size, 0 };
    Ear *e = calloc(1, sizeof(Ear));
    if (!e) return NULL;
    if (i32(&r) != 0x32524145 /* "EAR2" */) goto bad;
    e->chains = i32(&r);
    if (r.bad || e->chains < 2 || e->chains > MAX_CHAINS) goto bad;
    e->floor = f32(&r); e->slope = f32(&r);
    {
        float *w = halves(&r, FFT);
        if (!w) goto bad;
        memcpy(e->window, w, sizeof e->window);
        free(w);
    }
    for (int m = 0; m < MELS; m++) {
        e->lo[m] = i32(&r); e->len[m] = i32(&r);
        if (r.bad || e->lo[m] < 0 || e->len[m] < 0 || e->lo[m] + e->len[m] > BINS || !(e->bank[m] = halves(&r, e->len[m]))) goto bad;
    }
    for (int c = 0; c < e->chains; c++) {
        Chain *h = &e->c[c];
        const int n = i32(&r);
        if (r.bad || n < 1 || n > MAX_LAYERS) goto bad;
        int bands = c == 0 ? MELS : 1, ch = c == 0 ? 1 : 0;
        if (c > 0) { const Layer *q = &e->c[0].l[e->c[0].n - 1]; ch = q->cout; bands = q->fout; e->first[c] = i32(&r); }
        for (int i = 0; i < n; i++) {
            Layer *l = &h->l[i];
            h->n = i + 1;
            l->type = i32(&r); l->act = i32(&r); l->kt = i32(&r); l->kf = i32(&r); l->dil = i32(&r); l->cin = i32(&r); l->cout = i32(&r);
            if (r.bad || l->cin != ch || l->kt < 1 || l->kt > MAX_TAPS || l->kf < 1 || l->kf > 3 || l->dil < 1 || l->dil > 16 || l->cout < 1 || l->cout > 1024) goto bad;
            l->fin = bands;
            l->fout = l->type == POOL ? bands / l->kf : bands;
            l->span = (l->kt - 1) * l->dil + 1;
            if (l->fout < 1) goto bad;
            if (l->type == CONV) {
                l->w = halves(&r, l->kt * l->kf * l->cin * l->cout);
                l->b = halves(&r, l->cout);
                l->ring = malloc((size_t) l->span * l->fin * l->cin * sizeof(float));
                if (!l->w || !l->b || !l->ring) goto bad;
            } else if (l->cout != l->cin) goto bad;
            l->out = malloc((size_t) l->fout * l->cout * sizeof(float));
            if (!l->out) goto bad;
            bands = l->fout; ch = l->cout;
        }
        if (c > 0) {
            e->adds[c] = e->first[c] < e->outs;
            if (r.bad || bands != 1 || e->first[c] < 0 || e->first[c] > e->outs || (e->adds[c] && e->first[c] + ch > e->outs)) goto bad;
            if (!e->adds[c]) e->outs += ch;
        }
    }
    if (r.bad || !(e->row = malloc(e->outs * sizeof(float)))) goto bad;
    for (int i = 0; i < FFT / 2; i++) { const double a = -2 * 3.14159265358979323846 * i / FFT; e->cs[i] = (float) cos(a); e->sn[i] = (float) sin(a); }
    for (int i = 0; i < FFT; i++) { int v = 0; for (int b = 0; b < 9; b++) v |= ((i >> b) & 1) << (8 - b); e->rev[i] = v; }
    ear_reset(e);
    return e;
bad:
    ear_free(e);
    return NULL;
}

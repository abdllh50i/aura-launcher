/* The assistant's ear: see ear.c. Not for two threads at once. */
#ifndef AURA_EAR_H
#define AURA_EAR_H
#include <stdint.h>

typedef struct Ear Ear;

/* From the bytes of the network's file; NULL when they are not one. */
Ear *ear_make(const uint8_t *file, int size);
void ear_free(Ear *e);

/* How many numbers an answer has. */
int ear_outs(const Ear *e);

/* 16 kHz samples in, as many as there are; a row of answers (before the sigmoid) for each 80 ms that is complete. Gives how many rows were written, `rows` at most. */
int ear_feed(Ear *e, const int16_t *x, int n, float *out, int rows);

/* Nothing heard yet. */
void ear_reset(Ear *e);

#endif

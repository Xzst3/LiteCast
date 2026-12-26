/* SPDX-License-Identifier: GPL-3.0-only */
#ifndef LITECAST_MIRROR_METRICS_H
#define LITECAST_MIRROR_METRICS_H

#include <stdint.h>
#include <time.h>
#include <stdio.h>
#include "native_trace.h"

// Owned by a single mirror TCP thread. No payloads, absolute sender timestamps,
// addresses or sender-provided text are retained in the local report.
typedef struct {
    uint64_t start, prev_rx, prev_src, prev_local;
    unsigned packets, src_gap, rx_gap, rx_only, bad_pts, corrections, callback_ms;
} mirror_metrics_t;

static uint64_t mirror_mono_ns(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint64_t)now.tv_sec * 1000000000ULL + now.tv_nsec;
}

static void mirror_note_packet(mirror_metrics_t *s, uint64_t src, uint64_t local,
                               uint64_t rx) {
    const uint64_t gap = 65000000ULL;
    const uint64_t finished = mirror_mono_ns();
    const unsigned cb = (unsigned)((finished - rx) / 1000000);
    if (cb > s->callback_ms) s->callback_ms = cb;
    if (!s->start) s->start = rx;
    s->packets++;
    if (s->prev_rx) {
        const int late = rx - s->prev_rx >= gap;
        if (late) s->rx_gap++;
        if (!s->prev_src || src <= s->prev_src) {
            s->bad_pts++;
        } else {
            const uint64_t delta = src - s->prev_src;
            if (delta >= gap) s->src_gap++;
            else if (late) s->rx_only++;
            if (local && s->prev_local) {
                const uint64_t diff = local - s->prev_local;
                const uint64_t shift = diff > delta ? diff - delta : delta - diff;
                if (local < s->prev_local || shift > 4000000ULL) s->corrections++;
            }
        }
    }
    s->prev_rx = rx;
    s->prev_src = src;
    s->prev_local = local;
    if (rx - s->start >= 5000000000ULL) {
        char line[152];
        snprintf(line, sizeof(line),
                 "mirror.timing ms=%llu n=%u srcGap=%u rxGap=%u rxOnly=%u badPts=%u adjust=%u cbMaxMs=%u",
                 (unsigned long long)((rx - s->start) / 1000000), s->packets, s->src_gap,
                 s->rx_gap, s->rx_only, s->bad_pts, s->corrections, s->callback_ms);
        litecast_trace(line);
        s->start = rx;
        s->packets = s->src_gap = s->rx_gap = s->rx_only = s->bad_pts = 0;
        s->corrections = s->callback_ms = 0;
    }
}
#endif

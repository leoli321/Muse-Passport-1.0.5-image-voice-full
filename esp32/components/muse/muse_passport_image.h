/* SPDX-License-Identifier: Apache-2.0 */
/* Reply pictures on the FoloToy AI Passport (no PSRAM, phone bridge build).
 *
 * The phone finds the picture in a reply, downloads it and re-encodes it as a
 * small baseline JPEG. The chat row only carries a flag; the picture is named
 * by the row's sequence number, so the length of its URL doesn't matter here. */
#pragma once

#include <stdint.h>
#include "sdkconfig.h"

#if CONFIG_MUSE_PHONE_BRIDGE && CONFIG_MUSE_BOARD_FOLOTOY_PASSPORT

/* Starts the image task once the display is up. */
void muse_passport_image_start(void);
/* Queues the picture of chat row `seq`; it is drawn once speech has finished. */
void muse_passport_image_show(uint64_t seq);
/* Drops a queued picture and takes down one on screen, restoring the text UI. */
void muse_passport_image_hide(void);

#else

static inline void muse_passport_image_start(void) {}
static inline void muse_passport_image_show(uint64_t seq) { (void)seq; }
static inline void muse_passport_image_hide(void) {}

#endif

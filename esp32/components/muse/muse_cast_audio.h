/* Phone-cast media audio: G.711 u-law, 8 kHz mono, streamed over the phone
 * bridge while the phone casts video to the board. */
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* Create the ring lock; call once from phone_bridge_init(). */
void muse_cast_audio_init(void);

/* Append captured u-law samples. Starts playback on the first bytes and the
 * task stops by itself when the phone stops sending. */
void muse_cast_audio_receive(const uint8_t *data, size_t len);

/* Drop buffered audio; playback ends after at most one idle window. */
void muse_cast_audio_stop(void);

/* True while the speaker is playing phone-cast audio. */
bool muse_cast_audio_busy(void);

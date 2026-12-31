/* Phone-cast media audio: raw Opus packets, 16 kHz mono, 60 ms (960 samples,
 * at most 120 bytes), the same encoding the radio and reply speech use,
 * streamed over the phone bridge while the phone casts video to the board. */
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* Create the ring lock; call once from phone_bridge_init(). */
void muse_cast_audio_init(void);

/* Append one Opus packet. Starts playback on the first packet and the task
 * stops by itself after about 600 ms without new packets. */
void muse_cast_audio_receive(const uint8_t *data, size_t len);

/* Drop buffered packets and end playback promptly. */
void muse_cast_audio_stop(void);

/* True while the speaker is playing phone-cast audio. */
bool muse_cast_audio_busy(void);

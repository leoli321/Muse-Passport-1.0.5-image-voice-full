/* Phone-cast media audio: raw IMA ADPCM frames, 8 kHz mono, 50 ms (400
 * samples, 200 bytes), streamed over the phone bridge while the phone casts
 * video to the board. A frame fits one BLE write at MTU 247, and the decoder
 * needs no heap, leaving the 40 KB internal heap for live JPEG frames. */
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* Create the ring lock; call once from phone_bridge_init(). */
void muse_cast_audio_init(void);

/* Append one ADPCM frame. Starts playback on the first frame and the task
 * stops by itself after about 600 ms without new frames. */
void muse_cast_audio_receive(const uint8_t *data, size_t len);

/* Drop buffered frames and end playback promptly. */
void muse_cast_audio_stop(void);

/* True while the speaker is playing phone-cast audio. */
bool muse_cast_audio_busy(void);

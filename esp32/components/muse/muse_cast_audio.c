/* Phone-cast media audio playback for the Passport speaker.
 *
 * The phone captures its own media playback and encodes it with the same
 * Opus settings the radio and reply speech use: 16 kHz mono, 60 ms frames
 * (960 samples), at most 120 bytes per packet. Packets arrive over the BLE
 * phone bridge while the phone also casts video frames. The board decodes
 * each packet with the speech decoder and plays it through muse_audio_write,
 * which owns pacing, mute and the shared I2S bus - the same playback loop as
 * reply speech. A small packet ring absorbs BLE jitter; about 600 ms without
 * a packet and the task flushes one silence block, stops and frees the
 * decoder again. */
#include "muse_cast_audio.h"
#include "muse_audio.h"
#include "muse_speech.h"
#include "muse_state.h"
#include "passport_opus.h"
#include "esp_log.h"
#include "esp_heap_caps.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/semphr.h"
#include <stdatomic.h>
#include <string.h>

#define CAST_FRAMES 24      /* 24 x 60 ms = 1.44 s of Opus packets */
#define CAST_PACKET 120     /* Opus encoder output ceiling (same as speech) */
#define CAST_STACK 12288    /* Opus decode peaks at 9.1 KB, see muse_speech.c */
#define CAST_IDLE_TICKS 30  /* x 20 ms = 600 ms without a packet */
#define CAST_LOG_EVERY 100  /* progress log every 100 frames = 6 s */

static const char *TAG = "cast_audio";

static SemaphoreHandle_t lock;
static uint8_t ring[CAST_FRAMES][CAST_PACKET];
static uint8_t ring_len[CAST_FRAMES];
static unsigned w, r;       /* absolute packet counters, modulo CAST_FRAMES */
static atomic_uint dropped_packets, bad_packets;
static atomic_bool running, stopping;
static void *s_decoder;     /* created before the play task; the task owns it */

void muse_cast_audio_init(void) {
    if (!lock) lock = xSemaphoreCreateMutex();
}

/* Next packet for the speaker, or 0 when the ring is empty. Reply speech owns
 * the speaker first, so cast audio is dropped, not queued, while it plays. */
static size_t take(uint8_t *packet) {
    size_t len = 0;
    xSemaphoreTake(lock, portMAX_DELAY);
    if (muse_speech_busy()) {
        atomic_fetch_add(&dropped_packets, w - r);
        r = w;
    } else if (w != r) {
        len = ring_len[r % CAST_FRAMES];
        memcpy(packet, ring[r % CAST_FRAMES], len);
        r++;
    }
    xSemaphoreGive(lock);
    return len;
}

static void playback(void *arg) {
    (void)arg;
    void *decoder = s_decoder;
    s_decoder = NULL;
    int16_t pcm[960];
    uint8_t packet[CAST_PACKET];
    unsigned frames = 0;
    bool ok = decoder != NULL;
    int64_t started_us = esp_timer_get_time();
    int64_t decode_peak_us = 0;
    while (ok) {
        int idle = 0;
        while (ok) {
            if (atomic_load(&stopping)) { ok = false; break; }
            size_t len = take(packet);
            if (!len) {
                if (++idle < CAST_IDLE_TICKS) { vTaskDelay(pdMS_TO_TICKS(20)); continue; }
                break;  /* idle timeout: maybe end the session */
            }
            idle = 0;
            int64_t at = esp_timer_get_time();
            int decoded = passport_opus_decode(decoder, packet, (int)len, pcm);
            int64_t us = esp_timer_get_time() - at;
            if (us > decode_peak_us) decode_peak_us = us;
            if (decoded != 960) {
                if (atomic_fetch_add(&bad_packets, 1) < 3) {
                    ESP_LOGW(TAG, "decode failed len=%u result=%d", (unsigned)len, decoded);
                }
                continue;
            }
            /* 960 samples = three 20 ms DMA writes, exactly like reply speech. */
            for (unsigned off = 0; off < 960; off += MUSE_AUDIO_CHUNK) {
                if (muse_audio_write(pcm + off, MUSE_AUDIO_CHUNK) != ESP_OK) { ok = false; break; }
            }
            if (!ok) break;
            frames++;
            muse_state_set_level(muse_audio_level(pcm, 960));
            if (frames == 1 || frames % CAST_LOG_EVERY == 0) {
                ESP_LOGI(TAG, "frame=%u len=%u decode_peak_us=%lld heap_free=%u largest=%u",
                         frames, (unsigned)len, (long long)decode_peak_us,
                         (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
                         (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
            }
        }
        /* Flush the DMA tail with one silence block (~20 ms) while we still own the stream. */
        if (frames) {
            static const int16_t silence[MUSE_AUDIO_CHUNK];
            if (muse_audio_write(silence, MUSE_AUDIO_CHUNK) != ESP_OK) ok = false;
        }
        xSemaphoreTake(lock, portMAX_DELAY);
        /* A packet that slipped in during the idle wait keeps the session alive. */
        bool resume = ok && !atomic_load(&stopping) && w != r;
        if (!resume) atomic_store(&running, false);
        xSemaphoreGive(lock);
        if (resume) {
            continue;
        }
        break;
    }
    muse_state_set_level(0);
    ESP_LOGI(TAG, "finish frames=%u dropped=%u bad=%u ok=%d ms=%lld heap_free=%u",
             frames, atomic_load(&dropped_packets), atomic_load(&bad_packets), (int)ok,
             (long long)((esp_timer_get_time() - started_us) / 1000),
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
    if (decoder) passport_opus_decoder_destroy(decoder);
    vTaskDelete(NULL);
}

void muse_cast_audio_receive(const uint8_t *data, size_t len) {
    if (!lock || !data || !len) return;
    if (len > CAST_PACKET) {
        if (atomic_fetch_add(&bad_packets, 1) < 3) ESP_LOGW(TAG, "packet too long: %u", (unsigned)len);
        return;
    }
    bool started = false;
    xSemaphoreTake(lock, portMAX_DELAY);
    atomic_store(&stopping, false);
    if (w - r == CAST_FRAMES) { r++; atomic_fetch_add(&dropped_packets, 1); } /* overflow: drop the oldest */
    memcpy(ring[w % CAST_FRAMES], data, len);
    ring_len[w % CAST_FRAMES] = (uint8_t)len;
    w++;
    if (!atomic_load(&running)) {
        void *decoder = passport_opus_decoder_create();
        if (!decoder) {
            r = w;
            xSemaphoreGive(lock);
            ESP_LOGE(TAG, "decoder alloc failed: free=%u largest=%u",
                     (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
                     (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
            return;
        }
        s_decoder = decoder;
        atomic_store(&running, true);
        if (xTaskCreate(playback, "cast_audio", CAST_STACK, NULL, 5, NULL) != pdPASS) {
            s_decoder = NULL;
            atomic_store(&running, false);
            r = w;
            xSemaphoreGive(lock);
            passport_opus_decoder_destroy(decoder);
            ESP_LOGE(TAG, "task alloc failed: free=%u largest=%u",
                     (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
                     (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
            return;
        }
        started = true;
    }
    xSemaphoreGive(lock);
    if (started) {
        ESP_LOGI(TAG, "start session heap_free=%u largest=%u",
                 (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
                 (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
    }
}

void muse_cast_audio_stop(void) {
    if (!lock) return;
    xSemaphoreTake(lock, portMAX_DELAY);
    r = w;
    atomic_store(&stopping, true);
    xSemaphoreGive(lock);
}

bool muse_cast_audio_busy(void) { return atomic_load(&running); }

/* Low-memory phone-cast media audio playback for the Passport speaker.
 *
 * The phone captures its own media playback, downsamples it to 8 kHz mono,
 * encodes 50 ms (400 samples) as 200 bytes of IMA ADPCM and sends each frame
 * as one BLE write. The board decodes with the same tiny state machine the
 * voice upload uses, doubles the rate to the codec's 16 kHz and writes through
 * muse_audio_write, which owns pacing, mute and the shared I2S bus.
 *
 * Unlike the Opus reply decoder (18 KB heap + 12 KB stack), this path has no
 * per-session heap allocation and a 5 KB task stack, so it coexists with the
 * roughly 24 KB of transient buffers used to draw a live cast JPEG frame.
 * A small static frame ring absorbs BLE jitter; about 600 ms without a frame
 * and the task flushes one silence block, stops and deletes itself. */
#include "muse_cast_audio.h"
#include "muse_adpcm.h"
#include "muse_audio.h"
#include "muse_speech.h"
#include "muse_state.h"
#include "esp_log.h"
#include "esp_heap_caps.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/semphr.h"
#include <stdatomic.h>
#include <string.h>

#define CAST_SAMPLES 400    /* 50 ms at 8 kHz */
#define CAST_PACKET 200     /* 4-bit ADPCM for CAST_SAMPLES samples */
#define CAST_FRAMES 12      /* 12 x 50 ms = 600 ms of frames */
#define CAST_STACK 5120     /* decode + upsample buffers ~2.6 KB, logging headroom */
#define CAST_IDLE_TICKS 30  /* x 20 ms = 600 ms without a frame */
#define CAST_LOG_EVERY 40   /* progress log every 40 frames = 2 s */

static const char *TAG = "cast_audio";

static SemaphoreHandle_t lock;
static uint8_t ring[CAST_FRAMES][CAST_PACKET];
static uint8_t ring_len[CAST_FRAMES];
static unsigned w, r;       /* absolute frame counters, modulo CAST_FRAMES */
static atomic_uint dropped_frames, bad_frames;
static atomic_bool running, stopping;

void muse_cast_audio_init(void) {
    if (!lock) lock = xSemaphoreCreateMutex();
}

/* Next frame for the speaker, or 0 when the ring is empty. Reply speech owns
 * the speaker first, so cast audio is dropped, not queued, while it plays. */
static size_t take(uint8_t *packet) {
    size_t len = 0;
    xSemaphoreTake(lock, portMAX_DELAY);
    if (muse_speech_busy()) {
        atomic_fetch_add(&dropped_frames, w - r);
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
    int16_t pcm[CAST_SAMPLES];
    int16_t up[CAST_SAMPLES * 2];
    uint8_t packet[CAST_PACKET];
    muse_adpcm_t decoder = {0};
    unsigned frames = 0;
    bool ok = true;
    int64_t started_us = esp_timer_get_time();
    int16_t prev = 0;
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
            unsigned samples = (unsigned)len * 2;
            if (samples > CAST_SAMPLES) samples = CAST_SAMPLES;
            muse_adpcm_decode_block(&decoder, packet, samples, pcm);
            /* 8 kHz -> 16 kHz with one interpolated sample between originals. */
            for (unsigned i = 0; i < samples; i++) {
                int16_t cur = pcm[i];
                up[2 * i] = (int16_t)(((int)prev + (int)cur) / 2);
                up[2 * i + 1] = cur;
                prev = cur;
            }
            if (muse_audio_write(up, samples * 2) != ESP_OK) { ok = false; break; }
            frames++;
            muse_state_set_level(muse_audio_level(up, samples * 2));
            if (frames == 1 || frames % CAST_LOG_EVERY == 0) {
                ESP_LOGI(TAG, "frame=%u len=%u heap_free=%u largest=%u",
                         frames, (unsigned)len,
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
        /* A frame that slipped in during the idle wait keeps the session alive. */
        bool resume = ok && !atomic_load(&stopping) && w != r;
        if (!resume) atomic_store(&running, false);
        xSemaphoreGive(lock);
        if (resume) {
            continue;
        }
        break;
    }
    muse_state_set_level(0);
    ESP_LOGI(TAG, "finish frames=%u dropped=%u bad=%u ok=%d ms=%lld heap_free=%u largest=%u",
             frames, atomic_load(&dropped_frames), atomic_load(&bad_frames), (int)ok,
             (long long)((esp_timer_get_time() - started_us) / 1000),
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
             (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
    vTaskDelete(NULL);
}

void muse_cast_audio_receive(const uint8_t *data, size_t len) {
    if (!lock || !data || !len) return;
    if (len > CAST_PACKET) {
        if (atomic_fetch_add(&bad_frames, 1) < 3) ESP_LOGW(TAG, "frame too long: %u", (unsigned)len);
        return;
    }
    bool started = false;
    xSemaphoreTake(lock, portMAX_DELAY);
    atomic_store(&stopping, false);
    if (w - r == CAST_FRAMES) { r++; atomic_fetch_add(&dropped_frames, 1); } /* overflow: drop the oldest */
    memcpy(ring[w % CAST_FRAMES], data, len);
    ring_len[w % CAST_FRAMES] = (uint8_t)len;
    w++;
    if (!atomic_load(&running)) {
        atomic_store(&running, true);
        if (xTaskCreate(playback, "cast_audio", CAST_STACK, NULL, 5, NULL) != pdPASS) {
            atomic_store(&running, false);
            r = w;
            xSemaphoreGive(lock);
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

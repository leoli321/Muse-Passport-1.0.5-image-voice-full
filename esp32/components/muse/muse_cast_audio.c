/* Phone-cast media audio playback for the Passport speaker.
 *
 * The phone captures its own media playback and streams G.711 u-law, 8 kHz
 * mono, over the BLE phone bridge while it also casts video frames. The board
 * decodes to 16-bit PCM, doubles the rate to the codec's 16 kHz and writes
 * through muse_audio_write, which owns pacing, mute and the shared I2S bus.
 * Playback has no session state: the first bytes start a task, and about
 * 300 ms without new bytes let it stop on its own. */
#include "muse_cast_audio.h"
#include "muse_audio.h"
#include "muse_speech.h"
#include "muse_state.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/semphr.h"
#include <stdatomic.h>

#define CAST_RING 4096      /* 0.5 s of 8 kHz u-law */
#define CAST_CHUNK 160      /* 20 ms of u-law -> 320 samples at 16 kHz */
#define CAST_STACK 3072
#define CAST_IDLE_TICKS 15  /* x 20 ms */

static const char *TAG = "cast_audio";

static SemaphoreHandle_t lock;
static uint8_t ring[CAST_RING];
static unsigned w, r;       /* absolute byte counters, modulo CAST_RING */
static atomic_bool running;

void muse_cast_audio_init(void) {
    if (!lock) lock = xSemaphoreCreateMutex();
}

static int16_t ulaw_decode(uint8_t u) {
    u = (uint8_t)~u;
    int sign = u & 0x80;
    int exponent = (u >> 4) & 0x07;
    int mantissa = u & 0x0f;
    int sample = (((mantissa << 3) + 0x84) << exponent) - 0x84;
    return (int16_t)(sign ? -sample : sample);
}

static void playback(void *arg) {
    (void)arg;
    uint8_t bytes[CAST_CHUNK];
    int16_t pcm[CAST_CHUNK * 2];
    int16_t prev = 0;
    int idle = 0;
    for (;;) {
        unsigned have;
        xSemaphoreTake(lock, portMAX_DELAY);
        have = w - r;
        if (have) {
            unsigned n = have > CAST_CHUNK ? CAST_CHUNK : have;
            for (unsigned i = 0; i < n; i++) bytes[i] = ring[(r + i) % CAST_RING];
            r += n;
            xSemaphoreGive(lock);
            idle = 0;
            /* Reply speech owns the speaker first; cast audio is dropped, not queued. */
            if (muse_speech_busy()) {
                xSemaphoreTake(lock, portMAX_DELAY);
                r = w;
                xSemaphoreGive(lock);
                continue;
            }
            for (unsigned i = 0; i < n; i++) {
                int16_t sample = ulaw_decode(bytes[i]);
                pcm[2 * i] = (int16_t)(((int)prev + (int)sample) / 2);
                pcm[2 * i + 1] = sample;
                prev = sample;
            }
            if (muse_audio_write(pcm, 2 * n) != ESP_OK) {
                ESP_LOGW(TAG, "speaker unavailable; cast audio stopped");
                xSemaphoreTake(lock, portMAX_DELAY);
                r = w;
                atomic_store(&running, false);
                xSemaphoreGive(lock);
                break;
            }
            muse_state_set_level(muse_audio_level(pcm, 2 * n));
            continue;
        }
        if (++idle >= CAST_IDLE_TICKS) {
            /* Flush the DMA tail with one silence block (~20 ms). */
            static const int16_t silence[MUSE_AUDIO_CHUNK];
            muse_audio_write(silence, MUSE_AUDIO_CHUNK);
            xSemaphoreTake(lock, portMAX_DELAY);
            if (w == r) {
                atomic_store(&running, false);
                xSemaphoreGive(lock);
                break;
            }
            xSemaphoreGive(lock);
            idle = 0;
            continue;
        }
        xSemaphoreGive(lock);
        vTaskDelay(pdMS_TO_TICKS(20));
    }
    muse_state_set_level(0);
    vTaskDelete(NULL);
}

void muse_cast_audio_receive(const uint8_t *data, size_t len) {
    if (!lock || !data || !len) return;
    xSemaphoreTake(lock, portMAX_DELAY);
    for (size_t i = 0; i < len; i++) {
        if (w - r == CAST_RING) r++;    /* overflow: drop the oldest byte */
        ring[w % CAST_RING] = data[i];
        w++;
    }
    bool start = !atomic_load(&running);
    if (start) atomic_store(&running, true);
    xSemaphoreGive(lock);
    if (start && xTaskCreate(playback, "cast_audio", CAST_STACK, NULL, 4, NULL) != pdPASS) {
        ESP_LOGW(TAG, "cast audio task alloc failed");
        xSemaphoreTake(lock, portMAX_DELAY);
        r = w;
        atomic_store(&running, false);
        xSemaphoreGive(lock);
    }
}

void muse_cast_audio_stop(void) {
    if (!lock || !atomic_load(&running)) return;
    xSemaphoreTake(lock, portMAX_DELAY);
    r = w;
    xSemaphoreGive(lock);
}

bool muse_cast_audio_busy(void) { return atomic_load(&running); }

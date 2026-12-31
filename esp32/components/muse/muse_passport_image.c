/* SPDX-License-Identifier: Apache-2.0
 *
 * Reply pictures for the FoloToy AI Passport.
 *
 * There is no PSRAM: a 240x161 RGB565 picture is 77 KB and does not fit next
 * to LVGL, BLE and audio. The JPEG is pulled from the phone one chunk at a
 * time, decoded by the ROM tjpgd and drawn straight to the panel in 16-row
 * strips. Pulling means the phone can never outrun the decoder. Every buffer
 * exists only while a picture is drawn, leaving the heap to reply speech. */
#include "muse_passport_image.h"

#if CONFIG_MUSE_PHONE_BRIDGE && CONFIG_MUSE_BOARD_FOLOTOY_PASSPORT

#include <inttypes.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "esp_heap_caps.h"
#include "esp_lcd_panel_io.h"
#include "esp_lcd_panel_ops.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "rom/tjpgd.h"

#include "bsp_display.h"
#include "muse_board.h"
#include "muse_input.h"
#include "muse_link.h"
#include "muse_menu.h"
#include "muse_speech.h"
#include "muse_state.h"
#include "muse_ui.h"

static const char *TAG = "passport_image";

#define AREA_X          MUSE_UI_PASSPORT_IMAGE_X
#define AREA_Y          MUSE_UI_PASSPORT_IMAGE_Y
#define AREA_W          MUSE_UI_PASSPORT_IMAGE_W
#define AREA_H          MUSE_UI_PASSPORT_IMAGE_H
#define IMG_STACK       4096
#define IMG_POOL        3100            /* work area the ROM decoder needs */
#define IMG_BAND_ROWS   16              /* one row of 16x16 MCUs */
#define IMG_CHUNK       1536            /* fits the phone's 1800-byte response frame */
#define IMG_TRIES       3
#define MOTION_MAX      6144   /* compressed bytes, never a full RGB framebuffer */
#define MOTION_MIN_US   125000 /* cap at 8 fps, transport time counts toward this */
#define FIRST_CHUNK_US  (45LL * 1000000)   /* the phone is still downloading */
#define NEXT_CHUNK_US   (10LL * 1000000)
#define NOP_CMD         0x00

typedef struct {
    uint64_t seq;
    unsigned frame;
    uint32_t gen;               /* hide generation this picture belongs to */
    uint32_t offset;            /* JPEG bytes received so far */
    uint16_t have, used;        /* bytes in chunk, and how many were decoded */
    bool last;                  /* chunk is the end of the JPEG */
    bool entered;               /* the reply area is ours */
    int x0, y0, w, h;
    uint8_t *jpeg;              /* optional staging area for motion frames */
    uint8_t chunk[IMG_CHUNK];
    uint8_t pool[IMG_POOL] __attribute__((aligned(4)));
    uint16_t band[IMG_BAND_ROWS * AREA_W];   /* RGB565, high byte first */
} draw_t;

static portMUX_TYPE s_lock = portMUX_INITIALIZER_UNLOCKED;
static TaskHandle_t s_task;
/* Guarded by s_lock. */
static struct {
    uint64_t pending;           /* row to show, 0 none */
    uint32_t gen;
    uint32_t nonce;             /* the chunk request being waited for */
    uint8_t *out;               /* where it goes; NULL once abandoned */
    size_t len;
    int status;
    bool done;
} s_img;

static uint32_t current_gen(void)
{
    portENTER_CRITICAL(&s_lock);
    uint32_t gen = s_img.gen;
    portEXIT_CRITICAL(&s_lock);
    return gen;
}

static void on_chunk(void *ctx, int status, const uint8_t *data, size_t len, bool end)
{
    portENTER_CRITICAL(&s_lock);
    if ((uint32_t)(uintptr_t)ctx == s_img.nonce && s_img.out && !s_img.done) {
        if (status) s_img.status = status;
        if (len > IMG_CHUNK - s_img.len) {
            s_img.status = -1;
            end = true;
        } else if (len) {
            memcpy(s_img.out + s_img.len, data, len);
            s_img.len += len;
        }
        s_img.done = end || status < 0;
    }
    portEXIT_CRITICAL(&s_lock);
}

static bool next_chunk(draw_t *d)
{
    char path[104];
    snprintf(path, sizeof(path), "/passport/image?id=%" PRIu64 "&off=%" PRIu32 "&n=%d", d->seq, d->offset, IMG_CHUNK);
    if (d->frame) {
        size_t used = strlen(path);
        snprintf(path + used, sizeof(path) - used, "&f=%u", d->frame);
    }
    portENTER_CRITICAL(&s_lock);
    uint32_t nonce = ++s_img.nonce;
    s_img.out = d->chunk;
    s_img.len = 0;
    s_img.status = 0;
    s_img.done = false;
    portEXIT_CRITICAL(&s_lock);

    int64_t deadline = esp_timer_get_time() + (d->jpeg ? 2500000LL : (d->offset ? NEXT_CHUNK_US : FIRST_CHUNK_US));
    int64_t stream = muse_link_req_open("GET", path, NULL, true, on_chunk, (void *)(uintptr_t)nonce);
    bool done = false;
    while (stream && !done && current_gen() == d->gen && esp_timer_get_time() < deadline) {
        muse_state_poke();
        vTaskDelay(pdMS_TO_TICKS(10));
        portENTER_CRITICAL(&s_lock);
        done = s_img.done;
        portEXIT_CRITICAL(&s_lock);
    }
    portENTER_CRITICAL(&s_lock);
    s_img.out = NULL;           /* a late answer must not touch the buffer */
    int status = s_img.status;
    size_t len = s_img.len;
    portEXIT_CRITICAL(&s_lock);
    if (stream && !done) muse_link_req_cancel(stream);
    if (!done || status != 200) {
        ESP_LOGW(TAG, "chunk at %" PRIu32 " failed: sent=%d done=%d status=%d",
                 d->offset, stream != 0, (int)done, status);
        return false;
    }
    d->offset += len;
    d->have = len;
    d->used = 0;
    d->last = len < IMG_CHUNK;
    return true;
}

static UINT jpeg_in(JDEC *jd, BYTE *buf, UINT len)
{
    draw_t *d = jd->device;
    if (d->jpeg) {
        UINT n = d->offset - d->used;
        if (n > len) n = len;
        if (buf) memcpy(buf, d->jpeg + d->used, n);
        d->used += n;
        return n;
    }
    UINT got = 0;
    while (got < len) {
        if (d->used == d->have && (d->last || !next_chunk(d))) break;
        UINT n = d->have - d->used;
        if (n > len - got) n = len - got;
        if (buf) memcpy(buf + got, d->chunk + d->used, n);
        d->used += n;
        got += n;
    }
    return got;
}

static bool draw_band(draw_t *d, int y, int rows)
{
    if (!muse_board->display_lock(1000)) {
        ESP_LOGW(TAG, "display lock timeout");
        return false;
    }
    esp_err_t err = esp_lcd_panel_draw_bitmap(bsp_display_panel(), d->x0, d->y0 + y,
                                              d->x0 + d->w, d->y0 + y + rows, d->band);
    /* The strip goes out by DMA in the background. A command waits for it, so
     * the buffer is free to be filled with the next strip (or released). */
    esp_err_t idle = esp_lcd_panel_io_tx_param(bsp_display_io(), NOP_CMD, NULL, 0);
    muse_board->display_unlock();
    return err == ESP_OK && idle == ESP_OK;
}

static UINT jpeg_out(JDEC *jd, void *bitmap, JRECT *rect)
{
    draw_t *d = jd->device;
    if (current_gen() != d->gen) return 0;
    int top = rect->top - rect->top % IMG_BAND_ROWS;
    const uint8_t *rgb = bitmap;
    for (int y = rect->top; y <= rect->bottom; y++) {
        uint16_t *px = d->band + (y - top) * d->w + rect->left;
        for (int x = rect->left; x <= rect->right; x++, rgb += 3) {
            uint16_t c = (uint16_t)((rgb[0] & 0xF8) << 8 | (rgb[1] & 0xFC) << 3 | rgb[2] >> 3);
            *px++ = (uint16_t)(c >> 8 | c << 8);
        }
    }
    bool band_done = rect->right + 1 == d->w
                  && ((rect->bottom + 1) % IMG_BAND_ROWS == 0 || rect->bottom + 1 == d->h);
    return !band_done || draw_band(d, top, rect->bottom + 1 - top);
}

/* Hides the reply text and waits until LVGL has painted the area black: its
 * own task does that, since rendering needs a deeper stack than this one. */
static bool enter_ui(draw_t *d)
{
    if (!muse_board->display_lock(1000)) return false;
    uint32_t refreshes = muse_ui_passport_refreshes();
    d->entered = muse_ui_passport_image_enter();
    muse_board->display_unlock();
    for (int i = 0; d->entered && i < 100; i++) {
        if (muse_ui_passport_refreshes() != refreshes) return true;
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    return false;
}

static void leave_ui(void)
{
    if (muse_board->display_lock(-1)) {
        muse_ui_passport_image_leave();
        muse_board->display_unlock();
    }
}

/* Do not touch the panel until the whole JPEG has arrived. The old
 * picture remains visible through slow BLE reads and truncated transfers. */
static bool stage_motion(draw_t *d)
{
    d->jpeg = malloc(MOTION_MAX);
    if (!d->jpeg) return false;
    do {
        uint32_t off = d->offset;
        if (current_gen() != d->gen || !next_chunk(d) || d->offset > MOTION_MAX) return false;
        memcpy(d->jpeg + off, d->chunk, d->have);
        if (d->offset >= 4 && d->jpeg[d->offset - 2] == 0xff && d->jpeg[d->offset - 1] == 0xd9)
            return d->jpeg[0] == 0xff && d->jpeg[1] == 0xd8;
    } while (!d->last && d->offset < MOTION_MAX);
    return false;
}

static bool show(uint64_t seq, uint32_t gen, unsigned frame)
{
    draw_t *d = calloc(1, sizeof(*d));
    if (!d) {
        ESP_LOGW(TAG, "no memory: need=%u largest=%u", (unsigned)sizeof(*d),
                 (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
        return false;
    }
    d->seq = seq;
    d->frame = frame;
    d->gen = gen;
    if ((seq >> 40) == 0x15b && (!stage_motion(d) || current_gen() != gen ||
            muse_speech_busy() || muse_menu_is_open() || muse_ui_dark())) {
        free(d->jpeg);
        free(d);
        return false;
    }
    JDEC jd;
    JRESULT rc = jd_prepare(&jd, jpeg_in, d->pool, sizeof(d->pool), d);
    bool ok = false;
    if (rc != JDR_OK) {
        ESP_LOGW(TAG, "not a readable JPEG (rc %d)", (int)rc);
    } else if (jd.width < 8 || jd.height < 8 || jd.width > AREA_W || jd.height > AREA_H) {
        ESP_LOGW(TAG, "picture is %ux%u, limit %dx%d", (unsigned)jd.width, (unsigned)jd.height, AREA_W, AREA_H);
    } else {
        d->w = jd.width;
        d->h = jd.height;
        d->x0 = AREA_X + (AREA_W - d->w) / 2;
        d->y0 = AREA_Y + (AREA_H - d->h) / 2;
        if (!frame && !enter_ui(d)) {
            ESP_LOGW(TAG, "reply area unavailable");
        } else {
            rc = jd_decomp(&jd, jpeg_out, 0);
            ok = rc == JDR_OK && current_gen() == gen;
            if (!ok) ESP_LOGW(TAG, "drawing stopped (rc %d)", (int)rc);
        }
    }
    if (d->entered && !ok) leave_ui();
    ESP_LOGI(TAG, "reply image %s: %dx%d, %" PRIu32 " bytes, stack_free=%u", ok ? "shown" : "not shown",
             d->w, d->h, d->offset, (unsigned)uxTaskGetStackHighWaterMark(NULL));
    free(d->jpeg);
    free(d);
    return ok;
}

/* The picture waits for the spoken reply: together they don't fit in memory.
 * Speech gives up by itself when it stalls, so this always ends. */
static bool wait_for_turn(uint32_t gen)
{
    while (current_gen() == gen) {
        if (muse_state_asleep()) muse_input_wake_for_reply();
        muse_state_poke();
        if (!muse_speech_busy() && !muse_menu_is_open() && !muse_ui_dark()) return true;
        vTaskDelay(pdMS_TO_TICKS(50));
    }
    return false;
}

static void image_task(void *arg)
{
    (void)arg;
    bool showing = false;
    uint32_t shown_gen = 0;
    for (;;) {
        ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
        portENTER_CRITICAL(&s_lock);
        uint64_t seq = s_img.pending;
        uint32_t gen = s_img.gen;
        s_img.pending = 0;
        portEXIT_CRITICAL(&s_lock);
        if (showing && (seq || shown_gen != gen)) {
            showing = false;
            leave_ui();
        }
        for (int i = 0; seq && !showing && i < IMG_TRIES && wait_for_turn(gen); i++) {
            if (i) vTaskDelay(pdMS_TO_TICKS(1000));
            showing = show(seq, gen, 0);
            shown_gen = gen;
        }
        /* A 0x15b row is negotiated only on motion-capable idle polls.
         * 255 means a live stream, ended by cancellation or a new turn. */
        const bool motion = (seq >> 40) == 0x15b;
        unsigned frames = (motion || (seq >> 40) == 0x15a) ? (unsigned)((seq >> 32) & 255) : 0;
        const bool live = motion && frames == 255;
        int64_t next = esp_timer_get_time() + (motion ? MOTION_MIN_US : 500000);
        for (unsigned f = 1; showing && (live || (frames <= 12 && f < frames)); ++f) {
            while (current_gen() == gen && esp_timer_get_time() < next)
                vTaskDelay(pdMS_TO_TICKS(10));
            next = esp_timer_get_time() + (motion ? MOTION_MIN_US : 500000);
            portENTER_CRITICAL(&s_lock);
            bool changed = s_img.pending != 0 || s_img.gen != gen;
            portEXIT_CRITICAL(&s_lock);
            if (changed || muse_speech_busy() || muse_menu_is_open() || muse_ui_dark()) break;
            muse_state_poke();
            if (!show(seq, gen, f)) {
                ESP_LOGI(TAG, "cast ended before frame %u", f);
                break;
            }
        }
    }
}

void muse_passport_image_start(void)
{
    if (!s_task && xTaskCreate(image_task, "passport_img", IMG_STACK, NULL, 2, &s_task) != pdPASS) {
        s_task = NULL;
        ESP_LOGE(TAG, "image task allocation failed");
    }
}

void muse_passport_image_show(uint64_t seq)
{
    if (!s_task || !seq) return;
    portENTER_CRITICAL(&s_lock);
    s_img.pending = seq;
    portEXIT_CRITICAL(&s_lock);
    ESP_LOGI(TAG, "reply image queued: row %" PRIu64, seq);
    xTaskNotifyGive(s_task);
}

void muse_passport_image_hide(void)
{
    portENTER_CRITICAL(&s_lock);
    s_img.pending = 0;
    s_img.gen++;
    portEXIT_CRITICAL(&s_lock);
    if (s_task) xTaskNotifyGive(s_task);
}

#endif /* CONFIG_MUSE_PHONE_BRIDGE && CONFIG_MUSE_BOARD_FOLOTOY_PASSPORT */

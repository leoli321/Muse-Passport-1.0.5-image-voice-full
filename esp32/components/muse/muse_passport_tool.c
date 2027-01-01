/* SPDX-License-Identifier: Apache-2.0
 *
 * Board-menu tools for the phone bridge. A selection becomes a small GET to
 * /passport/tool, then a short silent voice turn lets the phone reply through
 * the ordinary speech/image path. */
#include "muse_passport_tool.h"

#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "sdkconfig.h"

#if CONFIG_MUSE_PHONE_BRIDGE

#include "muse_link.h"
#include "muse_speech.h"
#include "muse_state.h"
#include "muse_voice.h"

static const char *TAG = "passport_tool";
static portMUX_TYPE s_lock = portMUX_INITIALIZER_UNLOCKED;
static volatile int s_status;
static volatile bool s_done;

static void on_response(void *ctx, int status, const uint8_t *data, size_t len, bool end)
{
    (void)ctx;
    (void)data;
    (void)len;
    portENTER_CRITICAL(&s_lock);
    if (status) s_status = status;
    if (status < 0 || end) s_done = true;
    portEXIT_CRITICAL(&s_lock);
}

static void tool_task(void *arg)
{
    char *id = (char *)arg;
    if (!id) vTaskDelete(NULL);
    if (!muse_link_req_ready()) {
        muse_state_set_caption("请先连接手机");
        free(id);
        vTaskDelete(NULL);
        return;
    }

    char path[96];
    char encoded[48];
    size_t j = 0;
    for (size_t i = 0; id[i] && j + 4 < sizeof(encoded); i++) {
        if (id[i] == ':') {
            memcpy(encoded + j, "%3A", 3);
            j += 3;
        } else {
            encoded[j++] = id[i];
        }
    }
    encoded[j] = '\0';
    snprintf(path, sizeof(path), "/passport/tool?id=%s", encoded);

    portENTER_CRITICAL(&s_lock);
    s_status = 0;
    s_done = false;
    portEXIT_CRITICAL(&s_lock);

    int64_t stream = muse_link_req_open("GET", path, NULL, true, on_response, NULL);
    int64_t deadline = esp_timer_get_time() + 4000000;
    bool done = false;
    while (stream && !done && esp_timer_get_time() < deadline) {
        muse_state_poke();
        vTaskDelay(pdMS_TO_TICKS(10));
        portENTER_CRITICAL(&s_lock);
        done = s_done;
        portEXIT_CRITICAL(&s_lock);
    }
    portENTER_CRITICAL(&s_lock);
    int status = s_status;
    portEXIT_CRITICAL(&s_lock);
    if (stream && !done) muse_link_req_cancel(stream);

    if (done && status == 200) {
        ESP_LOGI(TAG, "tool armed: %s", id);
        if (muse_speech_busy()) {
            muse_speech_stop();
            vTaskDelay(pdMS_TO_TICKS(400));
        }
        if (strncmp(id, "tv:", 3) == 0) {
            /* TV rows cast from the phone player while the board stays idle;
             * a silent voice turn here would cancel the first cast frames. */
        } else if (!muse_voice_request_auto_turn()) {
            muse_state_set_caption("语音通道忙，请稍后再试");
        }
    } else {
        ESP_LOGW(TAG, "tool request failed: %s status=%d done=%d", id, status, done);
        muse_state_set_caption("手机端未响应，请更新伴侣 App");
    }
    free(id);
    vTaskDelete(NULL);
}

void muse_passport_tool_run(const char *id)
{
    if (!id || !id[0]) return;
    char *copy = strdup(id);
    if (!copy) return;
    if (xTaskCreate(tool_task, "passport_tool", 4096, copy, 4, NULL) != pdPASS) free(copy);
}

#else

void muse_passport_tool_run(const char *id)
{
    (void)id;
}

#endif

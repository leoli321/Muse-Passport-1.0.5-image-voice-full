#pragma once
#include "sdkconfig.h"

/* Ask the phone companion to arm a XiaoZhi tool, then start a short silent
 * turn so the normal board reply path plays it without any phone tap. */
void muse_passport_tool_run(const char *id);

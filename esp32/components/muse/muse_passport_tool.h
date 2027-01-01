#pragma once
#include "sdkconfig.h"

/* Ask the phone companion to arm a XiaoZhi tool. Radio and study tools then
 * start a short silent turn so the normal reply path plays them; TV tools
 * (tv:<channel>) keep the board idle because the phone casts live frames. */
void muse_passport_tool_run(const char *id);

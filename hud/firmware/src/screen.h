// SPDX-License-Identifier: MIT
// SPDX-FileCopyrightText: 2026 Dakuaisu
#pragma once

#include "open_hud.h"

// Everything that can be seen, taken from the decoder's state each time, so that nothing old can stay on the screen.
struct Scene {
  ohud_view_t view;
  ohud_nav_t nav;
  char road[OHUD_TEXT_MAX + 1];
  bool help, has_clock;
  uint8_t hour, minute;
};

void screen_begin();
void screen_draw(const Scene &scene);

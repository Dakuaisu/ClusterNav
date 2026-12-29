// SPDX-License-Identifier: MIT
// SPDX-FileCopyrightText: 2026 Dakuaisu
#pragma once

#include <LovyanGFX.hpp>
#include <stdint.h>

// Draws the arrow for a number of the registry in SPEC.md around a point. False for a number without a drawing: then
// nothing is drawn, and never a straight arrow in its place.
bool draw_arrow(lgfx::LovyanGFX &gfx, uint8_t icon, uint8_t exit_number, uint8_t exit_direction, int x, int y, int size);
// Words for the numbers that are shown as text, or nullptr.
const char *icon_words(uint8_t icon);

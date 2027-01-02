// SPDX-License-Identifier: MIT
// SPDX-FileCopyrightText: 2026 Dakuaisu
// The round 1.28 inch GC9A01 screen, 240 by 240.
#define LGFX_USE_V1
#include <Arduino.h>
#include <LovyanGFX.hpp>

#include "arrows.h"
#include "pins.h"
#include "screen.h"

namespace {

constexpr int SIZE = 240, MIDDLE = SIZE / 2;
constexpr uint32_t WHITE = 0xFFFFFFu, GREY = 0xA0A0A0u, YELLOW = 0xFFD000u, RED = 0xFF2020u;

class Display : public lgfx::LGFX_Device {
  lgfx::Panel_GC9A01 panel;
  lgfx::Bus_SPI bus;

 public:
  Display() {
    auto wires = bus.config();
    wires.spi_host = SPI2_HOST;
    wires.freq_write = 40000000;
    wires.pin_sclk = PIN_SCK;
    wires.pin_mosi = PIN_MOSI;
    wires.pin_miso = -1;
    wires.pin_dc = PIN_DC;
    bus.config(wires);
    panel.setBus(&bus);
    auto glass = panel.config();
    glass.pin_cs = PIN_CS;
    glass.pin_rst = PIN_RST;
    glass.pin_busy = -1;
    glass.panel_width = glass.memory_width = SIZE;
    glass.panel_height = glass.memory_height = SIZE;
    glass.invert = true;
    glass.readable = false;
    panel.config(glass);
    setPanel(&panel);
  }
};

Display display;
// Drawn here first, so that the screen never shows half a picture.
LGFX_Sprite canvas(&display);

void words(const char *text, int y, uint32_t colour, const lgfx::GFXfont *font) {
  canvas.setFont(font);
  canvas.setTextDatum(lgfx::middle_center);
  canvas.setTextColor(colour);
  canvas.drawString(text, MIDDLE, y);
}

// Cut, never rounded up: a turn must not look further away than it is.
void distance(uint32_t metres, char *out, size_t size) {
  if (metres == OHUD_UNKNOWN_24) {
    snprintf(out, size, "--");
  } else if (metres < 1000) {
    snprintf(out, size, "%u m", static_cast<unsigned>(metres / 10 * 10));
  } else if (metres < 100000) {
    snprintf(out, size, "%u.%u km", static_cast<unsigned>(metres / 1000), static_cast<unsigned>(metres % 1000 / 100));
  } else {
    snprintf(out, size, "%u km", static_cast<unsigned>(metres / 1000));
  }
}

void turn_ahead(const Scene &scene) {
  const ohud_nav_t &nav = scene.nav;
  char text[24], left[12], arrival[8] = "--";
  if (const char *spoken = icon_words(nav.icon)) {
    words(spoken, 56, WHITE, &lgfx::fonts::FreeSansBold12pt7b);
  } else {
    draw_arrow(canvas, nav.icon, nav.exit_number, nav.exit_direction, MIDDLE, 70, 84);
  }
  distance(nav.step_m, text, sizeof text);
  words(text, 138, WHITE, &lgfx::fonts::FreeSansBold24pt7b);

  // The built-in letters are ASCII only.
  char road[sizeof scene.road];
  size_t length = 0;
  for (const char *c = scene.road; *c && length < 22; c++) {
    if ((*c & 0xC0) == 0x80) continue;
    road[length++] = *c >= 0x20 && *c <= 0x7E ? *c : '?';
  }
  road[length] = '\0';
  canvas.setFont(&lgfx::fonts::FreeSans9pt7b);
  while (length && canvas.textWidth(road) > 196) road[--length] = '\0';
  words(road, 172, GREY, &lgfx::fonts::FreeSans9pt7b);

  distance(nav.remaining_m, left, sizeof left);
  if (nav.eta_min != OHUD_UNKNOWN_16) snprintf(arrival, sizeof arrival, "%02u:%02u", nav.eta_min / 60u, nav.eta_min % 60u);
  snprintf(text, sizeof text, "%s  %s", left, arrival);
  words(canvas.textWidth(text) <= 160 ? text : arrival, 195, WHITE, &lgfx::fonts::FreeSans9pt7b);
}

void marks(const Scene &scene) {
  if (scene.nav.flags & OHUD_FLAG_BEND) {
    const bool left = scene.nav.flags & OHUD_FLAG_BEND_LEFT;
    const char *mark = scene.nav.flags & OHUD_FLAG_HAIRPIN ? (left ? "LL" : "RR") : (left ? "L" : "R");
    const int x = left ? 34 : SIZE - 34;
    canvas.fillTriangle(x, 72, x - 24, 112, x + 24, 112, YELLOW);
    canvas.setFont(&lgfx::fonts::FreeSansBold9pt7b);
    canvas.setTextDatum(lgfx::middle_center);
    canvas.setTextColor(0x000000u);
    canvas.drawString(mark, x, 101);
  }
}

}  // namespace

void screen_begin() {
  display.init();
  display.setRotation(0);
  // 16 bits for each point would take a third of the chip's memory.
  canvas.setColorDepth(8);
  canvas.createSprite(SIZE, SIZE);
}

void screen_draw(const Scene &scene) {
  canvas.fillScreen(0x000000u);
  switch (scene.view) {
    case OHUD_VIEW_WAITING: words("Waiting for phone", MIDDLE, GREY, &lgfx::fonts::FreeSans12pt7b); break;
    case OHUD_VIEW_NO_DATA: words("No data", MIDDLE, GREY, &lgfx::fonts::FreeSansBold18pt7b); break;
    case OHUD_VIEW_IDLE:
      if (scene.has_clock) {
        char clock[8];
        snprintf(clock, sizeof clock, "%02u:%02u", scene.hour, scene.minute);
        words(clock, MIDDLE, WHITE, &lgfx::fonts::FreeSansBold24pt7b);
      }
      break;
    case OHUD_VIEW_GUIDING:
      if (scene.nav.phase == OHUD_PHASE_REROUTING) {
        words("Finding a", MIDDLE - 14, WHITE, &lgfx::fonts::FreeSans12pt7b);
        words("new route", MIDDLE + 14, WHITE, &lgfx::fonts::FreeSans12pt7b);
      } else if (scene.nav.phase == OHUD_PHASE_ARRIVED) {
        draw_arrow(canvas, 21, 0, 0, MIDDLE, 96, 96);
        words("Arrived", 176, WHITE, &lgfx::fonts::FreeSansBold18pt7b);
      } else {
        turn_ahead(scene);
        marks(scene);
      }
      break;
  }
  if (scene.help) {
    canvas.fillRoundRect(MIDDLE - 40, 206, 80, 24, 6, RED);
    words("HELP", 218, WHITE, &lgfx::fonts::FreeSansBold12pt7b);
  }
  canvas.pushSprite(0, 0);
}

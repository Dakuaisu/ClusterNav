// SPDX-License-Identifier: MIT
// SPDX-FileCopyrightText: 2026 Dakuaisu
#include "arrows.h"

#include <math.h>

namespace {

constexpr uint32_t WHITE = 0xFFFFFFu;
constexpr float DEGREES = 3.14159265f / 180.0f;

struct Pen {
  lgfx::LovyanGFX &gfx;
  int x, y, size;

  // Places are in parts of the size: right and down are positive, the rider comes from below.
  int px(float right) const { return x + static_cast<int>(lroundf(right * size / 2)); }
  int py(float down) const { return y + static_cast<int>(lroundf(down * size / 2)); }

  void line(float x0, float y0, float x1, float y1) const { gfx.drawWideLine(px(x0), py(y0), px(x1), py(y1), size / 16.0f, WHITE); }

  // A head whose point is at a place and that looks along an angle: 0 up, 90 right.
  void head(float x0, float y0, float angle) const {
    const float a = angle * DEGREES, length = 0.42f, half = 0.34f;
    const float ux = sinf(a), uy = -cosf(a);
    gfx.fillTriangle(px(x0 + ux * length), py(y0 + uy * length), px(x0 - uy * half), py(y0 + ux * half), px(x0 + uy * half), py(y0 - ux * half), WHITE);
  }

  // Up from below to a bend in the middle, then away at an angle.
  void turn(float angle) const {
    const float a = angle * DEGREES, reach = 0.5f, from = angle < 0 ? 0.25f : -0.25f;
    const float x1 = from + sinf(a) * reach, y1 = 0.05f - cosf(a) * reach;
    line(from, 0.95f, from, 0.05f);
    line(from, 0.05f, x1, y1);
    head(x1, y1, angle);
  }

  void u_turn(bool left) const {
    const float side = left ? -1.0f : 1.0f;
    line(-0.4f * side, 0.95f, -0.4f * side, -0.4f);
    line(-0.4f * side, -0.4f, 0.4f * side, -0.4f);
    line(0.4f * side, -0.4f, 0.4f * side, 0.25f);
    head(0.4f * side, 0.25f, 180);
  }

  // A ring that is entered from below. Its exit is drawn only when its direction is known.
  void roundabout(bool clockwise, uint8_t number, uint8_t direction) const {
    static const float EXITS[] = {-135, -90, -45, 0, 45, 90, 135, 180};
    const int outer = size / 4, inner = outer - size / 12;
    gfx.fillArc(x, y, outer, inner, 0, 360, WHITE);
    line(0, 0.95f, 0, 0.5f);
    if (direction >= 1 && direction <= 7) {
      const float angle = EXITS[direction - 1], a = angle * DEGREES;
      line(sinf(a) * 0.5f, -cosf(a) * 0.5f, sinf(a) * 0.62f, -cosf(a) * 0.62f);
      head(sinf(a) * 0.62f, -cosf(a) * 0.62f, angle);
    } else {
      // Which way round, on the ring itself.
      head(clockwise ? -0.42f : 0.42f, 0.1f, 0);
    }
    if (number) {
      gfx.setTextDatum(lgfx::middle_center);
      gfx.setTextColor(WHITE);
      gfx.setFont(&lgfx::fonts::FreeSansBold18pt7b);
      gfx.drawNumber(number, x, y);
    }
  }

  void destination() const {
    gfx.fillCircle(x, py(-0.25f), size / 4, WHITE);
    gfx.fillTriangle(px(-0.42f), py(-0.05f), px(0.42f), py(-0.05f), x, py(0.8f), WHITE);
    gfx.fillCircle(x, py(-0.25f), size / 10, 0x000000u);
  }
};

}  // namespace

bool draw_arrow(lgfx::LovyanGFX &gfx, uint8_t icon, uint8_t exit_number, uint8_t exit_direction, int x, int y, int size) {
  const Pen pen{gfx, x, y, size};
  switch (icon) {
    case 1:
      pen.line(0, 0.95f, 0, -0.45f);
      pen.head(0, -0.45f, 0);
      return true;
    case 2: pen.turn(-90); return true;
    case 3: pen.turn(90); return true;
    case 4: pen.turn(-45); return true;
    case 5: pen.turn(45); return true;
    case 6: pen.turn(-135); return true;
    case 7: pen.turn(135); return true;
    case 15: pen.u_turn(true); return true;
    case 16: pen.u_turn(false); return true;
    case 17: pen.roundabout(true, exit_number, exit_direction); return true;
    case 18: pen.roundabout(false, exit_number, exit_direction); return true;
    case 21: pen.destination(); return true;
    default: return false;
  }
}

const char *icon_words(uint8_t icon) {
  switch (icon) {
    case 8: return "KEEP LEFT";
    case 9: return "KEEP RIGHT";
    case 10: return "FORK LEFT";
    case 11: return "FORK RIGHT";
    case 12: return "RAMP LEFT";
    case 13: return "RAMP RIGHT";
    case 14: return "MERGE";
    case 19: return "FERRY";
    case 20: return "FERRY TRAIN";
    default: return nullptr;
  }
}

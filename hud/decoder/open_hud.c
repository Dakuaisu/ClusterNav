/* SPDX-License-Identifier: MIT */
/* SPDX-FileCopyrightText: 2026 Dakuaisu */
#include "open_hud.h"

#include <string.h>

static uint32_t u16(const uint8_t *b) { return (uint32_t)b[0] | (uint32_t)b[1] << 8; }
static uint32_t u24(const uint8_t *b) { return u16(b) | (uint32_t)b[2] << 16; }

static void decode_nav(const uint8_t *b, ohud_nav_t *nav) {
  nav->phase = b[2];
  nav->icon = b[3];
  nav->exit_number = b[4] & 0x0F;
  nav->exit_direction = b[4] >> 4;
  if (nav->exit_direction > 8) nav->exit_direction = 0;
  nav->step_m = u24(b + 5);
  nav->remaining_m = u24(b + 8);
  nav->remaining_min = (uint16_t)u16(b + 11);
  nav->eta_min = (uint16_t)u16(b + 13);
  if (nav->eta_min >= 24 * 60) nav->eta_min = OHUD_UNKNOWN_16;
  nav->flags = b[15];
  nav->limit_kmh = b[16];
  nav->text_id = b[17];
}

static bool decode_text(const uint8_t *b, size_t length, ohud_text_t *text) {
  size_t count = length - 4;
  if (count > sizeof text->bytes) count = sizeof text->bytes;
  text->text_id = b[2];
  text->index = b[3] & 0x0F;
  text->count = (uint8_t)((b[3] >> 4) + 1);
  text->length = (uint8_t)count;
  memcpy(text->bytes, b + 4, count);
  return text->text_id != 0 && text->count <= 3 && text->index < text->count;
}

static bool decode_time(const uint8_t *b, ohud_time_t *time) {
  time->major = b[2];
  time->minor = b[3];
  time->hour = b[4];
  time->minute = b[5];
  time->second = b[6];
  time->battery_bars = b[7];
  time->flags = b[8];
  return time->hour < 24 && time->minute < 60 && time->second < 60;
}

ohud_result_t ohud_decode(const uint8_t *bytes, size_t length, ohud_frame_t *out) {
  if (length == 0) return OHUD_BAD;
  memset(out, 0, sizeof *out);
  out->type = bytes[0];
  if (length > 1) out->seq = bytes[1];
  switch (bytes[0]) {
    case OHUD_NAV:
      if (length < 20) return OHUD_BAD;
      decode_nav(bytes, &out->as.nav);
      return OHUD_OK;
    case OHUD_TEXT:
      return length >= 5 && decode_text(bytes, length, &out->as.text) ? OHUD_OK : OHUD_BAD;
    case OHUD_TIME:
      return length >= 9 && decode_time(bytes, &out->as.time) ? OHUD_OK : OHUD_BAD;
    case OHUD_CLEAR:
      return length >= 2 ? OHUD_OK : OHUD_BAD;
    default:
      return OHUD_IGNORED;
  }
}

size_t ohud_encode_hello(uint8_t out[8], uint8_t caps, uint8_t buttons, uint8_t fw_major, uint8_t fw_minor, uint8_t fw_patch) {
  out[0] = OHUD_HELLO;
  out[1] = OHUD_PROTO_MAJOR;
  out[2] = OHUD_PROTO_MINOR;
  out[3] = caps;
  out[4] = buttons;
  out[5] = fw_major;
  out[6] = fw_minor;
  out[7] = fw_patch;
  return 8;
}

size_t ohud_encode_button(uint8_t out[3], uint8_t button, uint8_t press) {
  out[0] = OHUD_BUTTON;
  out[1] = button;
  out[2] = press;
  return 3;
}

size_t ohud_encode_battery(uint8_t out[3], uint8_t percent, bool charging) {
  out[0] = OHUD_BATTERY;
  out[1] = percent;
  out[2] = charging ? 1 : 0;
  return 3;
}

static void blank(ohud_state_t *s) {
  s->has_nav = false;
  s->road_id = s->road_length = 0;
  s->part_id = s->part_next = s->part_length = 0;
}

void ohud_init(ohud_state_t *s) { memset(s, 0, sizeof *s); }

void ohud_connected(ohud_state_t *s, uint32_t now_ms) {
  ohud_init(s);
  s->connected = true;
  s->heard_ms = now_ms;
}

void ohud_disconnected(ohud_state_t *s) { ohud_init(s); }

/* A character may straddle two fragments, so nothing is decoded before all of them are there. */
static void take_text(ohud_state_t *s, const ohud_text_t *text) {
  if (text->index == 0) {
    s->part_id = text->text_id;
    s->part_count = text->count;
    s->part_next = s->part_length = 0;
  } else if (text->text_id != s->part_id || text->count != s->part_count || text->index != s->part_next) {
    s->part_id = s->part_next = s->part_length = 0;
    return;
  }
  memcpy(s->part + s->part_length, text->bytes, text->length);
  s->part_length = (uint8_t)(s->part_length + text->length);
  s->part_next++;
  if (s->part_next < s->part_count) return;
  memcpy(s->road, s->part, s->part_length);
  s->road_length = s->part_length;
  s->road_id = s->part_id;
  s->part_id = s->part_next = s->part_length = 0;
}

ohud_result_t ohud_feed(ohud_state_t *s, const uint8_t *bytes, size_t length, uint32_t now_ms) {
  ohud_frame_t frame;
  ohud_result_t result = ohud_decode(bytes, length, &frame);
  if (result != OHUD_OK || !s->connected) return result;
  s->heard_ms = now_ms;
  switch (frame.type) {
    case OHUD_NAV:
      s->nav = frame.as.nav;
      s->nav_ms = now_ms;
      s->has_nav = true;
      s->help = frame.as.nav.flags & OHUD_FLAG_HELP;
      break;
    case OHUD_TEXT:
      take_text(s, &frame.as.text);
      break;
    case OHUD_TIME:
      s->hour = frame.as.time.hour;
      s->minute = frame.as.time.minute;
      s->has_time = true;
      s->help = frame.as.time.flags & OHUD_FLAG_HELP;
      break;
    default:
      blank(s);
      break;
  }
  return OHUD_OK;
}

ohud_view_t ohud_view(const ohud_state_t *s, uint32_t now_ms) {
  if (!s->connected) return OHUD_VIEW_WAITING;
  /* Differences, not times: the clock may have wrapped in between. */
  if (now_ms - s->heard_ms >= OHUD_LINK_TTL_MS) return OHUD_VIEW_NO_DATA;
  if (s->has_nav && now_ms - s->nav_ms < OHUD_NAV_TTL_MS && s->nav.phase >= OHUD_PHASE_TURN && s->nav.phase <= OHUD_PHASE_ARRIVED)
    return OHUD_VIEW_GUIDING;
  return OHUD_VIEW_IDLE;
}

const ohud_nav_t *ohud_guidance(const ohud_state_t *s, uint32_t now_ms) {
  return ohud_view(s, now_ms) == OHUD_VIEW_GUIDING ? &s->nav : NULL;
}

size_t ohud_road(const ohud_state_t *s, uint32_t now_ms, char *out, size_t capacity) {
  const ohud_nav_t *nav = ohud_guidance(s, now_ms);
  size_t length = 0;
  if (capacity == 0) return 0;
  if (nav && nav->text_id != 0 && nav->text_id == s->road_id) length = s->road_length;
  if (length > capacity - 1) {
    length = capacity - 1;
    /* Not in the middle of a character. */
    while (length > 0 && (s->road[length] & 0xC0) == 0x80) length--;
  }
  memcpy(out, s->road, length);
  out[length] = '\0';
  return length;
}

static bool is_live(const ohud_state_t *s, uint32_t now_ms) {
  ohud_view_t view = ohud_view(s, now_ms);
  return view == OHUD_VIEW_IDLE || view == OHUD_VIEW_GUIDING;
}

bool ohud_help(const ohud_state_t *s, uint32_t now_ms) { return s->help != 0 && is_live(s, now_ms); }

bool ohud_clock(const ohud_state_t *s, uint32_t now_ms, uint8_t *hour, uint8_t *minute) {
  if (!s->has_time || !is_live(s, now_ms)) return false;
  *hour = s->hour;
  *minute = s->minute;
  return true;
}

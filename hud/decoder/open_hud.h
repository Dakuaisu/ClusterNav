/* SPDX-License-Identifier: MIT */
/* SPDX-FileCopyrightText: 2026 Dakuaisu */
/* Decodes Open HUD version 1 and keeps its rules about what may still be shown. Written from ../SPEC.md. Plain C99, no
 * allocation, no global state, nothing of any board: the caller brings the bytes and a millisecond clock that may wrap. */
#ifndef OPEN_HUD_H
#define OPEN_HUD_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define OHUD_PROTO_MAJOR 1
#define OHUD_PROTO_MINOR 0

#define OHUD_SERVICE_UUID "4D930001-8017-4328-B0A3-AC32B1A2E7DE"
#define OHUD_FRAME_UUID "4D930002-8017-4328-B0A3-AC32B1A2E7DE"
#define OHUD_EVENTS_UUID "4D930003-8017-4328-B0A3-AC32B1A2E7DE"

#define OHUD_MAX_FRAME 20
#define OHUD_TEXT_MAX 48
#define OHUD_NAV_TTL_MS 5000u
#define OHUD_LINK_TTL_MS 6000u
#define OHUD_UNKNOWN_24 0xFFFFFFu
#define OHUD_UNKNOWN_16 0xFFFFu

#define OHUD_NAV 0x01
#define OHUD_TEXT 0x02
#define OHUD_TIME 0x03
#define OHUD_CLEAR 0x04
#define OHUD_HELLO 0x81
#define OHUD_BUTTON 0x82
#define OHUD_BATTERY 0x83

#define OHUD_PHASE_TURN 1
#define OHUD_PHASE_REROUTING 2
#define OHUD_PHASE_ARRIVED 3

#define OHUD_FLAG_BEND 0x01
#define OHUD_FLAG_BEND_LEFT 0x02
#define OHUD_FLAG_HAIRPIN 0x04
#define OHUD_FLAG_HELP 0x08
#define OHUD_FLAG_CAMERA 0x10

#define OHUD_CAN_TEXT 0x01
#define OHUD_CAN_BUTTONS 0x02
#define OHUD_CAN_BATTERY 0x04
#define OHUD_PRESS_SHORT 1
#define OHUD_PRESS_LONG 2

typedef enum { OHUD_OK, OHUD_IGNORED, OHUD_BAD } ohud_result_t;

typedef struct {
  uint8_t phase, icon, exit_number, exit_direction;
  uint32_t step_m, remaining_m;
  uint16_t remaining_min, eta_min;
  uint8_t flags, limit_kmh, text_id;
} ohud_nav_t;

typedef struct {
  uint8_t text_id, index, count, length;
  uint8_t bytes[OHUD_MAX_FRAME - 4];
} ohud_text_t;

typedef struct {
  uint8_t major, minor, hour, minute, second, battery_bars, flags;
} ohud_time_t;

typedef struct {
  uint8_t type, seq;
  union {
    ohud_nav_t nav;
    ohud_text_t text;
    ohud_time_t time;
  } as;
} ohud_frame_t;

typedef enum {
  OHUD_VIEW_WAITING, /* no phone */
  OHUD_VIEW_NO_DATA, /* a phone that has gone quiet */
  OHUD_VIEW_IDLE,    /* a live phone without guidance */
  OHUD_VIEW_GUIDING
} ohud_view_t;

/* Not to be read by the caller. */
typedef struct {
  bool connected, has_nav, has_time;
  uint32_t heard_ms, nav_ms;
  ohud_nav_t nav;
  uint8_t hour, minute, help;
  uint8_t road_id, road_length, road[OHUD_TEXT_MAX];
  uint8_t part_id, part_next, part_count, part_length, part[OHUD_TEXT_MAX];
} ohud_state_t;

ohud_result_t ohud_decode(const uint8_t *bytes, size_t length, ohud_frame_t *out);

size_t ohud_encode_hello(uint8_t out[8], uint8_t caps, uint8_t buttons, uint8_t fw_major, uint8_t fw_minor, uint8_t fw_patch);
size_t ohud_encode_button(uint8_t out[3], uint8_t button, uint8_t press);
size_t ohud_encode_battery(uint8_t out[3], uint8_t percent, bool charging);

void ohud_init(ohud_state_t *s);
void ohud_connected(ohud_state_t *s, uint32_t now_ms);
void ohud_disconnected(ohud_state_t *s);
ohud_result_t ohud_feed(ohud_state_t *s, const uint8_t *bytes, size_t length, uint32_t now_ms);

ohud_view_t ohud_view(const ohud_state_t *s, uint32_t now_ms);
/* NULL unless guiding. */
const ohud_nav_t *ohud_guidance(const ohud_state_t *s, uint32_t now_ms);
/* The road of that guidance as UTF-8, always ended with a zero. 0 when there is none, or not all of it has come. */
size_t ohud_road(const ohud_state_t *s, uint32_t now_ms, char *out, size_t capacity);
bool ohud_help(const ohud_state_t *s, uint32_t now_ms);
bool ohud_clock(const ohud_state_t *s, uint32_t now_ms, uint8_t *hour, uint8_t *minute);

#ifdef __cplusplus
}
#endif

#endif

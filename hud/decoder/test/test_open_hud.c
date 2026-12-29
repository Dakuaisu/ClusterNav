/* SPDX-License-Identifier: MIT */
/* SPDX-FileCopyrightText: 2026 Dakuaisu */
#include "open_hud.h"

#include <stdio.h>
#include <string.h>

typedef struct { uint8_t bytes[32]; size_t length; } frame_t;
typedef struct {
  const char *name;
  uint8_t bytes[32];
  size_t length;
  ohud_result_t result;
  struct { uint8_t type, seq; } head;
  uint32_t nav[11];
  struct { uint8_t text_id, index, count, length; uint8_t bytes[16]; } text;
  uint32_t time[7];
} decode_case_t;
typedef struct { const char *name, *type; uint8_t bytes[8]; size_t length; } event_case_t;

#include "vectors.inc"

#define COUNT(a) (sizeof(a) / sizeof((a)[0]))

static int failures;
static const char *running;

static void expect(bool ok, const char *what, int line) {
  if (ok) return;
  failures++;
  fprintf(stderr, "FAILED %s, line %d: %s\n", running, line, what);
}
#define EXPECT(condition) expect((condition), #condition, __LINE__)

static ohud_state_t live(uint32_t now) {
  ohud_state_t s;
  ohud_init(&s);
  ohud_connected(&s, now);
  return s;
}

static ohud_result_t feed(ohud_state_t *s, const char *name, uint32_t now) {
  size_t i;
  for (i = 0; i < COUNT(decode_cases); i++)
    if (strcmp(decode_cases[i].name, name) == 0) return ohud_feed(s, decode_cases[i].bytes, decode_cases[i].length, now);
  expect(false, name, __LINE__);
  return OHUD_BAD;
}

static bool same_nav(const uint32_t *v, const ohud_nav_t *n) {
  return v[0] == n->phase && v[1] == n->icon && v[2] == n->exit_number && v[3] == n->exit_direction && v[4] == n->step_m
      && v[5] == n->remaining_m && v[6] == n->remaining_min && v[7] == n->eta_min && v[8] == n->flags && v[9] == n->limit_kmh
      && v[10] == n->text_id;
}

static bool same_time(const uint32_t *v, const ohud_time_t *t) {
  return v[0] == t->major && v[1] == t->minor && v[2] == t->hour && v[3] == t->minute && v[4] == t->second
      && v[5] == t->battery_bars && v[6] == t->flags;
}

static void test_vectors_decode(void) {
  size_t i;
  for (i = 0; i < COUNT(decode_cases); i++) {
    const decode_case_t *c = &decode_cases[i];
    ohud_frame_t f;
    ohud_result_t result = ohud_decode(c->bytes, c->length, &f);
    bool same = result == c->result;
    if (same && result == OHUD_OK) {
      same = f.type == c->head.type && f.seq == c->head.seq;
      if (f.type == OHUD_NAV) same = same && same_nav(c->nav, &f.as.nav);
      if (f.type == OHUD_TIME) same = same && same_time(c->time, &f.as.time);
      if (f.type == OHUD_TEXT)
        same = same && f.as.text.text_id == c->text.text_id && f.as.text.index == c->text.index && f.as.text.count == c->text.count
            && f.as.text.length == c->text.length && memcmp(f.as.text.bytes, c->text.bytes, c->text.length) == 0;
    }
    expect(same, c->name, __LINE__);
  }
  EXPECT(COUNT(decode_cases) > 30);
}

static void test_events_encode(void) {
  size_t i;
  for (i = 0; i < COUNT(event_cases); i++) {
    const event_case_t *c = &event_cases[i];
    uint8_t out[8];
    size_t length;
    if (strcmp(c->type, "hello") == 0) {
      length = ohud_encode_hello(out, c->bytes[3], c->bytes[4], c->bytes[5], c->bytes[6], c->bytes[7]);
      /* The one of another version only differs in that. */
      if (c->bytes[1] != OHUD_PROTO_MAJOR) out[1] = c->bytes[1];
    } else if (strcmp(c->type, "button") == 0) {
      length = ohud_encode_button(out, c->bytes[1], c->bytes[2]);
    } else {
      length = ohud_encode_battery(out, c->bytes[1], c->bytes[2] != 0);
    }
    expect(length == c->length && memcmp(out, c->bytes, length) == 0, c->name, __LINE__);
  }
}

static void test_uuids_match_the_vectors(void) {
  EXPECT(strcmp(OHUD_SERVICE_UUID, VECTOR_SERVICE_UUID) == 0);
  EXPECT(strcmp(OHUD_FRAME_UUID, VECTOR_FRAME_UUID) == 0);
  EXPECT(strcmp(OHUD_EVENTS_UUID, VECTOR_EVENTS_UUID) == 0);
}

static void test_text_is_put_together(void) {
  const char *whole = "Church Street towards St. Mark's Road, past caf";
  const uint8_t shorter[] = {OHUD_TEXT, 0, 59, 0, 'N', 'H', ' ', '4', '8'};
  char road[64], small[6];
  ohud_state_t s = live(0);
  size_t i;
  for (i = 0; i < COUNT(long_road); i++) ohud_feed(&s, long_road[i].bytes, long_road[i].length, 0);
  EXPECT(COUNT(long_road) == 4);
  EXPECT(ohud_road(&s, 0, road, sizeof road) == 47 && strcmp(road, whole) == 0);
  EXPECT(ohud_road(&s, 0, small, sizeof small) == 5 && strcmp(small, "Churc") == 0);
  EXPECT(ohud_road(&s, 0, small, 0) == 0);

  /* The same id again with other bytes takes its place. */
  ohud_feed(&s, shorter, sizeof shorter, 1);
  EXPECT(ohud_road(&s, 1, road, sizeof road) == 5 && strcmp(road, "NH 48") == 0);

  /* Without its middle there is no text, and the arrow stays. */
  s = live(0);
  ohud_feed(&s, long_road[0].bytes, long_road[0].length, 0);
  ohud_feed(&s, long_road[2].bytes, long_road[2].length, 0);
  ohud_feed(&s, long_road[3].bytes, long_road[3].length, 0);
  EXPECT(ohud_road(&s, 0, road, sizeof road) == 0 && road[0] == '\0' && ohud_view(&s, 0) == OHUD_VIEW_GUIDING);

  /* A text that no arrow names is not shown. */
  s = live(0);
  ohud_feed(&s, shorter, sizeof shorter, 0);
  feed(&s, "turn-left-no-road", 0);
  EXPECT(ohud_road(&s, 0, road, sizeof road) == 0);
}

static void test_a_text_is_not_cut_inside_a_character(void) {
  const uint8_t cafe[] = {OHUD_TEXT, 0, 5, 0, 'c', 'a', 'f', 0xC3, 0xA9};
  uint8_t nav[20] = {OHUD_NAV, 1, OHUD_PHASE_TURN, 1};
  char road[5];
  ohud_state_t s = live(0);
  nav[17] = 5;
  ohud_feed(&s, cafe, sizeof cafe, 0);
  ohud_feed(&s, nav, sizeof nav, 0);
  EXPECT(ohud_road(&s, 0, road, sizeof road) == 3 && strcmp(road, "caf") == 0);
}

static void test_guidance_goes_after_five_seconds(void) {
  ohud_state_t s = live(1000);
  feed(&s, "turn-left-no-road", 1000);
  feed(&s, "heartbeat", 3000);
  feed(&s, "heartbeat", 5000);
  EXPECT(ohud_view(&s, 5999) == OHUD_VIEW_GUIDING && ohud_guidance(&s, 5999) != NULL && ohud_guidance(&s, 5999)->icon == 2);
  EXPECT(ohud_view(&s, 6000) == OHUD_VIEW_IDLE && ohud_guidance(&s, 6000) == NULL);
}

static void test_no_data_after_six_seconds(void) {
  ohud_state_t s = live(1000);
  uint8_t hour, minute;
  EXPECT(ohud_view(&s, 6999) == OHUD_VIEW_IDLE && ohud_view(&s, 7000) == OHUD_VIEW_NO_DATA);
  feed(&s, "heartbeat", 8000);
  EXPECT(ohud_clock(&s, 8000, &hour, &minute) && hour == 9 && minute == 5);
  /* What can't be read is no sign of life. */
  EXPECT(feed(&s, "unknown-type", 10000) == OHUD_IGNORED && feed(&s, "nav-too-short", 13000) == OHUD_BAD);
  EXPECT(ohud_view(&s, 13999) == OHUD_VIEW_IDLE && ohud_view(&s, 14000) == OHUD_VIEW_NO_DATA);
  EXPECT(!ohud_clock(&s, 14000, &hour, &minute));
}

static void test_clear_and_disconnect_blank_at_once(void) {
  char road[64];
  ohud_state_t s = live(0);
  feed(&s, "turn-right-with-road/1", 0);
  feed(&s, "turn-right-with-road/2", 0);
  EXPECT(ohud_road(&s, 0, road, sizeof road) == 7 && ohud_view(&s, 0) == OHUD_VIEW_GUIDING);
  feed(&s, "clear", 1);
  EXPECT(ohud_view(&s, 1) == OHUD_VIEW_IDLE);
  feed(&s, "turn-right-with-road/2", 2);
  EXPECT(ohud_view(&s, 2) == OHUD_VIEW_GUIDING && ohud_road(&s, 2, road, sizeof road) == 0);
  ohud_disconnected(&s);
  EXPECT(ohud_view(&s, 2) == OHUD_VIEW_WAITING && !ohud_help(&s, 2));
  EXPECT(feed(&s, "turn-left-no-road", 3) == OHUD_OK && ohud_view(&s, 3) == OHUD_VIEW_WAITING);
}

static void test_unknown_things_show_nothing(void) {
  ohud_state_t s = live(0);
  feed(&s, "unknown-phase", 0);
  EXPECT(ohud_view(&s, 0) == OHUD_VIEW_IDLE);
  feed(&s, "icon-without-a-drawing", 0);
  EXPECT(ohud_view(&s, 0) == OHUD_VIEW_GUIDING && ohud_guidance(&s, 0)->icon == 99);
}

static void test_help_follows_the_newest_frame(void) {
  uint8_t time[9] = {OHUD_TIME, 0, 1, 0, 9, 5, 30, 3, OHUD_FLAG_HELP};
  ohud_state_t s = live(0);
  EXPECT(!ohud_help(&s, 0));
  ohud_feed(&s, time, sizeof time, 0);
  EXPECT(ohud_help(&s, 0) && ohud_help(&s, 5999) && !ohud_help(&s, 6000));
  feed(&s, "turn-left-no-road", 100);
  EXPECT(!ohud_help(&s, 100));
}

static void test_the_clock_may_wrap(void) {
  uint32_t start = 0xFFFFFFFFu - 1000u;
  ohud_state_t s = live(start);
  feed(&s, "turn-left-no-road", start);
  EXPECT(ohud_view(&s, start + 4999u) == OHUD_VIEW_GUIDING && ohud_view(&s, start + 5000u) == OHUD_VIEW_IDLE);
  EXPECT(ohud_view(&s, start + 5999u) == OHUD_VIEW_IDLE && ohud_view(&s, start + 6000u) == OHUD_VIEW_NO_DATA);
}

int main(void) {
  static const struct { const char *name; void (*run)(void); } tests[] = {
    {"test_vectors_decode", test_vectors_decode},
    {"test_events_encode", test_events_encode},
    {"test_uuids_match_the_vectors", test_uuids_match_the_vectors},
    {"test_text_is_put_together", test_text_is_put_together},
    {"test_a_text_is_not_cut_inside_a_character", test_a_text_is_not_cut_inside_a_character},
    {"test_guidance_goes_after_five_seconds", test_guidance_goes_after_five_seconds},
    {"test_no_data_after_six_seconds", test_no_data_after_six_seconds},
    {"test_clear_and_disconnect_blank_at_once", test_clear_and_disconnect_blank_at_once},
    {"test_unknown_things_show_nothing", test_unknown_things_show_nothing},
    {"test_help_follows_the_newest_frame", test_help_follows_the_newest_frame},
    {"test_the_clock_may_wrap", test_the_clock_may_wrap},
  };
  size_t i;
  for (i = 0; i < COUNT(tests); i++) {
    running = tests[i].name;
    tests[i].run();
  }
  printf("%u tests, %d failures\n", (unsigned)COUNT(tests), failures);
  return failures ? 1 : 0;
}

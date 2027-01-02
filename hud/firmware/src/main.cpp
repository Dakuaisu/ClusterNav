// SPDX-License-Identifier: MIT
// SPDX-FileCopyrightText: 2026 Dakuaisu
// Reference firmware for an Open HUD. It has been compiled, and never run on a board. Written from ../../SPEC.md.
#include <Arduino.h>
#include <NimBLEDevice.h>

#include "open_hud.h"
#include "pins.h"
#include "screen.h"

namespace {

constexpr char NAME[] = "OpenHUD";
constexpr uint8_t FIRMWARE[3] = {0, 1, 0};
// In steps of 0.625 ms: 20 ms at first, 152.5 ms later.
constexpr uint16_t FAST = 32, SLOW = 244;
constexpr uint32_t FAST_FOR_MS = 30000, DRAW_EVERY_MS = 100, DEBOUNCE_MS = 30, LONG_PRESS_MS = 600;

struct Received {
  uint32_t at_ms;
  uint8_t length;
  uint8_t bytes[OHUD_MAX_FRAME];
};

QueueHandle_t received;
ohud_state_t state;
NimBLECharacteristic *events;
// Written by the Bluetooth task and read by loop().
volatile bool is_connected = false, is_subscribed = false, wants_advertising = true;
volatile uint32_t changed_at = 0;

class ServerEvents : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *server, NimBLEConnInfo &info) override {
    xQueueReset(received);
    // 30 to 45 ms, latency 0, given up after 6 s: within Apple's rules for accessories.
    server->updateConnParams(info.getConnHandle(), 24, 36, 0, 600);
    changed_at = millis();
    is_connected = true;
  }
  void onDisconnect(NimBLEServer *, NimBLEConnInfo &, int) override {
    is_connected = is_subscribed = false;
    changed_at = millis();
    wants_advertising = true;
  }
};

class FrameEvents : public NimBLECharacteristicCallbacks {
  // On the Bluetooth task: only copied here, and read in loop().
  void onWrite(NimBLECharacteristic *characteristic, NimBLEConnInfo &) override {
    const NimBLEAttValue value = characteristic->getValue();
    Received item{};
    item.at_ms = millis();
    item.length = static_cast<uint8_t>(min<size_t>(value.length(), sizeof item.bytes));
    memcpy(item.bytes, value.data(), item.length);
    xQueueSend(received, &item, 0);
  }
};

class EventsEvents : public NimBLECharacteristicCallbacks {
  void onSubscribe(NimBLECharacteristic *characteristic, NimBLEConnInfo &, uint16_t value) override {
    is_subscribed = value != 0;
    // The value stays the greeting for ever, so that it can be read at any time.
    if (is_subscribed) characteristic->notify();
  }
};

void advertise(uint16_t interval) {
  NimBLEAdvertising *advertising = NimBLEDevice::getAdvertising();
  advertising->stop();
  // Flags, the whole service number and the name take 30 of 31 bytes. A phone may never see more than this packet.
  NimBLEAdvertisementData data;
  data.setFlags(BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP);
  data.addServiceUUID(NimBLEUUID(OHUD_SERVICE_UUID));
  data.setName(NAME);
  advertising->setAdvertisementData(data);
  advertising->setMinInterval(interval);
  advertising->setMaxInterval(interval);
  advertising->start();
}

void begin_bluetooth() {
  NimBLEDevice::init(NAME);
  NimBLEServer *server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerEvents());
  server->advertiseOnDisconnect(false);
  NimBLEService *service = server->createService(OHUD_SERVICE_UUID);
  service->createCharacteristic(OHUD_FRAME_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR)->setCallbacks(new FrameEvents());
  events = service->createCharacteristic(OHUD_EVENTS_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  events->setCallbacks(new EventsEvents());
  uint8_t hello[8];
  const uint8_t buttons = PIN_BUTTON >= 0 ? 1 : 0;
  ohud_encode_hello(hello, OHUD_CAN_TEXT | (buttons ? OHUD_CAN_BUTTONS : 0), buttons, FIRMWARE[0], FIRMWARE[1], FIRMWARE[2]);
  events->setValue(hello, sizeof hello);
  server->start();
}

// `was_connected` is what loop() acted on last. A phone can only come back once the old arrow has been forgotten.
void keep_advertising(uint32_t now, bool was_connected) {
  static uint32_t since = 0;
  static uint16_t interval = 0;
  if (is_connected || was_connected) {
    interval = 0;
    return;
  }
  if (wants_advertising) {
    wants_advertising = false;
    since = now;
    interval = FAST;
    advertise(FAST);
  } else if (interval == FAST && now - since >= FAST_FOR_MS) {
    interval = SLOW;
    advertise(SLOW);
  }
}

void send_press(uint8_t press) {
  if (!is_connected || !is_subscribed) return;
  uint8_t event[3];
  // Not setValue: a read has to give the greeting.
  events->notify(event, ohud_encode_button(event, 1, press));
}

// The display times the press, so that the phone gets one event for each.
void read_button(uint32_t now) {
  static bool was_down = false, sent = false, raw = false;
  static uint32_t raw_since = 0, down_since = 0;
  if (PIN_BUTTON < 0) return;
  const bool reading = digitalRead(PIN_BUTTON) == LOW;
  if (reading != raw) {
    raw = reading;
    raw_since = now;
  }
  if (now - raw_since < DEBOUNCE_MS) return;
  if (raw && !was_down) {
    was_down = true;
    sent = false;
    down_since = now;
  } else if (raw && !sent && now - down_since >= LONG_PRESS_MS) {
    sent = true;
    send_press(OHUD_PRESS_LONG);
  } else if (!raw && was_down) {
    was_down = false;
    if (!sent) send_press(OHUD_PRESS_SHORT);
  }
}

void draw(uint32_t now) {
  static Scene shown;
  static bool has_drawn = false;
  // All of it zeroed, the gaps between the fields too: it is compared as bytes.
  Scene scene;
  memset(&scene, 0, sizeof scene);
  scene.view = ohud_view(&state, now);
  if (const ohud_nav_t *nav = ohud_guidance(&state, now)) {
    memcpy(&scene.nav, nav, sizeof scene.nav);
    ohud_road(&state, now, scene.road, sizeof scene.road);
  }
  scene.help = ohud_help(&state, now);
  scene.has_clock = ohud_clock(&state, now, &scene.hour, &scene.minute);
  if (has_drawn && memcmp(&scene, &shown, sizeof scene) == 0) return;
  memcpy(&shown, &scene, sizeof shown);
  has_drawn = true;
  screen_draw(scene);
}

}  // namespace

void setup() {
  Serial.begin(115200);
  if (PIN_BUTTON >= 0) pinMode(PIN_BUTTON, INPUT_PULLUP);
  received = xQueueCreate(8, sizeof(Received));
  ohud_init(&state);
  screen_begin();
  begin_bluetooth();
}

void loop() {
  static bool was_connected = false;
  static uint32_t drawn_at = 0;
  const uint32_t now = millis();
  const bool connected = is_connected;
  if (connected != was_connected) {
    was_connected = connected;
    if (connected) {
      ohud_connected(&state, changed_at);
    } else {
      ohud_disconnected(&state);
    }
  }
  Received item;
  while (connected && xQueueReceive(received, &item, 0) == pdTRUE) ohud_feed(&state, item.bytes, item.length, item.at_ms);
  keep_advertising(now, was_connected);
  read_button(now);
  if (now - drawn_at >= DRAW_EVERY_MS) {
    drawn_at = now;
    draw(millis());
  }
  delay(5);
}

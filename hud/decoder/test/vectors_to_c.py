#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
# SPDX-FileCopyrightText: 2026 Dakuaisu
"""Prints the golden vectors as C arrays: vectors_to_c.py <open-hud-v1.json>"""
import json
import sys

vectors = json.load(open(sys.argv[1], encoding="utf-8"))
RESULTS = {"ok": "OHUD_OK", "ignored": "OHUD_IGNORED", "bad": "OHUD_BAD"}
TYPES = {"nav": "OHUD_NAV", "text": "OHUD_TEXT", "time": "OHUD_TIME", "clear": "OHUD_CLEAR"}
NAV = ["phase", "icon", "exitNumber", "exitDirection", "stepMetres", "remainingMetres", "remainingMinutes", "etaMinutes",
       "flags", "limitKmh", "textId"]
TIME = ["major", "minor", "hour", "minute", "second", "batteryBars", "flags"]


def array(data):
    return "{" + ", ".join(str(byte) for byte in data or b"\0") + "}"


def numbers(fields, names):
    return "{" + ", ".join(str(fields[name]) for name in names) + "}"


print("static const decode_case_t decode_cases[] = {")
for case in vectors["decode"]:
    data, fields = bytes.fromhex(case["hex"]), case.get("fields", {"type": "clear", "seq": 0})
    text = bytes.fromhex(fields.get("bytes", ""))
    print('  {"%s", %s, %d, %s, {%s, %d}, %s, {%d, %d, %d, %d, %s}, %s},' % (
        case["name"], array(data), len(data), RESULTS[case["result"]], TYPES[fields["type"]], fields["seq"],
        numbers(fields, NAV) if fields["type"] == "nav" else "{0}",
        *((fields["textId"], fields["index"], fields["count"], len(text)) if text else (0, 0, 0, 0)), array(text),
        numbers(fields, TIME) if fields["type"] == "time" else "{0}"))
print("};")

events = {event["name"]: bytes.fromhex(event["hex"]) for event in vectors["events"]}
print("static const event_case_t event_cases[] = {")
for event in vectors["events"]:
    fields, data = event["fields"], bytes.fromhex(event["hex"])
    print('  {"%s", "%s", %s, %d},' % (event["name"], fields["type"], array(data), len(data)))
print("};")

frames = {case["name"]: case["frames"] for case in vectors["cases"] if case["frames"]}
print("static const frame_t long_road[] = {")
for text in frames["road-cut-at-a-character"]:
    data = bytes.fromhex(text)
    print("  {%s, %d}," % (array(data), len(data)))
print("};")
for name, uuid in vectors["uuids"].items():
    print('#define VECTOR_%s_UUID "%s"' % (name.upper(), uuid))

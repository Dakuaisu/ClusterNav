// SPDX-License-Identifier: MIT
// SPDX-FileCopyrightText: 2026 Dakuaisu
#pragma once

// The screen's SPI pins on the board.
constexpr int PIN_SCK = 4;
constexpr int PIN_MOSI = 6;
constexpr int PIN_DC = 2;
constexpr int PIN_CS = 7;
constexpr int PIN_RST = 3;
// To ground, with the chip's own pull-up. -1 without a button.
constexpr int PIN_BUTTON = 5;

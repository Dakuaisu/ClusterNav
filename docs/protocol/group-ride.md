# Group ride protocol, version 1

Enough to write a client for another platform. Two numbers exist: the `v` of a message, which is 1, and the version a relay greets with, now `relay 2`.

**Invite.** 16 random bytes, the secret, as unpadded base64url (22 characters) after the `#`: `https://<relay>/join#<secret>`. That page opens `n250ride://group?relay=<relay>#<secret>`, or joins the group itself. Everyone in a group has to use the same relay.

**Keys.** HKDF-SHA256 over the secret with an empty salt:

| Output | `info` | Length |
| --- | --- | --- |
| Room name, as lowercase hex | `clusternav group room v1` | 16 bytes |
| Message key | `clusternav group key v1` | 32 bytes |

For the secret `000102…0f` (`AAECAwQFBgcICQoLDA0ODw`), the room is `df27bf26618d21c341257263449820a9` and the key `dbc820bd9696f86508fe02c87e686f5fdc1722e110a5e6f07eb35655bda7721f`.

**Test vectors.** `relay/test/vectors/group-vectors.json` has links, sealed messages, frames and messages with what a client must make of them. The app's tests and the page's read the same file.

**Connection.** WebSocket to `wss://<relay>/v1/room/<room>`. Send text frames holding base64 of `nonce (12) || ciphertext || tag (16)`, AES-256-GCM with a random nonce and no associated data. It is standard base64 with `=` padding and without line breaks; URL-safe or unpadded text is not opened. Received frames are `<milliseconds the relay held it> <base64>`; only the messages replayed to someone who has just joined have a value above 0. Frames that don't begin with a digit are the relay's own, see **Delivery**; ignore those you don't know.

| Close code | Meaning |
| --- | --- |
| 4001 | The group is full. Final only for a rider the relay has never let in: the own lost connection may still hold the place |
| 4002 | A message was malformed, binary, empty or too long |
| 4003 | The relay gave the place of a connection silent for 30 s to somebody else |
| 1011 | An error on the connection |

The app connects again after every other close, waiting 1, 2, 4, 8, 16 and then 30 s, and from the beginning once the relay has been heard.

**Message.** JSON. Each one carries the rider's current state. A plan or some hazard pins may be left out to fit the size limit; when a plan leaves out pins, the next message carries them instead.

| Field | Meaning |
| --- | --- |
| `v` | `1`. Ignore the whole message if it is anything else |
| `rider` | UUID, new for each group, and kept by a rider who comes back to the same group within 12 hours. The app writes capitals, browsers small letters: compare without regard to case |
| `sent` | Sender's clock, whole ms since 1970, always increasing, above 0 and below 2^62. Never compare it with your own clock. Ignore a message that isn't newer than the last from that rider, or than their goodbye |
| `name` | Up to 24 characters as people count them, and 96 bytes of UTF-8. Control and format characters, except U+200C and U+200D, become spaces; spaces at the ends go. It may be empty |
| `position` | Optional: `at` {`latitude`, `longitude`}, `accuracy` in m, `age` in s when sent, optional `speed` in m/s and `course` in degrees. `accuracy` and `age` are required: without them, with coordinates out of range, `accuracy` outside 0 to 10,000 or `age` outside 0 to 86,400, the whole message is ignored. A `speed` outside 0 to 150, or a `course` below 0 or from 360, is left out by itself |
| `note` | Optional: `id` (UUID), `kind`: `fuel`, `wait`, `goOn`, `pullOver`, `allGood` or `help`; ignore others. Repeated for 45 s after the relay has confirmed it; `help`, and the `allGood` that takes it back, for 10 minutes, going on after any other note in between. One that is never confirmed is given up after 300 s, a call for help never. Show each `id` once, so remember the last ten of a rider, and only if the relay held the frame for less than 60 s, or 600 s for `help` and the `allGood` that answers it |
| `meet` | Optional: `at`, or absent when called off, `by`, `set` in ms. The highest `set` wins, and of two equal ones the first; everyone repeats it. Leave out one with a `set` not above 0 or more than 24 hours ahead of your clock. Give a new one the larger of your clock and the current `set` plus 1 |
| `role` | Optional: `lead` or `sweep`; ignore others. It is in every message; one without it ends the role |
| `plan` | Optional: a route to follow. `places` is the stops in order, then the destination (at most 9), each `a` latitude, `o` longitude, rounded to 5 decimals, and `l` label (up to 24 bytes); `by`; `set` in ms, highest wins. An empty list, more than 9 places or a `set` too far ahead leave out the plan only; a place out of range makes the whole message unreadable. Sent only by the rider offering it, every 10 s and after connecting, until a newer plan arrives. It can't be withdrawn. See **Kept messages** |
| `hazards` | Optional array, newest first, at most four: `id` (UUID), `kind` (`pothole`, `gravel`, `water`, `police` or `roadblock`), `at` {`latitude`, `longitude`} rounded to five decimals, and `age` in seconds when sent. Ignore unknown kinds and malformed items without discarding the rider. |
| `leaving` | `true` in the last message, which has no position. Nothing else in it is read. Remember it, to refuse older messages that arrive late |

**Size.** The relay disconnects anyone sending more than 2,048 base64 characters. When a plan is due, try the plan with all pins, the plan with the newest pin, then the plan alone. If none fits, try all pins without the plan, the newest pin without it, then neither.

**Age.** Work out how old a position or hazard is from the relay's hold time plus its `age`, not from `sent`: phone clocks differ. The app stops showing a rider as live after 25 s. Pins are repeated for up to 30 minutes while among the newest four. A client keeps at most 64, adds them by `id`, keeps the first copy, and never removes one merely because a later message omits it. Pins expire after 30 minutes and remain after their rider leaves; unknown kinds are ignored.

**Rate.** Every 2 s while moving, or 6 s to save energy, and every 10 s otherwise. Moving is a speed above 1 m/s, or an unknown one. Every 2 s also while something in it still has to be confirmed, and at once after connecting, with a new note or a new meeting point. The relay drops more than 5 messages in one second of its clock from one rider.

**Delivery.** A relay that begins with the frame `relay 2`, or a higher number, confirms each message it has passed on with `got <the first 16 characters of its base64>`. A message it dropped isn't confirmed and has to be sent again. The app's first message on a connection goes before it has read the greeting. An older relay says nothing at first and confirms nothing. With one of those the app sends a WebSocket ping right after a message and takes the answer for a confirmation, although Cloudflare answers pings itself, so it only shows that the connection carried both. Neither means that a friend has read it.

**Kept messages.** Somebody who joins gets the last message of each rider who is still connected, if it is less than an hour old. To a relay that has said `relay 2`, a message can be sent as `keep <base64>`: it is passed on without the word, and somebody who joins gets it too, before the rider's last message, until the next one to keep. A `keep` takes the place of that rider's last message as well. Send the messages with a `plan` that way, and one without a plan to displace a kept plan that is no longer offered. An older relay takes this for a malformed message.

**Limits.** 16 connections in a room, each counting whether it sends or not. Frames held for 24 hours or more are refused. Riders are forgotten after an hour without a word. A group ends for each rider 12 hours after they joined. The app ends a connection that sends it a frame of more than 8,192 bytes.

**Browser client.** The page in `relay/public/app/` is a second client. Somebody who only watches sends messages without a position. It never sends `plan`, `role` or `keep`. Browsers can't send pings, so it takes a missing `got` for a dead connection.

**Trust.** Everyone with the link is trusted completely. Messages aren't signed, so somebody in the group could write in another rider's name or call off the meeting point. The relay can't read or make up messages, but it could hold one back, delay it or send it again. Send the link only to people you ride with, and start a new group if it got out.

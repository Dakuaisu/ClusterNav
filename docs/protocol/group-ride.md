# Group ride protocol, version 1

Enough to write a client for another platform.

**Invite.** 16 random bytes, the secret, as unpadded base64url (22 characters) after the `#`: `https://<relay>/join#<secret>`. That page opens `n250ride://group?relay=<relay>#<secret>`. Everyone in a group has to use the same relay.

**Keys.** HKDF-SHA256 over the secret with an empty salt:

| Output | `info` | Length |
| --- | --- | --- |
| Room name, as lowercase hex | `clusternav group room v1` | 16 bytes |
| Message key | `clusternav group key v1` | 32 bytes |

For the secret `000102…0f` (`AAECAwQFBgcICQoLDA0ODw`), the room is `df27bf26618d21c341257263449820a9`.

**Connection.** WebSocket to `wss://<relay>/v1/room/<room>`. Send text frames holding base64 of `nonce (12) || ciphertext || tag (16)`, AES-256-GCM with a random nonce and no associated data. Received frames are `<milliseconds the relay held it> <base64>`; only the messages replayed to someone who has just joined have a value above 0. Frames that don't begin with a digit are the relay's own, see **Delivery**; ignore those you don't know. Close code 4001 means the group is full, 4002 that a message was malformed, 4003 that the relay gave the place of a connection silent for 30 s to somebody else; connect again after it.

**Message.** JSON. Each one is the rider's complete state, so a lost message needs no recovery.

| Field | Meaning |
| --- | --- |
| `v` | `1` |
| `rider` | UUID, new for each group |
| `sent` | Sender's clock, ms since 1970, always increasing. Ignore a message that isn't newer than the last from that rider |
| `name` | Up to 24 characters |
| `position` | Optional: `at` {`latitude`, `longitude`}, `accuracy` in m, `age` in s when sent, optional `speed` in m/s and `course` in degrees |
| `note` | Optional: `id` (UUID), `kind`: `fuel`, `wait`, `goOn`, `pullOver`, `allGood` or `help`; ignore others. Repeated for 45 s; `help`, and the `allGood` that takes it back, for 10 minutes, going on after any other note in between. Show each `id` once, so remember the last ten of a rider |
| `meet` | Optional: `at`, or absent when called off, `by`, `set` in ms. The highest `set` wins; everyone repeats it |
| `role` | Optional: `lead` or `sweep`; ignore others |
| `plan` | Optional: a route to follow. `places` is the stops in order, then the destination (at most 9), each `a` latitude, `o` longitude and `l` label (up to 24 bytes); `by`; `set` in ms, highest wins. Sent only by the rider offering it, every 10 s and after connecting. See **Kept messages** |
| `leaving` | `true` in the last message |

**Size.** The relay disconnects anyone sending more than 2,048 base64 characters. The largest message described here fits.

**Age.** Work out how old a position is from the relay's hold time plus `position.age`, not from `sent`: phone clocks differ. The app stops showing a rider as live after 25 s.

**Rate.** Every 2 s while moving, or 6 s to save energy, and every 10 s otherwise. Every 2 s also while something in it still has to be confirmed. The relay drops more than 5 messages a second from one rider.

**Delivery.** A relay that begins with the frame `relay 2` confirms each message it has passed on with `got <the first 16 characters of its base64>`. A message it dropped isn't confirmed and has to be sent again. An older relay says nothing at first and confirms nothing. With one of those the app sends a WebSocket ping right after a message and takes the answer for a confirmation, although Cloudflare answers pings itself, so it only shows that the connection carried both. Neither means that a friend has read it.

**Kept messages.** Somebody who joins gets the last message of each rider. To a relay that has said `relay 2`, a message can be sent as `keep <base64>`: it is passed on without the word, and somebody who joins gets it too, before the rider's last message, until the next one to keep. Send the messages with a `plan` that way. An older relay takes this for a malformed message.

**Trust.** Everyone with the link is trusted completely. Messages aren't signed, so somebody in the group could write in another rider's name or call off the meeting point. The relay can't read or make up messages, but it could hold one back, delay it or send it again. Send the link only to people you ride with, and start a new group if it got out.

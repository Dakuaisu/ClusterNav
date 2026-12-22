# Group ride relay

Passes encrypted messages between the phones of one group. It runs on your own Cloudflare account, stores nothing on disk, and can't read positions, names or messages. Cloudflare still sees each phone's IP address and when it is connected.

## Set it up once

You need [Node.js](https://nodejs.org) and a free Cloudflare account.

```sh
cd relay
npm install
npx wrangler login     # opens the browser
npm run deploy         # prints https://clusternav-relay.<you>.workers.dev
```

Put the printed host, without `https://`, in `Config/Local.xcconfig`:

```text
N250_GROUP_RELAY_HOST = clusternav-relay.<you>.workers.dev
```

Run `xcodegen generate` and install the app again, on friends' phones too: everyone needs a build with the same relay.

## Limits

- 16 riders per group, 5 messages per second per rider, 2 KB per message.
- Each phone sends about one message every 2 seconds while moving. The Workers Free plan allows 100,000 Durable Object requests a day and counts 20 incoming messages as one, so eight friends riding for five hours use under 4,000. Past a free limit, requests fail rather than being charged.
- Anyone who learns the relay's address could use up its free allowance. They can't join or read a group without its link.

`npm test` runs the relay locally and checks it. The message format is in [docs/protocol/group-ride.md](../docs/protocol/group-ride.md).

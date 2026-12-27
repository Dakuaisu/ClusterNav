# Group ride relay

Passes encrypted messages between the phones of one group. It stores nothing on disk, and can't read positions, names or messages. It runs on Cloudflare, which still sees each phone's IP address and when it is connected.

ClusterNav has the project's relay built in, so group rides need no setup. Run your own if you publish a changed version of the app, or want the traffic on your own account.

## Run your own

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

Run `xcodegen generate` and install the app again, on friends' phones too: everyone in a group needs a build with the same relay.

## Limits

- 16 riders per group, 5 messages per second per rider, 2 KB per message. In a full group, the connection that has been silent for longest makes room for whoever comes next, if that is more than 30 seconds.
- Each phone sends about one message every 2 seconds while moving. The Workers Free plan allows 100,000 Durable Object requests a day and counts 20 incoming messages as one, so eight friends riding for five hours use under 4,000. That is about 25 such groups a day for everyone on one relay. Past a free limit, requests fail rather than being charged.
- The address is in the app, so anyone could use up the free allowance. They can't join or read a group without its link.

`npm test` runs the relay locally and checks it. The message format is in [docs/protocol/group-ride.md](../docs/protocol/group-ride.md).

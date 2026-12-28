import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

process.env.WRANGLER_SEND_METRICS ??= "false";
const { createTestHarness } = createRequire(import.meta.url)("wrangler");

// The relay as it is deployed, on a port of its own. Another checkout can test at the same time.
export async function startRelay() {
  const harness = createTestHarness({
    root: fileURLToPath(new URL("../../", import.meta.url)),
    workers: [{ configPath: "./wrangler.jsonc" }],
  });
  const { url } = await harness.listen();
  return { origin: url.origin, host: url.host, port: Number(url.port), close: () => harness.close() };
}

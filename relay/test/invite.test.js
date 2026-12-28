import assert from "node:assert/strict";
import { test } from "node:test";
import { appLink, parseFragment } from "../public/app/invite.js";

test("the page finds the secret at the start of the fragment, whatever follows", () => {
  const secret = "AAECAwQFBgcICQoLDA0O_-";
  for (const end of ["", ".", ")", "%20", "?x=1"]) assert.equal(parseFragment(`#${secret}${end}`), secret, end);
  assert.equal(appLink("relay.example", secret), `n250ride://group?relay=relay.example#${secret}`);
  for (const hash of ["", "#", `#${secret.slice(2)}`, `#${secret}A`, "#\"><script>alert(1)</script>"]) {
    assert.equal(parseFragment(hash), null, hash);
  }
});

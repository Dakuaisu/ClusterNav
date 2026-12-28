import { appLink, parseFragment } from "./invite.js";

const secret = parseFragment(location.hash);
const shown = document.getElementById(secret ? "open" : "incomplete");
if (secret) shown.href = appLink(location.host, secret);
shown.hidden = false;

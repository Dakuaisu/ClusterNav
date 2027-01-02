import { called } from "./codec.js";
import { distance, formatDistance, gap } from "./geo.js";
import { drawSketch, scene } from "./sketch.js";
import { detail, NOTE_KINDS, noteLabel, titled } from "./text.js";

const SCREENS = ["stopped", "invitation", "outside", "ride"];
const CONNECTIONS = { connecting: "Connecting…", offline: "No connection" };
const COPIED_MS = 2_000;
const AWAKE = {
  on: "The screen stays on while this page is open.",
  unsupported: "This browser can't keep the screen on. Set the phone not to lock while you ride.",
  refused: "The browser refused to keep the screen on, perhaps to save battery. Set the phone not to lock while you ride.",
};

// A call for help must not go out by a slip. Everything else goes with one tap.
export async function noteTapped(kind, { confirm, say, isSharing }) {
  if (kind !== "help") return say(kind);
  const lines = ["Tell everyone you need help?"];
  if (!isSharing) lines.push("Your position is not shared, so friends won't see where you are.");
  return (await confirm(lines)) ? say(kind) : false;
}

// Everything the page shows. Names and labels come from other people, so they are only ever set as text.
export function createUi(document, { onRider, onNote }) {
  const find = (id) => document.getElementById(id);
  let shownRiders = "", drawn = null;

  function setText(id, text) {
    const element = find(id);
    // Setting the same text again would be read out again.
    if (element.textContent !== (text ?? "")) element.textContent = text ?? "";
  }

  function make(tag, className, text) {
    const element = document.createElement(tag);
    element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
  }

  function showRiders(rows) {
    const now = JSON.stringify(rows);
    if (now === shownRiders) return;
    shownRiders = now;
    find("riders").replaceChildren(...rows.map(({ dot, name, detail: text, centre }) => {
      const row = make("li", ""), title = make(centre ? "button" : "span", "name", name);
      if (centre) title.addEventListener("click", () => onRider(centre));
      row.append(make("span", `dot ${dot}`), title, make("span", "detail", text));
      return row;
    }));
  }

  function rows({ name, riders, me }, { map, isSharing }) {
    const own = me ? "Sharing your position" : isSharing ? "Waiting for GPS" : "Not sharing your position";
    const you = { dot: "me", name: `You · ${name}`, detail: own };
    const others = riders.map((rider) => ({
      dot: rider.stale ? "stale" : `slot-${rider.slot % 8}`,
      name: titled(rider),
      detail: detail(rider, me && rider.position ? gap(me, rider.position.at) : null),
      centre: map && rider.position ? rider.id : undefined,
    }));
    return [you, ...others];
  }

  const place = ({ at, label }) => label || `${at.latitude.toFixed(5)}, ${at.longitude.toFixed(5)}`;

  function showPlan(plan) {
    find("plan").hidden = !plan;
    if (!plan) return;
    const names = plan.places.map(place);
    setText("plan-to", `To ${names.at(-1)}`);
    setText("plan-via", names.length > 1 ? `via ${names.slice(0, -1).join(", ")}` : "");
    setText("plan-by", `Shared by ${called(plan.by)}. This page shows the places; it gives no directions.`);
  }

  function showMeet(meet, me) {
    setText("meet-text", meet ? `Set by ${called(meet.by)}${me ? ` · ${formatDistance(distance(me.at, meet.at))}` : ""}` : "");
    [find("meet-here").disabled, find("meet-needs").hidden, find("meet-off").hidden] = [!me, Boolean(me), !meet];
  }

  function showBanner(banner) {
    const urgent = Boolean(banner?.urgent), lines = urgent ? banner.lines : [];
    setText("news", banner && !urgent ? banner.lines[0] : "");
    find("dismiss").hidden = !urgent;
    const calls = find("calls");
    if (calls.childElementCount === lines.length && [...calls.children].every((line, i) => line.textContent === lines[i])) return;
    calls.replaceChildren(...lines.map((line) => make("p", "", line)));
  }

  function showSharing({ isSharing, shareProblem, awake }) {
    [find("share").hidden, find("share-terms").hidden, find("sharing").hidden] = [isSharing, isSharing, !isSharing];
    setText("share-problem", shareProblem);
    setText("awake-state", isSharing && find("awake").checked ? AWAKE[awake] : "");
  }

  // "ask", "on", "off" or "failed".
  function showMapState(state) {
    find("map-question").hidden = state !== "ask";
    find("map-answer").hidden = state === "ask";
    setText("map-state", `Map background: ${state === "off" ? "off" : "on"}`);
    setText("map-switch", state === "off" ? "Turn on" : "Turn off");
    setText("map-problem", state === "failed" ? "The map didn't load. You still see everyone on the sketch." : "");
  }

  let linkVersion = 0;
  const ui = {
    clearLinks() {
      linkVersion += 1;
      for (const id of ["open-first", "open-last", "other-relay-link"]) find(id).removeAttribute("href");
      for (const id of ["copy-link", "embedded-link"]) {
        find(id).value = "";
        find(id).hidden = true;
      }
      find("paste").value = "";
    },
    find,
    setText,

    show(screen) {
      for (const id of SCREENS) find(id).hidden = id !== screen;
    },

    // Nothing more can be done on this page.
    stop(reason) {
      setText("stopped-reason", reason);
      ui.show("stopped");
    },

    showRide(view, page) {
      const { canInvite, isKept, map, mapState } = page;
      setText("connection", CONNECTIONS[view.state] ? `${CONNECTIONS[view.state]} · Friends may have moved` : "");
      setText("trouble", view.problem);
      find("unkept").hidden = isKept;
      showBanner(view.banner);
      setText("waiting", view.isWaiting ? "Waiting for signal. Friends don't see it yet." : "");
      const list = rows(view, page);
      showRiders(view.riders.length ? list : [...list, { dot: "none", name: "Nobody else yet.", detail: "" }]);
      showSharing(page);
      showMeet(view.meet, view.me?.age >= 25 ? null : view.me);
      showPlan(view.plan);
      find("invite-now").hidden = !canInvite;
      find("invite-later").hidden = canInvite;
      drawn = scene(view.riders, view.meet, view.plan, view.me, view.hazards);
      const isEmpty = drawn.marks.length === 0;
      if (map) find("map").hidden = isEmpty;
      [find("sketch").hidden, find("nowhere").hidden] = [isEmpty || Boolean(map), !isEmpty];
      drawSketch(find("sketch"), drawn);
      map?.show(drawn);
      find("everyone").hidden = !map || isEmpty;
      showMapState(mapState);
    },

    redraw() {
      if (drawn) drawSketch(find("sketch"), drawn);
    },

    // True for "Send". Closing it any other way is a no.
    confirm(lines) {
      const ask = find("ask");
      if (ask.open) return Promise.resolve(false);
      find("ask-lines").replaceChildren(...lines.map((line) => make("p", "", line)));
      ask.returnValue = "";
      ask.showModal();
      return new Promise((resolve) => ask.addEventListener("close", () => resolve(ask.returnValue === "send"), { once: true }));
    },

    // Where the clipboard is refused, the link can be copied by hand.
    async copy(button, field, text) {
      const version = linkVersion;
      try {
        await navigator.clipboard.writeText(text);
        const label = button.textContent;
        button.textContent = "Copied";
        button.disabled = true;
        setTimeout(() => { button.textContent = label; button.disabled = false; }, COPIED_MS);
      } catch {
        if (version !== linkVersion) return;
        field.value = text;
        field.hidden = false;
        field.select();
      }
    },
  };
  find("notes").replaceChildren(...NOTE_KINDS.map((kind) => {
    const button = make("button", kind === "help" ? "help" : "quiet", noteLabel(kind));
    button.addEventListener("click", () => onNote(kind));
    return button;
  }));
  return ui;
}

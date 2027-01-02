// Loaded only once the visitor has agreed to it: from here on another host is asked for pictures.
const ENGINE = "/vendor/maplibre-gl-6.23.1/";
const STYLE = "/styles/group-dark.json";
const LOAD_MS = 15_000;
// More on the right, where the names are.
const MARGIN = { top: 48, right: 110, bottom: 48, left: 32 };
const CLOSEST = 15;

function addStylesheet() {
  const address = `${ENGINE}maplibre-gl.css`;
  if (document.querySelector(`link[href="${address}"]`)) return;
  const link = document.createElement("link");
  [link.rel, link.href] = ["stylesheet", address];
  document.head.append(link);
}

function loaded(map) {
  return new Promise((resolve, reject) => {
    const limit = setTimeout(() => reject(new Error("too slow")), LOAD_MS);
    map.once("load", () => { clearTimeout(limit); resolve(); });
    map.once("error", () => { clearTimeout(limit); reject(new Error("not loaded")); });
  });
}

const nameOf = (mark) => (mark.kind === "rider" ? mark.id : mark.kind === "hazard" ? `hazard ${mark.id}`
  : mark.kind === "place" ? `place ${mark.number}` : mark.kind);
const position = ({ at }) => [at.longitude, at.latitude];

// Names come from other people, so they are only ever set as text.
function makeElement() {
  const element = document.createElement("div"), arrow = document.createElement("span");
  const dot = document.createElement("span"), label = document.createElement("span");
  [arrow.className, label.className] = ["arrow", "label"];
  element.append(arrow, dot, label);
  return { element, arrow, dot, label };
}

function dress({ element, arrow, dot, label }, mark) {
  element.classList.add("mark", `mark-${mark.kind}`);
  dot.className = mark.kind === "rider" ? `dot ${mark.stale ? "stale" : `slot-${mark.slot % 8}`}` : `dot ${mark.kind}`;
  dot.textContent = mark.number !== undefined ? String(mark.number) : mark.stopped ? "II" : "";
  label.textContent = mark.label;
  arrow.hidden = mark.course === undefined;
  if (mark.course !== undefined) arrow.style.transform = `rotate(${mark.course}deg)`;
}

// Null when the map can't be shown: no WebGL2, no connection to the tile host, or no answer in time.
export async function openMap(container) {
  let map;
  try {
    addStylesheet();
    // It finds its worker beside itself.
    const { LngLatBounds, Map: MapView, Marker } = await import(`${ENGINE}maplibre-gl.mjs`);
    map = new MapView({ container, style: STYLE, dragRotate: false, pitchWithRotate: false,
      // The credit is a condition of their licences, so it never folds away.
      attributionControl: { compact: false, customAttribution: "MapLibre" } });
    map.touchZoomRotate.disableRotation();
    await loaded(map);
    // A tile that is missing later on is no reason to do without the map.
    map.on("error", () => {});
    return controls(map, { LngLatBounds, Marker });
  } catch {
    map?.remove();
    return null;
  }
}

function controls(map, { LngLatBounds, Marker }) {
  const markers = new Map();
  let hasFitted = false;

  const view = {
    show({ marks }) {
      const now = new Set(marks.map(nameOf));
      for (const [name, { marker }] of markers) if (!now.has(name)) { marker.remove(); markers.delete(name); }
      for (const mark of marks) {
        const name = nameOf(mark);
        let known = markers.get(name);
        if (!known) {
          const parts = makeElement();
          known = { parts, marker: new Marker({ element: parts.element }) };
          markers.set(name, known);
          known.marker.setLngLat(position(mark)).addTo(map);
        }
        known.marker.setLngLat(position(mark));
        dress(known.parts, mark);
      }
      if (!hasFitted && marks.length) {
        map.resize();
        hasFitted = true;
        view.fitAll(false);
      }
    },

    fitAll(animate = true) {
      if (!markers.size) return;
      const bounds = new LngLatBounds();
      for (const { marker } of markers.values()) bounds.extend(marker.getLngLat());
      map.fitBounds(bounds, { padding: MARGIN, maxZoom: CLOSEST, animate });
    },

    centre(id) {
      const known = markers.get(id);
      if (known) map.easeTo({ center: known.marker.getLngLat(), zoom: Math.max(map.getZoom(), CLOSEST - 2) });
    },

    remove() {
      markers.clear();
      map.remove();
    },
  };
  return view;
}

const EARTH_M = 6_371_000;
const MOVING_MPS = 3;
// A group standing on one spot would otherwise fill the picture with GPS noise.
const SMALLEST_VIEW_M = 600;
const radians = (degrees) => (degrees * Math.PI) / 180;

export function distance(a, b) {
  const p1 = radians(a.latitude), p2 = radians(b.latitude), dp = p2 - p1, dl = radians(b.longitude - a.longitude);
  const h = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
  const clamped = Math.min(Math.max(h, 0), 1);
  return 2 * EARTH_M * Math.atan2(Math.sqrt(clamped), Math.sqrt(1 - clamped));
}

// Degrees clockwise from north.
export function bearing(a, b) {
  const p1 = radians(a.latitude), p2 = radians(b.latitude), dl = radians(b.longitude - a.longitude);
  const angle = Math.atan2(Math.sin(dl) * Math.cos(p2), Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl));
  return ((angle * 180) / Math.PI + 360) % 360;
}

// Where a friend is as the crow flies. Only somebody who is moving has anybody ahead or behind.
export function gap(me, friend) {
  const metres = distance(me.at, friend);
  let side = null;
  if (me.speed >= MOVING_MPS && me.course !== undefined && metres >= 30) {
    const off = Math.abs(((bearing(me.at, friend) - me.course + 540) % 360) - 180);
    if (off <= 60) side = "ahead"; else if (off >= 120) side = "behind";
  }
  return { metres, side };
}

export function formatDistance(metres) {
  if (metres < 995) return `${Math.round(Math.max(metres, 0) / 10) * 10} m`;
  return `${(metres / 1_000).toFixed(1)} km`;
}

// Places in a picture with north up, all of them inside the margin.
export function layout(places, width, height, padding) {
  const latitudes = places.map(({ latitude }) => latitude), longitudes = places.map(({ longitude }) => longitude);
  const middle = (values) => (values.length ? (Math.min(...values) + Math.max(...values)) / 2 : 0);
  const [latitude, longitude] = [middle(latitudes), middle(longitudes)];
  const metres = places.map((place) => ({
    x: radians(place.longitude - longitude) * EARTH_M * Math.cos(radians(latitude)),
    y: radians(place.latitude - latitude) * EARTH_M,
  }));
  const reach = (axis) => 2 * Math.max(0, ...metres.map((point) => Math.abs(point[axis])));
  const metresPerPixel = Math.max(SMALLEST_VIEW_M / width, reach("x") / (width - 2 * padding), reach("y") / (height - 2 * padding));
  const points = metres.map(({ x, y }) => ({ x: width / 2 + x / metresPerPixel, y: height / 2 - y / metresPerPixel }));
  return { points, metresPerPixel };
}

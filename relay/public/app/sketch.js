import { layout } from "./geo.js";
import { titled } from "./text.js";

export const SLOT_COLOURS = ["#ff9f0a", "#ff375f", "#30d158", "#bf5af2", "#ffd60a", "#40c8e0", "#ff453a", "#5e5ce6"];
const GREY = "#8e8e93";
const BLUE = "#5e94eb";
const MARGIN = 32;
const MOVING_MPS = 1;

// What there is to draw, for the sketch and the map alike. The last ones lie on top.
export function scene(riders, meet, plan, me, hazards = []) {
  const marks = (plan?.places ?? []).map(({ at, label }, index) => ({ kind: "place", at, label, number: index + 1 }));
  if (meet) marks.push({ kind: "meet", at: meet.at, label: "Meet here" });
  for (const { id, at, kind } of hazards) {
    marks.push({ kind: "hazard", id, at, number: "!", label: kind[0].toUpperCase() + kind.slice(1) });
  }
  for (const rider of riders) {
    if (!rider.position) continue;
    const { at, speed, course } = rider.position, moves = !rider.stale && speed > MOVING_MPS;
    marks.push({ kind: "rider", id: rider.id, at, label: titled(rider), slot: rider.slot, course: moves ? course : undefined,
      stale: rider.stale, stopped: rider.stopped });
  }
  if (me) marks.push({ kind: "me", at: me.at, label: "You", course: me.speed > MOVING_MPS ? me.course : undefined });
  return { marks };
}

export function fit({ marks }, width, height) {
  return layout(marks.map(({ at }) => at), width, height, MARGIN);
}

// The longest of 1, 2, 5, 10, 20 … metres within a third of the picture.
export function scaleBar(metresPerPixel, width) {
  const longest = (width / 3) * metresPerPixel, power = 10 ** Math.floor(Math.log10(longest));
  const metres = [5, 2, 1].map((digit) => digit * power).find((length) => length <= longest);
  return { pixels: metres / metresPerPixel, label: metres < 1_000 ? `${metres} m` : `${metres / 1_000} km` };
}

function drawRider(context, mark) {
  const isMe = mark.kind === "me", colour = isMe ? "transparent" : mark.stale ? GREY : SLOT_COLOURS[mark.slot % SLOT_COLOURS.length];
  if (mark.course !== undefined) {
    context.save();
    context.rotate((mark.course * Math.PI) / 180);
    context.beginPath();
    context.moveTo(0, -20);
    context.lineTo(7, -9);
    context.lineTo(-7, -9);
    context.closePath();
    context.fillStyle = "#fff";
    context.fill();
    context.restore();
  }
  context.beginPath();
  context.arc(0, 0, 9, 0, 2 * Math.PI);
  context.fillStyle = colour;
  context.fill();
  context.lineWidth = isMe ? 5 : 2;
  context.strokeStyle = "#fff";
  context.stroke();
  if (mark.stopped) {
    context.fillStyle = "#000";
    context.fillRect(-4, -4, 3, 8);
    context.fillRect(1, -4, 3, 8);
  } else if (mark.stale) {
    // The hands of a clock.
    context.beginPath();
    context.moveTo(0, -5);
    context.lineTo(0, 0);
    context.lineTo(4, 2);
    context.stroke();
  }
}

function drawMeet(context) {
  context.fillStyle = "#fff";
  context.fillRect(-1, -18, 2, 18);
  context.beginPath();
  context.moveTo(1, -18);
  context.lineTo(15, -13);
  context.lineTo(1, -8);
  context.closePath();
  context.fillStyle = BLUE;
  context.fill();
}

function drawPlace(context, { number }) {
  context.fillStyle = "#fff";
  context.fillRect(-9, -9, 18, 18);
  context.fillStyle = "#000";
  context.textAlign = "center";
  context.fillText(String(number), 0, 0);
}

const DRAW = { rider: drawRider, me: drawRider, meet: drawMeet, place: drawPlace, hazard: drawPlace };

// A picture without a map: north up, and nothing asked of anybody. The list says the same in words.
export function drawSketch(canvas, drawing) {
  const width = canvas.clientWidth, height = canvas.clientHeight, sharp = globalThis.devicePixelRatio ?? 1;
  if (!width || !height) return;
  [canvas.width, canvas.height] = [width * sharp, height * sharp];
  const context = canvas.getContext("2d"), { points, metresPerPixel } = fit(drawing, width, height);
  context.scale(sharp, sharp);
  context.fillStyle = "#0d1424";
  context.fillRect(0, 0, width, height);
  context.font = "13px system-ui";
  context.textBaseline = "middle";
  drawing.marks.forEach((mark, index) => {
    const { x, y } = points[index], isRight = x > width / 2;
    const available = Math.max(1, (isRight ? x : width - x) - 20);
    context.save();
    context.translate(x, y);
    DRAW[mark.kind](context, mark);
    context.textAlign = isRight ? "right" : "left";
    context.lineWidth = 3;
    context.strokeStyle = "#0d1424";
    context.strokeText(mark.label, isRight ? -16 : 16, 0, available);
    context.fillStyle = "#fff";
    context.fillText(mark.label, isRight ? -16 : 16, 0, available);
    context.restore();
  });
  if (!points.length) return;
  const { pixels, label } = scaleBar(metresPerPixel, width);
  context.fillStyle = "#fff";
  context.fillRect(12, height - 12, pixels, 2);
  context.textAlign = "left";
  context.fillText(label, 12, height - 22);
}

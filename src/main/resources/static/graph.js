"use strict";

const runSelect = document.querySelector("#run");
const focus = document.querySelector("#focus");
const slider = document.querySelector("#time");
const play = document.querySelector("#play");
const statusMessage = document.querySelector("#status");
const viewer = document.querySelector("#viewer");
const canvas = document.querySelector("#graph");
const format = new Intl.NumberFormat("ru-RU");
const requestedRun = new URLSearchParams(location.search).get("runId");
let catalogKey = "";
let graph;
let points = [];
let animation = 0;

async function getJson(path) {
  const response = await fetch(path, {cache: "no-store"});
  const value = await response.json();
  if (!response.ok) throw new Error(value.detail || "HTTP " + response.status);
  return value;
}

async function refreshCatalog() {
  try {
    const data = await getJson("/api/cluster/runs/traces");
    const key = data.map(row => row.runId).join(",");
    if (catalogKey === key && runSelect.options.length) return;
    catalogKey = key;
    if (!data.length) {
      runSelect.disabled = true;
      runSelect.replaceChildren();
      stop();
      viewer.hidden = true;
      statusMessage.textContent = "Запустите серию в Swagger или включите trace=true для одиночного прогона.";
      return;
    }
    const preferred = runSelect.value || requestedRun;
    runSelect.replaceChildren(...data.map(row => new Option(
      row.method + " · " + new Date(row.startedAt).toLocaleTimeString("ru-RU") + " · " + row.nodeCount + " узлов",
      row.runId,
    )));
    runSelect.disabled = false;
    if (data.some(row => row.runId === preferred)) runSelect.value = preferred;
    if (graph?.summary.runId !== runSelect.value) await selectRun();
  } catch (error) {
    statusMessage.textContent = "Графы недоступны. " + error.message;
  }
}

async function selectRun() {
  stop();
  const runId = runSelect.value;
  statusMessage.textContent = "Загружаю граф…";
  try {
    const selected = await getJson("/api/cluster/runs/" + encodeURIComponent(runId) + "/graph");
    if (runSelect.value !== runId) return;
    graph = selected;
    const {summary, nodes, events} = graph;
    focus.replaceChildren(new Option("Все узлы", ""), ...nodes.map(node =>
      new Option((node.node + 1) + " · " + node.name, node.node)));
    slider.max = Math.max(1, summary.elapsedMillis, events.at(-1)?.atMillis || 0);
    slider.value = slider.max;
    play.disabled = events.length === 0;
    statusMessage.textContent = summary.method + " · " + new Date(summary.startedAt).toLocaleString("ru-RU");
    document.querySelector("#summary").textContent =
      format.format(summary.nodeCount) + " узлов · " + format.format(summary.capturedPackets) +
      " записанных передач · " + format.format(summary.injectedDrops) + " отброшено перед отправкой" +
      (summary.truncated ? " · записаны первые 12 000 передач прогона." : ".");
    viewer.hidden = false;
    draw();
  } catch (error) {
    statusMessage.textContent = "Граф недоступен. " + error.message;
  }
}

function stop() {
  if (animation) cancelAnimationFrame(animation);
  animation = 0;
  play.textContent = "Воспроизвести";
}

function progress() {
  const duration = +slider.max;
  if (+slider.value >= duration) slider.value = 0;
  const origin = performance.now();
  const start = +slider.value;
  const speed = Math.min(1, duration / 4500);
  play.textContent = "Пауза";
  function frame(now) {
    slider.value = Math.min(duration, Math.floor(start + (now - origin) * speed));
    draw();
    if (+slider.value < duration) animation = requestAnimationFrame(frame);
    else stop();
  }
  animation = requestAnimationFrame(frame);
}

function draw() {
  if (!graph || viewer.hidden) return;
  const time = +slider.value;
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  const ratio = window.devicePixelRatio || 1;
  canvas.width = Math.round(width * ratio);
  canvas.height = Math.round(height * ratio);
  const ctx = canvas.getContext("2d");
  ctx.scale(ratio, ratio);
  const radius = Math.min(width, height) * 0.43;
  const size = Math.max(2.6, Math.min(7, radius * 2.5 / graph.nodes.length));
  points = graph.nodes.map(({node}) => {
    const angle = -Math.PI / 2 + node * 2 * Math.PI / graph.nodes.length;
    return [width / 2 + radius * Math.cos(angle), height / 2 + radius * Math.sin(angle)];
  });
  const chosen = focus.value === "" ? null : Number(focus.value);
  const finished = time >= +slider.max;
  const recent = Math.max(32, +slider.max / 8);
  const candidates = graph.events.filter(e => e.atMillis <= time &&
    (finished || e.atMillis >= time - recent) && (chosen === null || e.from === chosen || e.to === chosen));
  const edges = new Map();
  for (const event of finished || chosen !== null ? candidates : candidates.slice(-180)) {
    edges.set(event.from + "/" + event.to + "/" + event.request, event);
  }
  ctx.lineWidth = chosen === null ? 1 : 1.7;
  for (const event of edges.values()) {
    const [x0, y0] = points[event.from];
    const [x1, y1] = points[event.to];
    const angle = Math.atan2(y1 - y0, x1 - x0);
    const x = x1 - (size + 2) * Math.cos(angle);
    const y = y1 - (size + 2) * Math.sin(angle);
    ctx.globalAlpha = chosen !== null ? 0.72 : finished ? 0.13 : 0.55;
    ctx.strokeStyle = ctx.fillStyle = event.request ? "#aa5a12" : "#087d67";
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x, y);
    ctx.stroke();
    const arrowSize = finished && chosen === null ? 3 : 6;
    ctx.beginPath();
    ctx.moveTo(x, y);
    ctx.lineTo(x - arrowSize * Math.cos(angle - 0.5), y - arrowSize * Math.sin(angle - 0.5));
    ctx.lineTo(x - arrowSize * Math.cos(angle + 0.5), y - arrowSize * Math.sin(angle + 0.5));
    ctx.fill();
  }
  ctx.globalAlpha = 1;
  for (const node of graph.nodes) {
    const [x, y] = points[node.node];
    const sourceDown = node.node === 0 && graph.summary.sourceCrashMillis !== null &&
      time >= graph.summary.sourceCrashMillis;
    ctx.fillStyle = node.failedAtStart || !node.connected || sourceDown ? "#be5c48" :
      node.firstMillis !== null && node.firstMillis <= time ? "#248d76" : "#a1b2b7";
    ctx.beginPath();
    ctx.arc(x, y, size + (node.node === chosen || node.node === 0 ? 2 : 0), 0, 2 * Math.PI);
    ctx.fill();
  }
  document.querySelector("#position").textContent = format.format(time) + " мс";
  const node = chosen === null ? null : graph.nodes[chosen];
  document.querySelector("#node-info").textContent = node
    ? "Узел " + (chosen + 1) + " · " + node.name + " · первое получение " +
      (node.firstMillis === null ? "—" : format.format(node.firstMillis) + " мс") +
      " · принято UDP " + format.format(node.receivedPackets)
    : "Выберите узел, чтобы увидеть его входящие и исходящие связи.";
}

canvas.addEventListener("click", event => {
  const box = canvas.getBoundingClientRect();
  const index = points.findIndex(([x, y]) => Math.hypot(x - event.clientX + box.left, y - event.clientY + box.top) < 9);
  focus.value = index < 0 ? "" : String(index);
  draw();
});
runSelect.addEventListener("change", selectRun);
focus.addEventListener("change", draw);
slider.addEventListener("input", () => { stop(); draw(); });
play.addEventListener("click", () => animation ? stop() : progress());
new ResizeObserver(draw).observe(canvas);
refreshCatalog();
setInterval(refreshCatalog, 3000);

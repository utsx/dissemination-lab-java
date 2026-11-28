"use strict";

const runSelect = document.querySelector("#run");
const focus = document.querySelector("#focus");
const slider = document.querySelector("#time");
const play = document.querySelector("#play");
const watch = document.querySelector("#watch");
const statusMessage = document.querySelector("#status");
const viewer = document.querySelector("#viewer");
const canvas = document.querySelector("#graph");
const format = new Intl.NumberFormat("ru-RU");
const params = new URLSearchParams(location.search);
const requestedRun = params.get("runId");
const embeddedRun = params.get("embed") === "1" ? requestedRun : null;
const flightMillis = 480;
const visiblePacketLimit = 80;
const visibleEdgeLimit = 80;
let catalogKey = "";
let graph;
let points = [];
let animation = 0;
let replay = null;
let liveAnimation = 0;
let liveFlights = [];
let watching = false;
let generation = 0;
let liveId = null;
let cursor = 0;

async function getJson(path) {
  const response = await fetch(path, {cache: "no-store"});
  const value = await response.json();
  if (!response.ok) throw new Error(value.detail || "HTTP " + response.status);
  return value;
}

async function refreshCatalog() {
  if (watching || embeddedRun) return;
  try {
    const data = await getJson("/api/cluster/runs/traces");
    if (watching) return;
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
    const preferred = runSelect.value || graph?.summary.runId || requestedRun;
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
  replay = null;
  clearFlights();
  const runId = runSelect.value;
  statusMessage.textContent = "Загружаю граф…";
  try {
    const selected = await getJson("/api/cluster/runs/" + encodeURIComponent(runId) + "/graph");
    if (watching || runSelect.value !== runId) return;
    display(selected, false);
    statusMessage.textContent = selected.summary.method + " · " + new Date(selected.summary.startedAt).toLocaleString("ru-RU");
  } catch (error) {
    statusMessage.textContent = "Граф недоступен. " + error.message;
  }
}

function display(selected, live) {
  const changed = graph?.summary.runId !== selected.summary.runId;
  graph = selected;
  const {summary, nodes, events} = graph;
  if (changed) {
    focus.replaceChildren(new Option("Все узлы", ""), ...nodes.map(node =>
      new Option((node.node + 1) + " · " + node.name, node.node)));
  }
  slider.max = Math.max(1, summary.elapsedMillis, events.at(-1)?.atMillis || 0);
  slider.value = live ? summary.elapsedMillis : slider.max;
  slider.disabled = watching;
  play.disabled = watching || events.length === 0;
  document.querySelector("#summary").textContent =
    format.format(summary.nodeCount) + " узлов · " + format.format(live ? summary.capturedPackets : summary.forwardedPackets) +
    " переслано · " + format.format(summary.injectedDrops) + " отброшено перед отправкой" +
    (summary.truncated ? " · для воспроизведения записаны первые 12 000 передач." : ".");
  viewer.hidden = false;
  draw();
}

function watchMode(enabled) {
  watching = enabled;
  generation++;
  stop();
  replay = null;
  clearFlights();
  liveId = null;
  cursor = 0;
  watch.textContent = enabled ? "Выбрать запись" : "Смотреть вживую";
  if (enabled) {
    runSelect.disabled = true;
    slider.disabled = true;
    play.disabled = true;
    statusMessage.textContent = "Ожидаю запуск с записью пакетов…";
    pollLive(generation);
  } else {
    catalogKey = "";
    if (graph) runSelect.value = graph.summary.runId;
    if (graph) display(graph, false);
    refreshCatalog();
  }
}

async function pollLive(epoch) {
  if (!watching || epoch !== generation) return;
  try {
    const query = new URLSearchParams({after: cursor});
    if (liveId) query.set("runId", liveId);
    if (embeddedRun) {
      query.set("runId", embeddedRun);
      query.set("follow", "true");
    }
    const response = await fetch("/api/cluster/runs/live?" + query.toString(), {cache: "no-store"});
    if (epoch !== generation) return;
    if (response.status === 204) {
      if (embeddedRun) return;
      if (liveId) {
        const finished = liveId;
        const lastCursor = cursor;
        liveId = null;
        cursor = 0;
        const saved = await getJson("/api/cluster/runs/" + encodeURIComponent(finished) + "/graph");
        if (epoch !== generation) return;
        display(saved, false);
        animatePackets(saved.events.slice(lastCursor), saved.summary.elapsedMillis);
        statusMessage.textContent = "Прогон завершён. Ожидаю следующий запуск.";
      }
      return;
    }
    if (!response.ok) throw new Error("HTTP " + response.status);
    const data = await response.json();
    if (epoch !== generation) return;
    if (data.finished && embeddedRun) {
      const saved = await getJson("/api/cluster/runs/" + encodeURIComponent(embeddedRun) + "/graph");
      if (epoch !== generation) return;
      watching = false;
      display(saved, false);
      if (cursor === 0 && saved.events.length) {
        progress();
      } else {
        animatePackets(saved.events.slice(cursor), saved.summary.elapsedMillis);
      }
      statusMessage.textContent = "Прогон завершён · " + data.method;
      return;
    }
    if (liveId !== data.runId) clearFlights();
    const events = liveId === data.runId ? graph.events.concat(data.events).slice(-2000) : data.events;
    liveId = data.runId;
    cursor = data.cursor;
    display({summary: {
      runId: data.runId, startedAt: data.startedAt, method: data.method, elapsedMillis: data.elapsedMillis,
      sourceCrashMillis: data.sourceCrashMillis, nodeCount: data.nodes.length, capturedPackets: data.cursor,
      injectedDrops: data.nodes.reduce((total, node) => total + node.injectedDrops, 0), truncated: data.truncated,
    }, nodes: data.nodes, events}, true);
    animatePackets(data.events, data.elapsedMillis);
    statusMessage.textContent = "Вживую · " + data.method;
  } catch (error) {
    if (epoch === generation) statusMessage.textContent = "Ожидаю данные · " + error.message;
  } finally {
    if (watching && epoch === generation) setTimeout(() => pollLive(epoch), 150);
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
  const flightSpan = flightMillis * speed;
  play.textContent = "Пауза";
  function frame(now) {
    const position = start + (now - origin) * speed;
    slider.value = Math.min(duration, Math.floor(position));
    replay = {position, flightSpan};
    draw();
    if (position < duration + flightSpan) {
      animation = requestAnimationFrame(frame);
    } else {
      replay = null;
      stop();
      draw();
    }
  }
  animation = requestAnimationFrame(frame);
}

function clearFlights() {
  if (liveAnimation) cancelAnimationFrame(liveAnimation);
  liveAnimation = 0;
  liveFlights = [];
}

function animatePackets(events, elapsedMillis) {
  const now = performance.now();
  for (const event of events) {
    const age = Math.max(0, elapsedMillis - event.atMillis);
    if (age < flightMillis) {
      liveFlights.push({event, start: now - Math.min(age, flightMillis / 3)});
    }
  }
  liveFlights = liveFlights.slice(-visiblePacketLimit);
  if (!liveAnimation && liveFlights.length) {
    liveAnimation = requestAnimationFrame(drawLiveFrame);
  }
}

function drawLiveFrame(now) {
  liveFlights = liveFlights.filter(flight => now - flight.start < flightMillis);
  draw();
  liveAnimation = liveFlights.length ? requestAnimationFrame(drawLiveFrame) : 0;
}

function touches(event, node) {
  return node === null || event.from === node || event.to === node;
}

function movingPackets(chosen) {
  if (liveFlights.length) {
    const now = performance.now();
    return liveFlights.filter(({event, start}) => touches(event, chosen) && now - start < flightMillis)
      .map(({event, start}) => ({event, progress: Math.max(0, now - start) / flightMillis}));
  }
  if (!replay) return [];
  const packets = [];
  for (let i = graph.events.length - 1; i >= 0 && packets.length < visiblePacketLimit; i--) {
    const event = graph.events[i];
    const age = replay.position - event.atMillis;
    if (age >= replay.flightSpan) break;
    if (age >= 0 && touches(event, chosen)) {
      packets.push({event, progress: age / replay.flightSpan});
    }
  }
  return packets;
}

function edgeKey(event) {
  return event.from + "/" + event.to + "/" + event.request;
}

function draw() {
  if (!graph || viewer.hidden) return;
  const time = +slider.value;
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  const ratio = window.devicePixelRatio || 1;
  const pixelWidth = Math.round(width * ratio);
  const pixelHeight = Math.round(height * ratio);
  if (canvas.width !== pixelWidth || canvas.height !== pixelHeight) {
    canvas.width = pixelWidth;
    canvas.height = pixelHeight;
  }
  const ctx = canvas.getContext("2d");
  ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
  ctx.clearRect(0, 0, width, height);
  const radius = Math.min(width, height) * 0.43;
  const size = Math.max(2.6, Math.min(7, radius * 2.5 / graph.nodes.length));
  points = graph.nodes.map(({node}) => {
    const angle = -Math.PI / 2 + node * 2 * Math.PI / graph.nodes.length;
    return [width / 2 + radius * Math.cos(angle), height / 2 + radius * Math.sin(angle)];
  });
  const chosen = focus.value === "" ? null : Number(focus.value);
  const packets = movingPackets(chosen);
  const activeEdges = new Set(packets.map(({event}) => edgeKey(event)));
  const edges = new Map(packets.map(({event}) => [edgeKey(event), event]));
  for (let i = graph.events.length - 1; i >= 0; i--) {
    if (chosen === null && edges.size >= visibleEdgeLimit) break;
    const event = graph.events[i];
    const key = edgeKey(event);
    if (event.atMillis <= time && touches(event, chosen) && !edges.has(key)) {
      edges.set(key, event);
    }
  }
  ctx.lineWidth = chosen === null ? 1 : 1.7;
  for (const event of edges.values()) {
    const [x0, y0] = points[event.from];
    const [x1, y1] = points[event.to];
    const angle = Math.atan2(y1 - y0, x1 - x0);
    const x = x1 - (size + 2) * Math.cos(angle);
    const y = y1 - (size + 2) * Math.sin(angle);
    const active = activeEdges.has(edgeKey(event));
    ctx.globalAlpha = active ? 0.8 : chosen !== null ? 0.47 : 0.2;
    ctx.strokeStyle = ctx.fillStyle = event.request ? "#aa5a12" : "#087d67";
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x, y);
    ctx.stroke();
    const arrowSize = active || chosen !== null ? 6 : 3;
    ctx.beginPath();
    ctx.moveTo(x, y);
    ctx.lineTo(x - arrowSize * Math.cos(angle - 0.5), y - arrowSize * Math.sin(angle - 0.5));
    ctx.lineTo(x - arrowSize * Math.cos(angle + 0.5), y - arrowSize * Math.sin(angle + 0.5));
    ctx.fill();
  }
  ctx.globalAlpha = 1;
  for (const {event, progress} of packets) {
    const [x0, y0] = points[event.from];
    const [x1, y1] = points[event.to];
    ctx.fillStyle = event.request ? "#ed9526" : "#00b694";
    ctx.strokeStyle = "#fff";
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.arc(x0 + (x1 - x0) * progress, y0 + (y1 - y0) * progress, 4.5, 0, 2 * Math.PI);
    ctx.fill();
    ctx.stroke();
  }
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
  if (2 * Math.PI * radius / graph.nodes.length >= 19) {
    ctx.fillStyle = "#3b575e";
    ctx.font = "11px system-ui";
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    const labelScale = (radius + 14) / radius;
    for (const node of graph.nodes) {
      const [x, y] = points[node.node];
      ctx.fillText(node.node + 1, width / 2 + (x - width / 2) * labelScale, height / 2 + (y - height / 2) * labelScale);
    }
  }
  document.querySelector("#position").textContent = format.format(time) + " мс";
  const node = chosen === null ? null : graph.nodes[chosen];
  document.querySelector("#node-info").textContent = node
    ? "Узел " + (chosen + 1) + " · " + node.name + " · первое получение " +
      (node.firstMillis === null ? "—" : format.format(node.firstMillis) + " мс") +
      " · принято UDP " + format.format(node.receivedPackets) +
      " · отброшено перед отправкой " + format.format(node.injectedDrops)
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
slider.addEventListener("input", () => { stop(); replay = null; draw(); });
play.addEventListener("click", () => animation ? stop() : progress());
watch.addEventListener("click", () => watchMode(!watching));
new ResizeObserver(draw).observe(canvas);
if (embeddedRun) {
  document.body.classList.add("embedded");
  watchMode(true);
} else {
  if (params.get("live") === "1") watchMode(true);
  else refreshCatalog();
  setInterval(refreshCatalog, 3000);
}

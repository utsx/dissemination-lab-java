"use strict";

const form = document.querySelector("#cluster-form");
const button = form.querySelector("button");
const method = form.elements.method;
const clusterState = document.querySelector("#cluster-state");
const progress = document.querySelector("#cluster-progress");
const packets = document.querySelector("#cluster-packets");
const graphView = document.querySelector("#cluster-graph-view");
const results = document.querySelector("#cluster-results");
const numbers = document.querySelector("#cluster-numbers");
const nodes = document.querySelector("#cluster-nodes");
const format = new Intl.NumberFormat("ru-RU", {maximumFractionDigits: 1});
let registered = 0;
let busy = false;
let requesting = false;

function updateButton() {
  const roundMillis = Math.max(5, Number(form.elements.roundMillis.value));
  form.elements.sourceCrash.max = String(Math.ceil(30000 / roundMillis));
  button.disabled = requesting || busy || registered < Number(form.elements.nodes.value);
}

async function refresh() {
  try {
    const response = await fetch("/api/cluster", {cache: "no-store"});
    if (!response.ok) throw new Error("HTTP " + response.status);
    const status = await response.json();
    registered = status.registered;
    busy = status.running;
    form.elements.nodes.max = String(registered);
    clusterState.textContent = "Подключено Java-приложений: " + format.format(registered);
    if (method.options.length === 0) {
      for (const id of status.methods) method.add(new Option(id, id));
      method.value = "push-fanout";
    }
  } catch (error) {
    registered = 0;
    clusterState.textContent = "Координатор недоступен. " + error.message;
  }
  updateButton();
}

function metric(name, value) {
  const item = document.createElement("div");
  const label = document.createElement("dt");
  const text = document.createElement("dd");
  label.textContent = name;
  text.textContent = value;
  item.append(label, text);
  return item;
}

function show(result) {
  const millis = value => value === null ? "—" : format.format(value) + " мс";
  numbers.replaceChildren(
    metric("Охват", result.informed + "/" + result.surviving),
    metric("До 95 %", millis(result.t95Millis)),
    metric("До 100 %", millis(result.t100Millis)),
    metric("UDP отправлено", format.format(result.sentPackets)),
    metric("UDP принято", format.format(result.receivedPackets)),
    metric("Внесено потерь", format.format(result.injectedDrops)),
  );
  nodes.replaceChildren();
  for (const peer of result.nodes) {
    const item = document.createElement("span");
    item.className = "node";
    if (peer.failedAtStart || (peer.node === 0 && result.request.sourceCrash > 0)) item.classList.add("failed");
    else if (!peer.connected) item.classList.add("disconnected");
    else if (peer.firstMillis !== null) item.classList.add("informed");
    item.textContent = String(peer.node + 1);
    item.title = peer.name + " · первое получение " + millis(peer.firstMillis) + " · UDP принято " + peer.receivedPackets;
    nodes.append(item);
  }
  results.hidden = false;
}

form.addEventListener("input", updateButton);
form.addEventListener("submit", async event => {
  event.preventDefault();
  const params = new URLSearchParams(new FormData(form));
  for (const key of ["loss", "failed"]) params.set(key, String(Number(params.get(key)) / 100));
  const roundMillis = Number(params.get("roundMillis"));
  const timeout = Math.min(30000, Math.max(4000, Number(params.get("nodes")) * roundMillis + 1500,
    Number(params.get("sourceCrash")) * roundMillis + 500));
  const runId = crypto.randomUUID();
  params.set("timeoutMillis", String(timeout));
  params.set("trace", "true");
  params.set("runId", runId);
  requesting = true;
  updateButton();
  results.hidden = true;
  graphView.src = "/graph.html?embed=1&live=1&runId=" + runId;
  packets.hidden = false;
  progress.hidden = false;
  progress.removeAttribute("data-error");
  progress.textContent = "Узлы передают пакеты…";
  try {
    const response = await fetch("/api/cluster/runs?" + params.toString(), {method: "POST"});
    const result = await response.json();
    if (!response.ok) throw new Error(result.detail || "HTTP " + response.status);
    progress.textContent = "Наблюдение завершено за " + format.format(result.elapsedMillis) + " мс. ID " + result.runId;
    show(result);
  } catch (error) {
    graphView.removeAttribute("src");
    packets.hidden = true;
    progress.setAttribute("data-error", "");
    progress.textContent = "Эксперимент не завершён. " + error.message;
  } finally {
    requesting = false;
    await refresh();
  }
});

refresh();
setInterval(refresh, 3000);

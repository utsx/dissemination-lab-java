"use strict";

const form = document.getElementById("experiment");
const button = form.querySelector("button");
const statusMessage = document.getElementById("status");
const results = document.getElementById("results");
const table = document.getElementById("algorithms");
const canvas = document.getElementById("curve");
const jsonLink = document.getElementById("json-link");
const number = new Intl.NumberFormat("ru-RU", {maximumFractionDigits: 2});
const percentage = new Intl.NumberFormat("ru-RU", {style: "percent", maximumFractionDigits: 1});
const colors = ["#48576d", "#8055a0", "#a44818", "#245cac", "#077b66", "#a83369"];
let lastRun;

function color(index) {
  return colors[index % colors.length];
}

form.addEventListener("submit", async event => {
  event.preventDefault();
  const params = new URLSearchParams(new FormData(form));
  for (const key of ["loss", "failed"]) {
    params.set(key, String(Number(params.get(key)) / 100));
  }
  const url = "/api/demo?" + params.toString();
  button.disabled = true;
  statusMessage.hidden = false;
  statusMessage.dataset.kind = "";
  statusMessage.textContent = "Симуляция выполняется…";
  results.hidden = true;
  jsonLink.hidden = true;
  try {
    const response = await fetch(url, {headers: {Accept: "application/json, application/problem+json"}});
    const run = await response.json();
    if (!response.ok) {
      throw new Error(run.detail || "HTTP " + response.status);
    }
    const startedAt = new Date(run.startedAt).toLocaleString("ru-RU");
    statusMessage.textContent = "Выполнено за " + number.format(run.elapsedMillis) + " мс. "
      + "Начало " + startedAt + ". ID запуска " + run.runId + ".";
    jsonLink.href = url;
    jsonLink.hidden = false;
    showResults(run);
  } catch (error) {
    statusMessage.dataset.kind = "error";
    statusMessage.textContent = "Не удалось выполнить прогон. " + error.message;
  } finally {
    button.disabled = false;
  }
});

function showResults(run) {
  lastRun = run;
  table.replaceChildren();
  run.results.forEach((algorithm, index) => {
    const row = table.insertRow();
    const label = document.createElement("th");
    label.scope = "row";
    const key = document.createElement("span");
    key.className = "key";
    key.style.backgroundColor = color(index);
    label.append(key, algorithm.label);
    row.append(label);
    row.insertCell().textContent = percentage.format(algorithm.coverage) + " (" + algorithm.informed + "/" + run.surviving + ")";
    for (const value of [algorithm.t95Millis, algorithm.t100Millis, algorithm.packets,
      algorithm.lostPackets, algorithm.deadRecipientPackets]) {
      row.insertCell().textContent = value === null ? "—" : number.format(value);
    }
  });
  results.hidden = false;
  drawCurve();
}

function drawCurve() {
  if (!lastRun || results.hidden) return;
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  const scale = window.devicePixelRatio || 1;
  canvas.width = Math.round(width * scale);
  canvas.height = Math.round(height * scale);
  const ctx = canvas.getContext("2d");
  ctx.scale(scale, scale);

  const {results: algorithms, roundMillis, surviving} = lastRun;
  const lastChange = Math.max(...algorithms.map(({informedByRound}) => {
    const finalCount = informedByRound.at(-1);
    return informedByRound.findIndex(count => count === finalCount);
  }));
  const maxRound = Math.min(algorithms[0].informedByRound.length - 1, Math.max(20, Math.ceil(lastChange * 1.08)));
  const [left, top, right, bottom] = [43, 14, width - 22, height - 31];
  const x = round => left + (right - left) * round / maxRound;
  const y = share => bottom - (bottom - top) * share;
  ctx.font = "12px system-ui";
  ctx.fillStyle = "#48606b";
  ctx.textAlign = "right";
  for (let i = 0; i <= 4; i++) {
    const at = y(i / 4);
    ctx.beginPath();
    ctx.moveTo(left, at);
    ctx.lineTo(right, at);
    ctx.strokeStyle = "#dce5e8";
    ctx.stroke();
    ctx.fillText(String(i * 25), left - 8, at + 4);
  }
  ctx.textAlign = "center";
  const ticks = width < 460 ? 4 : 6;
  for (let i = 0; i <= ticks; i++) {
    const round = Math.round(i * maxRound / ticks);
    ctx.fillText(number.format(round * roundMillis), x(round), height - 10);
  }

  algorithms.forEach(({informedByRound}, index) => {
    ctx.beginPath();
    ctx.moveTo(x(0), y(informedByRound[0] / surviving));
    for (let round = 1; round <= maxRound; round++) {
      ctx.lineTo(x(round), y(informedByRound[round - 1] / surviving));
      ctx.lineTo(x(round), y(informedByRound[round] / surviving));
    }
    ctx.strokeStyle = color(index);
    ctx.lineWidth = 2;
    ctx.stroke();
  });
}

window.addEventListener("resize", drawCurve);

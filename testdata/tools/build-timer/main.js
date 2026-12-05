function keyOf(project) {
  const clean = String(project.id).replace(/[^A-Za-z0-9._-]/g, "").slice(0, 56);
  return "time-" + (clean || "project");
}

function format(total, seconds) {
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const mm = (h > 0 && m < 10 ? "0" : "") + m;
  if (seconds) return (h > 0 ? h + ":" : "") + mm + ":" + (s < 10 ? "0" : "") + s;
  return h > 0 ? h + " h " + m + " min" : m + " min";
}

function onTick(event, am) {
  const key = keyOf(event.project);
  let total = Number(am.storage.get(key)) || 0;
  const working = event.idleMs < event.settings.pause * 1000;
  if (working) {
    total += 1;
    am.storage.set(key, String(total));
  }
  am.ui.badge((working ? "⏱ " : "⏸ ") + format(total, event.settings.seconds));
}

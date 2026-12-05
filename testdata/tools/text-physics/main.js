const BODY = 8;

function targets(event) {
  const now = event.project.timeMs;
  if (event.settings.which === 1) {
    return event.layers.filter((l) => l.kind === "text" && !l.locked && now >= l.startMs && now <= l.endMs);
  }
  return event.layers.filter((l) => event.selected.indexOf(l.id) >= 0 && !l.locked);
}

function onButton(id, event, am) {
  if (id !== "drop") return;
  const s = event.settings;
  const project = event.project;
  const fps = project.fps > 0 ? project.fps : 30;
  const list = targets(event).slice(0, 64);
  if (list.length === 0) throw new Error("Select a text layer first");
  const frames = Math.min(600, Math.max(1, Math.round(s.seconds * fps)));
  const scale = project.height / 1080;
  const sim = am.wasm.load("physics.wasm");
  const bodies = [];
  list.forEach((layer, i) => {
    const b = layer.bounds || [layer.x - 60 * scale, layer.y - 30 * scale, layer.x + 60 * scale, layer.y + 30 * scale];
    bodies.push(layer.x, layer.y, Math.max(1, (b[2] - b[0]) / 2), Math.max(1, (b[3] - b[1]) / 2),
      (b[0] + b[2]) / 2 - layer.x, (b[1] + b[3]) / 2 - layer.y, s.which === 1 ? i * s.stagger : 0, s.spin);
  });
  sim.write("f32", sim.call("bodies_ptr"), bodies);
  sim.call("simulate", list.length, frames, fps, s.gravity * 600 * scale, s.bounce / 100, project.height * s.floor / 100, 0, project.width, s.walls ? 1 : 0);
  const stride = sim.call("frame_stride");
  const track = sim.call("track_ptr");
  list.forEach((layer, i) => {
    const data = sim.read("f32", track + i * stride * 12, frames * 3);
    const start = Math.max(project.timeMs, layer.startMs);
    const place = [];
    const turn = [];
    for (let f = 0; f < frames; f++) {
      const ms = Math.round(start + (f * 1000) / fps);
      if (ms > layer.endMs) break;
      place.push([ms, [data[f * 3], data[f * 3 + 1]]]);
      turn.push([ms, layer.rotation + data[f * 3 + 2]]);
    }
    if (place.length === 0) return;
    am.project.keyframes(layer.id, "location", place);
    if (s.spin > 0) am.project.keyframes(layer.id, "rotation", turn);
  });
  am.log("Dropped " + list.length + " text layer(s) over " + frames + " frames");
}

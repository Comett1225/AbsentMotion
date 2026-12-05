const KINDS = ["tick", "click", "heavy", "double"];

function run(input, am) {
  const played = input.kind === 4 ? am.haptics.play("heavy") && am.haptics.play("double") : am.haptics.play(KINDS[input.kind]);
  return played ? "Played." : "Nothing played: this device has no vibration, vibration is off in Settings, or it played too many in a row.";
}

function grab(action, am) {
  am.status("Rendering the frame");
  var picture = am.project.frame();
  var done = [];
  if (action === 0 || action === 2) {
    done.push(am.clipboard.copy(picture) ? "Copied to the clipboard" : "Could not copy to the clipboard");
  }
  if (action === 1 || action === 2) {
    done.push("Saved to " + am.save(picture));
  }
  return { picture: picture, message: done.join(" · ") };
}

function run(input, am) {
  var result = grab(input.action || 0, am);
  am.status(result.message);
  return result.picture;
}

function onButton(id, event, am) {
  var result = grab((event.settings && event.settings.action) || 0, am);
  am.ui.toast(result.message);
}

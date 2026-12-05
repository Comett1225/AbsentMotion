const ANGLES = [90, 0, 45];

function run(input, am) {
  if (input.action === 1) {
    am.theme.clear();
    return "Home has its normal background again.";
  }
  const colours = [input.first, input.second];
  if (input.third) colours.push(input.last);
  am.theme.gradient(colours, ANGLES[input.direction] || 45);
  return "Home now has your gradient.";
}

# Text Physics

Drops text with gravity onto a floor where it bounces and settles.

1. Select a text layer and tap **Physics** in its tools (next to Crop and AI).
2. The text falls from where it is now, bounces on the floor and comes to rest.
3. It becomes position and rotation keyframes, one undo step, so you can change it afterwards.

Settings (Home › Tools › Text Physics): which text drops, gravity, bounce, floor height, side walls, spin, delay between texts and length.
For letters that fall one by one, put each letter on its own text layer and choose **All text at the playhead**.

The maths runs in `physics.wasm`, built from `wasm/physics.c` (or the same code in Rust, `wasm/rust`).

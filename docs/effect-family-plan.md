# Effect family plan

This plan tracks the three After Effects-style effect families: Sapphire, the native After Effects effects, and CycoreFX HD (the `CC` effects). It is paired with `docs/cycore-effects.json`, which adds the native equivalents and key controls for every CycoreFX HD effect.

**Counts**

| Family | Effects | Notes |
| --- | ---: | --- |
| Sapphire | 298 | Official `S_` names; the app's effect JSONs use `Sapphire <name>`. |
| After Effects built-in | 207 | 197 current effects plus 10 obsolete effects; Cycore/CC and Sapphire are excluded. |
| CyCoreFX HD | 75 | 71 current effects plus 4 legacy/obsolete effects. |

**Hints**

- **shader** - implement as an image-space SkSL/GPU pass. Most color, blur, distort, stylize, keying and wipe effects fit here; multi-pass is still a shader.
- **native** - needs platform/native code, an existing host feature, audio DSP, color management, 3D channel data, or an interactive tool (tracking, warping, paint, text).
- **engine** - needs a dedicated render engine: particles, 3D projection, temporal/multi-frame buffers, feedback, tracking, stabilization, or an effect graph.

## Sapphire

298 effects. The list follows the official Sapphire name index. The catalog `docs/sapphire-effects.json` stores the same names without the `S_` prefix.

- `S_AdvancedDefocus` — shader (blur / detail pass)
- `S_Aurora` — shader (light / glow pass)
- `S_AutoPaint` — shader (stylize pass)
- `S_BandPass` — shader (blur / detail pass)
- `S_Beauty` — shader (blur / detail pass)
- `S_BleachBypass` — shader (color grade)
- `S_Blur` — shader (blur / detail pass)
- `S_BlurChannels` — shader (blur / detail pass)
- `S_BlurChroma` — shader (blur / detail pass)
- `S_BlurDirectional` — shader (blur / detail pass)
- `S_BlurMoCurves` — shader (blur / detail pass)
- `S_BlurMotion` — shader (blur / detail pass)
- `S_BokehLights` — shader (light / glow pass)
- `S_BrushChalk` — shader (stylize pass)
- `S_BrushOil` — shader (stylize pass)
- `S_CardFlip` — engine (3D/parallax transform)
- `S_Cartoon` — shader (stylize pass)
- `S_CartoonPaint` — shader (stylize pass)
- `S_Caustics` — shader (light / glow pass)
- `S_ChannelSwitcher` — shader (color grade)
- `S_ClampChroma` — shader (color grade)
- `S_Clouds` — shader (procedural texture)
- `S_CloudsColorSmooth` — shader (procedural texture)
- `S_CloudsMultColor` — shader (procedural texture)
- `S_CloudsPerspective` — shader (procedural texture)
- `S_CloudsPsyko` — shader (procedural texture)
- `S_CloudsVortex` — shader (procedural texture)
- `S_ColorFuse` — shader (color grade)
- `S_Convolve` — shader (blur / detail pass)
- `S_ConvolveComp` — shader (blur / detail pass)
- `S_Crosshatch` — shader (stylize pass)
- `S_CutToDissolve` — shader (transition pass)
- `S_Deband` — shader (blur / detail pass)
- `S_DefocusPrism` — shader (blur / detail pass)
- `S_Diffuse` — shader (stylize pass)
- `S_DigitalDamage` — shader (stylize pass)
- `S_Dissolve` — shader (transition pass)
- `S_DissolveAutoPaint` — shader (transition pass)
- `S_DissolveBlur` — shader (transition pass)
- `S_DissolveBubble` — shader (transition pass)
- `S_DissolveDefocus` — shader (transition pass)
- `S_DissolveDiffuse` — shader (transition pass)
- `S_DissolveDigitalDamage` — shader (transition pass)
- `S_DissolveDistort` — shader (transition pass)
- `S_DissolveEdgeRays` — shader (transition pass)
- `S_DissolveFilm` — shader (transition pass)
- `S_DissolveFlashbulbs` — shader (transition pass)
- `S_DissolveGlare` — shader (transition pass)
- `S_DissolveGlint` — shader (transition pass)
- `S_DissolveGlintRainbow` — shader (transition pass)
- `S_DissolveGlow` — shader (transition pass)
- `S_DissolveLensFlare` — shader (transition pass)
- `S_DissolveLightLeak` — shader (transition pass)
- `S_DissolveLuma` — shader (transition pass)
- `S_DissolvePixelMosh` — shader (transition pass)
- `S_DissolvePixelSort` — shader (transition pass)
- `S_DissolvePuddle` — shader (transition pass)
- `S_DissolveRays` — shader (transition pass)
- `S_DissolveShake` — shader (transition pass)
- `S_DissolveSpeckle` — shader (transition pass)
- `S_DissolveStatic` — shader (transition pass)
- `S_DissolveTiles` — shader (transition pass)
- `S_DissolveUltraGlow` — shader (transition pass)
- `S_DissolveVortex` — shader (transition pass)
- `S_DissolveWaves` — shader (transition pass)
- `S_DissolveZap` — shader (transition pass)
- `S_Distort` — shader (warp / displacement)
- `S_DistortBlur` — shader (warp / displacement)
- `S_DistortChroma` — shader (warp / displacement)
- `S_DistortRGB` — shader (warp / displacement)
- `S_DogVision` — shader (color grade)
- `S_DropShadow` — shader (stylize pass)
- `S_DuoTone` — shader (color grade)
- `S_Dust` — shader (procedural texture)
- `S_EdgeAwareBlur` — shader (blur / detail pass)
- `S_EdgeBlur` — shader (blur / detail pass)
- `S_EdgeColorize` — shader (stylize pass)
- `S_EdgeDetect` — shader (stylize pass)
- `S_EdgeDetectDouble` — shader (stylize pass)
- `S_EdgeFlash` — shader (stylize pass)
- `S_EdgeRays` — shader (light / glow pass)
- `S_EdgesInDirection` — shader (stylize pass)
- `S_Effect` — engine (effect graph)
- `S_Emboss` — shader (stylize pass)
- `S_EmbossDistort` — shader (stylize pass)
- `S_EmbossGlass` — shader (stylize pass)
- `S_EmbossShiny` — shader (stylize pass)
- `S_Etching` — shader (stylize pass)
- `S_Feedback` — engine (feedback buffer)
- `S_FeedbackBubble` — engine (feedback buffer)
- `S_FeedbackDistort` — engine (feedback buffer)
- `S_FieldRemove` — engine (multi-frame temporal)
- `S_FilmBurn` — shader (stylize pass)
- `S_FilmBurnTransition` — shader (transition pass)
- `S_FilmDamage` — shader (stylize pass)
- `S_FilmEffect` — shader (stylize pass)
- `S_FilmRoll` — engine (3D/parallax transform)
- `S_Flashbulbs` — shader (light / glow pass)
- `S_Flicker` — engine (multi-frame temporal)
- `S_FlickerMatch` — engine (multi-frame temporal)
- `S_FlickerMatchColor` — engine (multi-frame temporal)
- `S_FlickerMatchMatte` — engine (multi-frame temporal)
- `S_FlickerMchMatteColor` — engine (multi-frame temporal)
- `S_FlickerRemove` — engine (multi-frame temporal)
- `S_FlickerRemoveColor` — engine (multi-frame temporal)
- `S_FlickerRemoveMatte` — engine (multi-frame temporal)
- `S_FlickerRmMatteColor` — engine (multi-frame temporal)
- `S_FlutterCut` — shader (transition pass)
- `S_FlysEyeCircles` — shader (warp / displacement)
- `S_FlysEyeHex` — shader (warp / displacement)
- `S_FlysEyeRect` — shader (warp / displacement)
- `S_FreeLens` — shader (image-space pass)
- `S_FreezeFrame` — engine (multi-frame temporal)
- `S_Gamma` — shader (color grade)
- `S_GetFrame` — engine (multi-frame temporal)
- `S_Glare` — shader (light / glow pass)
- `S_Glint` — shader (light / glow pass)
- `S_GlintRainbow` — shader (light / glow pass)
- `S_Glow` — shader (light / glow pass)
- `S_GlowAura` — shader (light / glow pass)
- `S_GlowDarks` — shader (light / glow pass)
- `S_GlowDist` — shader (light / glow pass)
- `S_GlowEdges` — shader (light / glow pass)
- `S_GlowNoise` — shader (light / glow pass)
- `S_GlowOrthicon` — shader (light / glow pass)
- `S_GlowRainbow` — shader (light / glow pass)
- `S_GlowRings` — shader (light / glow pass)
- `S_Gradient` — shader (color grade)
- `S_GradientMulti` — shader (color grade)
- `S_GradientRadial` — shader (color grade)
- `S_Grain` — shader (stylize pass)
- `S_GrainRemove` — shader (blur / detail pass)
- `S_GrainStatic` — shader (stylize pass)
- `S_Grid` — shader (stylize pass)
- `S_Grunge` — shader (procedural texture)
- `S_Halation` — shader (light / glow pass)
- `S_HalfTone` — shader (stylize pass)
- `S_HalfToneColor` — shader (stylize pass)
- `S_HalfToneRings` — shader (stylize pass)
- `S_Hotspots` — shader (light / glow pass)
- `S_HueSatBright` — shader (color grade)
- `S_HyperPull` — shader (transition pass)
- `S_HyperPush` — shader (transition pass)
- `S_InfiniteZoom` — shader (warp / displacement)
- `S_Invert` — shader (color grade)
- `S_JitterFrames` — engine (multi-frame temporal)
- `S_JpegDamage` — shader (stylize pass)
- `S_KaleidoDiamonds` — shader (warp / displacement)
- `S_KaleidoOct` — shader (warp / displacement)
- `S_KaleidoSquares` — shader (warp / displacement)
- `S_KaleidoTriangles` — shader (warp / displacement)
- `S_KaleidoPolar` — shader (warp / displacement)
- `S_KaleidoRadial` — shader (warp / displacement)
- `S_LaserBeam` — shader (light / glow pass)
- `S_Layer` — native (host layer / color management)
- `S_LensFlare` — shader (light / glow pass)
- `S_LensFlareAutoTrack` — engine (tracking + flare)
- `S_Light3D` — engine (3D/parallax transform)
- `S_LightLeak` — shader (light / glow pass)
- `S_Luna` — shader (light / glow pass)
- `S_MathOps` — shader (image-space pass)
- `S_MatteOps` — shader (image-space pass)
- `S_MatteOpsComp` — shader (image-space pass)
- `S_Median` — shader (blur / detail pass)
- `S_MochaWhip` — engine (3D/parallax transform)
- `S_Monochrome` — shader (color grade)
- `S_Mosaic` — shader (warp / displacement)
- `S_MotionDetect` — engine (multi-frame temporal)
- `S_MultiTone` — shader (color grade)
- `S_MuzzleFlash` — shader (light / glow pass)
- `S_NearestColor` — engine (multi-frame temporal)
- `S_NightSky` — shader (light / glow pass)
- `S_OCIOTransform` — native (host layer / color management)
- `S_ParallaxStrips` — engine (3D/parallax transform)
- `S_ParallaxStripsTransition` — engine (3D/parallax transform)
- `S_PixelMosh` — shader (image-space pass)
- `S_PixelSort` — shader (image-space pass)
- `S_Posterize` — shader (color grade)
- `S_PrismLens` — shader (warp / displacement)
- `S_PseudoColor` — shader (color grade)
- `S_PsykoBlobs` — shader (procedural texture)
- `S_PsykoStripes` — shader (procedural texture)
- `S_QuadTone` — shader (color grade)
- `S_RackDefocus` — shader (blur / detail pass)
- `S_RackDfComp` — shader (blur / detail pass)
- `S_RandomEdits` — engine (multi-frame temporal)
- `S_Rays` — shader (light / glow pass)
- `S_RepairFrames` — engine (multi-frame temporal)
- `S_Retime` — engine (multi-frame temporal)
- `S_ReverseClip` — engine (multi-frame temporal)
- `S_ReverseEdits` — engine (multi-frame temporal)
- `S_RomanTile` — shader (warp / displacement)
- `S_ScanLines` — shader (stylize pass)
- `S_ScanLinesMono` — shader (stylize pass)
- `S_Shake` — engine (per-frame transform)
- `S_Shape` — shader (stylize pass)
- `S_Sharpen` — shader (blur / detail pass)
- `S_ShowBadColors` — shader (color grade)
- `S_Sketch` — shader (stylize pass)
- `S_SoftFocus` — shader (blur / detail pass)
- `S_Solarize` — shader (color grade)
- `S_Sparkles` — shader (light / glow pass)
- `S_SparklesColor` — shader (light / glow pass)
- `S_SpotLight` — shader (light / glow pass)
- `S_Streaks` — shader (light / glow pass)
- `S_StretchFrameEdges` — shader (image-space pass)
- `S_StripSlide` — engine (3D/parallax transform)
- `S_StripSlideTransition` — engine (3D/parallax transform)
- `S_Swish3D` — engine (3D/parallax transform)
- `S_SwishPan` — engine (3D/parallax transform)
- `S_TVChannelChange` — shader (transition pass)
- `S_TVDamage` — shader (stylize pass)
- `S_TextureCells` — shader (procedural texture)
- `S_TextureChromaSpiral` — shader (procedural texture)
- `S_TextureFlux` — shader (procedural texture)
- `S_TextureFolded` — shader (procedural texture)
- `S_TextureLoops` — shader (procedural texture)
- `S_TextureMicro` — shader (procedural texture)
- `S_TextureMoire` — shader (procedural texture)
- `S_TextureNeurons` — shader (procedural texture)
- `S_TextureNoiseEmboss` — shader (procedural texture)
- `S_TextureNoisePaint` — shader (procedural texture)
- `S_TexturePlasma` — shader (procedural texture)
- `S_TextureRidges` — shader (procedural texture)
- `S_TextureSpots` — shader (procedural texture)
- `S_TextureTiles` — shader (procedural texture)
- `S_TextureWeave` — shader (procedural texture)
- `S_Threshold` — shader (color grade)
- `S_TileScramble` — shader (warp / displacement)
- `S_TimeAverage` — engine (multi-frame temporal)
- `S_TimeDisplace` — engine (multi-frame temporal)
- `S_TimeSlice` — engine (multi-frame temporal)
- `S_TimeWarpRGB` — engine (multi-frame temporal)
- `S_Tint` — shader (color grade)
- `S_Trails` — engine (multi-frame temporal)
- `S_TrailsDiffuse` — engine (multi-frame temporal)
- `S_Transition` — engine (effect graph)
- `S_TriTone` — shader (color grade)
- `S_UltraGlow` — shader (light / glow pass)
- `S_UltraGrain` — shader (stylize pass)
- `S_UltraZap` — shader (image-space pass)
- `S_VHSDamage` — shader (stylize pass)
- `S_Vignette` — shader (stylize pass)
- `S_VintageColor2Strip` — shader (color grade)
- `S_VintageColor3Strip` — shader (color grade)
- `S_WarpBubble` — shader (warp / displacement)
- `S_WarpBubble2` — shader (warp / displacement)
- `S_WarpChroma` — shader (warp / displacement)
- `S_WarpCornerPin` — shader (warp / displacement)
- `S_WarpDrops` — shader (warp / displacement)
- `S_WarpFishEye` — shader (warp / displacement)
- `S_WarpMagnify` — shader (warp / displacement)
- `S_WarpPerspective` — shader (warp / displacement)
- `S_WarpPolar` — shader (warp / displacement)
- `S_WarpPuddle` — shader (warp / displacement)
- `S_WarpPuff` — shader (warp / displacement)
- `S_WarpRepeat` — shader (warp / displacement)
- `S_WarpTransform` — shader (warp / displacement)
- `S_WarpVortex` — shader (warp / displacement)
- `S_WarpWaves` — shader (warp / displacement)
- `S_WarpWaves2` — shader (warp / displacement)
- `S_WhipLash` — engine (3D/parallax transform)
- `S_WipeBlobs` — shader (transition pass)
- `S_WipeBubble` — shader (transition pass)
- `S_WipeCells` — shader (transition pass)
- `S_WipeChecker` — shader (transition pass)
- `S_WipeCircle` — shader (transition pass)
- `S_WipeClock` — shader (transition pass)
- `S_WipeClouds` — shader (transition pass)
- `S_WipeDiffuse` — shader (transition pass)
- `S_WipeDots` — shader (transition pass)
- `S_WipeDoubleWedge` — shader (transition pass)
- `S_WipeFlux` — shader (transition pass)
- `S_WipeFourWedges` — shader (transition pass)
- `S_WipeLine` — shader (transition pass)
- `S_WipeMoire` — shader (transition pass)
- `S_WipePixelate` — shader (transition pass)
- `S_WipePlasma` — shader (transition pass)
- `S_WipePointalize` — shader (transition pass)
- `S_WipeRectangle` — shader (transition pass)
- `S_WipeRings` — shader (transition pass)
- `S_WipeStar` — shader (transition pass)
- `S_WipeStripes` — shader (transition pass)
- `S_WipeTiles` — shader (transition pass)
- `S_WipeWeave` — shader (transition pass)
- `S_WipeWedge` — shader (transition pass)
- `S_ZBlur` — engine (depth-aware multi-pass)
- `S_ZComp` — engine (depth-aware multi-pass)
- `S_ZConvolve` — engine (depth-aware multi-pass)
- `S_ZDefocus` — engine (depth-aware multi-pass)
- `S_ZFogExponential` — engine (depth-aware multi-pass)
- `S_ZFogLinear` — engine (depth-aware multi-pass)
- `S_ZGlow` — engine (depth-aware multi-pass)
- `S_Zap` — shader (light / glow pass)
- `S_ZapFrom` — shader (light / glow pass)
- `S_ZapTo` — shader (light / glow pass)
- `S_Zebrafy` — shader (color grade)
- `S_ZebrafyColor` — shader (color grade)

## After Effects built-in

207 effects from the After Effects Effects Reference, grouped by the menu category. This includes the ten effects in the Obsolete category because they are still part of the built-in set; they are marked in the list. It also includes the bundled CINEWARE, Synthetic Aperture Color Finesse, mocha shape and the Audio/Expression Controls categories, because they appear in the AE Effects menu.

### 3D Channel (7)

- 3D Channel Extract — native (3D channel data)
- Depth Matte — native (3D channel data)
- Depth of Field — shader (image-space pass)
- EXtractoR — native (3D channel data)
- Fog 3D — shader (depth-based fog)
- ID Matte — native (3D channel data)
- IDentifier — native (3D channel data)

### Audio (10)

- Backwards — native (audio DSP)
- Bass & Treble — native (audio DSP)
- Delay — native (audio DSP)
- Flange & Chorus — native (audio DSP)
- High-Low Pass — native (audio DSP)
- Modulator — native (audio DSP)
- Parametric EQ — native (audio DSP)
- Reverb — native (audio DSP)
- Stereo Mixer — native (audio DSP)
- Tone — native (audio DSP)

### Blur & Sharpen (12)

- Bilateral Blur — shader (multi-pass blur)
- Camera Lens Blur — shader (multi-pass blur)
- Camera-Shake Deblur — engine (temporal / multi-frame analysis)
- Channel Blur — shader (multi-pass blur)
- Compound Blur — shader (multi-pass blur)
- Directional Blur — shader (multi-pass blur)
- Fast Box Blur — shader (multi-pass blur)
- Gaussian Blur — shader (multi-pass blur)
- Radial Blur — shader (multi-pass blur)
- Sharpen — shader (multi-pass blur)
- Smart Blur — shader (multi-pass blur)
- Unsharp Mask — shader (multi-pass blur)

### Channel (12)

- Arithmetic — shader (image-space pass)
- Blend — shader (image-space pass)
- Calculations — shader (image-space pass)
- Channel Combiner — shader (image-space pass)
- Compound Arithmetic — shader (image-space pass)
- Invert — shader (image-space pass)
- Minimax — shader (image-space pass)
- Remove Color Matting — shader (image-space pass)
- Set Channels — shader (image-space pass)
- Set Matte — shader (image-space pass)
- Shift Channels — shader (image-space pass)
- Solid Composite — shader (image-space pass)

### CINEMA 4D (1)

- CINEWARE — engine (CINEMA 4D bridge)

### Color Correction (30)

- Auto Color — engine (temporal / multi-frame analysis)
- Auto Contrast — engine (temporal / multi-frame analysis)
- Auto Levels — engine (temporal / multi-frame analysis)
- Black & White — shader (per-pixel color)
- Brightness & Contrast — shader (per-pixel color)
- Broadcast Colors — shader (per-pixel color)
- Change Color — shader (per-pixel color)
- Change to Color — shader (per-pixel color)
- Channel Mixer — shader (per-pixel color)
- Color Balance — shader (per-pixel color)
- Color Balance (HLS) — shader (per-pixel color)
- Color Link — shader (per-pixel color)
- Color Stabilizer — engine (temporal / multi-frame analysis)
- Colorama — shader (per-pixel color)
- Curves — shader (per-pixel color)
- Equalize — shader (per-pixel color)
- Exposure — shader (per-pixel color)
- Gamma/Pedestal/Gain — shader (per-pixel color)
- Hue/Saturation — shader (per-pixel color)
- Leave Color — shader (per-pixel color)
- Levels — shader (per-pixel color)
- Levels (Individual Controls) — shader (per-pixel color)
- Lumetri Color — shader (per-pixel color)
- Photo Filter — shader (per-pixel color)
- PS Arbitrary Map — shader (per-pixel color)
- Selective Color — shader (per-pixel color)
- Shadow/Highlight — shader (per-pixel color)
- Tint — shader (per-pixel color)
- Tritone — shader (per-pixel color)
- Vibrance — shader (per-pixel color)

### Distort (23)

- Bezier Warp — native (interactive tool / host composite)
- Bulge — shader (warp / displacement)
- Corner Pin — shader (warp / displacement)
- Detail-preserving Upscale — engine (temporal / multi-frame analysis)
- Displacement Map — shader (warp / displacement)
- Liquify — native (interactive tool / host composite)
- Magnify — shader (warp / displacement)
- Mesh Warp — native (interactive tool / host composite)
- Mirror — shader (warp / displacement)
- Offset — shader (warp / displacement)
- Optics Compensation — shader (warp / displacement)
- Polar Coordinates — shader (warp / displacement)
- Reshape — native (interactive tool / host composite)
- Ripple — shader (warp / displacement)
- Rolling Shutter Repair — engine (temporal / multi-frame analysis)
- Smear — shader (warp / displacement)
- Spherize — shader (warp / displacement)
- Transform — native (interactive tool / host composite)
- Turbulent Displace — shader (warp / displacement)
- Twirl — shader (warp / displacement)
- Warp — shader (warp / displacement)
- Warp Stabilizer VFX — engine (tracking / stabilization)
- Wave Warp — shader (warp / displacement)

### Expression Controls (8)

- 3D Point Control — native (parameter rig)
- Angle Control — native (parameter rig)
- Checkbox Control — native (parameter rig)
- Color Control — native (parameter rig)
- Dropdown Control — native (parameter rig)
- Layer Control — native (parameter rig)
- Point Control — native (parameter rig)
- Slider Control — native (parameter rig)

### Generate (21)

- 4-Color Gradient — shader (procedural render)
- Advanced Lightning — shader (procedural render)
- Audio Spectrum — engine (audio analysis)
- Audio Waveform — engine (audio analysis)
- Beam — shader (procedural render)
- Cell Pattern — shader (procedural render)
- Checkerboard — shader (procedural render)
- Circle — shader (procedural render)
- Ellipse — shader (procedural render)
- Eyedropper Fill — shader (procedural render)
- Fill — shader (procedural render)
- Fractal — shader (procedural render)
- Gradient Ramp — shader (procedural render)
- Grid — shader (procedural render)
- Lens Flare — shader (procedural render)
- Paint Bucket — native (interactive tool / host composite)
- Radio Waves — shader (procedural render)
- Scribble — native (interactive tool / host composite)
- Stroke — native (interactive tool / host composite)
- Vegas — native (interactive tool / host composite)
- Write-on — native (interactive tool / host composite)

### Keying (9)

- Advanced Spill Suppressor — shader (key / matte)
- Color Difference Key — shader (key / matte)
- Color Range — shader (key / matte)
- Difference Matte — shader (key / matte)
- Extract — shader (key / matte)
- Inner/Outer Key — shader (key / matte)
- Key Cleaner — native (interactive tool / host composite)
- Keylight (1.2) — native (interactive tool / host composite)
- Linear Color Key — shader (key / matte)

### Matte (5)

- Matte Choker — shader (matte processing)
- mocha shape — native (interactive tool / host composite)
- Refine Hard Matte — native (interactive tool / host composite)
- Refine Soft Matte — native (interactive tool / host composite)
- Simple Choker — shader (matte processing)

### Noise & Grain (11)

- Add Grain — engine (temporal / multi-frame analysis)
- Dust & Scratches — shader (noise)
- Fractal Noise — shader (noise)
- Match Grain — engine (temporal / multi-frame analysis)
- Median — shader (noise)
- Noise — shader (noise)
- Noise Alpha — shader (noise)
- Noise HLS — shader (noise)
- Noise HLS Auto — shader (noise)
- Remove Grain — engine (temporal / multi-frame analysis)
- Turbulent Noise — shader (noise)

### Perspective (6)

- 3D Camera Tracker — engine (tracking / stabilization)
- 3D Glasses — shader (2.5D composite)
- Bevel Alpha — shader (2.5D composite)
- Bevel Edges — shader (2.5D composite)
- Drop Shadow — shader (2.5D composite)
- Radial Shadow — shader (2.5D composite)

### Simulation (6)

- Card Dance — engine (particle / simulation)
- Caustics — engine (particle / simulation)
- Foam — engine (particle / simulation)
- Particle Playground — engine (particle / simulation)
- Shatter — engine (particle / simulation)
- Wave World — engine (particle / simulation)

### Stylize (14)

- Brush Strokes — shader (stylize pass)
- Cartoon — shader (stylize pass)
- Color Emboss — shader (stylize pass)
- Emboss — shader (stylize pass)
- Find Edges — shader (stylize pass)
- Glow — shader (stylize pass)
- Mosaic — shader (stylize pass)
- Motion Tile — shader (stylize pass)
- Posterize — shader (stylize pass)
- Roughen Edges — shader (stylize pass)
- Scatter — shader (stylize pass)
- Strobe Light — engine (temporal / 3D transition)
- Texturize — shader (stylize pass)
- Threshold — shader (stylize pass)

### Synthetic Aperture (1)

- SA Color Finesse 3 — native (bundled host plug-in)

### Text (2)

- Numbers — native (text engine)
- Timecode — native (text engine)

### Time (6)

- Echo — engine (multi-frame temporal)
- Pixel Motion Blur — engine (multi-frame temporal)
- Posterize Time — engine (multi-frame temporal)
- Time Difference — engine (multi-frame temporal)
- Time Displacement — engine (multi-frame temporal)
- Timewarp — engine (multi-frame temporal)

### Transition (7)

- Block Dissolve — shader (wipe / transition)
- Card Wipe — engine (temporal / 3D transition)
- Gradient Wipe — shader (wipe / transition)
- Iris Wipe — shader (wipe / transition)
- Linear Wipe — shader (wipe / transition)
- Radial Wipe — shader (wipe / transition)
- Venetian Blinds — shader (wipe / transition)

### Utility (6)

- Apply Color LUT — native (color management / LUT)
- Cineon Converter — native (color management / LUT)
- Color Profile Converter — native (color management / LUT)
- Grow Bounds — native (color management / LUT)
- HDR Compander — native (color management / LUT)
- HDR Highlight Compression — native (color management / LUT)

### Obsolete (10)

- Basic 3D (obsolete) — shader (legacy image pass)
- Basic Text (obsolete) — native (legacy text engine)
- Color Key (obsolete) — shader (legacy image pass)
- Fast Blur (Legacy) (obsolete) — shader (legacy image pass)
- Gaussian Blur (Legacy) (obsolete) — shader (legacy image pass)
- Lightning (obsolete) — shader (legacy image pass)
- Luma Key (obsolete) — shader (legacy image pass)
- Path Text (obsolete) — native (legacy text engine)
- Reduce Interlace Flicker (obsolete) — shader (legacy image pass)
- Spill Suppressor (obsolete) — shader (legacy image pass)

## CyCoreFX HD

75 effects from CycoreFX HD 1.8.9. The four legacy effects are included so the list matches the official 75-effect package; the current menu exposes 71. Native equivalents and key controls for every entry are in `docs/cycore-effects.json`.

### Blur & Sharpen (4)

- CC Cross Blur — shader (multi-pass blur); closest native: Directional Blur, Gaussian Blur
- CC Radial Blur — shader (multi-pass blur); closest native: Radial Blur
- CC Radial Fast Blur — shader (multi-pass blur); closest native: Radial Blur, Fast Box Blur
- CC Vector Blur — shader (multi-pass blur); closest native: Displacement Map, Directional Blur

### Channel (1)

- CC Composite — native (layer composite); closest native: Blend, Set Matte

### Color Correction (4)

- CC Color Neutralizer — shader (per-pixel color); closest native: Color Balance, Auto Color
- CC Color Offset — shader (per-pixel color); closest native: Shift Channels, Channel Mixer
- CC Kernel — shader (3x3 convolution); closest native: none
- CC Toner — shader (per-pixel color); closest native: Tint, Tritone

### Distort (14)

- CC Bend It — shader (warp / displacement); closest native: Bezier Warp, Wave Warp
- CC Bender — shader (warp / displacement); closest native: Bezier Warp, Wave Warp
- CC Blobbylize — shader (warp / displacement); closest native: Liquify, Displacement Map
- CC Flo Motion — shader (warp / displacement); closest native: Liquify, Mesh Warp
- CC Griddler — shader (warp / displacement); closest native: Motion Tile, Grid
- CC Lens — shader (warp / displacement); closest native: Bulge, Spherize
- CC Page Turn — engine (3D page mesh); closest native: Card Wipe, Basic 3D
- CC Power Pin — shader (warp / displacement); closest native: Corner Pin
- CC Ripple Pulse — shader (warp / displacement); closest native: Ripple
- CC Slant — shader (warp / displacement); closest native: Transform
- CC Smear — shader (warp / displacement); closest native: Smear
- CC Split — shader (warp / displacement); closest native: Liquify, Offset
- CC Split 2 — shader (warp / displacement); closest native: Liquify, Offset
- CC Tiler — shader (warp / displacement); closest native: Motion Tile

### Generate (5)

- CC Glue Gun — shader (procedural stroke + lighting); closest native: Vegas, Stroke
- CC Light Burst 2.5 — shader (procedural light); closest native: Glow, Lens Flare
- CC Light Rays — shader (procedural light); closest native: Glow, Lens Flare
- CC Light Sweep — shader (procedural light); closest native: Lens Flare, Gradient Ramp
- CC Threads — shader (procedural pattern); closest native: Wave Warp, Turbulent Displace

### Keying (1)

- CC Simple Wire Removal — shader (inpaint / key); closest native: Dust & Scratches, Median

### Perspective (4)

- CC Cylinder — engine (3D projection / lighting); closest native: Basic 3D, Spherize
- CC Environment — engine (3D projection / lighting); closest native: none
- CC Sphere — engine (3D projection / lighting); closest native: Spherize, Basic 3D
- CC Spotlight — engine (3D projection / lighting); closest native: Radial Shadow

### Simulation (16)

- CC Ball Action — engine (particle / simulation); closest native: Shatter, Card Dance
- CC Bubbles — engine (particle / simulation); closest native: Foam, Particle Playground
- CC Drizzle — engine (particle / simulation); closest native: Liquify, Ripple
- CC Hair — engine (particle / simulation); closest native: Stroke, Vegas
- CC Mr. Mercury — engine (particle / simulation); closest native: Liquify, Particle Playground
- CC Particle Systems II — engine (particle / simulation); closest native: Particle Playground
- CC Particle World — engine (particle / simulation); closest native: Particle Playground, Card Dance
- CC Pixel Polly — engine (particle / simulation); closest native: Shatter
- CC Rain — engine (particle / simulation); closest native: Particle Playground, Fractal Noise
- CC Rainfall — engine (particle / simulation); closest native: Particle Playground, Fractal Noise
- CC Scatterize — shader (image-space pass); closest native: Scatter
- CC Snow — engine (particle / simulation); closest native: Particle Playground, Fractal Noise
- CC Snowfall — engine (particle / simulation); closest native: Particle Playground, Fractal Noise
- CC Star Burst — engine (particle / simulation); closest native: Particle Playground, Shatter
- CC PS Classic (legacy) — engine (particle / simulation); closest native: Particle Playground
- CC PS LE Classic (legacy) — engine (particle / simulation); closest native: Particle Playground

### Stylize (11)

- CC Block Load — shader (stylize pass); closest native: Block Dissolve
- CC Burn Film — shader (stylize pass); closest native: Gradient Wipe, Glow
- CC Glass — shader (stylize pass); closest native: Displacement Map, Turbulent Displace
- CC HexTile — shader (stylize pass); closest native: Grid, Motion Tile
- CC Kaleida — shader (stylize pass); closest native: Mirror, Polar Coordinates
- CC Mr. Smoothie — shader (stylize pass); closest native: Smart Blur, Median
- CC Plastic — shader (stylize pass); closest native: Bevel Alpha, Drop Shadow
- CC RepeTile — shader (stylize pass); closest native: Motion Tile
- CC Threshold — shader (stylize pass); closest native: Threshold
- CC Threshold RGB — shader (stylize pass); closest native: Threshold, Shift Channels
- CC Vignette — shader (stylize pass); closest native: Gradient Ramp, Curves

### Time (4)

- CC Force Motion Blur — engine (multi-frame temporal); closest native: Pixel Motion Blur
- CC Time Blend (legacy) — engine (multi-frame temporal); closest native: Echo
- CC Time Blend FX (legacy) — engine (multi-frame temporal); closest native: Echo, Time Displacement
- CC Wide Time — engine (multi-frame temporal); closest native: Echo

### Transition (10)

- CC Glass Wipe — shader (wipe / transition); closest native: Gradient Wipe, Displacement Map
- CC Grid Wipe — shader (wipe / transition); closest native: Linear Wipe, Venetian Blinds
- CC Image Wipe — shader (wipe / transition); closest native: Gradient Wipe
- CC Jaws — shader (wipe / transition); closest native: Linear Wipe, Venetian Blinds
- CC Light Wipe — shader (wipe / transition); closest native: Gradient Wipe, Glow
- CC Line Sweep — shader (wipe / transition); closest native: Linear Wipe
- CC Radial Scale Wipe — shader (wipe / transition); closest native: Radial Wipe, Iris Wipe
- CC Scale Wipe — shader (wipe / transition); closest native: Iris Wipe, Transform
- CC Twister — shader (wipe / transition); closest native: Twirl
- CC WarpoMatic — shader (wipe / transition); closest native: Mesh Warp, Liquify

### Utility (1)

- CC Overbrights — shader (image-space pass); closest native: HDR Highlight Compression, Levels

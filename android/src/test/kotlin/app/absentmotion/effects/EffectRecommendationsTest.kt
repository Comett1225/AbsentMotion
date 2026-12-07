package app.absentmotion.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EffectRecommendationsTest {
    private val catalog = EffectCatalog.parse { File("../shared/assets/effects", it).inputStream() }
    private val photo = EffectRecommendationTarget(EffectTargetKind.Photo)
    private val text = EffectRecommendationTarget(EffectTargetKind.Text)

    private fun rank(
        vararg targets: EffectRecommendationTarget,
        recent: List<String> = emptyList(),
        favourites: Set<String> = emptySet(),
        definitions: List<EffectDefinition> = catalog.definitions,
        habits: EffectHabits = EffectHabits(),
        now: Long = Day * 100,
    ) = recommendedEffects(definitions, targets.toList(), recent, favourites, habits, now).map { it.key }

    private val Day = 24L * 60 * 60 * 1000
    private fun EffectHabits.use(kind: EffectTargetKind, id: String, times: Int, at: Long = Day * 100) =
        (1..times).fold(this) { h, _ -> h.used(listOf(kind), "absent.$id", at) }

    @Test fun whatYouUseOnAKindOfLayerComesFirstButOnlyForThatKind() {
        val habits = EffectHabits().use(EffectTargetKind.Text, "rgbsplit", 4)
        assertEquals("rgbsplit", rank(text, habits = habits).first())
        assertTrue("rgbsplit" !in rank(photo, habits = habits))
        assertEquals(listOf("glow", "texttransform", "pulseopacity"), rank(text, habits = EffectHabits().use(EffectTargetKind.Text, "rgbsplit", 1)))
        assertTrue("rgbsplit" !in rank(text.copy(effects = setOf("absent.rgbsplit")), habits = habits))
    }

    @Test fun habitsTakeAtMostTwoPlacesAndTheClipStillGetsWhatFitsIt() {
        val habits = EffectHabits().use(EffectTargetKind.Video, "rgbsplit", 6).use(EffectTargetKind.Video, "pixelate", 5).use(EffectTargetKind.Video, "mirror", 4)
        val green = EffectRecommendationTarget(EffectTargetKind.Video, look = MediaLook(screen = ScreenColor.Green))
        val row = rank(green, habits = habits)
        assertEquals(3, row.size)
        assertEquals(2, row.count { it in setOf("rgbsplit", "pixelate", "mirror") })
        assertTrue("chromakey" in row)
    }

    @Test fun oldHabitsFadeAndSkippedSuggestionsGiveOthersAChance() {
        val old = EffectHabits().use(EffectTargetKind.Photo, "rgbsplit", 4, at = 0L)
        assertTrue("rgbsplit" !in rank(photo, habits = old, now = Day * 300))
        val fresh = EffectHabits().use(EffectTargetKind.Photo, "rgbsplit", 3)
        assertEquals("rgbsplit", rank(photo, habits = fresh).first())
        val ignored = (1..3).fold(fresh) { h, _ -> h.ignored(listOf(EffectTargetKind.Photo), listOf("absent.rgbsplit")) }
        assertTrue("rgbsplit" !in rank(photo, habits = ignored).take(1))
        assertEquals("rgbsplit", rank(photo, habits = ignored.used(listOf(EffectTargetKind.Photo), "absent.rgbsplit", Day * 100)).first())
    }

    @Test fun habitsSurviveSavingAndBadDataIsIgnored() {
        val habits = EffectHabits().use(EffectTargetKind.Shape, "mirror", 2).ignored(listOf(EffectTargetKind.Shape), listOf("absent.mirror"))
        val back = EffectHabits.decode(habits.encode())
        assertEquals(habits.uses, back.uses)
        assertTrue(EffectHabits.decode("not json").uses.isEmpty())
        assertTrue(EffectHabits.decode(null).uses.isEmpty())
    }

    @Test fun newShowsOnlyTheLatestMinorLine() {
        assertEquals(setOf("5.3.0", "5.3.1"), newestLine(listOf("5.0.0", "5.2.3", "5.3.0", "5.3.1", "4.4.0")))
        assertEquals(setOf("5.4.0"), newestLine(listOf("5.3.0", "5.3.2", "5.4.0")))
        assertEquals(setOf("5.10.0"), newestLine(listOf("5.9.0", "5.10.0")))
        assertEquals(setOf("bumpmap2", "lightsweep", "sshake", "sduotone", "sglow", "semboss", "sblur", "sblurdirectional", "ccradialfastblur", "stiltshift", "cccrossblur", "srackdefocus", "ccvectorblur", "swarpvortex", "sturbulentdisplace", "cclens", "swarppolar", "opticscompensation", "sglint", "tritone", "cclightburst", "srays", "sbleachbypass", "sflicker", "fractalnoise", "svignette", "szap", "saura", "sgrid", "cclightsweep", "sinfinitezoom", "ccpageturn", "sedgerays", "ssharpen", "schromablur", "sglowedges", "ssparkles", "shuesatbright", "cctoner", "scontrast", "scolorize", "ccthresholdrgb", "sgamma", "slevels", "sexposure", "sdirectionalblur", "sradialblur", "swarpchroma", "sstrobe", "sdust", "sscratches", "srgbnoise", "sdissolveblur", "sdissolveshake", "sswish3d", "linearwipe", "sradialwipe", "venetianblinds", "sdissolveflash", "cardwipe", "ccdropshadow", "bevelalpha", "sdeepshadow", "basic3d", "sextract", "sfilmeffect", "sscanlines", "szebra", "cckaleida", "sedecolorize", "ccrepetile", "ccspotlight", "cornerpin", "ccsphere", "cccylinder", "chromakeyae", "spillsuppressor", "lumakeyae", "mattechokerae", "setmatteae", "roughenedgesae", "cartoonae", "glassae", "ccballaction", "radiowaves", "cloudsae", "cellpattern", "unsharpmaskae", "sdeband", "shiftchannelsae", "invertae", "alphalevels", "channelblur", "transformae", "autocontrastae", "zblurae", "timereverse", "sapphire_advanceddefocus", "sapphire_aurora", "sapphire_autopaint", "sapphire_bandpass", "sapphire_beauty", "sapphire_blurchannels", "sapphire_blurchroma", "sapphire_blurmocurves", "sapphire_blurmotion", "sapphire_bokehlights", "sapphire_brushchalk", "sapphire_brushoil", "sapphire_cardflip", "sapphire_cartoonpaint", "sapphire_caustics", "sapphire_channelswitcher", "sapphire_clampchroma", "sapphire_cloudscolorsmooth", "sapphire_cloudsmultcolor", "sapphire_cloudsperspective", "sapphire_cloudspsyko", "sapphire_cloudsvortex", "sapphire_colorfuse", "sapphire_convolve", "sapphire_convolvecomp", "sapphire_crosshatch", "sapphire_cuttodissolve", "sapphire_defocusprism", "sapphire_diffuse", "sapphire_digitaldamage", "sapphire_dissolve", "sapphire_dissolveautopaint", "sapphire_dissolvebubble", "sapphire_dissolvedefocus", "sapphire_dissolvediffuse", "sapphire_dissolvedigitaldamage", "sapphire_dissolvedistort", "sapphire_dissolveedgerays", "sapphire_dissolvefilm", "sapphire_dissolveflashbulbs", "sapphire_dissolveglare", "sapphire_dissolveglint", "sapphire_dissolveglintrainbow", "sapphire_dissolveglow", "sapphire_dissolvelensflare", "sapphire_dissolvelightleak", "sapphire_dissolveluma", "sapphire_dissolvepixelmosh", "sapphire_dissolvepixelsort", "sapphire_dissolvepuddle", "sapphire_dissolverays", "sapphire_dissolvespeckle", "sapphire_dissolvestatic", "sapphire_dissolvetiles", "sapphire_dissolveultraglow", "sapphire_dissolvevortex", "sapphire_dissolvewaves", "sapphire_dissolvezap", "sapphire_distort", "sapphire_distortblur", "sapphire_distortchroma", "sapphire_distortrgb", "sapphire_dogvision", "sapphire_edgeawareblur", "sapphire_edgeblur", "sapphire_edgedetect", "sapphire_edgedetectdouble", "sapphire_edgeflash", "sapphire_edgesindirection", "sapphire_effect", "sapphire_embossdistort", "sapphire_embossglass", "sapphire_embossshiny", "sapphire_etching", "sapphire_feedback", "sapphire_feedbackbubble", "sapphire_feedbackdistort", "sapphire_fieldremove", "sapphire_filmburn", "sapphire_filmburntransition", "sapphire_filmdamage", "sapphire_filmroll", "sapphire_flashbulbs", "sapphire_flickermatch", "sapphire_flickermatchcolor", "sapphire_flickermatchmatte", "sapphire_flickermchmattecolor", "sapphire_flickerremove", "sapphire_flickerremovecolor", "sapphire_flickerremovematte", "sapphire_flickerrmmattecolor", "sapphire_fluttercut", "sapphire_flyseyecircles", "sapphire_flyseyehex", "sapphire_flyseyerect", "sapphire_freelens", "sapphire_freezeframe", "sapphire_getframe", "sapphire_glare", "sapphire_glintrainbow", "sapphire_glowaura", "sapphire_glowdarks", "sapphire_glowdist", "sapphire_glownoise", "sapphire_gloworthicon", "sapphire_glowrainbow", "sapphire_glowrings", "sapphire_gradient", "sapphire_gradientmulti", "sapphire_gradientradial", "sapphire_grain", "sapphire_grainremove", "sapphire_grainstatic", "sapphire_grunge", "sapphire_halation", "sapphire_halftone", "sapphire_halftonecolor", "sapphire_halftonerings", "sapphire_hotspots", "sapphire_hyperpull", "sapphire_hyperpush", "sapphire_jitterframes", "sapphire_jpegdamage", "sapphire_kaleidodiamonds", "sapphire_kaleidooct", "sapphire_kaleidopolar", "sapphire_kaleidoradial", "sapphire_kaleidosquares", "sapphire_kaleidotriangles", "sapphire_laserbeam", "sapphire_layer", "sapphire_lensflare", "sapphire_lensflareautotrack", "sapphire_light3d", "sapphire_lightleak", "sapphire_luna", "sapphire_mathops", "sapphire_matteops", "sapphire_matteopscomp", "sapphire_median", "sapphire_mochawhip", "sapphire_monochrome", "sapphire_mosaic", "sapphire_motiondetect", "sapphire_multitone", "sapphire_muzzleflash", "sapphire_nearestcolor", "sapphire_nightsky", "sapphire_ociotransform", "sapphire_parallaxstrips", "sapphire_parallaxstripstransition", "sapphire_pixelmosh", "sapphire_pixelsort", "sapphire_posterize", "sapphire_prismlens", "sapphire_pseudocolor", "sapphire_psykoblobs", "sapphire_psykostripes", "sapphire_quadtone", "sapphire_rackdfcomp", "sapphire_randomedits", "sapphire_repairframes", "sapphire_retime", "sapphire_reverseclip", "sapphire_reverseedits", "sapphire_romantile", "sapphire_scanlinesmono", "sapphire_shake", "sapphire_shape", "sapphire_showbadcolors", "sapphire_sketch", "sapphire_softfocus", "sapphire_solarize", "sapphire_sparkles", "sapphire_sparklescolor", "sapphire_streaks", "sapphire_stretchframeedges", "sapphire_stripslide", "sapphire_stripslidetransition", "sapphire_swish3d", "sapphire_swishpan", "sapphire_texturecells", "sapphire_texturechromaspiral", "sapphire_textureflux", "sapphire_texturefolded", "sapphire_textureloops", "sapphire_texturemicro", "sapphire_texturemoire", "sapphire_textureneurons", "sapphire_texturenoiseemboss", "sapphire_texturenoisepaint", "sapphire_textureplasma", "sapphire_textureridges", "sapphire_texturespots", "sapphire_texturetiles", "sapphire_textureweave", "sapphire_threshold", "sapphire_tilescramble", "sapphire_timeaverage", "sapphire_timedisplace", "sapphire_timeslice", "sapphire_timewarprgb", "sapphire_tint", "sapphire_trails", "sapphire_trailsdiffuse", "sapphire_transition", "sapphire_tvchannelchange", "sapphire_tvdamage", "sapphire_ultraglow", "sapphire_ultragrain", "sapphire_ultrazap", "sapphire_vhsdamage", "sapphire_vintagecolor2strip", "sapphire_vintagecolor3strip", "sapphire_warpbubble", "sapphire_warpbubble2", "sapphire_warpcornerpin", "sapphire_warpdrops", "sapphire_warpfisheye", "sapphire_warpmagnify", "sapphire_warpperspective", "sapphire_warppuddle", "sapphire_warppuff", "sapphire_warprepeat", "sapphire_warptransform", "sapphire_warpwaves", "sapphire_warpwaves2", "sapphire_whiplash", "sapphire_wipeblobs", "sapphire_wipebubble", "sapphire_wipecells", "sapphire_wipechecker", "sapphire_wipecircle", "sapphire_wipeclock", "sapphire_wipeclouds", "sapphire_wipediffuse", "sapphire_wipedots", "sapphire_wipedoublewedge", "sapphire_wipeflux", "sapphire_wipefourwedges", "sapphire_wipeline", "sapphire_wipemoire", "sapphire_wipepixelate", "sapphire_wipeplasma", "sapphire_wipepointalize", "sapphire_wiperectangle", "sapphire_wiperings", "sapphire_wipestar", "sapphire_wipestripes", "sapphire_wipetiles", "sapphire_wipeweave", "sapphire_wipewedge", "sapphire_zapfrom", "sapphire_zapto", "sapphire_zcomp", "sapphire_zconvolve", "sapphire_zdefocus", "sapphire_zebrafy", "sapphire_zebrafycolor", "sapphire_zfogexponential", "sapphire_zfoglinear", "sapphire_zglow", "ae_3dcameratracker", "ae_3dchannelextract", "ae_3dglasses", "ae_3dpointcontrol", "ae_4colorgradient", "ae_addgrain", "ae_advancedlightning", "ae_advancedspillsuppressor", "ae_anglecontrol", "ae_applycolorlut", "ae_arithmetic", "ae_audiospectrum", "ae_audiowaveform", "ae_autocolor", "ae_autolevels", "ae_backwards", "ae_basic3dobsolete", "ae_basictextobsolete", "ae_basstreble", "ae_beam", "ae_bevelalpha", "ae_beveledges", "ae_bezierwarp", "ae_bilateralblur", "ae_blackwhite", "ae_blend", "ae_blockdissolve", "ae_brightnesscontrast", "ae_broadcastcolors", "ae_brushstrokes", "ae_bulge", "ae_calculations", "ae_cameralensblur", "ae_camerashakedeblur", "ae_carddance", "ae_cardwipe", "ae_caustics", "ae_ccballaction", "ae_ccbender", "ae_ccbendit", "ae_ccblobbylize", "ae_ccblockload", "ae_ccbubbles", "ae_ccburnfilm", "ae_cccolorneutralizer", "ae_cccoloroffset", "ae_cccomposite", "ae_cccrossblur", "ae_cccylinder", "ae_ccdrizzle", "ae_ccenvironment", "ae_ccflomotion", "ae_ccforcemotionblur", "ae_ccglass", "ae_ccglasswipe", "ae_ccgluegun", "ae_ccgriddler", "ae_ccgridwipe", "ae_cchair", "ae_cchextile", "ae_ccimagewipe", "ae_ccjaws", "ae_cckaleida", "ae_cckernel", "ae_cclens", "ae_cclightburst25", "ae_cclightrays", "ae_cclightsweep", "ae_cclightwipe", "ae_cclinesweep", "ae_ccmrmercury", "ae_ccmrsmoothie", "ae_ccoverbrights", "ae_ccpageturn", "ae_ccparticlesystemsii", "ae_ccparticleworld", "ae_ccpixelpolly", "ae_ccplastic", "ae_ccpowerpin", "ae_ccpsclassiclegacy", "ae_ccpsleclassiclegacy", "ae_ccradialblur", "ae_ccradialfastblur", "ae_ccradialscalewipe", "ae_ccrain", "ae_ccrainfall", "ae_ccrepetile", "ae_ccripplepulse", "ae_ccscalewipe", "ae_ccscatterize", "ae_ccsimplewireremoval", "ae_ccslant", "ae_ccsmear", "ae_ccsnow", "ae_ccsnowfall", "ae_ccsphere", "ae_ccsplit", "ae_ccsplit2", "ae_ccspotlight", "ae_ccstarburst", "ae_ccthreads", "ae_ccthreshold", "ae_ccthresholdrgb", "ae_cctiler", "ae_cctimeblendfxlegacy", "ae_cctimeblendlegacy", "ae_cctoner", "ae_cctwister", "ae_ccvectorblur", "ae_ccvignette", "ae_ccwarpomatic", "ae_ccwidetime", "ae_cellpattern", "ae_changecolor", "ae_changetocolor", "ae_channelblur", "ae_channelcombiner", "ae_channelmixer", "ae_checkboxcontrol", "ae_checkerboard", "ae_cineonconverter", "ae_cineware", "ae_circle", "ae_colorama", "ae_colorbalance", "ae_colorbalancehls", "ae_colorcontrol", "ae_colordifferencekey", "ae_coloremboss", "ae_colorkeyobsolete", "ae_colorlink", "ae_colorprofileconverter", "ae_colorrange", "ae_colorstabilizer", "ae_compoundarithmetic", "ae_compoundblur", "ae_cornerpin", "ae_curves", "ae_delay", "ae_depthmatte", "ae_depthoffield", "ae_detailpreservingupscale", "ae_differencematte", "ae_displacementmap", "ae_dropdowncontrol", "ae_dustscratches", "ae_echo", "ae_ellipse", "ae_equalize", "ae_exposure", "ae_extract", "ae_extractor", "ae_eyedropperfill", "ae_fastblurlegacyobsolete", "ae_fastboxblur", "ae_fill", "ae_findedges", "ae_flangechorus", "ae_foam", "ae_fog3d", "ae_fractal", "ae_fractalnoise", "ae_gammapedestalgain", "ae_gaussianblur", "ae_gaussianblurlegacyobsolete", "ae_gradientramp", "ae_gradientwipe", "ae_growbounds", "ae_hdrcompander", "ae_hdrhighlightcompression", "ae_highlowpass", "ae_huesaturation", "ae_identifier", "ae_idmatte", "ae_innerouterkey", "ae_iriswipe", "ae_keycleaner", "ae_keylight12", "ae_layercontrol", "ae_leavecolor", "ae_lensflare", "ae_levelsindividualcontrols", "ae_lightningobsolete", "ae_linearcolorkey", "ae_liquify", "ae_lumakeyobsolete", "ae_lumetricolor", "ae_magnify", "ae_matchgrain", "ae_median", "ae_meshwarp", "ae_minimax", "ae_mirror", "ae_mochashape", "ae_modulator", "ae_mosaic", "ae_motiontile", "ae_noise", "ae_noisealpha", "ae_noisehls", "ae_noisehlsauto", "ae_numbers", "ae_offset", "ae_opticscompensation", "ae_paintbucket", "ae_parametriceq", "ae_particleplayground", "ae_pathtextobsolete", "ae_photofilter", "ae_pixelmotionblur", "ae_pointcontrol", "ae_polarcoordinates", "ae_posterize", "ae_posterizetime", "ae_psarbitrarymap", "ae_radialshadow", "ae_radiowaves", "ae_reduceinterlaceflickerobsolete", "ae_refinehardmatte", "ae_refinesoftmatte", "ae_removecolormatting", "ae_removegrain", "ae_reshape", "ae_reverb", "ae_ripple", "ae_rollingshutterrepair", "ae_sacolorfinesse3", "ae_scatter", "ae_scribble", "ae_selectivecolor", "ae_setchannels", "ae_shadowhighlight", "ae_shatter", "ae_simplechoker", "ae_slidercontrol", "ae_smartblur", "ae_smear", "ae_solidcomposite", "ae_spherize", "ae_spillsuppressorobsolete", "ae_stereomixer", "ae_strobelight", "ae_stroke", "ae_texturize", "ae_threshold", "ae_timecode", "ae_timedifference", "ae_timedisplacement", "ae_timewarp", "ae_tint", "ae_tone", "ae_tritone", "ae_turbulentnoise", "ae_twirl", "ae_vegas", "ae_venetianblinds", "ae_vibrance", "ae_warp", "ae_warpstabilizervfx", "ae_wavewarp", "ae_waveworld", "ae_writeon", "cycore_bender", "cycore_bendit", "cycore_blobbylize", "cycore_blockload", "cycore_bubbles", "cycore_burnfilm", "cycore_colorneutralizer", "cycore_coloroffset", "cycore_composite", "cycore_drizzle", "cycore_environment", "cycore_flomotion", "cycore_forcemotionblur", "cycore_glass", "cycore_glasswipe", "cycore_gluegun", "cycore_griddler", "cycore_gridwipe", "cycore_hair", "cycore_hextile", "cycore_imagewipe", "cycore_jaws", "cycore_kernel", "cycore_lightrays", "cycore_lightwipe", "cycore_linesweep", "cycore_mrmercury", "cycore_mrsmoothie", "cycore_overbrights", "cycore_particlesystemsii", "cycore_particleworld", "cycore_pixelpolly", "cycore_plastic", "cycore_powerpin", "cycore_psclassic", "cycore_psleclassic", "cycore_radialblur", "cycore_radialscalewipe", "cycore_rain", "cycore_rainfall", "cycore_ripplepulse", "cycore_scalewipe", "cycore_scatterize", "cycore_simplewireremoval", "cycore_slant", "cycore_smear", "cycore_snow", "cycore_snowfall", "cycore_split", "cycore_split2", "cycore_starburst", "cycore_threads", "cycore_threshold", "cycore_tiler", "cycore_timeblend", "cycore_timeblendfx", "cycore_twister", "cycore_vignette", "cycore_warpomatic", "cycore_widetime"
            ), catalog.definitions.filter(catalog::isNew).mapTo(HashSet()) { it.key })
    }

    @Test fun threeDifferentSuggestionsFitTheLayerWithNoHistory() {
        assertEquals(listOf("exposure", "sharpen", "vignette"), rank(photo))
        assertEquals(listOf("glow", "texttransform", "pulseopacity"), rank(text))
        assertEquals(listOf("directionalblur", "exposure", "sharpen"), rank(EffectRecommendationTarget(EffectTargetKind.Video, animated = true)))
        assertEquals(rank(photo), rank(photo, definitions = catalog.definitions.reversed()))
    }

    @Test fun recentAndFavouriteEffectsGiveContextualSuggestionsASmallBoost() {
        assertEquals("huesaturation", rank(photo, recent = listOf("absent.huesaturation")).first())
        assertEquals("brightnesscontrast", rank(photo, favourites = setOf("absent.brightnesscontrast")).first())
        assertEquals("glow", rank(text, recent = listOf("absent.exposure"), favourites = setOf("absent.exposure")).first())
        assertEquals("sharpen", rank(photo.copy(effects = setOf("absent.exposure"))).first())
    }

    @Test fun theRowSkipsAppliedHiddenAndUnavailableEffects() {
        val definitions = catalog.definitions.map {
            when (it.key) {
                "exposure" -> it.copy(status = "unsupported")
                "sharpen" -> it.copy(shortcut = "alias")
                else -> it
            }
        }
        val results = rank(photo.copy(effects = setOf("absent.vignette"), hiddenEffects = setOf("absent.huesaturation")), definitions = definitions)
        assertEquals(3, results.size)
        assertTrue(results.none { it in setOf("exposure", "sharpen", "vignette", "huesaturation") })
    }

    @Test fun mixedLayersSkipTextOnlyEffectsAndInactiveMotionDoesNotCount() {
        assertTrue(rank(photo, text).none { it.startsWith("text") })
        val video = EffectRecommendationTarget(EffectTargetKind.Video, effects = setOf("absent.oscillate"))
        assertEquals("directionalblur", rank(video).first())
        assertTrue("directionalblur" !in rank(video.copy(effects = emptySet(), hiddenEffects = video.effects)))
    }

    @Test fun aGreenScreenClipPutsChromaKeyFirst() {
        val green = MediaLook(screen = ScreenColor.Green)
        assertEquals("chromakey", rank(EffectRecommendationTarget(EffectTargetKind.Video, look = green)).first())
        assertEquals("chromakey", rank(photo.copy(look = MediaLook(screen = ScreenColor.Blue))).first())
        assertTrue("chromakey" !in rank(photo))
        assertTrue("chromakey" !in rank(photo.copy(look = green, effects = setOf("absent.chromakey"))))
    }

    @Test fun beatMarksShortClipsCutoutsAndDarkFootageGetTheEffectsTheyCallFor() {
        assertEquals("beatshake", rank(photo.copy(beats = true)).first())
        assertEquals(1, rank(photo.copy(beats = true)).count { it.startsWith("beat") })
        assertEquals("textshake", rank(text.copy(short = true)).first())
        assertEquals("autoshake", rank(EffectRecommendationTarget(EffectTargetKind.Shape, short = true)).first())
        assertTrue(rank(photo).none { it.startsWith("beat") || it.endsWith("shake") })
        assertEquals("dropshadow", rank(photo.copy(look = MediaLook(cutout = true))).first())
        assertEquals("exposure", rank(photo.copy(look = MediaLook(dark = true)), favourites = setOf("absent.huesaturation")).first())
    }

    @Test fun pixelsRevealGreenScreensCutoutsAndDarkFootageButNotLandscapes() {
        fun picture(pixel: (Int, Int) -> Int) = IntArray(40 * 30) { pixel(it % 40, it / 40) }
        val person = 0xffc89070.toInt()
        val screen = picture { x, y -> if (x in 14..25 && y in 6..29) person else 0xff00b140.toInt() }
        assertEquals(ScreenColor.Green, mediaLook(screen, 40, 30).screen)
        assertEquals(ScreenColor.Blue, mediaLook(picture { x, y -> if (x in 14..25 && y in 6..29) person else 0xff0047bb.toInt() }, 40, 30).screen)
        val landscape = picture { _, y -> if (y < 15) 0xff2a5ac8.toInt() else 0xff3c9a28.toInt() }
        assertEquals(null, mediaLook(landscape, 40, 30).screen)
        assertEquals(null, mediaLook(picture { _, _ -> 0xff648c3c.toInt() }, 40, 30).screen)
        assertTrue(mediaLook(picture { x, _ -> if (x < 10) 0 else person }, 40, 30).cutout)
        assertTrue(mediaLook(picture { _, _ -> 0xff1a1612.toInt() }, 40, 30).dark)
        assertTrue(!mediaLook(screen, 40, 30).dark && !mediaLook(screen, 40, 30).cutout)
        assertEquals(ScreenColor.Green, screenFromName("file:///clips/Dancer%20Green%20Screen%20(1).mp4"))
        assertEquals(null, screenFromName("file:///clips/greenery.jpg"))
    }

    @Test fun sparseCatalogsAndEmptySelectionsNeverInventResults() {
        assertTrue(rank().isEmpty())
        assertTrue(rank(photo, definitions = emptyList()).isEmpty())
        assertEquals(listOf("exposure"), rank(photo, definitions = listOf(catalog.find("absent.exposure")!!)))
    }
}

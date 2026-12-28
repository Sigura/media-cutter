package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombineTest {
    private fun video(w: Int, h: Int, frames: Int = 300, seconds: Double = 10.0, name: String = "v.mp4") =
        CombineInput(name, CombineKind.VIDEO, w, h, frames, (seconds * 1e6).toLong(), "video/avc", 8_000_000, hasAudio = true)

    private fun gif(w: Int, h: Int, frames: Int = 50, seconds: Double = 5.0) =
        CombineInput("a.gif", CombineKind.GIF, w, h, frames, (seconds * 1e6).toLong(), "gif")

    private val portrait = video(1080, 1920)

    private fun sideWarnings(vararg inputs: CombineInput) = Combine.sideBySideWarnings(inputs.toList(), CombineRules())

    @Test
    fun threeEqualPortraitVideosAskWhichLayout() {
        val a = Combine.analyse(listOf(portrait, portrait, portrait))
        assertEquals(CombineChoice.Ask, a.choice)
        val best = a.sideBySide.best!!
        assertEquals(3240, best.width)
        assertEquals(1920, best.height)
        assertEquals(listOf(0, 1080, 2160), best.placements.map { it.x })
        assertEquals(emptyList<Loss>(), best.losses)
        assertEquals(0.0, best.score, 0.0)
    }

    @Test
    fun suggestedLayout() {
        assertEquals(Layout.SIDE_BY_SIDE, Combine.analyse(listOf(portrait, portrait, portrait)).suggested)
        assertEquals(Layout.ONE_AFTER_ANOTHER, Combine.analyse(listOf(portrait, video(1920, 1080), portrait)).suggested)
        assertEquals(null, Combine.analyse(listOf(portrait, gif(270, 480))).suggested)
        // Both lose something: side by side downscales two files a lot; one after another pads one, which costs less.
        val compare = Combine.analyse(listOf(portrait, portrait, video(608, 1080)))
        assertEquals(CombineChoice.Compare, compare.choice)
        assertTrue(compare.oneAfter.best!!.score < compare.sideBySide.best!!.score)
        assertEquals(Layout.ONE_AFTER_ANOTHER, compare.suggested)
    }

    @Test
    fun mixedKindsAreImpossible() {
        val a = Combine.analyse(listOf(portrait, gif(270, 480)))
        val c = a.choice as CombineChoice.Impossible
        assertTrue(c.reasons.contains("One after another: GIFs and videos can't be mixed"))
        assertTrue(c.reasons.contains("Side by side: GIFs and videos can't be mixed"))
    }

    @Test
    fun aLandscapeInputWarnsOnSideBySideAndSuggestsOneAfterAnother() {
        val a = Combine.analyse(listOf(portrait, video(1920, 1080), portrait))
        assertTrue(a.sideBySide.warnings.any { it.startsWith("file 2 is not portrait") })
        assertTrue(a.sideBySide.possible)
        assertEquals(CombineChoice.Compare, a.choice)
        assertEquals(Layout.ONE_AFTER_ANOTHER, a.suggested)
        // Its restriction is padding, not a blocker.
        assertTrue(a.oneAfter.possible)
        assertTrue(a.oneAfter.best!!.losses.any { it is Loss.Padding })
    }

    @Test
    fun portraitLimitIsExclusive() {
        // 0.85 wide per 1 high is not portrait; 2 × 0.85 = 1.7 is within 8 % of 16:9.
        assertTrue(sideWarnings(video(850, 1000), video(850, 1000)).any { it.startsWith("file 1 is not portrait") })
        assertEquals(emptyList<String>(), sideWarnings(video(848, 1000), video(848, 1000)))
    }

    @Test
    fun rowAspectMustBeWithin8PercentOf16To9() {
        // Two 9:16 videos make a 1.125:1 row (10.1:9).
        assertTrue(sideWarnings(portrait, portrait).contains("the row would be 10.1:9 (16:14.2), 37 % narrower than 16:9; at most 8 % is allowed"))
        // Four 0.45 inputs: 1.8:1 is 1.25 % off; four 0.5 inputs: 2:1 is 12.5 % off.
        assertEquals(emptyList<String>(), sideWarnings(video(864, 1920), video(864, 1920), video(864, 1920), video(864, 1920)))
        assertTrue(sideWarnings(video(960, 1920), video(960, 1920), video(960, 1920), video(960, 1920)).any { it.startsWith("the row would be 18:9 (16:8), ") && it.contains("wider than 16:9") })
    }

    @Test
    fun atMostFourSideBySide() {
        val five = List(5) { video(640, 1920) }
        assertTrue(sideWarnings(*five.toTypedArray()).contains("at most 4 files fit in a row, 5 given"))
    }

    @Test
    fun durationToleranceLimit() {
        // Same 30 fps; 10.5 s is 5 % longer than 10 s, 10.6 s is 6 %.
        assertEquals(emptyList<String>(), sideWarnings(portrait, portrait, video(1080, 1920, 315, 10.5)))
        assertTrue(sideWarnings(portrait, portrait, video(1080, 1920, 318, 10.6)).contains("durations differ by 6 %, at most 5 %"))
    }

    @Test
    fun fpsToleranceLimit() {
        // Same 10 s; 31.5 fps is 5 % faster than 30, 31.6 fps 5.3 %.
        assertEquals(emptyList<String>(), sideWarnings(portrait, portrait, video(1080, 1920, 315)))
        assertTrue(sideWarnings(portrait, portrait, video(1080, 1920, 316)).contains("frame rates differ by 5 %, at most 5 %"))
    }

    @Test
    fun gifHeightToleranceLimitButVideosMayDiffer() {
        assertEquals(emptyList<String>(), sideWarnings(gif(270, 480), gif(270, 480), gif(270, 504)))
        assertTrue(sideWarnings(gif(270, 480), gif(270, 480), gif(270, 505)).contains("GIF heights differ by 5 %, at most 5 %"))
        // Videos are resized: 1080p next to 1920p is fine.
        assertEquals(emptyList<String>(), sideWarnings(portrait, portrait, video(608, 1080)))
    }

    @Test
    fun atLeastTwoFrames() {
        val still = gif(270, 480, frames = 1, seconds = 0.1)
        assertTrue(sideWarnings(still, still, still).contains("file 1 has 1 frame, at least 2 are needed"))
    }

    @Test
    fun restrictionsOnBothShowTheCards() {
        // Two 1920 high videos next to a 1080 high one are downscaled to 1080.
        val a = Combine.analyse(listOf(portrait, portrait, video(608, 1080)))
        assertEquals(CombineChoice.Compare, a.choice)
        val best = a.sideBySide.best!!
        assertEquals(1080, best.height)
        assertTrue(best.losses.contains(Loss.Downscale(0, 1080 / 1920.0)))
        assertTrue(a.oneAfter.best!!.losses.isNotEmpty())
    }

    @Test
    fun smallUpscaleBeatsDownscalingMostInputs() {
        // Three 1920 high and one 1880 high: upscaling one by 2 % costs less than downscaling three by 2 %.
        val tall = video(864, 1920)
        val plans = Combine.sideBySidePlans(listOf(tall, tall, tall, video(846, 1880)), CombineRules())
        assertEquals(1920, plans[0].height)
        assertTrue(plans[0].losses.single() is Loss.Upscale)
        assertEquals(1880, plans[1].height)
        assertTrue(plans[0].score < plans[1].score)
    }

    @Test
    fun noUpscaleWhenItWouldDownscaleFewer() {
        // Two 1880 high and two 1920 high: H 1880 downscales two; H 1920 upscales two, which costs more.
        val plans = Combine.sideBySidePlans(listOf(video(864, 1920), video(864, 1920), video(846, 1880), video(846, 1880)), CombineRules())
        assertEquals(1880, plans[0].height)
    }

    @Test
    fun sideBySideChangesSpeedThenTrimsToTheShortest() {
        val plans = Combine.sideBySidePlans(listOf(portrait, portrait, video(1080, 1920, 290)), CombineRules())
        val best = plans[0]
        assertEquals(30.0, best.fps!!, 1e-9)
        assertEquals(290, best.frames)
        assertEquals(30 / 29.0, best.speeds[2], 1e-9)
        assertTrue(best.losses.contains(Loss.Speed(2, 30 / 29.0)))
        assertEquals(1.0 / 3, (best.losses.first { it is Loss.Trim && it.input == 0 } as Loss.Trim).seconds, 1e-9)
        assertEquals("0.3 s cut from file 1", best.losses.first { it is Loss.Trim }.text)
        assertEquals(29.0, plans[1].fps!!, 1e-9)
    }

    @Test
    fun gifRowRunsAtAFrameRateGifCanShow() {
        // 10 fps and 9.8 fps: GIF delays are whole centiseconds, so 9.8 becomes 100 / 10 cs.
        val best = Combine.sideBySidePlans(listOf(gif(270, 480), gif(270, 480), gif(270, 480, frames = 49)), CombineRules())[0]
        assertEquals(10.0, best.fps!!, 1e-9)
        assertEquals(49, best.frames)
        assertEquals(810, best.width)
    }

    @Test
    fun oneAfterAnotherPrefersTheBoundingBoxOverDownscaling() {
        val plans = Combine.oneAfterPlans(listOf(video(1920, 1080), video(1080, 1920)), CombineRules())
        val best = plans[0]
        assertEquals("Frame around every file, 30 fps", best.label)
        assertEquals(1920, best.width)
        assertEquals(1920, best.height)
        assertEquals(Placement(0, 0, 420, 1920, 1080), best.placements[0])
        assertEquals(Placement(1, 420, 0, 1080, 1920), best.placements[1])
        assertTrue(best.losses.contains(Loss.Padding(1, 1 - 1080.0 / 1920, "pillarbox")))
        assertEquals("file 2: pillarbox 44 %", best.losses.first { it is Loss.Padding && it.input == 1 }.text)
        val largest = plans.first { it.label.startsWith("Frame of the largest") }
        assertTrue(largest.losses.any { it is Loss.Downscale })
        assertTrue(largest.score > best.score)
    }

    @Test
    fun oneAfterAnotherDropsFramesOnlyFromFasterFilesAndNeverTrims() {
        val fast = video(1080, 1920, frames = 6000, seconds = 100.0)
        val plans = Combine.oneAfterPlans(listOf(portrait, fast, portrait), CombineRules())
        // 60 fps keeps every frame; 30 fps (the most common) drops half of file 2's.
        assertEquals(60.0, plans[0].fps!!, 1e-9)
        assertEquals(emptyList<Loss>(), plans[0].losses)
        assertEquals(120_000_000L, plans[0].durationUs)
        assertEquals(30.0, plans[1].fps!!, 1e-9)
        assertEquals("file 2: fps 60→30, frames dropped", plans[1].losses.single().text)
        assertFalse(plans.any { p -> p.losses.any { it is Loss.Trim || it is Loss.Speed } })
    }

    @Test
    fun aSlowerFileKeepsItsRateWithoutALoss() {
        // Media3 can't add frames: 29.97 fps stays 29.97 in a 30 fps sequence.
        val plans = Combine.oneAfterPlans(listOf(portrait, video(1080, 1920, frames = 2997, seconds = 100.0), portrait), CombineRules())
        assertEquals(30.0, plans[0].fps!!, 1e-9)
        assertEquals(emptyList<Loss>(), plans[0].losses)
    }

    @Test
    fun plansShrinkToWhatTheEncoderCanWrite() {
        val rules = CombineRules(videoSizeOk = { w, h -> w <= 1920 && h <= 1920 })
        val row = Combine.sideBySidePlans(listOf(portrait, portrait, portrait), rules)[0]
        assertTrue(row.width <= 1920)
        assertTrue(row.losses.any { it is Loss.Downscale })
        val seq = Combine.oneAfterPlans(listOf(video(1920, 1080), video(1080, 1920)), rules)[0]
        assertEquals(1920, seq.width)
        assertEquals(1920, seq.height)
        val small = Combine.oneAfterPlans(listOf(video(1920, 1080), video(1080, 1920)), CombineRules(videoSizeOk = { w, h -> w * h <= 1920 * 1080 }))[0]
        assertTrue(small.width * small.height <= 1920 * 1080)
    }

    @Test
    fun aShrinkForTheEncoderIsExplained() {
        // Two 1080×1920 videos make 2160×1920; this encoder takes at most 1944×1728 pixels.
        val rules = CombineRules(videoSizeOk = { w, h -> w * h <= 1944 * 1728 })
        val row = Combine.sideBySidePlans(listOf(portrait, portrait), rules)[0]
        assertEquals(1728, row.height)
        assertEquals(listOf("this phone's encoder can't write 2160×1920; made 1944×1728"), row.notes)
        assertEquals(emptyList<String>(), Combine.sideBySidePlans(listOf(portrait, portrait), CombineRules())[0].notes)
    }

    @Test
    fun theEncoderSizeIsFoundExactly() {
        // At most 2048 wide: 1822 is the largest even height whose row (2 × 1024) fits; 1824 makes 2 × 1026.
        val row = Combine.sideBySidePlans(listOf(portrait, portrait), CombineRules(videoSizeOk = { w, _ -> w <= 2048 }, rowHeight = 1920))[0]
        assertEquals(1822, row.height)
        assertEquals(2048, row.width)
        assertEquals(listOf("this phone's encoder can't write 2160×1920; made 2048×1822"), row.notes)
    }

    @Test
    fun rowHeightAskedFor() {
        val down = Combine.sideBySidePlans(listOf(portrait, portrait), CombineRules(rowHeight = 1080))
        assertEquals(setOf(1080), down.map { it.height }.toSet())
        assertEquals(1216, down[0].width)
        assertTrue(down[0].losses.contains(Loss.Downscale(0, 1080 / 1920.0)))
        // Above the 2304 high cap: made 2304 high and said so.
        val up = Combine.sideBySidePlans(listOf(portrait, portrait), CombineRules(rowHeight = 3000))[0]
        assertEquals(2304, up.height)
        assertEquals(listOf("3376×3000 is over the 4096×2304 limit"), up.notes)
        assertTrue(up.losses.any { it is Loss.Upscale })
    }

    @Test
    fun anEncoderThatTakesNothingStillEnds() {
        val none = CombineRules(videoSizeOk = { _, _ -> false })
        assertTrue(Combine.sideBySidePlans(listOf(portrait, portrait, portrait), none).all { it.height <= 16 })
        assertTrue(Combine.oneAfterPlans(listOf(video(1920, 1080), video(1080, 1920)), none).all { it.width <= 16 || it.height <= 16 })
    }

    @Test
    fun sameFilesOneAfterAnotherLoseNothing() {
        val a = Combine.analyse(listOf(gif(270, 480), gif(270, 480)))
        assertTrue(a.oneAfter.clean)
        assertEquals(null, a.oneAfter.best!!.fps)
    }

    @Test
    fun scoreIsTheWeightedSum() {
        assertEquals(0.0, LossWeights.score(LossTerms()), 0.0)
        assertEquals(LossWeights.DOWNSCALE * 0.1, LossWeights.score(LossTerms(downscale = 0.1)), 1e-12)
        assertEquals(LossWeights.UPSCALE * 0.1, LossWeights.score(LossTerms(upscale = 0.1)), 1e-12)
        assertEquals(LossWeights.PADDING * 0.1, LossWeights.score(LossTerms(padding = 0.1)), 1e-12)
        assertEquals(LossWeights.CUT * 0.1, LossWeights.score(LossTerms(cut = 0.1)), 1e-12)
        assertEquals(LossWeights.SPEED * 0.1, LossWeights.score(LossTerms(speed = 0.1)), 1e-12)
        assertEquals(LossWeights.FPS * 0.1, LossWeights.score(LossTerms(fps = 0.1)), 1e-12)
        val all = LossWeights.DOWNSCALE + LossWeights.UPSCALE + LossWeights.PADDING + LossWeights.CUT + LossWeights.SPEED + LossWeights.FPS
        assertEquals(all, LossWeights.score(LossTerms(1.0, 1.0, 1.0, 1.0, 1.0, 1.0)), 1e-12)
    }

    @Test
    fun weightsRankLosses() {
        // Upscaling by 4 % is worse than the pixels a 4 % downscale loses (about 8 %).
        assertTrue(LossWeights.score(LossTerms(upscale = 0.04)) > LossWeights.score(LossTerms(downscale = 1 - 0.96 * 0.96)))
        // Cutting 5 % of the seconds is worse than playing 5 % faster.
        assertTrue(LossWeights.score(LossTerms(cut = 0.05)) > LossWeights.score(LossTerms(speed = 0.05)))
        // A speed change is worse than an fps conversion of the same size.
        assertTrue(LossWeights.score(LossTerms(speed = 0.05)) > LossWeights.score(LossTerms(fps = 0.05)))
    }

    @Test
    fun bitrateFollowsTheBestInputWithAFloor() {
        val plan = Combine.analyse(listOf(portrait, portrait, portrait)).sideBySide.best!!
        // 8 Mbit/s at 1080×1920×30 is 0.129 bits per pixel.
        assertEquals((8_000_000.0 / (1080 * 1920 * 30) * 3240 * 1920 * 30).toInt(), Combine.videoBitrate(listOf(portrait, portrait, portrait), plan))
        val low = video(1080, 1920).copy(bitrate = 1_000_000)
        assertEquals((0.1 * 3240 * 1920 * 30).toInt(), Combine.videoBitrate(listOf(low, low, low), plan))
    }

    @Test
    fun dHashAndName() {
        val n = Grey.SIZE
        val rising = ByteArray(n * n) { (it % n * 4).toByte() }
        val falling = ByteArray(n * n) { ((n - 1 - it % n) * 4).toByte() }
        assertEquals(0L, Combine.dHash(rising))
        assertEquals(-1L, Combine.dHash(falling))
        val plans = Combine.analyse(listOf(portrait, portrait, portrait)).sideBySide.plans
        val name = Combine.outputName(listOf(1L, 2L), plans[0], "mp4")
        assertTrue(name, name.matches(Regex("[0-9a-f]{32}\\.row\\.3240x1920\\.mp4")))
        assertEquals(name, Combine.outputName(listOf(1L, 2L), plans[0], "mp4"))
        assertNotEquals(name.substringBefore('.'), Combine.outputName(listOf(2L, 1L), plans[0], "mp4").substringBefore('.'))
    }
}

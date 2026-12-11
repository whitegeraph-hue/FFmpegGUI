package com.cuscus.ffmpeggui.core.command

import com.cuscus.ffmpeggui.core.model.CanvasRatio
import com.cuscus.ffmpeggui.core.model.ConversionRequest
import com.cuscus.ffmpeggui.core.model.Effects
import com.cuscus.ffmpeggui.core.model.EncodingSettings
import com.cuscus.ffmpeggui.core.model.OutputFormat
import com.cuscus.ffmpeggui.core.model.Resolution
import com.cuscus.ffmpeggui.core.model.SourceInfo
import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import com.cuscus.ffmpeggui.core.project.ModelJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watermark box: where its fractions land in the exported frame's pixels,
 * what each method asks FFmpeg for, and that it survives a project file.
 */
class WatermarkTest {

    private val builder = CommandBuilder { bold -> if (bold) "/fonts/Bold.ttf" else "/fonts/Regular.ttf" }

    private fun request(
        width: Int = 1000,
        height: Int = 1000,
        configure: ConversionRequest.() -> ConversionRequest = { this },
    ): ConversionRequest = ConversionRequest(
        format = OutputFormat.MP4,
        inputFileName = "clip.mov",
        sources = listOf(SourceInfo(durationMs = 20_000, width = width, height = height, hasAudio = true)),
    ).configure()

    private fun args(request: ConversionRequest): List<String> =
        builder.build(request, MediaPaths.aliasesFor(request)).arguments

    private fun List<String>.valueOf(flag: String): String = this[indexOf(flag) + 1]

    /** The box of the test clips: a third of the frame wide, two fifths tall, a tenth in. */
    private val box = Watermark(left = 0.1f, top = 0.2f, width = 0.3f, height = 0.4f)

    // -- Where the box lands ----------------------------------------------------------

    @Test
    fun `fill is delogo on the box, softened so its bands do not show`() {
        val result = args(request { copy(effects = Effects(watermark = box)) })
        assertEquals(
            "delogo=x=100:y=200:w=300:h=400," +
                "split[wma][wmb];" +
                "[wmb]crop=w=300:h=400:x=100:y=200,gblur=sigma=12.00:steps=2[wmc];" +
                "[wma][wmc]overlay=x=100:y=200",
            result.valueOf("-vf"),
        )
    }

    @Test
    fun `blur crops the box out of a copy and lays it back on the same pixels`() {
        val result = args(request { copy(effects = Effects(watermark = box.copy(method = WatermarkMethod.BLUR))) })
        assertEquals(
            "split[wma][wmb];" +
                "[wmb]crop=w=300:h=400:x=100:y=200,gblur=sigma=57.00:steps=2[wmc];" +
                "[wma][wmc]overlay=x=100:y=200",
            result.valueOf("-vf"),
        )
    }

    @Test
    fun `a stronger blur reaches wider`() {
        val soft = watermarkFilter(box.copy(method = WatermarkMethod.BLUR, blurStrength = 0f), 1000, 1000, "wm")!!
        val hard = watermarkFilter(box.copy(method = WatermarkMethod.BLUR, blurStrength = 1f), 1000, 1000, "wm")!!
        assertTrue(soft.contains("sigma=24.00"))
        assertTrue(hard.contains("sigma=90.00"))
    }

    @Test
    fun `both methods work on the same box`() {
        val fill = watermarkFilter(box, 1000, 1000)!!
        val blur = watermarkFilter(box.copy(method = WatermarkMethod.BLUR), 1000, 1000)!!
        // Switching method moves nothing: the two boxes are read off the same pixels.
        assertTrue(fill.startsWith("delogo=x=100:y=200:w=300:h=400"))
        assertTrue(blur.contains("crop=w=300:h=400:x=100:y=200"))
    }

    @Test
    fun `the box is measured on the exported frame, not on the footage`() {
        val result = args(
            request(width = 1920, height = 1080) {
                copy(
                    effects = Effects(watermark = Watermark()),
                    encoding = EncodingSettings(resolution = Resolution.P720),
                )
            },
        )
        // scale=-2:720 turns 1920x1080 into 1280x720, and the box follows it.
        assertTrue(result.valueOf("-vf").contains("scale=-2:720,delogo=x=844:y=28:w=384:h=94,"))
    }

    @Test
    fun `the box follows the canvas it is drawn on`() {
        val result = args(
            request(width = 1920, height = 1080) {
                copy(effects = Effects(watermark = Watermark()), canvas = CanvasRatio.SQUARE)
            },
        )
        // A square canvas of 1920x1080 footage is 1920x1920: the box is measured in that.
        assertTrue(result.valueOf("-vf").contains("delogo=x=1266:y=76:w=576:h=250,"))
    }

    @Test
    fun `a box dragged over the frame's edge is pulled back inside it`() {
        val filter = watermarkFilter(box.copy(left = 1f, top = 1f), 1000, 1000)!!
        assertTrue(filter.startsWith("delogo=x=698:y=598:w=300:h=400,"))
    }

    @Test
    fun `a sliver made by a tap still takes something away`() {
        // A box of nothing becomes the floor, six thousandths of the frame: small
        // enough for a logo, never nothing at all.
        val filter = watermarkFilter(Watermark(left = 0.5f, top = 0.5f, width = 0f, height = 0f), 1000, 1000)!!
        assertTrue(filter.startsWith("delogo=x=500:y=500:w=6:h=6,"))
    }

    @Test
    fun `a box over the whole frame is kept off its border`() {
        val filter = watermarkFilter(Watermark(left = 0f, top = 0f, width = 4f, height = 4f), 1000, 1000)!!
        assertTrue(filter.startsWith("delogo=x=2:y=2:w=996:h=996,"))
    }

    @Test
    fun `a frame too small for a box gets none`() {
        assertNull(watermarkFilter(Watermark(), 8, 8))
        assertNull(watermarkFilter(Watermark(), 0, 0))
    }

    @Test
    fun `the box lands on whole chroma pairs`() {
        val filter = watermarkFilter(
            Watermark(left = 0.101f, top = 0.203f, width = 0.307f, height = 0.411f, method = WatermarkMethod.BLUR),
            1001,
            999,
            "wm",
        )!!
        val numbers = Regex("""(?:x|y)=(\d+)""").findAll(filter).map { it.groupValues[1].toInt() }.toList()
        val sizes = Regex("""(?:w|h)=(\d+)""").findAll(filter).map { it.groupValues[1].toInt() }.toList()
        assertTrue(numbers.all { it % 2 == 0 })
        assertTrue(sizes.all { it % 2 == 0 })
    }

    // -- What the export does with it -------------------------------------------------

    @Test
    fun `no box, no filter`() {
        assertFalse("-vf" in args(request()))
    }

    @Test
    fun `a watermark is never stream copied`() {
        val result = args(
            request {
                copy(
                    effects = Effects(watermark = box),
                    encoding = EncodingSettings(streamCopy = true),
                )
            },
        )
        assertFalse("-c" in result)
        assertTrue(result.valueOf("-vf").contains("delogo=x=100:y=200:w=300:h=400"))
    }

    @Test
    fun `the box comes after the canvas and the output size`() {
        val result = args(
            request(width = 1920, height = 1080) {
                copy(
                    effects = Effects(watermark = Watermark()),
                    encoding = EncodingSettings(resolution = Resolution.P720),
                    canvas = CanvasRatio.SQUARE,
                )
            },
        )
        val chain = result.valueOf("-vf")
        assertTrue(chain.indexOf("pad=") < chain.indexOf("scale=-2:720"))
        assertTrue(chain.indexOf("scale=-2:720") < chain.indexOf("delogo="))
    }

    // -- The project file -------------------------------------------------------------

    @Test
    fun `a project keeps the box, its method and its strength`() {
        val effects = Effects(
            watermark = Watermark(
                left = 0.12f,
                top = 0.34f,
                width = 0.25f,
                height = 0.2f,
                method = WatermarkMethod.BLUR,
                blurStrength = 0.75f,
            ),
        )
        assertEquals(effects, ModelJson.effects(ModelJson.write(effects)))
    }

    @Test
    fun `a project without a box reads none`() {
        assertNull(ModelJson.effects(ModelJson.write(Effects.NONE)).watermark)
    }

    @Test
    fun `a box drawn small still reaches the filter, in whole chroma pairs`() {
        // A logo is often much smaller than a crop: eight thousandths of the frame
        // is about ten pixels across, and must not be refused.
        val small = Watermark(left = 0.4f, top = 0.4f, width = 0.008f, height = 0.008f)
        val box = small.boxIn(1280, 720)!!
        assertTrue(box.width >= MIN_BOX_PIXELS)
        assertTrue(box.height >= MIN_BOX_PIXELS)
        assertEquals(0, box.width % 2)
        assertEquals(0, box.height % 2)
        val filter = watermarkFilter(small, 1280, 720)!!
        assertTrue(filter.startsWith("delogo="))
        assertTrue(filter.contains("w=${box.width}") && filter.contains("h=${box.height}"))
    }

    @Test
    fun `an odd size is rounded up, never down, and stays inside the frame`() {
        val odd = Watermark(left = 0f, top = 0f, width = 0.0079f, height = 0.0079f)
        val box = odd.boxIn(1013, 577)!!
        assertEquals(0, box.width % 2)
        assertEquals(0, box.height % 2)
        assertTrue(box.width >= MIN_BOX_PIXELS && box.height >= MIN_BOX_PIXELS)
        assertTrue(box.x + box.width <= 1013)
        assertTrue(box.y + box.height <= 577)
    }

    @Test
    fun `the smallest box is a few pixels, not a share of the picture`() {
        val nothing = Watermark(left = 0.5f, top = 0.5f, width = 0f, height = 0f)
        val box = nothing.boxIn(1280, 720)!!
        assertTrue(box.width >= MIN_BOX_PIXELS)
        assertTrue(box.height >= MIN_BOX_PIXELS)
        // And the model's own box for the same setting is a real one.
        assertTrue(nothing.pixels(1280, 720)!!.width >= MIN_BOX_PIXELS)
    }
}

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.cuscus.ffmpeggui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.BrandingWatermark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.FormatColorFill
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cuscus.ffmpeggui.core.model.Watermark
import com.cuscus.ffmpeggui.core.model.WatermarkMask
import com.cuscus.ffmpeggui.core.model.WatermarkMethod
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialShapes
import com.cuscus.ffmpeggui.ui.expressive.OptionTile
import com.cuscus.ffmpeggui.ui.expressive.OptionTileRow
import com.cuscus.ffmpeggui.ui.expressive.PanelCard
import com.cuscus.ffmpeggui.ui.expressive.PanelHint
import com.cuscus.ffmpeggui.ui.expressive.TileOption
import com.cuscus.ffmpeggui.ui.expressive.ValueSlider
import kotlin.math.roundToInt

/*
 * The Remove watermark tool: a box over the logo, drawn on the preview, and
 * how what is under it goes.
 *
 * The box itself is dragged on the video (see PreviewContainer's watermarkBox),
 * so what is framed here is the export's own frame: the same fractions reach
 * the filter. This panel only picks the method and says what each one is good
 * at; the box is there to be seen while it is moved.
 */

/** A change of the watermark, as one undo step per [String] key (null: a step of its own). */
internal typealias WatermarkChange = (String?, (Watermark?) -> Watermark?) -> Unit

/** Where the box lives: on the clip he has selected, or on the whole video. */
internal enum class WatermarkScope { CLIP, WHOLE }

/**
 * Which part of the video a tool applies to, named the way the rest of the editor names it:
 * "Whole video" first, then one chip per clip, scrolling when there are more than fit. [selected]
 * is the clip's id, or null for the whole video.
 */
@Composable
internal fun ScopeChipRow(
    clips: List<Pair<String, String>>,
    selected: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().selectableGroup(),
    ) {
        item {
            FilterChip(
                selected = selected == null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onSelect(null)
                },
                enabled = enabled,
                label = { Text(stringResource(R.string.scope_whole), maxLines = 1) },
                leadingIcon = { Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
        }
        items(clips) { (id, label) ->
            FilterChip(
                selected = selected == id,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onSelect(id)
                },
                enabled = enabled,
                label = { Text(label, maxLines = 1) },
                leadingIcon = { Icon(Icons.Rounded.Movie, contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
        }
    }
}

@Composable
internal fun WatermarkPanel(
    watermark: Watermark?,
    onChange: WatermarkChange,
    enabled: Boolean,
    /** Every clip, as its id and the words he reads for it ("Clip 3"). */
    clips: List<Pair<String, String>>,
    /** The clip it is on now, or null for the whole video. */
    scopeClipId: String?,
    /** The chosen clip in words he would use ("0:03 to 0:11"), or null when it is the whole video. */
    clipLabel: String?,
    onScope: (String?) -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val haptic = LocalHapticFeedback.current
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
        // Where it lands: the same two shapes the rest of the editor uses for a
        // choice, the chosen one morphed and filled, so the scope is seen before
        // it is read. Shown before a box exists, because where it applies is the
        // first thing to settle.
        PanelCard {
            Text(
                text = stringResource(R.string.watermark_scope_title),
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
            // The same chip row the other tools use to name a clip: "Whole video" first, then
            // one chip per clip, scrolling when there are more than fit.
            ScopeChipRow(
                clips = clips,
                selected = scopeClipId,
                enabled = enabled,
                onSelect = onScope,
            )
            PanelHint(
                when {
                    scopeClipId != null && clipLabel != null ->
                        stringResource(R.string.watermark_scope_clip_note, clipLabel)
                    scopeClipId != null -> stringResource(R.string.watermark_scope_pick_clip)
                    else -> stringResource(R.string.watermark_scope_whole_note)
                },
            )
        }
        if (watermark == null) {
            PanelCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.BrandingWatermark,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.watermark_title),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        PanelHint(stringResource(R.string.watermark_empty_hint))
                    }
                }
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        onChange(null) { Watermark() }
                    },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.watermark_add_box), style = MaterialTheme.typography.labelLargeEmphasized)
                }
            }
            return@Column
        }

        PanelCard {
            Text(
                text = stringResource(R.string.watermark_how),
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
            // Three ways, not five: the model is a choice inside the AI fill, so
            // the row stays readable on a phone.
            val ai = watermark.method == WatermarkMethod.AI_STILL ||
                watermark.method == WatermarkMethod.AI_FAST ||
                watermark.method == WatermarkMethod.AI_BEST
            OptionTileRow(
                options = listOf(
                    TileOption(WatermarkMethod.FILL, stringResource(R.string.watermark_fill), Icons.Rounded.FormatColorFill),
                    TileOption(WatermarkMethod.BLUR, stringResource(R.string.watermark_blur), Icons.Rounded.BlurOn),
                    TileOption(WatermarkMethod.AI_STILL, stringResource(R.string.watermark_ai_still), Icons.Rounded.AutoFixHigh),
                ),
                selected = if (ai) WatermarkMethod.AI_STILL else watermark.method,
                onSelect = { method ->
                    // Tapping AI fill when an AI fill is already chosen keeps the model he picked.
                    val chosen = if (method == WatermarkMethod.AI_STILL && ai) watermark.method else method
                    onChange(null) { it?.copy(method = chosen) }
                },
                enabled = enabled,
            )
            // What inside the box goes. The box is the default because it cannot guess wrong;
            // the letters keep the background that did not need touching, and are only used
            // when the fill finds them clearly in the frames, otherwise the box is filled and
            // the fill says why.
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.watermark_mask_title),
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
            OptionTileRow(
                options = listOf(
                    TileOption(WatermarkMask.AUTO, stringResource(R.string.watermark_mask_auto), Icons.Rounded.AutoFixHigh),
                    TileOption(WatermarkMask.BOX, stringResource(R.string.watermark_mask_box), Icons.Rounded.CropSquare),
                    TileOption(WatermarkMask.GLYPHS, stringResource(R.string.watermark_mask_glyphs), Icons.Rounded.TextFields),
                ),
                selected = watermark.mask,
                onSelect = { mask -> onChange(null) { it?.copy(mask = mask) } },
                enabled = enabled,
            )
            PanelHint(
                stringResource(
                    when (watermark.mask) {
                        WatermarkMask.AUTO -> R.string.watermark_mask_note
                        WatermarkMask.BOX -> R.string.watermark_mask_box_note
                        WatermarkMask.GLYPHS -> R.string.watermark_mask_glyphs_note
                    },
                ),
            )
            AnimatedVisibility(
                visible = ai,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.watermark_ai_model),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OptionTileRow(
                        options = listOf(
                            TileOption(WatermarkMethod.AI_STILL, stringResource(R.string.watermark_ai_auto), Icons.Rounded.AutoFixHigh),
                            TileOption(WatermarkMethod.AI_FAST, stringResource(R.string.watermark_ai_fast), Icons.Rounded.Bolt),
                            TileOption(WatermarkMethod.AI_BEST, stringResource(R.string.watermark_ai_best), Icons.Rounded.AutoAwesome),
                        ),
                        selected = watermark.method,
                        onSelect = { method -> onChange(null) { it?.copy(method = method) } },
                        enabled = enabled,
                    )
                }
            }
            AnimatedVisibility(
                visible = watermark.method == WatermarkMethod.BLUR,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                ValueSlider(
                    label = stringResource(R.string.watermark_strength),
                    valueText = stringResource(R.string.watermark_strength_value, (watermark.blurStrength * 100).roundToInt()),
                    value = watermark.blurStrength,
                    onValueChange = { value -> onChange("blurStrength") { it?.copy(blurStrength = value) } },
                    valueRange = 0f..1f,
                    icon = Icons.Rounded.BlurOn,
                    defaultValue = 0.5f,
                    startLabel = stringResource(R.string.watermark_strength_low),
                    endLabel = stringResource(R.string.watermark_strength_high),
                    enabled = enabled,
                )
            }
            PanelHint(
                stringResource(
                    when (watermark.method) {
                        WatermarkMethod.FILL -> R.string.watermark_fill_hint
                        WatermarkMethod.BLUR -> R.string.watermark_blur_hint
                        WatermarkMethod.AI_STILL -> R.string.watermark_ai_still_hint
                        WatermarkMethod.AI_FAST -> R.string.watermark_ai_fast_hint
                        WatermarkMethod.AI_BEST -> R.string.watermark_ai_best_hint
                    },
                ),
            )
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onChange(null) { null }
                },
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.filledTonalButtonColors(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.watermark_clear), style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
        PanelHint(stringResource(R.string.watermark_drag_hint))
        PanelHint(stringResource(R.string.watermark_expect))
    }
}

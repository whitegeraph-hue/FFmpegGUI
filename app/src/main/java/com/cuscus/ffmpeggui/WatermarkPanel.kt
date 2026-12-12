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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.LaunchedEffect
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
    val state = rememberLazyListState()
    val choiceIndex = clips.indexOfFirst { it.first == selected } + 1
    LaunchedEffect(choiceIndex) {
        val visible = state.layoutInfo.visibleItemsInfo
        if (choiceIndex > 0 && visible.none { it.index == choiceIndex &&
                    it.offset >= state.layoutInfo.viewportStartOffset &&
                    it.offset + it.size <= state.layoutInfo.viewportEndOffset }) {
            state.scrollToItem(choiceIndex)
        } else if (choiceIndex == 0) {
            state.scrollToItem(0)
        }
    }
    LazyRow(
        state = state,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().selectableGroup(),
    ) {
        item {
            ScopePill(stringResource(R.string.scope_whole), selected == null, enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                onSelect(null)
            }
        }
        items(clips, key = { it.first }) { (id, label) ->
            ScopePill(label, selected == id, enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                onSelect(id)
            }
        }
    }
}

@Composable
private fun ScopePill(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.heightIn(min = 40.dp).selectable(selected, enabled = enabled,
            role = Role.RadioButton, onClick = onSelect),
    ) {
        Text(label, maxLines = 1,
            style = MaterialTheme.typography.labelMediumEmphasized,
            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
            modifier = Modifier.clip(CircleShape)
                .background(if (selected) colors.primaryContainer else colors.surfaceContainerHighest)
                .padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun WatermarkPanel(
    watermark: Watermark?,
    onChange: WatermarkChange,
    enabled: Boolean,
    installs: Map<com.cuscus.ffmpeggui.erase.EraseVariant, com.cuscus.ffmpeggui.ui.expressive.ModelInstallUi> = emptyMap(),
) {
    val motion = MaterialTheme.motionScheme
    val haptic = LocalHapticFeedback.current
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
    ) {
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
            // What inside the box goes: only the AI fill can take the letters and nothing else,
            // so with Fill or Blur chosen this is not on screen at all rather than offering a
            // choice that would do nothing. The box is the default because it cannot guess wrong.
            AnimatedVisibility(
                visible = ai,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                }
            }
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
                    val variant = if (watermark.method == WatermarkMethod.AI_BEST) {
                        com.cuscus.ffmpeggui.erase.EraseVariant.PRECISE
                    } else {
                        com.cuscus.ffmpeggui.erase.EraseVariant.FAST
                    }
                    val ready = com.cuscus.ffmpeggui.erase.LocalMagicErase.current?.ready?.get(variant) == true
                    if (!ready) installs[variant]?.let {
                        com.cuscus.ffmpeggui.ui.expressive.ModelInstallProgress(it, enabled = enabled && ai)
                    }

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

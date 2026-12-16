package com.andre.ideas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/**
 * A word button, written "Select" rather than Light's "SELECT", in Light's `Fine` size (25sp, a
 * step down from its 30sp bar buttons): the user's ask. No outline (tried, and taken off again).
 * Greyed when disabled.
 */
@Composable
fun WordButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: LightTextVariant = LightTextVariant.Fine,
) {
    Box(
        modifier
            .lightClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 0.7f.gridUnitsAsDp(), vertical = 0.25f.gridUnitsAsDp()),
        contentAlignment = Alignment.Center,
    ) {
        LightText(text = text, variant = variant, maxLines = 1, lighten = !enabled)
    }
}

/**
 * Light's bottom bar (same height and side padding), with [WordButton]s for its words. Three
 * slots: left, middle, right (null leaves one empty). Unlike Light's, a slot isn't cut to a third
 * of the width, so a longer word isn't clipped.
 */
@Composable
fun WordBottomBar(left: LightBarButton?, middle: LightBarButton?, right: LightBarButton?) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(4f.gridUnitsAsDp())
            .padding(horizontal = 2f.gridUnitsAsDp()),
    ) {
        BarItem(left, Modifier.align(Alignment.CenterStart))
        BarItem(middle, Modifier.align(Alignment.Center))
        BarItem(right, Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun BarItem(item: LightBarButton?, modifier: Modifier) {
    when (item) {
        null -> Unit
        is LightBarButton.Text -> WordButton(item.text, { item.onClick?.invoke() }, modifier, item.enabled)
        is LightBarButton.LightIcon -> LightIcon(
            icon = item.icon,
            size = item.sizeUnits,
            contentDescription = item.contentDescription,
            modifier = modifier.lightClickable(enabled = item.enabled) { item.onClick?.invoke() },
        )
        is LightBarButton.Icon -> Unit
    }
}

package labs.dx.readr.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity

/**
 * For scrolling content inside a bottom sheet; place it before `verticalScroll`. Scrolling up past
 * the end otherwise hands the leftover drag and fling to the sheet, which stretches above its open
 * position and springs back, so the sheet bounces up and down. This keeps that leftover in the
 * content. Pulling down at the top still reaches the sheet, so it can be swiped closed.
 */
@Composable
fun Modifier.keepSheetOverscrollInContent(): Modifier {
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0f) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                if (available.y < 0f) Velocity(0f, available.y) else Velocity.Zero
        }
    }
    return nestedScroll(connection)
}

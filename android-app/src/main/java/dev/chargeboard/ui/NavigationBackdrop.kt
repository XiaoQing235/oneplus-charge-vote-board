package dev.chargeboard.ui

import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.suqi8.coui.kmp.blur.ViewBlurStyle
import io.github.suqi8.coui.kmp.blur.couiViewBlur
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.blur.rememberLayerBackdrop
import io.github.suqi8.coui.kmp.effect.MaterialBackdropProvider

internal class NavigationBackdrop(val capture: Modifier, val provider: MaterialBackdropProvider)

@RequiresApi(33)
@Composable
internal fun rememberNavigationBackdrop(): NavigationBackdrop {
    val layer = rememberLayerBackdrop()
    return remember(layer) {
        NavigationBackdrop(Modifier.layerBackdrop(layer)) { spec, shape ->
            Modifier.couiViewBlur(layer,
                ViewBlurStyle(spec.blurRadiusPx, spec.layer1, spec.mode1, spec.layer2, spec.mode2), shape)
        }
    }
}

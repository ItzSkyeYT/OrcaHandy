// DialogProperties(decorFitsSystemWindows = …) is Android's; on iOS a dialog always draws edge to edge, so the
// argument is taken and the rest passed on. Imported by name with the class, so Android's calls find it.
package androidx.compose.ui.window

fun DialogProperties(
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    usePlatformDefaultWidth: Boolean = true,
    @Suppress("UNUSED_PARAMETER") decorFitsSystemWindows: Boolean,
): DialogProperties = DialogProperties(
    dismissOnBackPress = dismissOnBackPress,
    dismissOnClickOutside = dismissOnClickOutside,
    usePlatformDefaultWidth = usePlatformDefaultWidth,
)

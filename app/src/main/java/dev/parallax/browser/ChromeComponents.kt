package dev.parallax.browser

import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
internal fun chromeFieldMinHeight() =
    ParallaxMetrics.fieldMinHeightDp(LocalDensity.current.fontScale).dp

/**
 * 48dp layout first; animation affects only the icon's pixels, never the touch
 * geometry. Compose's animator observes the system duration scale.
 */
@Composable
internal fun ChromeIconAction(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = LocalParallaxPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) .96f else 1f,
        animationSpec = tween(if (pressed) 90 else 120), label = "Chrome press"
    )
    IconButton(onClick = onClick,
        modifier = modifier.size(ParallaxMetrics.MinTouchDp.dp).semantics {
            contentDescription = description
        },
        enabled = enabled, interactionSource = interaction) {
        Icon(painterResource(icon), contentDescription = null,
            tint = palette.ink.pxColor.copy(alpha = if (enabled) 1f else .38f),
            modifier = Modifier.size(ParallaxMetrics.IconDp.dp).graphicsLayer {
                scaleX = scale
                scaleY = scale
            })
    }
}

@Composable
internal fun ChromeTextAction(
    label: String,
    description: String = label,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = LocalParallaxPalette.current
    Box(modifier.defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
        .clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = description }
        .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = palette.ink.pxColor.copy(alpha = if (enabled) 1f else .38f))
    }
}

/** Independent visible Tabs control, never a count inside the address. */
@Composable
internal fun ChromeTabsAction(openTabs: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ChromeIconAction(R.drawable.hugeicons_layers_01, "Show tabs", onClick,
        modifier.testTag("browser-tabs").semantics {
            stateDescription = "${openTabs.coerceAtLeast(0)} open"
        })
}

/** Temporary compatibility for callers during the isolated revision. */
@Deprecated("An independent ChromeTabsAction belongs outside the address pill.")
@Composable
internal fun ChromeTabCountAction(openTabs: Int, onClick: () -> Unit, modifier: Modifier = Modifier) =
    ChromeTabsAction(openTabs, onClick, modifier)

/**
 * Only a presentation control: the caller owns the genuine task/process switch.
 * The eye state reflects the actual current browsing mode, not a cosmetic toggle.
 */
@Composable
internal fun ChromeModeAction(privateMode: Boolean, onClick: () -> Unit,
                              modifier: Modifier = Modifier, enabled: Boolean = true) {
    ChromeIconAction(
        if (privateMode) R.drawable.hugeicons_view_off else R.drawable.hugeicons_view,
        if (privateMode) "Switch to normal browsing" else "Switch to private browsing",
        onClick,
        modifier.testTag("browser-mode-eye").semantics {
            stateDescription = if (!enabled && !privateMode)
                "Private browsing is unavailable on this Android version"
            else if (privateMode) "Private browsing" else "Normal browsing"
        },
        enabled
    )
}

/** Browser affordance, distinct from Android's own horizontal gesture bar. */
@Composable
internal fun ChromeRestoreAction(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalParallaxPalette.current
    Box(modifier.size(width = ParallaxMetrics.RestoreWidthDp.dp, height = 48.dp)
        .testTag("browser-restore-chrome")
        .clip(CircleShape).background(p.glass.pxColor)
        .border(1.dp, p.glassRim.pxColor, CircleShape)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "Show browser controls" }, contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.hugeicons_arrow_up_01), contentDescription = null,
            tint = p.secondary.pxColor, modifier = Modifier.size(20.dp))
    }
}

/**
 * The site host is laid out with start ellipsis so the end of a long domain is
 * not silently hidden. The surrounding, separately clickable pill owns the full
 * host/address label for accessibility.
 */
@Composable
internal fun ChromeHostLabel(
    label: String,
    placeholder: Boolean,
    modifier: Modifier = Modifier
) {
    val p = LocalParallaxPalette.current
    val color = if (placeholder) p.meta.pxColor else p.ink.pxColor
    val addressTypeface = remember(placeholder) {
        android.graphics.Typeface.create(if (placeholder) "sans-serif" else "sans-serif-medium",
            android.graphics.Typeface.NORMAL)
    }
    AndroidView(
        factory = { ctx ->
            TextView(ctx).apply {
                textSize = 16f
                typeface = addressTypeface
                setSingleLine()
                includeFontPadding = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                ellipsize = if (placeholder) android.text.TextUtils.TruncateAt.END
                    else android.text.TextUtils.TruncateAt.START
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        },
        update = { view ->
            view.text = label
            view.ellipsize = if (placeholder) android.text.TextUtils.TruncateAt.END
                else android.text.TextUtils.TruncateAt.START
            if (view.typeface != addressTypeface) view.typeface = addressTypeface
            view.setTextColor(color.toArgb())
        },
        modifier = modifier
    )
}

/**
 * Search/editor primitive used by existing-page and new-tab input.
 * BasicTextField retains real Android IME, selection, cursor and editable
 * semantics; only the chrome/placeholder layout is drawn by Parallax.
 * The outer and inner modifiers are deliberately separate: focus requester is
 * installed on the actual editable node. Trailing actions own their targets.
 */
@Composable
internal fun ParallaxSearchField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    inputDescription: String,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    requester: FocusRequester? = null,
    invalid: Boolean = false,
    containerColor: Color = LocalParallaxPalette.current.well.pxColor,
    focused: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Uri,
    imeAction: ImeAction = ImeAction.Go,
    leadingSearch: Boolean = false,
    privateInput: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    val palette = LocalParallaxPalette.current
    val selection = LocalBrowserSelection.current
    var editableFocused by remember { mutableStateOf(false) }
    val active = focused || editableFocused
    val borderColor = if (invalid) palette.danger.pxColor
        else if (active) palette.accent.pxColor else palette.line.pxColor
    val focusModifier = if (requester == null) Modifier else Modifier.focusRequester(requester)
    Row(modifier.heightIn(min = chromeFieldMinHeight()).clip(CircleShape)
        .background(containerColor).border(1.dp, borderColor, CircleShape),
        verticalAlignment = Alignment.CenterVertically) {
        if (leadingSearch) Box(
            Modifier.width(ParallaxMetrics.EditorSearchDecorationDp.dp).heightIn(min = 48.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(R.drawable.hugeicons_search_01), contentDescription = null,
                tint = palette.secondary.pxColor, modifier = Modifier.size(20.dp))
        }
        // The weighted box stays the actual editable region; the IME policy
        // wrapper adds no layout or hit target. Its lifetime is scoped to the real
        // mode, not to a user-entered draft or cosmetic eye state.
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            BrowserEditorImePolicy(privateInput) {
                BasicTextField(
                    value = value, onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .padding(start = if (leadingSearch) 0.dp else 14.dp, end = 8.dp)
                        .then(focusModifier).onFocusChanged { editableFocused = it.isFocused }
                        .then(fieldModifier).semantics {
                            contentDescription = inputDescription
                            if (invalid) error("Enter a supported web address or a search.")
                        },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.ink.pxColor),
                    cursorBrush = SolidColor(selection.caret),
                    visualTransformation = selection.selectedText(value.selection),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = keyboardType, imeAction = imeAction,
                        autoCorrectEnabled = if (privateInput) false else null
                    ),
                    keyboardActions = KeyboardActions(onGo = { onSubmit() }, onSearch = { onSubmit() }, onDone = { onSubmit() }),
                    decorationBox = { input ->
                        val fontScale = LocalDensity.current.fontScale
                        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            contentAlignment = Alignment.CenterStart) {
                            val prompt = when {
                                privateInput && maxWidth.value < 116 * fontScale -> "Private"
                                privateInput && maxWidth.value < 218 * fontScale -> "Private search"
                                placeholder == "Search or enter address" &&
                                    ParallaxMetrics.shortEditorPrompt(maxWidth.value, fontScale) -> "Search"
                                else -> placeholder
                            }
                            if (value.text.isEmpty()) Text(prompt, color = palette.meta.pxColor,
                                style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            input()
                        }
                    }
                )
            }
        }
        trailing()
    }
}

/**
 * Compose UI 1.7 introduced the platform text-input interceptor. Set the Android
 * EditorInfo hint *after* the actual connection creates its attributes; keep
 * the same stable interceptor throughout the composition so typing is not
 * interrupted by restarting the input session. This is an IME request, not a
 * guarantee that third-party keyboards comply or cannot observe typed text.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun BrowserEditorImePolicy(privateInput: Boolean, content: @Composable () -> Unit) {
    if (!privateInput) {
        content()
        return
    }
    val interceptor = remember {
        PlatformTextInputInterceptor { request, nextHandler ->
            nextHandler.startInputMethod(object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    val connection = request.createInputConnection(outAttributes)
                    outAttributes.imeOptions =
                        outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    return connection
                }
            })
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}

/** Consistent low-chrome heading; no fake system navigation. */
@Composable
internal fun ParallaxPanelHeader(title: String, onBack: () -> Unit, backEnabled: Boolean = true,
                                 trailing: @Composable RowScope.() -> Unit = {}) {
    val palette = LocalParallaxPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(CircleShape)
            .clickable(enabled = backEnabled, role = Role.Button, onClick = onBack)
            .semantics { contentDescription = "Back" }, contentAlignment = Alignment.Center) {
            val icon = if (androidx.compose.ui.platform.LocalLayoutDirection.current ==
                androidx.compose.ui.unit.LayoutDirection.Ltr) R.drawable.hugeicons_arrow_left_01
                else R.drawable.hugeicons_arrow_right_01
            Icon(painterResource(icon), contentDescription = null,
                tint = palette.ink.pxColor.copy(alpha = if (backEnabled) 1f else .38f),
                modifier = Modifier.size(24.dp))
        }
        Text(title, Modifier.weight(1f).semantics { heading() },
            color = palette.ink.pxColor, style = MaterialTheme.typography.headlineLarge)
        trailing()
    }
}

@Composable
internal fun ParallaxPanelGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalParallaxPalette.current
    Column {
        Text(title, Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            color = p.meta.pxColor, style = MaterialTheme.typography.labelMedium)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            color = p.panel.pxColor, border = BorderStroke(.75.dp, p.line.pxColor)) {
            Column(content = content)
        }
    }
}

@Composable
internal fun ParallaxPanelRow(title: String, description: String? = null,
                             modifier: Modifier = Modifier,
                             trailing: @Composable RowScope.() -> Unit = {}) {
    val p = LocalParallaxPalette.current
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = p.ink.pxColor, style = MaterialTheme.typography.titleMedium)
            description?.let {
                Text(it, color = p.meta.pxColor, style = MaterialTheme.typography.bodySmall)
            }
        }
        trailing()
    }
}

@Composable
internal fun ParallaxPanelDivider(startInset: Int = 16) {
    HorizontalDivider(Modifier.padding(start = startInset.dp, end = 16.dp),
        thickness = .75.dp, color = LocalParallaxPalette.current.line.pxColor)
}

/**
 * Trusted browser error content, never injected into the untrusted webpage.
 * Retry uses Page's guarded navigation path; certificate errors have no bypass.
 */
@Composable
internal fun ParallaxPageError(
    failure: NavigationFailure?,
    host: String,
    httpStatus: Int? = null,
    onRetry: () -> Unit,
    onTabs: () -> Unit
) {
    val p = LocalParallaxPalette.current
    val renderer = failure == NavigationFailure.RendererGone
    val (title, description) = when (failure) {
        NavigationFailure.RendererGone -> "This page stopped responding" to
            "Reload the page or switch to another tab."
        NavigationFailure.Certificate -> "Connection blocked" to
            "Parallax couldn’t verify the site’s certificate. Check the address and try again."
        NavigationFailure.InsecureAddress -> "Connection blocked" to
            "Enter a supported secure web address."
        NavigationFailure.Offline -> "You’re offline" to
            "Check your internet connection and try again."
        NavigationFailure.Dns -> "Couldn’t find this site" to
            "Check the address or your internet connection."
        NavigationFailure.Timeout -> "The site took too long to respond" to
            "Check your connection and try again."
        NavigationFailure.Http -> "Couldn’t load this page." to
            if (httpStatus != null) "The site returned HTTP $httpStatus. Try again in a moment."
            else "The site returned an error. Try again in a moment."
        NavigationFailure.ProviderUnavailable -> "Browser engine unavailable" to
            "Make sure Android System WebView is installed and up to date."
        null -> "Loading stopped" to "Reload the page to continue, or switch to another tab."
        else -> "Couldn’t load this page." to "Check your internet connection and try again."
    }
    val retryLabel = if (renderer) "Reload page" else "Retry"
    Box(Modifier.fillMaxSize().background(p.canvas.pxColor).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 460.dp).fillMaxWidth().testTag("parallax-page-error"),
            shape = RoundedCornerShape(20.dp), color = p.panel.pxColor,
            border = BorderStroke(.75.dp, p.line.pxColor)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(p.well.pxColor),
                    contentAlignment = Alignment.Center) {
                    Text("!", color = p.secondary.pxColor, style = MaterialTheme.typography.titleLarge)
                }
                Text(title, Modifier.semantics { heading() }, color = p.ink.pxColor,
                    style = MaterialTheme.typography.titleLarge)
                if (host.isNotBlank()) Text(host, color = p.meta.pxColor,
                    style = MaterialTheme.typography.bodySmall)
                Text(description, color = p.secondary.pxColor, style = MaterialTheme.typography.bodyMedium)
                val scale = LocalDensity.current.fontScale
                val primary: @Composable (Modifier) -> Unit = { modifier ->
                    Button(onClick = onRetry, modifier = modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = p.ink.pxColor,
                            contentColor = p.canvas.pxColor)) { Text(retryLabel) }
                }
                val secondary: @Composable (Modifier) -> Unit = { modifier ->
                    FilledTonalButton(onClick = onTabs, modifier = modifier.heightIn(min = 48.dp)) {
                        Text("Show tabs")
                    }
                }
                BoxWithConstraints {
                    if (maxWidth < 280.dp || scale > 1.3f) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            primary(Modifier.fillMaxWidth())
                            secondary(Modifier.fillMaxWidth())
                        }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        primary(Modifier.weight(1f))
                        secondary(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

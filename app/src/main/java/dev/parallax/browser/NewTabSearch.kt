package dev.parallax.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Ephemeral, per-Activity request; never saved or passed between tasks. */
internal data class BrowserEditor(
    val id: Long,
    val pageId: String,
    val purpose: EditorPurpose,
    val initialText: String = "",
    val selectAll: Boolean = false,
    val typed: Boolean = false
)

/** Same full-width composer for page edit and new tab. The eye invokes the
 * Activity-owned real process switch; a private palette is never a mode switch. */
@Composable
internal fun AddressComposer(
    entry: BrowserEditor,
    page: Page,
    onDismiss: () -> Unit,
    onOpen: (String?) -> Unit,
    onSwitchMode: () -> Unit
) {
    val palette = LocalParallaxPalette.current
    val prefs by page.library.prefs.collectAsState()
    val preferencesReady by page.library.localPreferencesReady.collectAsState()
    val engine = SearchEngineId.fromPreference(prefs["Engine"])
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val requester = remember(entry.id) { FocusRequester() }
    var draft by remember(entry.id) {
        val text = entry.initialText.take(4096)
        mutableStateOf(TextFieldValue(text,
            if (entry.selectAll) TextRange(0, text.length) else TextRange(text.length)))
    }
    var typed by remember(entry.id) { mutableStateOf(entry.typed) }
    var invalid by remember(entry.id) { mutableStateOf(false) }
    var finished by remember(entry.id) { mutableStateOf(false) }
    val mode = if (privateSession) BrowsingContext.Private else BrowsingContext.Normal

    fun clearAndExit(action: () -> Unit) {
        if (finished) return
        finished = true
        // Invalidate pending rows synchronously, including during rapid taps.
        draft = TextFieldValue()
        typed = false
        focus.clearFocus(force = true)
        keyboard?.hide()
        action()
    }
    fun dismiss() = clearAndExit(onDismiss)
    fun commit(target: String?) {
        if (finished || page.id != entry.pageId ||
            (target == null && entry.purpose != EditorPurpose.NewTab) ||
            (target != null && httpsUrl(target) != target)) return
        clearAndExit { onOpen(target) }
    }
    fun submit() {
        if (draft.text.isBlank() && entry.purpose == EditorPurpose.NewTab) { commit(null); return }
        val target = destination(draft.text, engine.searchPrefix)
        if (target == null) invalid = true else commit(target)
    }

    val suggestionRequest = LocalSuggestionRequest(
        SuggestionOwner(entry.pageId, entry.id, entry.purpose, mode, page.visualGeneration), draft.text, engine,
        preferencesReady && localSuggestionsEnabled(prefs), typed, !finished && page.id == entry.pageId
    )
    val suggestions = rememberLocalAddressSuggestions(page.library, suggestionRequest) { target ->
        // The composition may not yet have caught up with the latest IME event.
        // Check the live draft and active owner again at the browser entry.
        if (!finished && draft.text == suggestionRequest.draft && typed &&
            page.visualGeneration == suggestionRequest.owner.documentGeneration &&
            SearchEngineId.fromPreference(page.library.prefs.value["Engine"]) == engine &&
            (page.library.localPreferencesReady.value && localSuggestionsEnabled(page.library.prefs.value)) ==
                suggestionRequest.localEnabled) commit(target)
    }

    LaunchedEffect(entry.id) {
        withFrameNanos {}
        requester.requestFocus()
        keyboard?.show()
    }
    val ime = WindowInsets.ime
    // An intentional hide dismisses the editor. Orientation reconnects create
    // a new observer without treating initial zero insets as a Back action.
    LaunchedEffect(entry.id, configuration.orientation) {
        var wasShown = false
        snapshotFlow { ime.getBottom(density) }.collect { height ->
            if (height > 0) wasShown = true
            else if (wasShown) {
                delay(180)
                if (ime.getBottom(density) == 0) dismiss()
            }
        }
    }
    BackHandler { dismiss() }

    Box(Modifier.fillMaxSize().testTag("address-composer")) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = if (palette.dark) .10f else .08f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.Button, onClickLabel = "Dismiss address editor", onClick = ::dismiss)
            .semantics { contentDescription = "Dismiss address editor" })
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).navigationBarsPadding().imePadding()) {
            val maxRows = (maxHeight - chromeFieldMinHeight() - 42.dp).coerceAtLeast(0.dp)
            val compact = maxWidth / density.fontScale < 300.dp
            val placeholder = when {
                privateSession && !compact -> "Private search or address"
                privateSession -> "Private search"
                compact -> "Search"
                else -> "Search or enter address"
            }
            Column(Modifier.align(Alignment.BottomCenter).widthIn(max = ParallaxMetrics.ChromeMaxWidthDp.dp)
                .fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (maxRows >= 48.dp && (!finished && (suggestions.rows.isNotEmpty() ||
                        entry.purpose == EditorPurpose.NewTab || privateSession))) {
                    // Active editor excludes page capture; a neutral material is
                    // deliberate while IME or any sensitive context is visible.
                    androidx.compose.material3.Surface(
                        modifier = Modifier.fillMaxWidth().heightIn(max = maxRows),
                        color = palette.panel.pxColor,
                        shape = RoundedCornerShape(22.dp),
                        border = androidx.compose.foundation.BorderStroke(.7.dp, palette.line.pxColor)
                    ) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                            if (privateSession) Text("Private browsing · history stays separate",
                                color = palette.meta.pxColor, style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                            if (suggestions.rows.isNotEmpty()) LocalAddressSuggestionRows(suggestions)
                            if (entry.purpose == EditorPurpose.NewTab) {
                                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .clickable(role = Role.Button, enabled = !finished, onClick = { commit(null) })
                                    .padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                                    Text("Open blank tab", color = palette.ink.pxColor,
                                        style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
                if (invalid) Text("Enter a supported web address or a search.", color = palette.danger.pxColor,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
                ParallaxSearchField(draft, { value ->
                    if (!finished && value.text.length <= 4096) {
                        if (value.text != draft.text) typed = true
                        draft = value
                        invalid = false
                    }
                }, placeholder = placeholder,
                    inputDescription = if (entry.purpose == EditorPurpose.NewTab) "New tab search input" else "Search or enter address",
                    onSubmit = ::submit, modifier = Modifier.fillMaxWidth(), requester = requester,
                    invalid = invalid, containerColor = palette.glass.pxColor, leadingSearch = true,
                    privateInput = privateSession) {
                    ChromeModeAction(privateSession,
                        onClick = { clearAndExit(onSwitchMode) },
                        enabled = !finished && android.os.Build.VERSION.SDK_INT >= 28)
                }
            }
        }
    }
}

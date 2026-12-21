package dev.parallax.browser

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewTabSearch(
    initialPrivate: Boolean,
    privateAvailable: Boolean,
    engine: String,
    onDismiss: () -> Unit,
    onOpen: (String?, Boolean) -> Unit
) {
    // Deliberately not saved or forwarded to the address/suggestions system while typing.
    var draft by remember { mutableStateOf(TextFieldValue()) }
    var privateMode by remember { mutableStateOf(initialPrivate) }
    var invalid by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val selection = LocalBrowserSelection.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        properties = ModalBottomSheetProperties(
            securePolicy = if (privateMode) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
            shouldDismissOnBackPress = true
        )
    ) {
        val sheetKeyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        fun finish(address: String?) {
            if (submitted) return
            submitted = true
            focus.clearFocus(force = true)
            sheetKeyboard?.hide()
            onOpen(address, privateMode)
        }
        fun submit() {
            if (draft.text.isBlank()) return
            val address = destination(draft.text, engine)
            if (address == null) invalid = true else finish(address)
        }

        LaunchedEffect(Unit) {
            withFrameNanos {}
            requester.requestFocus()
            sheetKeyboard?.show()
        }

        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (privateMode) "Private tab" else "New tab",
                    Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.hugeicons_cancel_01), "Dismiss new tab search")
                }
            }

            TextField(
                value = draft,
                onValueChange = { if (it.text.length <= 4096) { draft = it; invalid = false } },
                modifier = Modifier.fillMaxWidth().focusRequester(requester).semantics {
                    contentDescription = "New tab search input"
                },
                singleLine = true,
                placeholder = { Text("Search or enter address") },
                trailingIcon = if (privateAvailable) ({
                    IconToggleButton(
                        checked = privateMode,
                        onCheckedChange = { privateMode = it },
                        enabled = !initialPrivate,
                        modifier = Modifier.size(48.dp).semantics {
                            stateDescription = if (privateMode) "Private search on" else "Private search off"
                        }
                    ) {
                        Icon(painterResource(if (privateMode) R.drawable.hugeicons_view_off else R.drawable.hugeicons_view),
                            contentDescription = "Private search")
                    }
                }) else null,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    errorContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    errorIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    cursorColor = selection.caret,
                    selectionColors = selection.selectionColors
                ),
                visualTransformation = selection.selectedText(draft.selection),
                isError = invalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() })
            )
            if (invalid) {
                Text("Enter a supported web address or a search.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            } else if (privateMode) {
                Text("Private tabs stay out of your Parallax history.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { finish(null) }) { Text("Open blank tab") }
                Button(onClick = { submit() }, enabled = draft.text.isNotBlank() && !submitted) { Text("Go") }
            }
        }
    }
}

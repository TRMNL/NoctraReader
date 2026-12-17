package app.noctra.feature.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.MakerDraft
import app.noctra.core.MakerSite
import app.noctra.core.MakerTest
import app.noctra.data.CoreImage
import app.noctra.data.challengeUrl
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.ui.navigation.noctraViewModel
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * "Make a plugin": a site address, and for sites whose design Noctra doesn't know, the
 * name of one manga on the site. The core works out the plugin, tries it step by step,
 * and adds it to the plugin list. Nobody sees code or selectors.
 */
class MakePluginViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core

    sealed interface Step {
        data object Address : Step
        data class NeedsManga(val site: MakerSite) : Step
        data class Tested(val draft: MakerDraft, val test: MakerTest, val design: String?) : Step
        data class Added(val name: String) : Step
    }

    private val _step = MutableStateFlow<Step>(Step.Address)
    val step = _step.asStateFlow()

    /** What the app is doing right now, in words, or null when it waits for the person. */
    private val _working = MutableStateFlow<String?>(null)
    val working = _working.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    /** A site check (such as Cloudflare's) the person has to pass in the site view. */
    private val _checkUrl = MutableStateFlow<String?>(null)
    val checkUrl = _checkUrl.asStateFlow()

    /** A site address, or a plugin file someone shared (pasted as text). */
    fun start(input: String) = work("Looking at the site…") {
        if (input.trimStart().startsWith("{")) {
            val draft = io { core.makerReadFile(input) }
            test(draft, design = null)
            return@work
        }
        val site = core.makerStart(input)
        val draft = site.draft
        if (draft != null) test(draft, site.design) else _step.value = Step.NeedsManga(site)
    }

    fun learn(site: MakerSite, manga: String) = work("Finding \"${manga.trim()}\" and learning the site…") {
        val draft = core.makerLearn(site.baseUrl, manga)
        test(draft, design = null, query = manga)
    }

    fun retry() {
        when (val s = _step.value) {
            is Step.Tested -> work("Trying it again…") { test(s.draft, s.design) }
            else -> _error.value = null
        }
    }

    fun add(draft: MakerDraft) = work("Adding ${draft.name}…") {
        val source = core.makerInstall(draft)
        container.messages.show("${source.name} added to your sources")
        _step.value = Step.Added(source.name)
    }

    fun back() {
        _error.value = null
        _checkUrl.value = null
        _step.value = Step.Address
    }

    private suspend fun test(draft: MakerDraft, design: String?, query: String = "") {
        _working.value = "Trying ${draft.name}…"
        val result = core.makerTest(draft, query)
        _checkUrl.value = result.checkUrl
        _step.value = Step.Tested(draft, result, design)
    }

    private fun work(what: String, action: suspend () -> Unit) {
        if (_working.value != null) return
        viewModelScope.launch {
            _working.value = what
            _error.value = null
            _checkUrl.value = null
            runCatching { action() }.onFailure {
                _error.value = it.userMessage()
                _checkUrl.value = it.challengeUrl
            }
            _working.value = null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MakePluginDialog(onDismiss: () -> Unit, onOpenSite: (String) -> Unit, onAdded: () -> Unit) {
    val vm = noctraViewModel { MakePluginViewModel(it) }
    val step by vm.step.collectAsStateWithLifecycle()
    val working by vm.working.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val checkUrl by vm.checkUrl.collectAsStateWithLifecycle()

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Make a plugin") },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") } },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (val s = step) {
                    MakePluginViewModel.Step.Address -> AddressStep(busy = working != null, onGo = vm::start)
                    is MakePluginViewModel.Step.NeedsManga -> MangaStep(s.site, busy = working != null, onGo = { vm.learn(s.site, it) }, onBack = vm::back)
                    is MakePluginViewModel.Step.Tested -> ResultsStep(s, busy = working != null, onAdd = { vm.add(s.draft) }, onRetry = vm::retry, onBack = vm::back)
                    is MakePluginViewModel.Step.Added -> {
                        Text("${s.name} is ready", style = MaterialTheme.typography.headlineSmall)
                        Text("You'll find it under Sources. It's also in your plugin list under Made by you, where you can share it.")
                        Button(onClick = { onAdded(); onDismiss() }) { Text("Done") }
                    }
                }
                working?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(it)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                checkUrl?.let { url ->
                    OutlinedButton(onClick = { onOpenSite(url) }) { Text("Open the site to pass its check") }
                }
            }
        }
    }
}

@Composable
private fun AddressStep(busy: Boolean, onGo: (String) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    Text("Which website do you read manga on?", style = MaterialTheme.typography.titleLarge)
    Text("Type its address. Noctra looks at the site and makes the plugin for you.")
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text("Website") },
        placeholder = { Text("mangasite.com") },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (address.isNotBlank()) onGo(address) }),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(enabled = address.isNotBlank() && !busy, onClick = { onGo(address) }) { Text("Next") }
    Spacer(Modifier.height(8.dp))
    Text(
        "Got a plugin file from a friend? Paste it in the box instead.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MangaStep(site: MakerSite, busy: Boolean, onGo: (String) -> Unit, onBack: () -> Unit) {
    var manga by rememberSaveable { mutableStateOf("") }
    SiteHeader(site.name, site.baseUrl, site.iconUrl)
    Text("Name one manga that's on this site", style = MaterialTheme.typography.titleLarge)
    Text("Noctra searches for it and learns where the site keeps its manga, chapters and pages.")
    OutlinedTextField(
        value = manga,
        onValueChange = { manga = it },
        label = { Text("Manga name") },
        placeholder = { Text("One Piece") },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (manga.isNotBlank()) onGo(manga) }),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(enabled = !busy, onClick = onBack) { Text("Back") }
        Button(enabled = manga.isNotBlank() && !busy, onClick = { onGo(manga) }) { Text("Make plugin") }
    }
}

@Composable
private fun ResultsStep(
    step: MakePluginViewModel.Step.Tested,
    busy: Boolean,
    onAdd: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val draft = step.draft
    SiteHeader(draft.name, draft.baseUrl, draft.iconUrl)
    step.design?.let { Text("This site uses the $it design, which Noctra already reads.") }
    Text(if (step.test.passed) "It works!" else "Some steps didn't work", style = MaterialTheme.typography.titleLarge)
    step.test.steps.forEach { s ->
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                if (s.ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                contentDescription = if (s.ok) "Worked" else "Didn't work",
                tint = if (s.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Column(Modifier.weight(1f)) {
                Text(s.title, style = MaterialTheme.typography.titleSmall)
                Text(s.detail, style = MaterialTheme.typography.bodySmall)
            }
            s.imageUrl?.let {
                AsyncImage(
                    model = CoreImage(it),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(40.dp, 56.dp).clip(MaterialTheme.shapes.extraSmall),
                )
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(enabled = !busy, onClick = onBack) { Text("Start over") }
        if (!step.test.passed) OutlinedButton(enabled = !busy, onClick = onRetry) { Text("Try again") }
        // A plugin that only half works can still be added: some sites fail one step now and then.
        Button(enabled = !busy && step.test.steps.any { it.ok }, onClick = onAdd) {
            Text(if (step.test.passed) "Add plugin" else "Add anyway")
        }
    }
}

@Composable
private fun SiteHeader(name: String, address: String, iconUrl: String?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PluginIcon(iconUrl, Modifier.size(40.dp).clip(MaterialTheme.shapes.small))
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

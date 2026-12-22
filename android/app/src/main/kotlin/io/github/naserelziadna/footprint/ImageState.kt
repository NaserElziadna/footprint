package io.github.naserelziadna.footprint

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import io.github.naserelziadna.footprint.core.CopyFinder
import io.github.naserelziadna.footprint.core.ImageEngine
import io.github.naserelziadna.footprint.core.ImageFindings
import io.github.naserelziadna.footprint.core.ImageSearcher
import io.github.naserelziadna.footprint.core.MergedMatch
import io.github.naserelziadna.footprint.core.RobotCheckException
import io.github.naserelziadna.footprint.core.Settings
import io.github.naserelziadna.footprint.core.mergeMatches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.io.InterruptedIOException

/** What one service is doing. */
@Immutable
sealed interface ServiceStatus {
    data object Searching : ServiceStatus

    /** It wants to see a person first. */
    data object NeedsCheck : ServiceStatus
    data class Done(val matches: Int) : ServiceStatus
    data class Failed(val reason: String) : ServiceStatus
}

@Immutable
data class ImageSearchState(
    /** Tells one search from the next, so that late answers to an old one are dropped. */
    val id: Int = 0,
    val picture: Picture? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val services: Map<ImageEngine, ServiceStatus> = emptyMap(),
    val findings: Map<ImageEngine, ImageFindings> = emptyMap(),
    val matches: List<MergedMatch> = emptyList(),
    /** How many answers are still being compared with the picture. */
    val comparing: Int = 0,
) {
    val running get() = services.values.any { it == ServiceStatus.Searching }
    val labels get() = findings.values.flatMap { it.labels }.distinct()
}

/** The image search: which picture, which services, and what they answered so far. */
class ImageStateHolder(private val context: Context, private val scope: CoroutineScope, private val settings: () -> Settings, private val includeAdult: () -> Boolean) {
    private val preferences = context.getSharedPreferences("images", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(ImageSearchState())
    val state: StateFlow<ImageSearchState> = _state.asStateFlow()

    private val _services = MutableStateFlow(
        preferences.getStringSet("services", null)?.let { saved -> ImageEngine.entries.filter { it.name in saved }.toSet() } ?: ImageEngine.entries.toSet(),
    )
    val services: StateFlow<Set<ImageEngine>> = _services.asStateFlow()

    /** The service whose robot check is on the screen. */
    val openCheck = MutableStateFlow<ImageEngine?>(null)

    private var job: Job? = null

    /** One answer is compared at a time, to keep the phone responsive. */
    private val comparison = Mutex()

    fun toggle(engine: ImageEngine) {
        _services.update { if (engine in it) it - engine else it + engine }
        preferences.edit().putStringSet("services", _services.value.map { it.name }.toSet()).apply()
    }

    fun load(uri: Uri) = load("photo") { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("no data") }

    /** Loads the picture behind a link and searches for it right away. */
    fun searchLink(url: String) = load("link", thenSearch = true) { ImageSearcher(settings()).use { it.download(url) } }

    private fun load(kind: String, thenSearch: Boolean = false, read: suspend () -> ByteArray) {
        clear()
        _state.update { it.copy(loading = true) }
        job = scope.launch(Dispatchers.IO) {
            val new = try {
                val bytes = read()
                val picture = runInterruptible { decodePicture(bytes) }
                AppLog.i("picture from $kind: ${picture.preview.width}x${picture.preview.height}, ${picture.jpeg.size} bytes")
                ImageSearchState(id = _state.value.id, picture = picture)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // unreadable file, or the app that owns it failed
                AppLog.w("picture from $kind could not be loaded: ${e.javaClass.simpleName}")
                val reason = if (kind == "link") "This link does not open a picture. Use the address of the image itself." else "This photo could not be opened."
                ImageSearchState(id = _state.value.id, error = reason)
            }
            _state.value = new
            if (thenSearch && new.picture != null) search()
        }
    }

    fun clear() {
        job?.cancel()
        openCheck.value = null
        _state.update { ImageSearchState(id = it.id + 1) }
    }

    fun stop() {
        job?.cancel()
        openCheck.value = null
        _state.update { s ->
            s.copy(id = s.id + 1, comparing = 0, services = s.services.mapValues { (_, status) -> if (status is ServiceStatus.Done || status is ServiceStatus.Failed) status else ServiceStatus.Failed("stopped") })
        }
    }

    fun search() {
        val picture = _state.value.picture ?: return
        val chosen = _services.value
        val id = _state.value.id + 1
        AppLog.i("image search: ${picture.jpeg.size} bytes, ${chosen.joinToString { it.name }}")
        openCheck.value = null
        // The ones that need a browser are picked up by BrowserSearches.
        _state.value = ImageSearchState(id, picture, services = chosen.sorted().associateWith { ServiceStatus.Searching })
        val adult = includeAdult()
        job = scope.launch(Dispatchers.IO) {
            ImageSearcher(settings()).use { searcher ->
                val calls = chosen.filterNot { it.inBrowser }.map { engine ->
                    launch {
                        try {
                            found(id, engine, searcher.search(engine, picture.jpeg, adult))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.w("image search ${engine.name} failed: $e")
                            failed(
                                id, engine,
                                when (e) {
                                    is RobotCheckException -> "asked for a robot check, try again later"
                                    is InterruptedIOException -> "is too busy, try again later"
                                    is IOException -> e.message?.removePrefix(engine.title)?.trimStart(':', ' ') ?: "did not answer"
                                    else -> "sent an unexpected answer"
                                },
                            )
                        }
                    }
                }
                calls.forEach { it.join() }
            }
        }
    }

    fun found(id: Int, engine: ImageEngine, answer: ImageFindings) {
        AppLog.i("image search ${engine.name}: ${answer.matches.size} matches")
        _state.update {
            if (it.id != id) return@update it
            val findings = it.findings + (engine to answer)
            it.copy(
                services = it.services + (engine to ServiceStatus.Done(answer.matches.size)), findings = findings,
                matches = mergeMatches(findings.values), comparing = it.comparing + 1,
            )
        }
        val picture = _state.value.takeIf { it.id == id }?.picture ?: return
        scope.launch(Dispatchers.IO) { compare(id, engine, picture, answer) }
    }

    /** Looks at the pictures a service returned and marks the ones that are copies. */
    private suspend fun compare(id: Int, engine: ImageEngine, picture: Picture, answer: ImageFindings) {
        val marked = try {
            comparison.withLock {
                if (_state.value.id != id) return
                val photo = grayPicture(picture.jpeg) ?: return
                ImageSearcher(settings()).use { CopyFinder(it, ::grayPicture).mark(photo, answer.matches) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w("comparing pictures from ${engine.name} failed: $e")
            answer.matches
        }
        AppLog.i("image search ${engine.name}: ${marked.count { it.exact }} copies")
        _state.update {
            if (it.id != id) return@update it
            val findings = it.findings + (engine to ImageFindings(marked, answer.labels))
            it.copy(findings = findings, matches = mergeMatches(findings.values), comparing = it.comparing - 1)
        }
    }

    fun failed(id: Int, engine: ImageEngine, reason: String) = status(id, engine, ServiceStatus.Failed(reason))

    fun status(id: Int, engine: ImageEngine, status: ServiceStatus) =
        _state.update { if (it.id != id || it.services[engine] == status) it else it.copy(services = it.services + (engine to status)) }
}

package dev.parallax.browser

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

@Entity
data class Tab(@PrimaryKey val id: String = UUID.randomUUID().toString(),
    val url: String = "", val title: String = "", val active: Boolean = false,
    val touched: Long = System.currentTimeMillis(), val position: Int = 0)

internal const val HISTORY_KIND = "History"

@Entity(primaryKeys = ["kind","url"])
data class Link(val kind: String, val url: String, val title: String,
    val time: Long = System.currentTimeMillis())

@Dao
interface LibraryDao {
    @Query("SELECT * FROM Tab ORDER BY position") suspend fun tabs(): List<Tab>
    @Query("DELETE FROM Tab") suspend fun clearTabs()
    @Insert suspend fun insert(tabs: List<Tab>)
    @Transaction suspend fun replace(tabs: List<Tab>) {
        clearTabs()
        insert(tabs)
    }
    @Query("SELECT * FROM Link ORDER BY time DESC") fun links(): Flow<List<Link>>
    @Query("SELECT * FROM Link WHERE kind=:kind ORDER BY time DESC") fun linksOfKind(kind: String): Flow<List<Link>>
    @Query("""
        SELECT * FROM Link WHERE kind IN ('Favourites', 'Bookmarks', 'History')
          AND (title LIKE :contains ESCAPE '\' OR url LIKE :contains ESCAPE '\')
        ORDER BY CASE kind WHEN 'Favourites' THEN 0 WHEN 'Bookmarks' THEN 1 ELSE 2 END,
          CASE WHEN title LIKE :prefix ESCAPE '\' OR url LIKE :prefix ESCAPE '\'
            OR url LIKE ('https://' || :prefix) ESCAPE '\' THEN 0 ELSE 1 END,
          time DESC, url ASC
        LIMIT :limit
    """)
    fun suggestionLinks(contains: String, prefix: String, limit: Int): Flow<List<Link>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(link: Link)
    @Delete suspend fun remove(link: Link)
    @Query("DELETE FROM Link WHERE kind = 'History' AND url = :url AND time = :time AND title = :title")
    suspend fun removeExactHistory(url: String, time: Long, title: String): Int
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertIfAbsent(link: Link): Long
    @Query("DELETE FROM Link WHERE kind=:kind") suspend fun clear(kind: String)
    @Query("UPDATE Link SET title = :title, time = :time WHERE kind = 'Archive' AND url = :url AND time < :time")
    suspend fun updateArchiveIfNewer(url: String, title: String, time: Long)
    @Transaction suspend fun archiveAndReplace(old: List<Tab>, keep: List<Tab>) {
        old.filter { httpsUrl(it.url) != null }.forEach {
            // A later archived visit must not be replaced with stale tab metadata.
            if (insertIfAbsent(Link("Archive", it.url, it.title, it.touched)) == -1L)
                updateArchiveIfNewer(it.url, it.title, it.touched)
        }
        replace(keep)
    }
}

@Database(entities = [Tab::class, Link::class], version = 1, exportSchema = false)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao
}

fun List<Tab>.partitionByAge(now: Long) = partition {
    !it.active && it.touched < now - 30L * 86400000
}

/** Opaque ticket tied to one exact removed visit and the clear-history fence.
 * Undo waits for that deletion, and never overwrites a revisit.
 */
internal class HistoryUndo internal constructor(
    internal val link: Link, internal val epoch: Long,
    internal val deleted: Deferred<Boolean>
)

private val Context.preferences by preferencesDataStore("browser")
class Library(context: Context) {
    private val app = context.applicationContext
    private val db = if (privateSession) Room.inMemoryDatabaseBuilder(app,LibraryDb::class.java).build() else Room.databaseBuilder(app, LibraryDb::class.java, "library.db").build()
    val dao = db.dao()
    private val storageError = MutableStateFlow<String?>(null)
    internal val storageIssue: StateFlow<String?> = storageError.asStateFlow()
    private fun reportStorageFailure() {
        // Keep a truthful session-level warning without exposing paths/URLs or
        // repeatedly notifying for every failed queued write.
        storageError.value = "Local storage is unavailable. Changes may not be saved."
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, _ -> reportStorageFailure() })
    private val lock = Mutex()
    private val historyLock = Mutex()
    private val historyEpoch = HistoryEpoch()
    private val siteDataState = MutableStateFlow(SiteDataStatus())
    internal val siteDataStatus = siteDataState.asStateFlow()

    /** Keep this operation in the regular app scope, not a settings sheet or
     * Activity job. A configuration change must not reopen a live document
     * while the provider is clearing its shared storage. Tabs, bookmarks and
     * history remain untouched; unsaved live form state is disclosed in UI. */
    internal fun clearRegularSiteData(pages: List<Page>) {
        if (privateSession || siteDataState.value.running) return
        siteDataState.value = SiteDataStatus(true, "Clearing site data…")
        val cacheRequested = runCatching { pages.firstNotNullOfOrNull { it.live }?.clearCache(true) }
        // Release every live regular document, including inactive tabs, before
        // provider deletion. No renderer callback may grant access or record a
        // late successful visit after release.
        val released = pages.map { runCatching { it.release() }.getOrDefault(false) }.all { it } &&
            pages.all { it.live == null }
        if (!released) {
            siteDataState.value = SiteDataStatus(message = "Couldn’t stop all pages. Try again.")
            return
        }
        scope.launch {
            val message = try {
                val result = deleteRegularSiteData()
                if (cacheRequested.isFailure && result.startsWith("Cookies cleared"))
                    "$result Cache deletion could not be requested."
                else result
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                "Couldn’t confirm site data deletion. Try again."
            }
            siteDataState.value = SiteDataStatus(message = message)
        }
    }

    private val preferenceState = MutableStateFlow(emptyMap<String, String>())
    private val preferenceReadyState = MutableStateFlow(false)
    val prefs: StateFlow<Map<String, String>> = preferenceState.asStateFlow()
    internal val localPreferencesReady = preferenceReadyState.asStateFlow()
    init {
        if (!privateSession) scope.launch {
            app.preferences.data.catch {
                // Do not briefly expose history suggestions through an empty
                // fallback map if persisted local suggestions were disabled.
                preferenceReadyState.value = false
                preferenceState.value = emptyMap()
                reportStorageFailure()
            }.collect { values ->
                preferenceState.value = values.asMap().entries.associate { it.key.name to it.value.toString() }
                preferenceReadyState.value = true
            }
        }
    }
    fun set(key: String, value: String) {
        if (privateSession) return
        scope.launch { app.preferences.edit { it[stringPreferencesKey(key)] = value } }
    }
    fun save(link: Link) {
        if (privateSession || httpsUrl(link.url) == null) return
        if (link.kind == HISTORY_KIND) {
            recordVisit(link, historyToken())
        } else scope.launch { dao.save(link) }
    }
    fun remove(link: Link) {
        if (privateSession) return
        if (link.kind == HISTORY_KIND) removeHistory(link) else scope.launch { dao.remove(link) }
    }
    fun clear(kind: String) {
        if (privateSession) return
        if (kind == HISTORY_KIND) clearHistory() else scope.launch { dao.clear(kind) }
    }

    internal fun links(): Flow<List<Link>> =
        if (privateSession) flowOf(emptyList()) else dao.links().catch { reportStorageFailure(); emit(emptyList()) }

    /** Real normal-only search rows. An explicit mode gate is checked again
     * at the repository, before touching the DAO or any regular storage. */
    internal fun localSuggestionCandidates(request: LocalSuggestionRequest): Flow<List<LocalSuggestionCandidate>> {
        if (!localPreferencesReady.value || !localSuggestionsEnabled(prefs.value)) return flowOf(emptyList())
        val query = localSuggestionQuery(request, privateSession) ?: return flowOf(emptyList())
        val contains = literalLikePattern(query) ?: return flowOf(emptyList())
        val prefix = literalLikePattern(query, prefixOnly = true) ?: return flowOf(emptyList())
        return dao.suggestionLinks(contains, prefix, LOCAL_SUGGESTION_CANDIDATE_LIMIT)
            .map { rows -> rows.take(LOCAL_SUGGESTION_CANDIDATE_LIMIT).map { row ->
                LocalSuggestionCandidate(row.kind, row.url, row.title, row.time)
            } }
            .catch { reportStorageFailure(); emit(emptyList()) }
    }

    internal fun browsingHistory(): Flow<List<Link>> =
        if (privateSession) flowOf(emptyList()) else dao.linksOfKind(HISTORY_KIND).catch {
            reportStorageFailure()
            emit(emptyList())
        }

    // Capture on main at navigation initiation, not when a delayed load finishes.
    internal fun historyToken(): Long = historyEpoch.token()

    internal fun recordVisit(link: Link, token: Long) {
        if (privateSession || link.kind != HISTORY_KIND || httpsUrl(link.url) == null) return
        scope.launch {
            historyLock.withLock {
                if (historyEpoch.accepts(token)) dao.save(link)
            }
        }
    }

    internal fun removeHistory(link: Link): HistoryUndo? {
        if (privateSession || link.kind != HISTORY_KIND) return null
        val token = historyToken()
        val deleted = scope.async {
            try {
                historyLock.withLock {
                    historyEpoch.accepts(token) && dao.removeExactHistory(link.url, link.time, link.title) == 1
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                reportStorageFailure()
                false
            }
        }
        return HistoryUndo(link, token, deleted)
    }

    internal fun undoHistory(ticket: HistoryUndo) {
        if (privateSession || ticket.link.kind != HISTORY_KIND) return
        scope.launch {
            if (ticket.deleted.await()) historyLock.withLock {
                // Insert IGNORE is atomic; a concurrent revisit keeps its title/time.
                if (historyEpoch.accepts(ticket.epoch)) dao.insertIfAbsent(ticket.link)
            }
        }
    }

    internal fun clearHistory() {
        if (privateSession) return
        historyEpoch.clear()
        scope.launch { historyLock.withLock { dao.clear(HISTORY_KIND) } }
    }
    fun persist(tabs: List<Tab>) {
        if (privateSession) return
        // Snapshot before suspension; list order and active flags are a single transaction.
        val snapshot = tabs.toList()
        scope.launch { lock.withLock { dao.replace(snapshot) } }
    }
    suspend fun restore(): List<Tab> = lock.withLock {
        val (old, keep) = dao.tabs().partitionByAge(System.currentTimeMillis())
        val retained = keep.ifEmpty { listOf(Tab()) }.map { tab ->
            if (tab.url.isEmpty()) tab
            else httpsUrl(tab.url)?.let { tab.copy(url = it) } ?: tab.copy(url = "", title = "")
        }
        val selected = retained.firstOrNull { it.active } ?: retained.first()
        val normalized = retained.mapIndexed { index, tab ->
            tab.copy(active = tab.id == selected.id, position = index)
        }
        // Persist archive+remaining tabs atomically even if UI is destroyed before
        // its first snapshot. No repeated archive of the same expired tab on restore.
        if (old.isNotEmpty() || normalized != keep) dao.archiveAndReplace(old, normalized)
        normalized
    }
    companion object {
        private var instance: Library? = null
        @Synchronized fun get(context: Context) = instance ?: Library(context).also { instance = it }
    }
}

val engines = SearchEngineId.entries.associateTo(linkedMapOf()) { it.label to it.searchPrefix }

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
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(link: Link)
    @Delete suspend fun remove(link: Link)
    @Query("DELETE FROM Link WHERE kind=:kind") suspend fun clear(kind: String)
}

@Database(entities = [Tab::class, Link::class], version = 1, exportSchema = false)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao
}

fun List<Tab>.partitionByAge(now: Long) = partition {
    !it.active && it.touched < now - 30L * 86400000
}

private val Context.preferences by preferencesDataStore("browser")
class Library(context: Context) {
    private val app = context.applicationContext
    private val db = if (privateSession) Room.inMemoryDatabaseBuilder(app,LibraryDb::class.java).build() else Room.databaseBuilder(app, LibraryDb::class.java, "library.db").build()
    val dao = db.dao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    val prefs = if (privateSession) MutableStateFlow(emptyMap<String,String>()) else app.preferences.data.map { values ->
        values.asMap().entries.associate { it.key.name to it.value.toString() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())
    fun set(key: String, value: String) {
        if (privateSession) return
        scope.launch { app.preferences.edit { it[stringPreferencesKey(key)] = value } }
    }
    fun save(link: Link) {
        if (privateSession) return
        if (link.url.startsWith("https://")) scope.launch { dao.save(link) }
    }
    fun remove(link: Link) { scope.launch { dao.remove(link) } }
    fun clear(kind: String) { scope.launch { dao.clear(kind) } }

    internal fun browsingHistory(): Flow<List<Link>> =
        if (privateSession) flowOf(emptyList()) else dao.linksOfKind(HISTORY_KIND)

    internal fun removeHistory(link: Link) {
        if (!privateSession && link.kind == HISTORY_KIND) remove(link)
    }

    internal fun clearHistory() {
        if (!privateSession) clear(HISTORY_KIND)
    }
    fun persist(tabs: List<Tab>) {
        if (privateSession) return
        scope.launch { lock.withLock { dao.replace(tabs) } }
    }
    suspend fun restore(): List<Tab> = lock.withLock {
        val (old, keep) = dao.tabs().partitionByAge(System.currentTimeMillis())
        old.filter { it.url.isNotBlank() }.forEach { dao.save(Link("Archive", it.url, it.title, it.touched)) }
        keep.ifEmpty { listOf(Tab()) }
    }
    companion object {
        private var instance: Library? = null
        @Synchronized fun get(context: Context) = instance ?: Library(context).also { instance = it }
    }
}

val engines = linkedMapOf("Google" to "https://www.google.com/search?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q=", "Bing" to "https://www.bing.com/search?q=")

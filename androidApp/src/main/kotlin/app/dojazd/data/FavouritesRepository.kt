package app.dojazd.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri
import app.dojazd.R
import app.dojazd.storage.FavouriteJourney
import app.dojazd.storage.FavouriteLine
import app.dojazd.storage.FavouritesCodec
import app.dojazd.storage.FavouritesDocument
import app.dojazd.storage.Place
import app.dojazd.storage.merge
import app.dojazd.storage.with
import app.dojazd.storage.without
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.util.UUID

/** A file outside the app that a backup of the favourites is kept in. */
data class FavouritesBackupFile(
    val uri: Uri,
    /** Where the file is, as the user would find it: a folder path, or the app or service that holds it. */
    val path: String,
    /** False when the file could not be written the last time it was tried. */
    val reachable: Boolean = true,
)

/**
 * What the user saved to have at hand: places (home, work and others), journeys
 * and lines, kept in `dojazd-data.json` in the app's private storage. They leave
 * the device only when the user exports them, or chooses a backup file (see
 * [setBackup]): that file is then written on every change. It is never read back
 * on its own; restoring from it is an import.
 */
class FavouritesRepository(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val file = File(context.filesDir, "dojazd-data.json")

    /** Where a file the app could not read is kept, rather than written over with an empty one. */
    private val unreadable = File(file.path + ".unreadable")
    private val mutex = Mutex()
    private var document = FavouritesDocument()

    private val prefs = context.getSharedPreferences("places", Context.MODE_PRIVATE)

    private val _places = MutableStateFlow<List<Place>>(emptyList())
    val places: StateFlow<List<Place>> = _places.asStateFlow()

    private val _journeys = MutableStateFlow<List<FavouriteJourney>>(emptyList())

    /** The favourite journeys, of every city, in the order they were added. */
    val journeys: StateFlow<List<FavouriteJourney>> = _journeys.asStateFlow()

    private val _lines = MutableStateFlow<List<FavouriteLine>>(emptyList())

    /** The favourite lines, of every city, in the order they were added. */
    val lines: StateFlow<List<FavouriteLine>> = _lines.asStateFlow()

    private val _backup = MutableStateFlow<FavouritesBackupFile?>(null)

    /** The file a backup of the places is kept in, or null when there is none. */
    val backup: StateFlow<FavouritesBackupFile?> = _backup.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                show(load())
                _backup.value =
                    prefs.getString(KEY_BACKUP, null)?.let { saved ->
                        val uri = saved.toUri()
                        FavouritesBackupFile(uri, describe(uri))
                    }
            }
        }
    }

    /** Keeps a backup of the places in the new file at [uri] from now on. False when the file cannot be written. */
    suspend fun setBackup(uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    writeTo(uri, document)
                    prefs.edit { putString(KEY_BACKUP, uri.toString()) }
                    _backup.value = FavouritesBackupFile(uri, describe(uri))
                    true
                } catch (e: IOException) {
                    false
                } catch (e: SecurityException) {
                    false
                }
            }
        }

    /** Stops writing the backup; the file is left as it is. */
    fun removeBackup() {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                val current = _backup.value ?: return@withLock
                try {
                    context.contentResolver.releasePersistableUriPermission(current.uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (e: SecurityException) {
                    // Already gone, for example because the file was deleted.
                }
                prefs.edit { remove(KEY_BACKUP) }
                _backup.value = null
            }
        }
    }

    private fun writeTo(
        uri: Uri,
        changed: FavouritesDocument,
    ) {
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot open $uri")
        output.bufferedWriter().use { it.write(FavouritesCodec.encode(changed)) }
    }

    /**
     * The file's place for showing to the user. Android hands out only content
     * addresses, so the folder path is worked out where the provider gives it
     * away (the device's own storage and Downloads); anything else is named by
     * the app that holds it, such as a cloud drive.
     */
    private fun describe(uri: Uri): String {
        val name = displayName(uri)
        val id =
            try {
                DocumentsContract.getDocumentId(uri)
            } catch (e: IllegalArgumentException) {
                null
            }
        return when {
            id == null -> {
                name
            }

            uri.authority == EXTERNAL_STORAGE && id.contains(':') -> {
                val (volume, path) = id.split(':', limit = 2)
                val root = if (volume == "primary") context.getString(R.string.storage_internal) else volume
                "$root/$path"
            }

            uri.authority == DOWNLOADS && id.startsWith("raw:") -> {
                id.removePrefix("raw:").removePrefix("/storage/emulated/0/")
            }

            else -> {
                val holder =
                    uri.authority
                        ?.let { context.packageManager.resolveContentProvider(it, 0) }
                        ?.loadLabel(context.packageManager)
                        ?.toString()
                if (holder != null) "$holder/$name" else name
            }
        }
    }

    private fun displayName(uri: Uri): String =
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: SecurityException) {
            null
        } ?: uri.lastPathSegment.orEmpty()

    fun newId(): String = UUID.randomUUID().toString()

    /** Adds [place], or updates the saved place with the same id. */
    fun save(place: Place) = change { it.with(place) }

    fun delete(id: String) = change { it.without(id) }

    /** Makes [journey] a favourite when [favourite], and no longer one otherwise. */
    fun setFavourite(
        journey: FavouriteJourney,
        favourite: Boolean,
    ) = change { if (favourite) it.with(journey) else it.without(journey) }

    /** Makes [line] a favourite when [favourite], and no longer one otherwise. */
    fun setFavourite(
        line: FavouriteLine,
        favourite: Boolean,
    ) = change { if (favourite) it.with(line) else it.without(line) }

    /** Deletes every favourite place, journey and line; the backup file, when there is one, is emptied too. */
    fun deleteAll() =
        change {
            // A file set aside as unreadable holds favourites too, and the user asked for all of them to go.
            unreadable.delete()
            FavouritesDocument()
        }

    /** Writes everything saved to the document the user picked. False when it could not be written. */
    suspend fun exportTo(uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: return@withLock false
                    output.bufferedWriter().use { it.write(FavouritesCodec.encode(document)) }
                    true
                } catch (e: IOException) {
                    false
                } catch (e: SecurityException) {
                    false
                }
            }
        }

    /** Adds what the document the user picked holds. Returns how many favourites that is, or null when it is not a file of them. */
    suspend fun importFrom(uri: Uri): Int? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    val text =
                        context.contentResolver
                            .openInputStream(uri)
                            ?.bufferedReader()
                            ?.use { reader ->
                                // Such a file is a few kilobytes; anything far larger was picked by mistake.
                                val buffer = CharArray(MAX_IMPORT_CHARS + 1)
                                var length = 0
                                while (length < buffer.size) {
                                    val count = reader.read(buffer, length, buffer.size - length)
                                    if (count < 0) break
                                    length += count
                                }
                                if (length > MAX_IMPORT_CHARS) return@withLock null
                                String(buffer, 0, length)
                            }
                            ?: return@withLock null
                    val imported = FavouritesCodec.decode(text)
                    store(document.merge(imported))
                    imported.places.size + imported.journeys.size + imported.lines.size
                } catch (e: IOException) {
                    null
                } catch (e: SecurityException) {
                    null
                } catch (e: SerializationException) {
                    null
                } catch (e: IllegalArgumentException) {
                    null
                }
            }
        }

    private fun change(transform: (FavouritesDocument) -> FavouritesDocument) {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                try {
                    store(transform(document))
                } catch (e: IOException) {
                    // The list on screen keeps showing what is really saved.
                }
            }
        }
    }

    private fun store(changed: FavouritesDocument) {
        storeLocally(changed)
        val current = _backup.value ?: return
        val written =
            try {
                writeTo(current.uri, changed)
                true
            } catch (e: IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
        _backup.value = current.copy(reachable = written)
    }

    private fun storeLocally(changed: FavouritesDocument) {
        // Written next to the file and renamed, so a crash mid-write cannot leave half a file.
        val incoming = File(file.path + ".new")
        incoming.writeText(FavouritesCodec.encode(changed))
        if (!incoming.renameTo(file)) throw IOException("Cannot store favourites")
        show(changed)
    }

    private fun show(changed: FavouritesDocument) {
        document = changed
        _places.value = changed.places
        _journeys.value = changed.journeys
        _lines.value = changed.lines
    }

    private fun load(): FavouritesDocument {
        if (!file.exists()) return FavouritesDocument()
        return try {
            FavouritesCodec.decode(file.readText())
        } catch (e: IOException) {
            FavouritesDocument()
        } catch (e: SerializationException) {
            setAsideUnreadable()
        } catch (e: IllegalArgumentException) {
            setAsideUnreadable()
        }
    }

    /** Keeps a file the app cannot read under another name instead of overwriting it with an empty list. */
    private fun setAsideUnreadable(): FavouritesDocument {
        // When it cannot even be moved it stays where it is, and the next change writes over it.
        if (!file.renameTo(unreadable)) unreadable.delete()
        return FavouritesDocument()
    }

    private companion object {
        const val KEY_BACKUP = "backup_file"
        const val MAX_IMPORT_CHARS = 1_000_000
        const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
        const val DOWNLOADS = "com.android.providers.downloads.documents"
    }
}

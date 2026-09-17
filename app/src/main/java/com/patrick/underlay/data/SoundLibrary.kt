package com.patrick.underlay.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore

/**
 * The library = the bundled sound files under assets/sounds/, plus any audio the
 * user later drops into Music/Ambient/. No manifest, no metadata: filename is
 * the display name.
 */
object SoundLibrary {

    private const val ASSET_DIR = "sounds"

    /** Bundled sounds, discovered by listing the assets folder. */
    fun bundled(context: Context): List<SoundItem> {
        val files = try {
            context.assets.list(ASSET_DIR)?.toList().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        return files.filter { it.isAudio() }.sorted().map { file ->
            SoundItem(
                id = "asset:$ASSET_DIR/$file",
                name = file.substringBeforeLast('.'),
                ref = Ref.Asset("$ASSET_DIR/$file"),
            )
        }
    }

    /** Query Music/Ambient/ via MediaStore. Empty if the folder is empty or the
     *  READ_MEDIA_AUDIO permission has not been granted. */
    fun scanUserFolder(context: Context): List<SoundItem> {
        val out = ArrayList<SoundItem>()
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("Music/Ambient/%")
        try {
            context.contentResolver.query(
                collection, projection, selection, args,
                "${MediaStore.Audio.Media.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val display = cursor.getString(nameCol) ?: continue
                    val uri = ContentUris.withAppendedId(collection, id)
                    out.add(
                        SoundItem(
                            id = "file:$uri",
                            name = display.substringBeforeLast('.'),
                            ref = Ref.FileUri(uri),
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            // Permission not granted yet, or provider hiccup: just show bundled.
        }
        return out
    }

    private fun String.isAudio(): Boolean {
        val ext = substringAfterLast('.', "").lowercase()
        return ext in setOf("m4a", "mp3", "aac", "wav", "ogg", "opus", "flac", "mp4")
    }
}

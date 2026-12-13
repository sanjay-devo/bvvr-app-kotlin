package com.bvvr.icc.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import androidx.lifecycle.LifecycleCoroutineScope
import com.bvvr.icc.BvvrApp
import com.bvvr.icc.data.VideoStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Video thumbnails: disk cache (VideoStorage) + small memory cache. Loads off the main thread. */
object Thumbnails {
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun key(path: String): String {
        val f = File(path)
        return "$path|${f.lastModified()}|${f.length()}"
    }

    fun load(view: ImageView, path: String, scope: LifecycleCoroutineScope, placeholder: Int) {
        view.tag = path
        memory.get(key(path))?.let { view.setImageBitmap(it); return }
        view.setImageResource(placeholder)
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                VideoStorage.thumbnail(BvvrApp.instance, path)?.let { BitmapFactory.decodeFile(it.absolutePath) }
                    ?.also { memory.put(key(path), it) }
            }
            if (bmp != null && view.tag == path) view.setImageBitmap(bmp)
        }
    }
}

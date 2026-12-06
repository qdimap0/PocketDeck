package io.github.qdimap0.pocketdeck.desk

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.Collections

/**
 * Icons from the PC (real exe icons, Steam covers, uploaded pictures), cached on the phone by hash.
 * The PC is asked once per connection with "have=<hash>", so unchanged icons cost no traffic.
 */
class IconCache(context: Context, private val link: AgentLink, private val scope: CoroutineScope) {
    private val dir = File(context.filesDir, "desk_icons").apply { mkdirs() }
    private val index = context.getSharedPreferences("desk_icons", Context.MODE_PRIVATE)
    private val _images = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    val images: StateFlow<Map<String, ImageBitmap>> = _images.asStateFlow()
    private val askedThisSession = Collections.synchronizedSet(mutableSetOf<String>())

    init {
        scope.launch {
            link.events.collect { if (it.optString("t") == "icon") onIcon(it) }
        }
    }

    fun newSession() = askedThisSession.clear()

    fun request(ref: IconRef?) {
        if (ref == null || !ref.remote) return
        val key = ref.key
        // Trust the index only if the file is really there (a lost file must be sent again).
        val hash = index.getString(key, null)?.takeIf { File(dir, it).isFile }
        if (key !in _images.value && hash != null) {
            scope.launch(Dispatchers.IO) { decode(File(dir, hash))?.let { put(key, it) } }
        }
        if (key in askedThisSession) return
        val sent = link.send(JSONObject().put("t", "icon").put("ref", ref.json()).put("have", hash.orEmpty()).put("req", key))
        if (sent) askedThisSession += key
    }

    private fun onIcon(o: JSONObject) {
        val key = o.optString("key").ifBlank { o.optString("req") }.ifBlank { return }
        if (o.optBoolean("missing")) return
        val hash = o.optString("hash")
        scope.launch(Dispatchers.IO) {
            val file = File(dir, hash)
            if (!o.optBoolean("same")) {
                val bytes = runCatching { Base64.decode(o.optString("data"), Base64.DEFAULT) }.getOrNull() ?: return@launch
                file.writeBytes(bytes)
            }
            index.edit().putString(key, hash).apply()
            decode(file)?.let { put(key, it) }
        }
    }

    private fun put(key: String, img: ImageBitmap) {
        _images.value = _images.value + (key to img)
    }

    private fun decode(f: File): ImageBitmap? {
        if (!f.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 360) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }
}

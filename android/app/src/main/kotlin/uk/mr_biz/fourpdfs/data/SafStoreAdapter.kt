package uk.mr_biz.fourpdfs.data

import android.content.ContentResolver
import android.net.Uri
import uk.mr_biz.fourpdfs.SafStore
import java.io.IOException

/** A [Store] on a folder the user picked, over [SafStore]'s nullable/boolean operations. */
class SafStoreAdapter(resolver: ContentResolver, uri: String, override val label: String) : Store {
    private val saf = SafStore(resolver, Uri.parse(uri))

    override fun list(): List<String> =
        saf.list()?.toList() ?: throw IOException("$label cannot be read (is its access still granted?)")

    override fun read(path: String): ByteArray = saf.read(path) ?: throw IOException("$path: not found in $label")

    override fun write(path: String, data: ByteArray) {
        if (!saf.write(path, data)) throw IOException("$path: could not write to $label")
    }

    override fun remove(path: String) {
        if (!saf.remove(path)) throw IOException("$path: could not remove from $label")
    }

    override fun exists(path: String): Boolean = saf.exists(path)
}

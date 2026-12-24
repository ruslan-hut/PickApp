package ua.com.programmer.pick.core.util

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Puts a registry PDF where the system viewer can open it. */
@Singleton
class CourierPdfStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    fun save(pickupId: String, bytes: ByteArray): Uri {
        val dir = File(context.cacheDir, "courier_pdf").apply { mkdirs() }
        // Only the last one is ever needed.
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "registry-$pickupId.pdf").apply { writeBytes(bytes) }
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }
}

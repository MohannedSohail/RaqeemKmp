@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.mohtech.app.feature.reports

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.create
import platform.Foundation.stringByAppendingPathComponent
import platform.Foundation.writeToFile

actual object PlatformReportBridge {
    actual fun shareFile(filePath: String, mimeType: String) {
        // Handled via iOS share sheet integration when wired
    }

    actual fun saveFile(sourcePath: String, defaultFileName: String, mimeType: String) {
        // Handled via iOS UIDocumentPickerViewController when wired
    }
}

actual fun writeExportFileToCache(fileName: String, bytes: ByteArray): String {
    val tempDir = NSTemporaryDirectory()
    val fullPath = (tempDir as NSString).stringByAppendingPathComponent(fileName)
    if (bytes.isEmpty()) {
        NSData.create(bytes = null, length = 0u).writeToFile(fullPath, atomically = true)
    } else {
        bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
                .writeToFile(fullPath, atomically = true)
        }
    }
    return fullPath
}

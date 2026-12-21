@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.luolit.app.shared.edu

import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSDataWritingFileProtectionComplete
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileNoSuchFileError
import platform.Foundation.NSFileReadNoSuchFileError
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL

internal class IosEduAccountFiles : EduAccountFiles {
    private val files = NSFileManager.defaultManager

    override var isAccountCleanupPending: Boolean
        get() = applicationSupportDirectory().cleanupMarkerFile().restoreFileData() != null
        set(value) {
            val support = applicationSupportDirectory()
            val marker = support.cleanupMarkerFile()
            if (!value) {
                removeIfPresent(marker)
                return
            }
            val created = files.createDirectoryAtURL(support, true, attributes = null, error = null)
            if (!created || !"1".utf8Data().writeToURL(marker, NSDataWritingAtomic, error = null)) {
                throw storageFailure()
            }
        }

    override fun restoreTimetable(): String? {
        val data = accountDirectory().timetableFile().restoreFileData() ?: return null
        return data.utf8String() ?: throw storageFailure()
    }

    override fun writeTimetable(content: String) {
        val directory = accountDirectory()
        val created = files.createDirectoryAtURL(directory, true, attributes = null, error = null)
        if (!created || !directory.setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)) {
            throw storageFailure()
        }
        val options = NSDataWritingAtomic or NSDataWritingFileProtectionComplete
        if (!content.utf8Data().writeToURL(directory.timetableFile(), options, error = null)) {
            throw storageFailure()
        }
    }

    override fun clearAccountData() = removeIfPresent(accountDirectory())

    private fun removeIfPresent(url: NSURL) = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        error.value = null
        if (!files.removeItemAtURL(url, error.ptr) && !error.value.isMissingFile()) {
            throw storageFailure()
        }
    }

    private fun NSURL.restoreFileData(): NSData? = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        error.value = null
        val data = NSData.dataWithContentsOfURL(this@restoreFileData, options = 0u, error = error.ptr)
        if (data != null) return data
        if (error.value.isMissingFile()) null else throw storageFailure()
    }

    private fun applicationSupportDirectory(): NSURL =
        files.URLsForDirectory(NSApplicationSupportDirectory, NSUserDomainMask).firstOrNull()
            as? NSURL ?: throw storageFailure()

    private fun accountDirectory(): NSURL =
        applicationSupportDirectory().URLByAppendingPathComponent("EduAccount", isDirectory = true)
            ?: throw storageFailure()

    private fun NSURL.cleanupMarkerFile(): NSURL =
        URLByAppendingPathComponent("EduAccountCleanupPending.marker", isDirectory = false) ?: throw storageFailure()

    private fun NSURL.timetableFile(): NSURL =
        URLByAppendingPathComponent("timetable.json", isDirectory = false) ?: throw storageFailure()
}

private fun NSError?.isMissingFile(): Boolean =
    this != null && domain == NSCocoaErrorDomain && (code == NSFileNoSuchFileError || code == NSFileReadNoSuchFileError)

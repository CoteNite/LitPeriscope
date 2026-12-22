@file:OptIn(kotlinx.cinterop.BetaInteropApi::class)

package com.luolit.app.shared.edu

import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding

internal fun String.utf8Data(): NSData =
    NSString.create(string = this).dataUsingEncoding(NSUTF8StringEncoding) ?: throw storageFailure()

internal fun NSData.utf8String(): String? =
    NSString.create(data = this, encoding = NSUTF8StringEncoding)?.toString()

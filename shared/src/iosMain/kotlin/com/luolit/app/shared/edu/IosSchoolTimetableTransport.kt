@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.luolit.app.shared.edu

import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.HTTPBody
import platform.Foundation.HTTPMethod
import platform.Foundation.HTTPShouldHandleCookies
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.NSURLErrorDataNotAllowed
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorInternationalRoamingOff
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class IosSchoolTimetableTransport : SchoolTimetableTransport {
    private val session = NSURLSession.sessionWithConfiguration(
        configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration().apply {
            HTTPCookieStorage = null
            HTTPShouldSetCookies = false
            URLCache = null
            URLCredentialStorage = null
            requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
            timeoutIntervalForRequest = 20.0
            timeoutIntervalForResource = 30.0
        },
        delegate = NoRedirects(),
        delegateQueue = null,
    )

    override suspend fun execute(request: SchoolTimetableRequest): SchoolTimetableResponse {
        val form = request.formBody
        val method = when {
            form != null && request.path == SCHOOL_CALENDAR_PATH -> "POST"
            form == null && (request.path == SCHOOL_WELCOME_PATH || MONTH_REQUEST.matches(request.path)) -> "GET"
            else -> throw TimetableFailure(TimetableFailure.Kind.Unavailable)
        }
        val url = checkNotNull(NSURL.URLWithString(SCHOOL_TIMETABLE_ORIGIN + request.path))

        val nativeRequest = NSMutableURLRequest.requestWithURL(url).apply {
            HTTPShouldHandleCookies = false
            HTTPMethod = method
            setValue(request.cookieHeader, forHTTPHeaderField = "Cookie")
            if (url.path == SCHOOL_WELCOME_PATH) {
                setValue("text/html", forHTTPHeaderField = "Accept")
            } else {
                setValue("application/json, text/javascript, */*; q=0.01", forHTTPHeaderField = "Accept")
                setValue("XMLHttpRequest", forHTTPHeaderField = "X-Requested-With")
                setValue(SCHOOL_TIMETABLE_ORIGIN + SCHOOL_WELCOME_PATH, forHTTPHeaderField = "Referer")
            }
            if (form != null) {
                setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField = "Content-Type")
                HTTPBody = form.utf8Data()
            }
        }
        return suspendCancellableCoroutine { continuation ->
            val task = session.dataTaskWithRequest(nativeRequest) { data, response, error ->
                val http = response as? NSHTTPURLResponse
                if (error != null || http == null) {
                    continuation.resumeWithException(TimetableFailure(error.failureKind()))
                } else {
                    continuation.resume(
                        SchoolTimetableResponse(
                            status = http.statusCode.toInt(),
                            body = data?.utf8String().orEmpty(),
                            location = http.valueForHTTPHeaderField("Location"),
                        ),
                    )
                }
            }
            continuation.invokeOnCancellation { task.cancel() }
            task.resume()
        }
    }

    fun close() {
        session.invalidateAndCancel()
    }

    private class NoRedirects : NSObject(), NSURLSessionTaskDelegateProtocol {
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            willPerformHTTPRedirection: NSHTTPURLResponse,
            newRequest: NSURLRequest,
            completionHandler: (NSURLRequest?) -> Unit,
        ) = completionHandler(null)
    }
}

private val MONTH_REQUEST = Regex("""$SCHOOL_MONTH_PATH\?month=[0-9]{4}-(0[1-9]|1[0-2])""")

private fun NSError?.failureKind(): TimetableFailure.Kind =
    if (this != null && domain == NSURLErrorDomain && code in offlineErrorCodes) {
        TimetableFailure.Kind.Offline
    } else {
        TimetableFailure.Kind.Unavailable
    }

private val offlineErrorCodes = setOf(
    NSURLErrorNotConnectedToInternet,
    NSURLErrorDataNotAllowed,
    NSURLErrorInternationalRoamingOff,
)

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.luolit.app.shared.edu

import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIAlertAction
import platform.UIKit.UIAlertActionStyleDefault
import platform.UIKit.UIAlertController
import platform.UIKit.UIAlertControllerStyleAlert
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIBarButtonItemStyle.UIBarButtonItemStyleDone
import platform.UIKit.UIBarButtonItemStyle.UIBarButtonItemStylePlain
import platform.UIKit.UIViewController
import platform.UIKit.navigationItem
import platform.WebKit.WKContentRuleListStore
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationActionPolicy.WKNavigationActionPolicyAllow
import platform.WebKit.WKNavigationActionPolicy.WKNavigationActionPolicyCancel
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationResponsePolicy
import platform.WebKit.WKNavigationResponsePolicy.WKNavigationResponsePolicyAllow
import platform.WebKit.WKNavigationResponsePolicy.WKNavigationResponsePolicyCancel
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

internal class IosEduLoginViewController(
    private val scope: CoroutineScope,
    private val onComplete: suspend (String) -> Boolean,
) : UIViewController(nibName = null, bundle = null), WKNavigationDelegateProtocol {
    private val siteData = WKWebsiteDataStore.nonPersistentDataStore()
    private lateinit var web: WKWebView
    private lateinit var done: UIBarButtonItem
    private var navigationVersion = 0
    private var acceptedResponse = false
    private var innerPage = false
    private var checkingCookies = false
    private var verification: Job? = null
    private var closed = false

    override fun loadView() {
        web = WKWebView(frame = CGRectZero.readValue(), configuration = WKWebViewConfiguration().apply {
            websiteDataStore = siteData
        })
        web.navigationDelegate = this
        view = web
    }

    override fun viewDidLoad() {
        super.viewDidLoad()
        title = "学校教务登录"
        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title = "取消", style = UIBarButtonItemStylePlain, target = this,
            action = NSSelectorFromString("onCancelLogin"),
        )
        done = UIBarButtonItem(
            title = "完成", style = UIBarButtonItemStyleDone, target = this,
            action = NSSelectorFromString("onFinishLogin"),
        ).apply { enabled = false }
        navigationItem.rightBarButtonItem = done

        // Navigation delegates do not see subresources. Block non-school loads there too.
        val rules = WKContentRuleListStore.defaultStore()
        if (rules == null) {
            showMessage("无法开启安全登录，请取消后重试")
            return
        }
        rules.compileContentRuleListForIdentifier(SCHOOL_RULES_ID, encodedContentRuleList = SCHOOL_RULES) { rule, _ ->
            dispatch_async(dispatch_get_main_queue()) {
                if (closed) return@dispatch_async
                if (rule == null) {
                    showMessage("无法开启安全登录，请取消后重试")
                } else {
                    web.configuration.userContentController.addContentRuleList(rule)
                    openSchoolLogin()
                }
            }
        }
    }

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        val action = decidePolicyForNavigationAction
        if (closed || !action.request.URL.isSchoolHttps()) {
            decisionHandler(WKNavigationActionPolicyCancel)
            return
        }
        // Reuse the same private web view for school links targeting a new window.
        if (action.targetFrame == null) {
            decisionHandler(WKNavigationActionPolicyCancel)
            webView.loadRequest(action.request)
            return
        }
        if (action.targetFrame?.mainFrame == true) {
            navigationVersion++
            verification?.cancel()
            verification = null
            innerPage = false
            acceptedResponse = false
            updateDoneButton()
        }
        decisionHandler(WKNavigationActionPolicyAllow)
    }

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationResponse: WKNavigationResponse,
        decisionHandler: (WKNavigationResponsePolicy) -> Unit,
    ) {
        val navigation = decidePolicyForNavigationResponse
        val response = navigation.response
        if (closed || !response.URL.isSchoolHttps()) {
            decisionHandler(WKNavigationResponsePolicyCancel)
            return
        }
        if (navigation.forMainFrame) {
            val status = (response as? NSHTTPURLResponse)?.statusCode
            acceptedResponse = status != null && status in 200L..299L && response.URL.isInnerEduPage()
        }
        decisionHandler(WKNavigationResponsePolicyAllow)
    }

    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        innerPage = acceptedResponse && webView.URL.isInnerEduPage()
        updateDoneButton()
    }

    override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) {
        if (closed || (withError.domain == NSURLErrorDomain && withError.code == NSURLErrorCancelled)) return
        showMessage("无法打开学校登录页，请检查网络后重试", retry = ::openSchoolLogin)
    }

    @ObjCAction
    fun onCancelLogin() = closeLogin()

    @ObjCAction
    fun onFinishLogin() {
        if (closed || !innerPage || checkingCookies || verification != null || !web.URL.isInnerEduPage()) return
        checkingCookies = true
        updateDoneButton()
        val version = navigationVersion
        siteData.httpCookieStore.getAllCookies { cookies ->
            dispatch_async(dispatch_get_main_queue()) {
                if (closed) return@dispatch_async
                checkingCookies = false
                updateDoneButton()
                if (version != navigationVersion || !innerPage || !web.URL.isInnerEduPage()) return@dispatch_async
                val header = applicableCookieHeader(cookies)
                if (header == null) {
                    showMessage("没有取得教务会话，请先在学校页面完成登录")
                } else {
                    verifyThenComplete(header, version)
                }
            }
        }
    }

    private fun verifyThenComplete(header: String, version: Int) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (onComplete(header)) {
                    closeLogin()
                } else {
                    showMessage("无法保存教务会话，请重试")
                }
            } catch (failure: TimetableFailure) {
                if (closed || version != navigationVersion) return@launch
                val message = when (failure.kind) {
                    TimetableFailure.Kind.Expired -> "学校尚未确认登录，请先完成登录"
                    TimetableFailure.Kind.Offline -> "当前设备未连接网络"
                    TimetableFailure.Kind.Unavailable -> "暂时无法确认教务登录，请稍后重试"
                }
                showMessage(message)
            } finally {
                if (version == navigationVersion) {
                    verification = null
                    updateDoneButton()
                }
            }
        }
        verification = job
        updateDoneButton()
        job.start()
    }

    private fun openSchoolLogin() {
        val url = checkNotNull(NSURL.URLWithString("$SCHOOL_TIMETABLE_ORIGIN/"))
        web.loadRequest(NSURLRequest.requestWithURL(url))
    }

    private fun updateDoneButton() {
        done.enabled = innerPage && !checkingCookies && verification == null && !closed
    }

    private fun closeLogin() {
        if (closed) return
        closed = true
        verification?.cancel()
        web.stopLoading()
        web.navigationDelegate = null
        dismissViewControllerAnimated(true, completion = null)
    }

    private fun showMessage(message: String, retry: (() -> Unit)? = null) {
        if (closed || presentedViewController != null) return
        val alert = UIAlertController.alertControllerWithTitle("学校教务登录", message, UIAlertControllerStyleAlert)
        alert.addAction(UIAlertAction.actionWithTitle("知道了", UIAlertActionStyleDefault, handler = null))
        if (retry != null) {
            alert.addAction(UIAlertAction.actionWithTitle("重试", UIAlertActionStyleDefault) { retry() })
        }
        presentViewController(alert, animated = true, completion = null)
    }
}

private fun NSURL?.isSchoolHttps(): Boolean {
    if (this == null || scheme != "https" || user != null || password != null) return false
    if (port != null && port?.intValue != 443) return false
    val host = host?.lowercase() ?: return false
    return host == "lit.edu.cn" || host.endsWith(".lit.edu.cn")
}

private fun NSURL?.isInnerEduPage(): Boolean {
    if (this == null || !isSchoolHttps() || host?.lowercase() != SCHOOL_TIMETABLE_HOST) return false
    val path = path ?: return false
    return path.startsWith("/new/") && path.length > "/new/".length &&
        !path.contains("login", ignoreCase = true) && path != "/new/stampVerify"
}

private fun applicableCookieHeader(cookies: List<*>?): String? {
    val now = NSDate().timeIntervalSince1970
    // 会话只保存一个请求头，Cookie 必须适用于校验页面及两处取数接口。
    val applicable = cookies.orEmpty().asSequence().filterIsInstance<NSHTTPCookie>()
        .filter { cookie ->
            cookie.domain.removePrefix(".").equals(SCHOOL_TIMETABLE_HOST, ignoreCase = true) &&
                (cookie.expiresDate?.timeIntervalSince1970?.let { it > now } ?: true) &&
                SCHOOL_WELCOME_PATH.isCoveredByCookiePath(cookie.path) &&
                SCHOOL_MONTH_PATH.isCoveredByCookiePath(cookie.path) &&
                SCHOOL_CALENDAR_PATH.isCoveredByCookiePath(cookie.path) &&
                cookie.name.isNotEmpty() && cookie.name.none { it <= ' ' || it in "=;\u007f" } &&
                cookie.value.none { it < ' ' || it in ";\u007f" }
        }
        .sortedByDescending { it.path.length }
        .distinctBy { it.name }
        .toList()
    if (applicable.none { it.name == "JSESSIONID" && it.value.isNotBlank() }) return null
    return applicable.joinToString("; ") { "${it.name}=${it.value}" }
}

private fun String.isCoveredByCookiePath(path: String): Boolean {
    if (!path.startsWith('/') || !startsWith(path)) return false
    return this == path || path.endsWith('/') || getOrNull(path.length) == '/'
}

private const val SCHOOL_RULES_ID = "private-edu-login-v1"
private const val SCHOOL_RULES = """
[
  {"trigger":{"url-filter":"^[a-z]+://"},"action":{"type":"block"}},
  {"trigger":{"url-filter":"^https://lit\\.edu\\.cn/"},"action":{"type":"ignore-previous-rules"}},
  {"trigger":{"url-filter":"^https://lit\\.edu\\.cn:443/"},"action":{"type":"ignore-previous-rules"}},
  {"trigger":{"url-filter":"^https://[a-z0-9.-]+\\.lit\\.edu\\.cn/"},"action":{"type":"ignore-previous-rules"}},
  {"trigger":{"url-filter":"^https://[a-z0-9.-]+\\.lit\\.edu\\.cn:443/"},"action":{"type":"ignore-previous-rules"}}
]
"""

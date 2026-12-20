package com.luolit.app.core.model

/**
 * 启动时「要不要自动刷一次教务」。
 *
 * 抽成纯函数是为了能被单测钉住 —— 这条判断出过错：
 * 老实现只看「缓存超过 5 分钟」，完全不看设置里那个「自动刷新」开关，
 * 于是用户明明关掉了自动刷新，每次打开 App 还是会悄悄打一遍教务。
 *
 * 三条规则：
 *  1. **没有缓存**：一定刷。界面是空的，不刷就只能显示「加载中」，
 *     用户会以为坏了。这不是「自动刷新」，是首次加载。
 *  2. **开关关着**：不刷。用户明确说过不要后台自动拉。
 *  3. **开关开着且缓存过期**：刷。
 *
 * @param loggedIn 当前有没有教务登录态。没登录时谈不上刷新。
 * @param hasSnapshot 本机有没有上一次的课表缓存。
 * @param autoRefreshOn 设置里「自动刷新」开关。
 * @param ageSeconds 缓存距今多少秒；没有缓存时传 null。
 * @param staleSeconds 多久算过期。
 */
fun shouldAutoRefreshOnStart(
    loggedIn: Boolean,
    hasSnapshot: Boolean,
    autoRefreshOn: Boolean,
    ageSeconds: Long?,
    staleSeconds: Long = 300L,
): Boolean {
    if (!loggedIn) return false
    // 没有缓存 = 首次加载，必须刷，否则界面一直空着
    if (!hasSnapshot) return true
    // 有缓存但用户关掉了自动刷新：一个字都不许自己拉
    if (!autoRefreshOn) return false
    return (ageSeconds ?: Long.MAX_VALUE) > staleSeconds
}

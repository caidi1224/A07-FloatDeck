package com.a07.desktop.media

import android.service.notification.NotificationListenerService

/**
 * 只为拿媒体会话权限而存在的空服务。
 *
 * Android 里普通应用读 `MediaSessionManager.getActiveSessions()` 需要
 * MEDIA_CONTENT_CONTROL（系统级，装不上），但持有"通知使用权"的应用也可以读。
 * 所以挂一个 NotificationListenerService，把这个权限拿到手，
 * 真正的数据读取和 UI 都在 MediaCard 里做。
 */
class MediaListenerService : NotificationListenerService()

package com.a07.desktop.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * 原厂 Launcher 的 MainPanelService 客户端。
 *
 * 这个 Binder 是**手写实现**（不是 AIDL 生成），所以没法直接用 Stub 代理，
 * 只能按反编译得到的 transaction code 手动 marshalling。
 *
 * 事实来源：docs/01-车机系统架构.md + Launcher.apk 清单
 *   服务   com.omosoft.launcher.service.MainPanelService   exported=true
 *   action 与类名同名，category DEFAULT
 *   descriptor  com.omosoft.launcher.ILauncherSharedOperatorAidl
 *
 * transaction code：
 *   1 addOperatorListener(IBinder)
 *   2 removeOperatorListener(IBinder)
 *   3 getScreenShowType() -> int
 *   4 setScreenShowType(int)
 *   5 isShowDockBar() -> boolean
 *   6 setDockBarShow(boolean)
 *   7 setScreenPanelEnabled(String, boolean)
 *
 * 布尔值在 Parcel 里就是 1/0 的 int，所以 writeBoolean 和 writeInt(1) 字节一致，
 * 两种写法都兼容。
 */
class LauncherPanel(private val ctx: Context) {

    companion object {
        private const val TAG = "A07Dock"
        const val PKG = "com.omosoft.launcher"
        const val SERVICE = "com.omosoft.launcher.service.MainPanelService"
        const val DESCRIPTOR = "com.omosoft.launcher.ILauncherSharedOperatorAidl"

        /** 回调接口，反编译自 ILauncherSharedOperatorListener */
        const val DESCRIPTOR_LISTENER = "com.omosoft.launcher.ILauncherSharedOperatorListener"
        const val CB_ON_SLIDE_WIDGET_SHOW = 1
        const val CB_ON_DOCK_BAR_SHOW = 2

        const val T_ADD_LISTENER = 1
        const val T_REMOVE_LISTENER = 2
        const val T_GET_SCREEN_SHOW = 3
        const val T_SET_SCREEN_SHOW = 4
        const val T_IS_SHOW_DOCK = 5
        const val T_SET_DOCK_SHOW = 6
        const val T_SET_PANEL_ENABLED = 7
    }

    private var binder: IBinder? = null

    var onStateChanged: ((connected: Boolean) -> Unit)? = null

    /** 左侧巡航栏滑出状态，值原样透传（实测 1=滑出 / 0=收起） */
    var onSlideWidgetShow: ((state: Int) -> Unit)? = null

    /** 底部空调栏显隐回调 */
    var onDockBarShow: ((shown: Boolean) -> Unit)? = null

    /**
     * 回调桩。launcher 侧会拿这个 Binder 反向调用我们，
     * descriptor 和 code 必须与反编译结果一致，否则会抛 SecurityException。
     */
    private val listener: Binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != CB_ON_SLIDE_WIDGET_SHOW && code != CB_ON_DOCK_BAR_SHOW) {
                return super.onTransact(code, data, reply, flags)
            }
            try {
                data.enforceInterface(DESCRIPTOR_LISTENER)
            } catch (e: Exception) {
                Log.w(TAG, "回调 descriptor 不匹配: $e")
                return false
            }
            if (code == CB_ON_SLIDE_WIDGET_SHOW) {
                val state = data.readInt()
                Log.i(TAG, "onSlideWidgetShow(state=$state)")
                onSlideWidgetShow?.invoke(state)
            } else {
                val shown = data.readInt() != 0
                Log.i(TAG, "onDockBarShow(shown=$shown)")
                onDockBarShow?.invoke(shown)
            }
            reply?.writeNoException()
            return true
        }
    }

    private var listenerRegistered = false

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binder = service
            Log.i(TAG, "已连上 MainPanelService, binder=$service")
            onStateChanged?.invoke(service != null)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            Log.w(TAG, "MainPanelService 断开")
            onStateChanged?.invoke(false)
        }
    }

    fun bind() {
        if (binder != null) return
        val i = Intent().apply {
            setClassName(PKG, SERVICE)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        runCatching {
            val ok = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE)
            Log.i(TAG, "bindService -> $ok")
        }.onFailure { Log.e(TAG, "bindService 异常: $it") }
    }

    fun unbind() {
        if (binder == null) return
        runCatching { ctx.unbindService(conn) }
        binder = null
    }

    val isConnected: Boolean get() = binder?.isBinderAlive == true

    /** 注册左侧巡航栏 / 空调栏的回调，连上以后调用 */
    fun registerListener(): Boolean {
        if (listenerRegistered) return true
        val b = binder ?: run {
            Log.w(TAG, "未连接，无法注册监听")
            return false
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeStrongBinder(listener)
            val ok = b.transact(T_ADD_LISTENER, data, reply, 0)
            runCatching { reply.readException() }
            listenerRegistered = ok
            Log.i(TAG, "addOperatorListener -> $ok")
            ok
        } catch (e: Exception) {
            Log.e(TAG, "addOperatorListener 失败: $e")
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun unregisterListener(): Boolean {
        if (!listenerRegistered) return true
        val b = binder ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeStrongBinder(listener)
            val ok = b.transact(T_REMOVE_LISTENER, data, reply, 0)
            runCatching { reply.readException() }
            listenerRegistered = false
            Log.i(TAG, "removeOperatorListener -> $ok")
            ok
        } catch (e: Exception) {
            Log.e(TAG, "removeOperatorListener 失败: $e")
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** 巡航栏当前是否显示；连不上时返回 null */
    fun isDockBarShown(): Boolean? = transactBoolRead(T_IS_SHOW_DOCK)

    /** 显示 / 隐藏底部巡航栏 */
    fun setDockBarShown(show: Boolean): Boolean? = transactBoolWrite(T_SET_DOCK_SHOW, show)

    /** 布局模式 0/1/2，对应 key_screen_show */
    fun getScreenShowType(): Int? {
        val b = binder ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            if (!b.transact(T_SET_SCREEN_SHOW - 1, data, reply, 0)) return null
            reply.readException()
            reply.readInt()
        } catch (e: Exception) {
            Log.e(TAG, "getScreenShowType 失败: $e")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun setScreenShowType(type: Int): Boolean? {
        val b = binder ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(type)
            if (!b.transact(T_SET_SCREEN_SHOW, data, reply, 0)) return null
            reply.readException()
            true
        } catch (e: Exception) {
            Log.e(TAG, "setScreenShowType 失败: $e")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** 面板启用/禁用，如 "dock_widget_edit" */
    fun setScreenPanelEnabled(name: String, enabled: Boolean): Boolean? {
        val b = binder ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(name)
            data.writeInt(if (enabled) 1 else 0)
            if (!b.transact(T_SET_PANEL_ENABLED, data, reply, 0)) return null
            reply.readException()
            true
        } catch (e: Exception) {
            Log.e(TAG, "setScreenPanelEnabled 失败: $e")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun transactBoolWrite(code: Int, value: Boolean): Boolean? {
        val b = binder ?: run {
            Log.w(TAG, "未连接，跳过 code=$code")
            return null
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(if (value) 1 else 0)
            val ok = b.transact(code, data, reply, 0)
            Log.i(TAG, "transact code=$code value=$value -> $ok")
            if (!ok) return null
            runCatching { reply.readException() }
            true
        } catch (e: Exception) {
            Log.e(TAG, "transact code=$code 失败: $e")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun transactBoolRead(code: Int): Boolean? {
        val b = binder ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            if (!b.transact(code, data, reply, 0)) return null
            runCatching { reply.readException() }
            val v = reply.readInt() != 0
            Log.i(TAG, "transact code=$code 读出 $v")
            v
        } catch (e: Exception) {
            Log.e(TAG, "transact code=$code 读失败: $e")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

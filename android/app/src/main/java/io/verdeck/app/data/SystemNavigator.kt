package io.verdeck.app.data

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

sealed interface NavOutcome {
    data object Ok : NavOutcome
    data class Info(val message: String) : NavOutcome
    data class Error(val message: String) : NavOutcome
}

object SystemNavigator {

    fun launchApp(context: Context, packageName: String): NavOutcome {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(launchIntent)
                NavOutcome.Ok
            } catch (_: SecurityException) {
                openAppInfo(context, packageName, fallbackNotice = true)
            } catch (_: ActivityNotFoundException) {
                openAppInfo(context, packageName, fallbackNotice = true)
            }
        }
        return openAppInfo(context, packageName, fallbackNotice = true)
    }

    fun openExternalUrl(context: Context, url: String): NavOutcome {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return NavOutcome.Error("尚未设置更新网址")
        }
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            ?: return NavOutcome.Error("网址格式无效")
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return NavOutcome.Error("仅支持打开 http 或 https 网址")
        }

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            NavOutcome.Ok
        } catch (_: ActivityNotFoundException) {
            NavOutcome.Error("未找到可用的系统浏览器")
        } catch (_: SecurityException) {
            NavOutcome.Error("无法调用浏览器打开该网址")
        }
    }

    fun openAppInfo(
        context: Context,
        packageName: String,
        fallbackNotice: Boolean = false,
    ): NavOutcome {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            if (fallbackNotice) {
                NavOutcome.Info("该应用无桌面启动入口，已打开系统应用详情")
            } else {
                NavOutcome.Ok
            }
        } catch (_: ActivityNotFoundException) {
            NavOutcome.Error("无法打开系统应用详情页")
        }
    }

    fun copyToClipboard(context: Context, label: String, text: String): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        return true
    }
}

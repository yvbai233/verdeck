package io.verdeck.app.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import io.verdeck.app.core.InstalledAppSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

interface InstalledPackageSource {
    suspend fun queryTrackedPackages(packageNames: Collection<String>): List<InstalledAppSnapshot>
    suspend fun queryAllInstalledApps(includeSystem: Boolean): List<InstalledAppSnapshot>
    fun observePackageChanges(): Flow<Unit>
}

class PackageRepository(private val appContext: Context) : InstalledPackageSource {

    private val pm: PackageManager = appContext.packageManager
    private val selfPackage: String = appContext.packageName

    override suspend fun queryTrackedPackages(
        packageNames: Collection<String>,
    ): List<InstalledAppSnapshot> = withContext(Dispatchers.IO) {
        if (packageNames.isEmpty()) return@withContext emptyList()
        packageNames.distinct().mapNotNull { pkg ->
            currentCoroutineContext().ensureActive()
            runCatching { getPackageInfoCompat(pkg) }
                .getOrNull()
                ?.let { info ->
                    val appInfo = info.applicationInfo ?: return@let null
                    toSnapshot(
                        info = info,
                        appInfo = appInfo,
                        isSystem = isSystemApplication(appInfo),
                        includeCanLaunch = true,
                    )
                }
        }
    }

    override suspend fun queryAllInstalledApps(
        includeSystem: Boolean,
    ): List<InstalledAppSnapshot> = withContext(Dispatchers.IO) {
        val packages = getInstalledPackagesCompat()
        val collator = Collator.getInstance(Locale.getDefault()).apply {
            strength = Collator.PRIMARY
        }

        val result = ArrayList<InstalledAppSnapshot>(packages.size)
        for (info in packages) {
            currentCoroutineContext().ensureActive()
            if (info.packageName == selfPackage) continue
            val appInfo = info.applicationInfo ?: continue
            val isSystem = isSystemApplication(appInfo)
            if (!includeSystem && isSystem) continue
            result.add(
                toSnapshot(
                    info = info,
                    appInfo = appInfo,
                    isSystem = isSystem,
                    includeCanLaunch = false,
                ),
            )
        }

        result.sortWith { a, b ->
            val sysCmp = a.isSystemApp.compareTo(b.isSystemApp)
            if (sysCmp != 0) sysCmp
            else collator.compare(a.appName, b.appName)
        }
        result
    }

    override fun observePackageChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        awaitClose {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    private fun getPackageInfoCompat(packageName: String): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
    }

    private fun getInstalledPackagesCompat(): List<PackageInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
    }

    private fun isSystemApplication(appInfo: ApplicationInfo): Boolean =
        (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

    private fun toSnapshot(
        info: PackageInfo,
        appInfo: ApplicationInfo,
        isSystem: Boolean,
        includeCanLaunch: Boolean,
    ): InstalledAppSnapshot {
        val label = appInfo.loadLabel(pm).toString().trim().ifEmpty { info.packageName }
        val versionName = info.versionName?.trim().orEmpty().ifEmpty {
            PackageInfoCompat.getLongVersionCode(info).toString()
        }
        val canLaunch = if (includeCanLaunch) {
            pm.getLaunchIntentForPackage(info.packageName) != null
        } else {
            false
        }

        return InstalledAppSnapshot(
            packageName = info.packageName,
            appName = label,
            versionName = versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            isSystemApp = isSystem,
            canLaunch = canLaunch,
        )
    }
}

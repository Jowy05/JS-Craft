package dev.jowy05.jscraft.kiosk

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import dev.jowy05.jscraft.core.AppPrefs

class KioskManager(
    private val context: Context,
    private val prefs: AppPrefs
) {
    private val dpm: DevicePolicyManager =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    val adminComponent: ComponentName =
        ComponentName(context, JsCraftDeviceAdminReceiver::class.java)

    fun isDeviceOwner(): Boolean = try {
        dpm.isDeviceOwnerApp(context.packageName)
    } catch (_: Exception) {
        false
    }

    fun isBatteryOptimizationIgnored(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isGestureNavigationEnabled(): Boolean {
        return try {
            Settings.Secure.getInt(context.contentResolver, "navigation_mode", 0) == 2
        } catch (_: Exception) {
            false
        }
    }

    fun enterKiosk(activity: Activity): Boolean {
        val owner = isDeviceOwner()
        try {
            if (owner) {
                dpm.setLockTaskPackages(adminComponent, arrayOf(context.packageName))
                dpm.setLockTaskFeatures(
                    adminComponent,
                    DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
                )
                if (prefs.kioskSuspendApps) {
                    suspendBackgroundApps()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    activity.window.setSustainedPerformanceMode(true)
                } catch (_: Exception) {
                }
            }
            if (owner || prefs.kioskAutoLock) {
                activity.startLockTask()
                return true
            }
        } catch (_: Exception) {
        }
        return false
    }

    fun exitKiosk(activity: Activity) {
        try {
            activity.stopLockTask()
        } catch (_: Exception) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                activity.window.setSustainedPerformanceMode(false)
            }
        } catch (_: Exception) {
        }
        if (isDeviceOwner()) {
            resumeSuspendedApps()
        }
    }

    private fun suspendBackgroundApps() {
        if (!isDeviceOwner()) return
        try {
            val pm = context.packageManager
            val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            val targets = installed.filter { app ->
                val pkg = app.packageName
                val isUserApp = (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                isUserApp && pkg != context.packageName && !pkg.startsWith("com.google.android.inputmethod")
            }.map { it.packageName }
            if (targets.isNotEmpty()) {
                // Se apunta antes: Android mantiene la suspensión aunque la app se cierre o se reinicie.
                prefs.suspendedPackages = prefs.suspendedPackages + targets
                dpm.setPackagesSuspended(adminComponent, targets.toTypedArray(), true)
            }
        } catch (_: Exception) {
        }
    }

    fun resumeSuspendedApps() {
        val pending = prefs.suspendedPackages
        if (!isDeviceOwner() || pending.isEmpty()) return
        try {
            val failed = dpm.setPackagesSuspended(adminComponent, pending.toTypedArray(), false)
            // Solo quedan pendientes las que Android no ha podido liberar y siguen instaladas.
            prefs.suspendedPackages = failed.filter { pkg ->
                try {
                    context.packageManager.getApplicationInfo(pkg, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
            }.toSet()
        } catch (_: Exception) {
        }
    }

    fun isLocked(): Boolean = try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
    } catch (_: Exception) {
        false
    }

    /** Deja de ser Device Owner. Sin esto la app no se podría desinstalar sin restablecer el móvil. */
    fun removeDeviceOwner(activity: Activity): Boolean {
        exitKiosk(activity)
        return try {
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(context.packageName)
            !isDeviceOwner()
        } catch (_: Exception) {
            false
        }
    }

    fun adbProvisionCommand(): String =
        "adb shell dpm set-device-owner ${context.packageName}/.kiosk.JsCraftDeviceAdminReceiver"
}

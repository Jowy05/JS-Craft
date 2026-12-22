package dev.jowy05.jscraft.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build

/** Por qué murió la app la última vez, según Android (desde Android 11). */
object AppExitReason {
    /** El último cierre si no fue normal, en claro; `null` si no lo hay o Android no lo sabe. */
    fun last(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .firstOrNull { it.processName == context.packageName }
                ?.let { describe(it.reason, it.status) }
        } catch (_: Exception) {
            null
        }
    }

    fun describe(reason: Int, status: Int = 0): String? = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Android cerró la app por falta de memoria"
        // Muchos móviles no distinguen la falta de memoria: solo dicen que la mató una señal 9.
        ApplicationExitInfo.REASON_SIGNALED ->
            if (status == 9) "Android cerró la app de golpe (casi siempre por memoria o ahorro de batería)" else "la app se cerró por la señal $status"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "la app falló"
        ApplicationExitInfo.REASON_ANR -> "la app dejó de responder"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android cerró la app por gastar demasiado"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "la app se cerró desde los ajustes o la lista de recientes"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "Android reinició la app al cambiar un permiso"
        else -> null
    }
}

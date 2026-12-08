package com.feelime.ime

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import com.feelime.ime.panel.RecentScreenshot

/**
 * 剪贴板「最近截图」的照片权限：直接弹系统授权窗（同 Gboard），不用再翻系统设置。
 * 系统不再弹窗（被永久拒绝）时秒回拒绝，此时退回打开本应用设置页。
 */
class PhotoPermissionActivity : Activity() {

    private var requested = false
    private var askedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        if (savedInstanceState != null) requested = true
        if (RecentScreenshot.hasPermission(this)) {
            notifyGranted()
            finish()
            return
        }
        if (!requested) {
            requested = true
            askedAt = SystemClock.elapsedRealtime()
            val perm = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES
            else android.Manifest.permission.READ_EXTERNAL_STORAGE
            requestPermissions(arrayOf(perm), REQUEST_CODE)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        if (requestCode != REQUEST_CODE) return
        val granted = grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            notifyGranted()
        } else if (SystemClock.elapsedRealtime() - askedAt < 300L) {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        finish()
    }

    private fun notifyGranted() {
        sendBroadcast(Intent(ACTION_PHOTO_PERMISSION_GRANTED).setPackage(packageName))
    }

    companion object {
        private const val REQUEST_CODE = 4202
        const val ACTION_PHOTO_PERMISSION_GRANTED = "com.feelime.ime.PHOTO_PERMISSION_GRANTED"
    }
}

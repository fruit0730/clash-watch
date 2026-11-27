package com.github.kr328.clash

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.github.kr328.clash.common.log.Log

/**
 * Device Administrator component.
 *
 * Once activated (via `dpm set-active-admin`, done at install time with root),
 * Android treats this app as a device-admin: it can no longer be force-stopped
 * and vendor memory guards (ColorOS Athena / low-memory killer) exempt it.
 * Combined with the system "Always-on VPN", this keeps the VPN resident with
 * no app-side polling and negligible battery cost.
 *
 * No admin policies are actually exercised; the receiver exists purely to hold
 * the device-admin protection level.
 */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        Log.i("Device admin enabled: app protected from force-stop / memory kill")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.i("Device admin disabled")
    }
}

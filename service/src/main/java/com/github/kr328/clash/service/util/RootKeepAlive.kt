package com.github.kr328.clash.service.util

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.service.store.ServiceStore
import java.util.concurrent.TimeUnit

/**
 * Root-assisted, battery-friendly keep-alive for low-RAM watch devices.
 *
 * The primary keep-alive is the **system "Always-on VPN"** feature
 * (`Settings.Secure.always_on_vpn_app`). Once registered, Android's own
 * VpnManagerService monitors the tunnel and restarts it on disconnect / at
 * boot - entirely event-driven, with **no app-side polling and no extra
 * wakeups**, so it costs essentially zero battery.
 *
 * Root is used only for a one-shot hardening when the service starts:
 *  1. register this package as the Always-on VPN (non-lockdown, so the watch
 *     still has network if the tunnel is briefly down);
 *  2. pin both app processes with oom_score_adj=-1000 so the low-memory
 *     killer never reclaims them (avoids the disconnect in the first place);
 *  3. whitelist against Doze / vendor idle management.
 *
 * Because [protect] runs in the service's onCreate, every system-initiated
 * restart re-applies the hardening automatically - no watchdog loop needed.
 * Everything degrades gracefully to a no-op when root is unavailable.
 */
object RootKeepAlive {
    private const val TAG = "RootKeepAlive"

    @Volatile
    private var rootConfirmed = false

    private fun su(cmd: String, timeoutMs: Long = 8000): String? {
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
                return null
            }
            if (proc.exitValue() == 0) out else null
        } catch (e: Exception) {
            null
        }
    }

    val rootAvailable: Boolean
        get() {
            if (rootConfirmed) return true
            val ok = su("id")?.contains("uid=0") == true
            if (ok) rootConfirmed = true
            return ok
        }

    /** Called from the VPN / proxy service's onCreate. Fully async, no polling. */
    fun protect(context: Context) {
        val pkg = context.packageName

        Thread({
            if (!rootAvailable) {
                Log.d("$TAG: root unavailable, skip")
                return@Thread
            }

            try {
                // 1. System Always-on VPN: the OS itself keeps the tunnel up
                //    and reconnects on drop / reboot. Non-lockdown (0) keeps
                //    the watch online even if the VPN is momentarily down.
                su("settings put secure always_on_vpn_app $pkg")
                su("settings put secure always_on_vpn_lockdown 0")

                // 1b. Device Admin: once active, the system forbids force-stop
                //    and vendor memory guards (Athena / LMK) exempt the app,
                //    so the VPN process stays resident. Idempotent.
                //    Gated by the "设备管理器保活" switch in Settings.
                if (ServiceStore(context).deviceAdminKeepAlive) {
                    su("dpm set-active-admin $pkg/com.github.kr328.clash.AdminReceiver")
                } else {
                    removeAdmin(context)
                }

                // 2. One-shot: shield main + :background processes from LMKD.
                //    Use pgrep -f (full cmdline): pidof fails on names >15 chars.
                su(
                    "for p in \$(pgrep -f $pkg 2>/dev/null); do " +
                        "echo -1000 > /proc/\$p/oom_score_adj 2>/dev/null; done"
                )

                // 3. One-shot: Doze / vendor idle whitelist + background appops.
                su("dumpsys deviceidle whitelist +$pkg")
                su("cmd appops set $pkg RUN_IN_BACKGROUND allow")
                su("cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
                su("cmd activity set-inactive $pkg false")

                // AMS re-computes oom_score_adj when TunService turns
                // foreground, overwriting the pin above. Re-pin once after it
                // settles (one-shot delay - not a polling loop).
                Thread.sleep(4000)
                su(
                    "for p in \$(pgrep -f $pkg 2>/dev/null); do " +
                        "echo -1000 > /proc/\$p/oom_score_adj 2>/dev/null; done"
                )

                Log.i("$TAG: always-on VPN + root hardening applied for $pkg")
            } catch (e: Exception) {
                Log.w("$TAG: protect failed: ${e.message}")
            }
        }, "cmfa-root-keepalive").start()
    }

    /**
     * Called when the USER explicitly turns the VPN off (stopClashService).
     * Releases the keep-alive so the app returns to normal:
     *  - clear Always-on VPN so the system does NOT auto-restart it;
     *  - deactivate Device Admin so the app can be stopped / uninstalled.
     * Fully async; no-op without root. Re-armed by [protect] on next start.
     */
    fun unprotect(context: Context) {
        // An app can always remove its OWN active admin via the framework API
        // (no root / testOnly needed, unlike `dpm remove-active-admin`).
        removeAdmin(context)

        Thread({
            if (!rootAvailable) return@Thread

            try {
                su("settings delete secure always_on_vpn_app")
                su("settings delete secure always_on_vpn_lockdown")

                Log.i("$TAG: keep-alive released (VPN off): always-on cleared, device admin removed")
            } catch (e: Exception) {
                Log.w("$TAG: unprotect failed: ${e.message}")
            }
        }, "cmfa-root-unkeepalive").start()
    }

    /**
     * Activate / deactivate Device Admin on user request (Settings switch
     * "设备管理器保活"). Activation needs root on this watch (`dpm`); removal
     * uses the framework API which the owning app is always allowed to call.
     */
    fun applyDeviceAdmin(context: Context, enable: Boolean) {
        val pkg = context.packageName

        if (!enable) {
            removeAdmin(context)
            Log.i("$TAG: device admin disabled by user")
            return
        }

        Thread({
            if (!rootAvailable) {
                Log.w("$TAG: root unavailable, cannot activate device admin")
                return@Thread
            }

            try {
                su("dpm set-active-admin $pkg/com.github.kr328.clash.AdminReceiver")
                Log.i("$TAG: device admin enabled by user")
            } catch (e: Exception) {
                Log.w("$TAG: applyDeviceAdmin failed: ${e.message}")
            }
        }, "cmfa-device-admin").start()
    }

    /** Remove our own active admin (always allowed for the owning app). */
    private fun removeAdmin(context: Context) {
        try {
            val dpm =
                context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            dpm.removeActiveAdmin(
                ComponentName(context.packageName, "com.github.kr328.clash.AdminReceiver")
            )
        } catch (e: Exception) {
            Log.w("$TAG: removeActiveAdmin failed: ${e.message}")
        }
    }
}

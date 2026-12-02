package com.cantoshub

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.facebook.react.PackageList
import com.facebook.react.ReactApplication
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint.loadReactNative
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import rikka.shizuku.Shizuku

class MainApplication : Application(), ReactApplication {

  override val reactHost: ReactHost by lazy {
    getDefaultReactHost(
      context = applicationContext,
      packageList =
        PackageList(this).packages.apply {
          // Packages that cannot be autolinked yet can be added manually here, for example:
          // add(MyReactNativePackage())
          add(CantosHubPackage())
        },
    )
  }

  override fun onCreate() {
    super.onCreate()
    // ShizukuKickActivity's ":kick" process only shows a window for a moment: no React Native,
    // no PRO watchers there.
    if (!isMainProcess()) return
    loadReactNative(this)
    AdbShell.init(this)
    ProKeeper.init(this)
    // Shizuku came back (or was already running): catch up on owed work through it.
    try {
      Shizuku.addBinderReceivedListenerSticky { onShellReady(this) }
    } catch (e: Exception) { }
    // The built-in connection is never opened from here (or anywhere in the background): each
    // connection pops Android's "Wireless debugging connected" alert. It connects when
    // CantosHub's screen opens (MainActivity -> ProKeeper), and owed work runs then.
    watchWifi()
  }

  /**
   * Wireless debugging switches itself off when the phone leaves its Wi-Fi. Only the app's PRO
   * status follows the network here: no reconnect and no PRO work when Wi-Fi comes back - that
   * switched Wireless debugging on again from the background and popped Android's alert (or its
   * "Allow on this network?" dialog) every time the phone joined another Wi-Fi.
   */
  private fun watchWifi() {
    try {
      val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
      cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        private var onWifi = AdbShell.onWifi(this@MainApplication)

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
          val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
          val paired = AdbShell.isPaired(this@MainApplication)
          if (paired && !wifi && onWifi) leftWifi()
          if (paired && wifi != onWifi) AdbShell.onChange?.invoke() // the app's PRO status follows
          onWifi = wifi
        }

        override fun onLost(network: Network) {
          if (onWifi) {
            leftWifi()
            AdbShell.onChange?.invoke()
          }
          onWifi = false
        }

        // Wireless debugging went off with the Wi-Fi, and the connection with it: drop it rather
        // than keep a dead one. Not when only the default network flipped and it's still on.
        private fun leftWifi() {
          if (AdbShell.isConnected() && !AdbShell.wirelessOn(this@MainApplication)) AdbShell.disconnect()
        }
      })
    } catch (e: Exception) { }
  }

  private fun isMainProcess(): Boolean {
    val name = try {
      if (android.os.Build.VERSION.SDK_INT >= 28) {
        getProcessName()
      } else {
        java.io.File("/proc/self/cmdline").readText().trim { it <= ' ' || it == '\u0000' }
      }
    } catch (e: Exception) {
      null
    }
    return name == null || name == packageName
  }

  companion object {
    /**
     * A shell is available again (Shizuku or built-in): give back a top bar Kids lock left
     * off, undo frozen apps / lowered resolution a boost left, and lock the bar again if
     * Kids Mode is on.
     */
    fun onShellReady(ctx: Context) {
      KidsService.releaseBar(ctx)
      KidsService.restorePip(ctx)
      BoostService.undoLeftovers(ctx)
      KidsService.instance?.reapplyLock()
      HiddenApps.rehideClosed(ctx)
    }
  }
}

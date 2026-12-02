package com.cantoshub

import android.app.Activity
import android.os.Process

/**
 * Invisible, for a moment, in its own process (":kick"), right after CantosHub started Shizuku.
 *
 * Shizuku's helper hands its connection to an app when one of that app's processes newly shows
 * a screen. CantosHub's own screen was already showing when it started the helper, so the
 * connection only arrived after leaving CantosHub and coming back - and opening CantosHub again
 * before it arrived started Shizuku a second time, killing the first. A new process showing a
 * window for a moment triggers the hand-over right away.
 */
class ShizukuKickActivity : Activity() {
  override fun onResume() {
    super.onResume()
    window.decorView.postDelayed({
      finish()
      @Suppress("DEPRECATION")
      overridePendingTransition(0, 0)
    }, 300)
  }

  override fun onDestroy() {
    super.onDestroy()
    // Nothing else ever runs in ":kick".
    Process.killProcess(Process.myPid())
  }
}

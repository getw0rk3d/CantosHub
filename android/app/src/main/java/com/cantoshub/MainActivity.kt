package com.cantoshub

import com.facebook.react.ReactActivity
import com.facebook.react.ReactActivityDelegate
import com.facebook.react.defaults.DefaultNewArchitectureEntryPoint.fabricEnabled
import com.facebook.react.defaults.DefaultReactActivityDelegate

class MainActivity : ReactActivity() {

  /**
   * Returns the name of the main component registered from JavaScript. This is used to schedule
   * rendering of the component.
   */
  override fun getMainComponentName(): String = "CantosHub"

  companion object {
    /** True while CantosHub's screen is really in front (Kids Mode uses it to drop its cover). */
    @Volatile
    var resumed = false
      private set
  }

  override fun onResume() {
    super.onResume()
    resumed = true
    // The one moment PRO may connect (never from the background): Shizuku if it's running,
    // else the built-in connection, starting Shizuku over it when it's installed. Then owed
    // work runs - e.g. a hidden game played from here is hidden again once it has closed.
    ProKeeper.onAppInFront(this)
  }

  override fun onPause() {
    resumed = false
    super.onPause()
  }

  /**
   * Returns the instance of the [ReactActivityDelegate]. We use [DefaultReactActivityDelegate]
   * which allows you to enable New Architecture with a single boolean flags [fabricEnabled]
   */
  override fun createReactActivityDelegate(): ReactActivityDelegate =
      DefaultReactActivityDelegate(this, mainComponentName, fabricEnabled)
}

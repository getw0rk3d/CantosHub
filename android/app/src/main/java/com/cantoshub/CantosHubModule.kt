package com.cantoshub

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.Base64
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

/**
 * RN bridge for CantosHub. Exposes permission status/launchers, live telemetry,
 * boost service control, and quick toggle setters (no-root), plus the optional
 * Shizuku "Pro" tier (owner-authorized ADB-level access — still no root).
 */
class CantosHubModule(private val ctx: ReactApplicationContext) :
  ReactContextBaseJavaModule(ctx) {

  override fun getName() = "CantosHub"

  private var shizukuPromise: Promise? = null
  private val shizukuPermListener =
    Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
      if (requestCode == SHIZUKU_REQ) {
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
          KidsService.releaseBar(ctx)
          BoostService.undoLeftovers(ctx)
        }
        shizukuPromise?.resolve(grantResult == PackageManager.PERMISSION_GRANTED)
        shizukuPromise = null
      }
    }

  // "Forgot Kids PIN": the phone's own lock-screen check unlocks Kids Mode.
  private var credPromise: Promise? = null
  private var homePromise: Promise? = null
  private val activityListener = object : BaseActivityEventListener() {
    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
      if (requestCode == HOME_REQ) {
        val held = isHomeRoleHeld()
        if (!held) KidsPrefs.setTookHome(ctx, false)
        // Declined: put the Home alias back the way it was so CantosHub isn't offered as a launcher.
        if (!held && !KidsPrefs.isActive(ctx)) KidsService.setHomeAliasEnabled(ctx, false)
        homePromise?.resolve(held)
        homePromise = null
        return
      }
      if (requestCode != CRED_REQ) return
      KidsPrefs.allowSystemFor(ctx, 0)
      val ok = resultCode == Activity.RESULT_OK
      if (ok) {
        KidsPrefs.clearPinFails(ctx)
        stopKidsNow()
      }
      credPromise?.resolve(ok)
      credPromise = null
    }
  }

  init {
    ctx.addActivityEventListener(activityListener)
    // The built-in connection came or went: the app re-reads its PRO status.
    AdbShell.onChange = {
      try {
        ctx.getJSModule(
          com.facebook.react.modules.core.DeviceEventManagerModule.RCTDeviceEventEmitter::class.java,
        ).emit("CantosHubShellChanged", null)
      } catch (e: Exception) {
      }
    }
    try {
      Shizuku.addRequestPermissionResultListener(shizukuPermListener)
    } catch (e: Exception) {
      // Shizuku not present yet; status calls will just report unavailable.
    }
  }

  override fun invalidate() {
    try {
      Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
    } catch (e: Exception) {
    }
    super.invalidate()
  }

  companion object {
    private const val SHIZUKU_REQ = 4001
    private const val CRED_REQ = 4002
    private const val HOME_REQ = 4003
    private const val SAMSUNG_HOME = "com.sec.android.app.launcher"
    // Home apps with no Hide apps of their own: hiding there would mean switching apps off.
    private val NO_HIDE_HOMES = setOf("com.google.android.apps.nexuslauncher", "com.android.launcher3")
  }

  // --- Permissions ---
  @ReactMethod
  fun getPermissionStatus(promise: Promise) {
    try {
      val m = Arguments.createMap()
      m.putBoolean("usageAccess", hasUsageAccess())
      m.putBoolean("writeSettings", Settings.System.canWrite(ctx))
      m.putBoolean("dndAccess", hasDndAccess())
      m.putBoolean("overlay", Settings.canDrawOverlays(ctx))
      m.putBoolean("ignoreBatteryOptimizations", isIgnoringBattery())
      m.putBoolean("notifications", hasNotifications())
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("PERM_ERR", e)
    }
  }

  @ReactMethod
  fun openPermissionSettings(which: String) {
    val pkg = "package:${ctx.packageName}"
    val intent = when (which) {
      "usageAccess" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
      "writeSettings" -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse(pkg))
      "dndAccess" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
      "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse(pkg))
      "ignoreBatteryOptimizations" ->
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse(pkg))
      "notifications" -> notificationSettingsIntent()
      else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse(pkg))
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      ctx.startActivity(intent)
    } catch (e: Exception) {
      val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse(pkg))
      fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      ctx.startActivity(fallback)
    }
  }

  private fun notificationSettingsIntent(): Intent {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
    } else {
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
    }
  }

  // --- Telemetry ---
  @ReactMethod
  fun getTelemetry(promise: Promise) {
    try {
      val m = Arguments.createMap()
      val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
      m.putInt("batteryLevel", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))

      val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
      val mi = ActivityManager.MemoryInfo()
      am.getMemoryInfo(mi)
      m.putDouble("totalMem", mi.totalMem.toDouble())
      m.putDouble("availMem", mi.availMem.toDouble())
      m.putBoolean("lowMemory", mi.lowMemory)

      val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
      val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm.currentThermalStatus else -1
      m.putInt("thermalStatus", thermal)
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("TELEMETRY_ERR", e)
    }
  }

  // --- Boost service control ---
  @ReactMethod
  fun startBoost(profileJson: String, showOverlay: Boolean, freeRam: Boolean, promise: Promise) {
    try {
      val intent = Intent(ctx, BoostService::class.java).apply {
        action = BoostService.ACTION_START
        putExtra(BoostService.EXTRA_PROFILE, profileJson)
        putExtra(BoostService.EXTRA_OVERLAY, showOverlay)
        putExtra(BoostService.EXTRA_FREERAM, freeRam)
      }
      startBoostService(intent)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("BOOST_START_ERR", e)
    }
  }

  @ReactMethod
  fun startAutoBoost(profilesJson: String, showOverlay: Boolean, freeRam: Boolean, promise: Promise) {
    try {
      val intent = Intent(ctx, BoostService::class.java).apply {
        action = BoostService.ACTION_START_AUTO
        putExtra(BoostService.EXTRA_PROFILES, profilesJson)
        putExtra(BoostService.EXTRA_OVERLAY, showOverlay)
        putExtra(BoostService.EXTRA_FREERAM, freeRam)
      }
      startBoostService(intent)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("BOOST_AUTO_ERR", e)
    }
  }

  // --- Kids Mode ---
  @ReactMethod
  fun kidsGetConfig(promise: Promise) {
    try {
      val m = Arguments.createMap()
      m.putBoolean("active", KidsPrefs.isActive(ctx))
      m.putBoolean("running", KidsService.isRunning)
      m.putBoolean("hasPin", KidsPrefs.hasPin(ctx))
      val arr = Arguments.createArray()
      val allowed = KidsPrefs.allowed(ctx)
      allowed.forEach { arr.pushString(it) }
      m.putArray("allowed", arr)
      // Kids apps hidden from the phone right now (however they were hidden), and the ones
      // asleep until opened, which CantosHub can't hide.
      val hidden = HiddenApps.hidden(ctx)
      m.putArray("hiddenFromPhone", Arguments.fromList(allowed.filter { it in hidden }))
      m.putArray("asleep", Arguments.fromList(allowed.filter { HiddenApps.asleep(ctx, it) }))
      val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
      m.putBoolean("deviceSecure", km.isDeviceSecure)
      m.putBoolean("strongLock", ShizukuManager.hasPermission())
      m.putBoolean("a11yLock", KidsAccessibilityService.isEnabled(ctx))
      m.putBoolean("homeRole", isHomeRoleHeld())
      m.putBoolean("gestureNav", KidsService.usesGestureNav(ctx))
      // Kids Mode borrowed Home and has ended: keep asking until a real default Home is saved.
      // Once a real default exists again, hand the Home button back for good.
      val owesHome = KidsPrefs.tookHome(ctx) && !KidsPrefs.isActive(ctx)
      val handedBack = owesHome && defaultHomeSet()
      if (handedBack) {
        KidsPrefs.setTookHome(ctx, false)
        KidsService.setHomeAliasEnabled(ctx, false)
      }
      m.putBoolean("homeRoleTaken", owesHome && !handedBack)
      m.putString("restricted", restrictedSettingsState())
      // Top bar still off from Kids lock: retry now, and tell the parent if Shizuku is gone.
      KidsService.releaseBar(ctx)
      m.putBoolean("barStuck", !KidsPrefs.isActive(ctx) && KidsPrefs.barLocked(ctx) && !ShizukuManager.canRun())
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("KIDS_CFG_ERR", e)
    }
  }

  @ReactMethod
  fun kidsSetAllowed(json: String, promise: Promise) {
    try {
      val arr = JSONArray(json)
      KidsPrefs.setAllowed(ctx, (0 until arr.length()).map { arr.optString(it) })
      // Taken off the Kids list: an app hidden from the phone in the Kids tab comes back, or
      // nothing would show it any more.
      val dropped = KidsPrefs.kidsHidden(ctx) - KidsPrefs.allowed(ctx)
      if (dropped.isNotEmpty()) {
        HiddenApps.show(ctx, dropped) { shown -> KidsPrefs.setKidsHidden(ctx, KidsPrefs.kidsHidden(ctx) - shown.toSet()) }
      }
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("KIDS_ALLOWED_ERR", e)
    }
  }

  /**
   * Which Kids apps to hide from the phone (PRO): they disappear from the Home screen and app
   * drawer but stay on the kids screen, which switches one on while it's used (HiddenApps).
   * Kids apps not in [packageNames] that are hidden come back. Resolves {hidden, shown,
   * asleep, failed}: asleep apps can't be hidden from here (only the system changes that).
   */
  @ReactMethod
  fun kidsSetHidden(packageNames: ReadableArray, promise: Promise) {
    val allowed = KidsPrefs.allowed(ctx)
    val want = packageNames.toArrayList().mapNotNull { it as? String }.filter { it in allowed }.toSet()
    val hiddenNow = HiddenApps.hidden(ctx).filter { it in allowed }.toSet()
    val asleep = want.filter { it !in hiddenNow && HiddenApps.asleep(ctx, it) }
    val toHide = want - hiddenNow - asleep.toSet()
    val toShow = hiddenNow - want
    HiddenApps.hide(ctx, toHide) { hidden ->
      HiddenApps.show(ctx, toShow) { shown ->
        KidsPrefs.setKidsHidden(ctx, (KidsPrefs.kidsHidden(ctx) - shown.toSet()) + hidden)
        val m = Arguments.createMap()
        m.putArray("hidden", Arguments.fromList(hidden))
        m.putArray("shown", Arguments.fromList(shown))
        m.putArray("asleep", Arguments.fromList(asleep))
        m.putArray("failed", Arguments.fromList(((toHide - hidden.toSet()) + (toShow - shown.toSet())).toList()))
        promise.resolve(m)
      }
    }
  }

  /** Set or change the parent PIN. Changing an existing PIN needs the old one. */
  @ReactMethod
  fun kidsSetPin(oldPin: String, newPin: String, promise: Promise) {
    if (newPin.length < 4 || !newPin.all { it.isDigit() }) {
      promise.resolve(false)
      return
    }
    if (KidsPrefs.hasPin(ctx) && !KidsPrefs.checkPin(ctx, oldPin)) {
      promise.resolve(false)
      return
    }
    KidsPrefs.setPin(ctx, newPin)
    promise.resolve(true)
  }

  /** Returns "OK" or why it can't start: NO_PIN, NO_APPS, NO_OVERLAY, NO_USAGE. */
  @ReactMethod
  fun kidsStart(promise: Promise) {
    when {
      !KidsPrefs.hasPin(ctx) -> promise.resolve("NO_PIN")
      KidsPrefs.allowed(ctx).isEmpty() -> promise.resolve("NO_APPS")
      !Settings.canDrawOverlays(ctx) -> promise.resolve("NO_OVERLAY")
      !hasUsageAccess() -> promise.resolve("NO_USAGE")
      else -> {
        KidsPrefs.setUsed(ctx, emptySet())
        KidsPrefs.setActive(ctx, true)
        KidsService.start(ctx)
        promise.resolve("OK")
      }
    }
  }

  /**
   * Resolves {ok, waitMs}. waitMs > 0: too many wrong PINs, the pad waits that long (a PIN
   * typed meanwhile isn't checked or counted). The phone's own lock still works.
   */
  @ReactMethod
  fun kidsStop(pin: String, promise: Promise) {
    val m = Arguments.createMap()
    val left = KidsPrefs.pinWaitLeftMs(ctx)
    val ok = left == 0L && KidsPrefs.checkPin(ctx, pin)
    if (ok) {
      KidsPrefs.clearPinFails(ctx)
      stopKidsNow()
    }
    m.putBoolean("ok", ok)
    m.putDouble("waitMs", (if (ok) 0L else if (left > 0) left else KidsPrefs.notePinFail(ctx)).toDouble())
    promise.resolve(m)
  }

  @ReactMethod
  fun kidsUnlockWithDeviceCredential(promise: Promise) {
    try {
      val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
      val activity = ctx.currentActivity
      @Suppress("DEPRECATION")
      val intent = km.createConfirmDeviceCredentialIntent("Exit Kids Mode", "Confirm it's you to unlock the phone")
      if (!km.isDeviceSecure || intent == null || activity == null) {
        promise.resolve(false)
        return
      }
      KidsPrefs.allowSystemFor(ctx, 120_000)
      credPromise = promise
      activity.startActivityForResult(intent, CRED_REQ)
    } catch (e: Exception) {
      KidsPrefs.allowSystemFor(ctx, 0)
      promise.reject("KIDS_CRED_ERR", e)
    }
  }

  /**
   * Open the Kids lock switch itself (its own page in Accessibility) so the parent
   * doesn't have to hunt for it; falls back to the Accessibility list.
   */
  @ReactMethod
  fun openAccessibilitySettings(promise: Promise) {
    val me = ComponentName(ctx, KidsAccessibilityService::class.java).flattenToString()
    val direct = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
      .putExtra(Intent.EXTRA_COMPONENT_NAME, me)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    for (i in listOf(direct, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
      try {
        ctx.startActivity(i)
        promise.resolve(true)
        return
      } catch (e: Exception) {
      }
    }
    promise.resolve(false)
  }

  /**
   * "allowed" / "denied" / "unknown": Android 13+ blocks Accessibility for apps installed
   * outside an app store until the owner taps App info -> menu -> Allow restricted settings.
   */
  private fun restrictedSettingsState(): String = try {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
      "allowed"
    } else {
      val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
      when (ops.unsafeCheckOpNoThrow("android:access_restricted_settings", Process.myUid(), ctx.packageName)) {
        AppOpsManager.MODE_ALLOWED -> "allowed"
        AppOpsManager.MODE_ERRORED, AppOpsManager.MODE_IGNORED -> "denied"
        else -> "unknown"
      }
    }
  } catch (e: Exception) {
    "unknown"
  }

  private fun isHomeRoleHeld(): Boolean = KidsService.homeRoleHeld(ctx)

  /**
   * Kids Mode without Shizuku: make the kids screen the Home app through Android's own
   * "set as default Home app" prompt (the user confirms it). The Home alias is switched on
   * first so CantosHub qualifies. Call it AFTER kidsStart: the app's self-heal (reconcile)
   * switches the alias off whenever Kids Mode is not active, which would cancel the role.
   * When Kids Mode ends the alias goes off, and the parent re-picks their Home through
   * openHomeChooser. Resolves true if CantosHub is now the Home app.
   */
  @ReactMethod
  fun kidsRequestHomeRole(promise: Promise) {
    // Swipe navigation stops working while another app is Home on Samsung (usesGestureNav).
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || KidsService.usesGestureNav(ctx)) { promise.resolve(false); return }
    try {
      KidsService.setHomeAliasEnabled(ctx, true)
      val rm = ctx.getSystemService(Context.ROLE_SERVICE) as RoleManager
      if (rm.isRoleHeld(RoleManager.ROLE_HOME)) { promise.resolve(true); return }
      val activity = ctx.currentActivity
      if (activity == null || !rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
        KidsService.setHomeAliasEnabled(ctx, KidsPrefs.isActive(ctx))
        promise.resolve(false)
        return
      }
      homePromise?.resolve(false)
      homePromise = promise
      // Recorded now, not in onActivityResult: granting the role relaunches CantosHub as the
      // new Home and the result never arrives. Harmless if declined - the unlock only keeps
      // Home when the role is really held (KidsService.releaseSystemLock).
      KidsPrefs.setTookHome(ctx, true)
      activity.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), HOME_REQ)
    } catch (e: Exception) {
      homePromise = null
      promise.resolve(false)
    }
  }

  /**
   * Hide games without Shizuku: open the launcher's own settings, where Samsung's One UI
   * Home has "Hide apps on Home and Apps screens". Resolves "samsung" when that page opened,
   * "home" for the generic Home settings, "" if neither exists.
   */
  @ReactMethod
  fun openLauncherHideApps(promise: Promise) {
    val home = homePackage()
    // Samsung's settings page only helps when One UI Home is the Home app (not Nova on a Galaxy).
    if (home == null || home == SAMSUNG_HOME) {
      try { ctx.startActivity(samsungHomeSettings()); promise.resolve("samsung"); return } catch (e: Exception) {}
    }
    // Another Home app: its own settings (where Nova, Lawnchair, Niagara... keep Hide apps).
    if (home != null) {
      try {
        ctx.startActivity(
          Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(home).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        promise.resolve("home")
        return
      } catch (e: Exception) {}
    }
    try {
      ctx.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      promise.resolve("home")
    } catch (e: Exception) {
      promise.resolve("")
    }
  }

  /**
   * Can the Home screen hide apps by itself? Apps hidden that way stay switched on, so their
   * notifications, background sync and Play Store updates keep working - unlike CantosHub's own
   * hide (pm disable-user), the only kind Android's shell allows, which stops all of that.
   * kind: "samsung" (One UI Home: "Hide apps on Home and Apps screens"), "launcher" (another
   * Home app; most have Hide apps in their settings), "none" (Pixel / stock Launcher3 can't).
   */
  @ReactMethod
  fun homeHideInfo(promise: Promise) {
    val pm = ctx.packageManager
    val home = homePackage()
    val samsungThere = try {
      pm.resolveActivity(samsungHomeSettings(), 0) != null
    } catch (e: Exception) {
      false
    }
    val kind = when {
      home == SAMSUNG_HOME && samsungThere -> "samsung"
      home == null -> if (samsungThere) "samsung" else "none" // e.g. Kids Mode holds Home right now
      home in NO_HIDE_HOMES -> "none"
      else -> "launcher"
    }
    val label = try {
      val pkg = if (kind == "samsung") SAMSUNG_HOME else home
      if (pkg == null) "" else pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
      ""
    }
    val m = Arguments.createMap()
    m.putString("kind", kind)
    m.putString("label", label)
    promise.resolve(m)
  }

  private fun samsungHomeSettings(): Intent = Intent().setClassName(
    SAMSUNG_HOME, "com.android.homescreen.settings.HomeScreenSettingsActivity",
  ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

  /** The phone's real Home app (not CantosHub while Kids Mode holds Home); null if none is set. */
  private fun homePackage(): String? = try {
    val ri = ctx.packageManager.resolveActivity(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
    )
    ri?.activityInfo?.packageName?.takeIf { it != "android" && it != ctx.packageName }
  } catch (e: Exception) {
    null
  }

  /** A default Home app is saved (Home doesn't land on Android's "Select a Home app"). */
  private fun defaultHomeSet(): Boolean = try {
    val ri = ctx.packageManager.resolveActivity(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
    )
    val pkg = ri?.activityInfo?.packageName
    pkg != null && pkg != "android" && pkg != ctx.packageName
  } catch (e: Exception) {
    true
  }

  /**
   * After Kids Mode: open Settings > Default apps > Home app so the parent picks their usual
   * Home again (Kids Mode borrowed the Home role). One tap there saves it - unlike the
   * "Select a Home app" sheet, where tapping the icon without "Always" saves nothing.
   */
  @ReactMethod
  fun openHomeChooser(promise: Promise) {
    val tries = listOf(
      Intent(Settings.ACTION_HOME_SETTINGS),
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
    )
    for (i in tries) {
      try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        promise.resolve(true)
        return
      } catch (e: Exception) {
      }
    }
    promise.resolve(false)
  }

  private fun stopKidsNow() {
    KidsPrefs.setActive(ctx, false)
    KidsService.closeUsedApps(ctx)
    KidsService.stop(ctx)
    KidsService.releaseSystemLock(ctx) // also covers a service that already died
  }

  /**
   * The app's boost settings, saved natively so home-screen shortcuts and the Quick tile use
   * today's profiles and the app's mode (see QuickPrefs).
   */
  @ReactMethod
  fun syncBoostSettings(profilesJson: String, activeId: String, auto: Boolean, overlay: Boolean, freeRam: Boolean, promise: Promise) {
    try {
      QuickPrefs.saveSettings(ctx, profilesJson, activeId, auto, overlay, freeRam)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("BOOST_SYNC_ERR", e)
    }
  }

  /** {running, auto, profileId (Manual), game (the game Auto is boosting)}. */
  @ReactMethod
  fun getBoostState(promise: Promise) {
    val m = Arguments.createMap()
    m.putBoolean("running", BoostService.isRunning)
    m.putBoolean("auto", BoostService.isRunning && BoostService.isAuto)
    BoostService.runningProfileId?.let { m.putString("profileId", it) } ?: m.putNull("profileId")
    BoostService.boostedGame?.let { m.putString("game", it) } ?: m.putNull("game")
    promise.resolve(m)
  }

  /**
   * Built-in PRO access: start pairing (the notification with the code box) and open
   * Developer options at Wireless debugging.
   */
  @ReactMethod
  fun startBuiltInPairing(promise: Promise) {
    try {
      AdbPairingService.start(ctx)
      openWirelessDebugging()
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("PAIR_ERR", e)
    }
  }

  @ReactMethod
  fun stopBuiltInPairing(promise: Promise) {
    try {
      AdbPairingService.stop(ctx)
    } catch (e: Exception) {
    }
    promise.resolve(true)
  }

  /**
   * Paired before: connect again now (switching Wireless debugging on if CantosHub may), and
   * start Shizuku over it when that's switched on. True if PRO is on now.
   */
  @ReactMethod
  fun reconnectBuiltIn(promise: Promise) {
    Thread {
      val r = ProKeeper.bringUp(ctx, force = true, startShizuku = ProKeeper.autoStart(ctx))
      promise.resolve(r == "shizuku" || r == "builtin" || r == "needsPermission")
    }.start()
  }

  /**
   * "Keep PRO on until restart": start the Shizuku app's helper now over CantosHub's own
   * connection (needs Wi-Fi this once). Resolves what happened (see ProKeeper.bringUp).
   */
  @ReactMethod
  fun startShizukuNow(promise: Promise) {
    Thread {
      promise.resolve(ProKeeper.bringUp(ctx, force = true, startShizuku = true))
    }.start()
  }

  /** Start Shizuku by itself whenever CantosHub opens (on by default). */
  @ReactMethod
  fun setAutoShizuku(on: Boolean, promise: Promise) {
    ProKeeper.setAutoStart(ctx, on)
    promise.resolve(true)
  }

  /** Show or hide the overlay HUD of a running boost, without restarting it. */
  @ReactMethod
  fun setBoostOverlay(show: Boolean, promise: Promise) {
    try {
      if (BoostService.isRunning) {
        ctx.startService(
          Intent(ctx, BoostService::class.java).apply {
            action = BoostService.ACTION_SET_OVERLAY
            putExtra(BoostService.EXTRA_OVERLAY, show)
          },
        )
      }
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("BOOST_OVERLAY_ERR", e)
    }
  }

  /** Developer options, scrolled to Wireless debugging where the phone supports it. */
  private fun openWirelessDebugging() {
    val key = "toggle_adb_wireless"
    val args = android.os.Bundle().apply { putString(":settings:fragment_args_key", key) }
    val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
      .putExtra(":settings:fragment_args_key", key)
      .putExtra(":settings:show_fragment_args", args)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      ctx.startActivity(i)
    } catch (e: Exception) {
      ctx.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
  }

  /** Apps the freeze picker must not offer (ShizukuActions.neverFreeze). */
  @ReactMethod
  fun freezeBlocked(promise: Promise) {
    val arr = Arguments.createArray()
    ShizukuActions.neverFreeze(ctx).forEach { arr.pushString(it) }
    promise.resolve(arr)
  }

  /** Push edited profiles to a running boost (Auto or Manual) without restarting it. */
  @ReactMethod
  fun updateAutoProfiles(profilesJson: String, promise: Promise) {
    try {
      if (BoostService.isRunning) {
        val intent = Intent(ctx, BoostService::class.java).apply {
          action = BoostService.ACTION_UPDATE_PROFILES
          putExtra(BoostService.EXTRA_PROFILES, profilesJson)
        }
        ctx.startService(intent)
      }
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("BOOST_UPDATE_ERR", e)
    }
  }

  /** What this device can actually do, so the UI can hide toggles that would be no-ops. */
  @ReactMethod
  fun getCapabilities(promise: Promise) {
    try {
      val m = Arguments.createMap()
      m.putBoolean("peakRefreshRate", BoostActions.isPeakRefreshSupported(ctx))
      m.putBoolean("samsung", Build.MANUFACTURER.equals("samsung", ignoreCase = true))
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("CAPS_ERR", e)
    }
  }

  /** Undo any settings left applied if the app was killed mid-boost. Idempotent. */
  @ReactMethod
  fun reconcile(promise: Promise) {
    try {
      if (KidsPrefs.isActive(ctx)) {
        if (!KidsService.isRunning) KidsService.start(ctx)
      } else {
        KidsService.releaseSystemLock(ctx) // e.g. CantosHub left as Home after Shizuku died
      }
      if (!BoostService.isRunning) {
        BoostActions.revert(ctx)
        ShizukuActions.revert(ctx) { }
      }
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("RECONCILE_ERR", e)
    }
  }

  private fun startBoostService(intent: Intent) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      ctx.startForegroundService(intent)
    } else {
      ctx.startService(intent)
    }
  }

  @ReactMethod
  fun stopBoost(promise: Promise) {
    try {
      val intent = Intent(ctx, BoostService::class.java).apply { action = BoostService.ACTION_STOP }
      ctx.startService(intent)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("BOOST_STOP_ERR", e)
    }
  }

  @ReactMethod
  fun isBoostRunning(promise: Promise) {
    promise.resolve(BoostService.isRunning)
  }

  // --- Quick setters (delegate to BoostActions) ---
  @ReactMethod
  fun setDnd(enable: Boolean, promise: Promise) =
    resolveAction(promise) { BoostActions.setDnd(ctx, enable) }

  @ReactMethod
  fun setMaxBrightness(enable: Boolean, promise: Promise) =
    resolveAction(promise) { BoostActions.setMaxBrightness(ctx, enable) }

  @ReactMethod
  fun setKeepAwake(enable: Boolean, promise: Promise) =
    resolveAction(promise) { BoostActions.setKeepAwake(ctx, enable) }

  @ReactMethod
  fun setPeakRefreshRate(enable: Boolean, promise: Promise) =
    resolveAction(promise) { BoostActions.setPeakRefreshRate(ctx, enable) }

  private inline fun resolveAction(promise: Promise, block: () -> Boolean) {
    try {
      promise.resolve(block())
    } catch (e: Exception) {
      promise.reject("ACTION_ERR", e)
    }
  }

  // --- Shizuku "Pro" tier (no root) ---
  @ReactMethod
  fun getShizukuStatus(promise: Promise) {
    try {
      val m = Arguments.createMap()
      // available/granted: a shell is there for PRO features, from Shizuku or built-in.
      m.putBoolean("available", ShizukuManager.isAvailable())
      m.putBoolean("granted", ShizukuManager.hasPermission())
      m.putBoolean("shizukuRunning", ShizukuManager.shizukuRunning())
      m.putBoolean("shizukuGranted", ShizukuManager.shizukuGranted())
      ShizukuManager.via()?.let { m.putString("via", it) } ?: m.putNull("via")
      val b = Arguments.createMap()
      b.putBoolean("paired", AdbShell.isPaired(ctx))
      b.putBoolean("connected", AdbShell.isConnected())
      b.putBoolean("ready", AdbShell.ready())
      b.putBoolean("devOptions", AdbShell.devOptionsOn(ctx))
      b.putBoolean("wireless", AdbShell.wirelessOn(ctx))
      b.putBoolean("wifi", AdbShell.onWifi(ctx))
      b.putBoolean("autoStart", AdbShell.canAutoStart(ctx))
      b.putString("pairing", AdbPairingService.state)
      m.putMap("builtIn", b)
      // "Keep PRO on until restart": CantosHub starts the Shizuku app's helper itself.
      val k = Arguments.createMap()
      k.putBoolean("shizukuInstalled", ProKeeper.shizukuInstalled(ctx))
      k.putBoolean("autoStart", ProKeeper.autoStart(ctx))
      k.putBoolean("shizukuAsleep", ProKeeper.shizukuInstalled(ctx) && ShizukuManager.shizukuAppAsleep(ctx))
      k.putString("state", ProKeeper.state)
      m.putMap("keeper", k)
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("SHIZUKU_STATUS_ERR", e)
    }
  }

  @ReactMethod
  fun requestShizukuPermission(promise: Promise) {
    try {
      if (!ShizukuManager.shizukuRunning()) {
        promise.resolve(false)
        return
      }
      if (ShizukuManager.shizukuGranted()) {
        promise.resolve(true)
        return
      }
      shizukuPromise = promise
      Shizuku.requestPermission(SHIZUKU_REQ)
    } catch (e: Exception) {
      shizukuPromise = null
      promise.reject("SHIZUKU_REQ_ERR", e)
    }
  }

  @ReactMethod
  fun applyShizukuProfile(profileJson: String, promise: Promise) {
    try {
      ShizukuActions.apply(ctx, JSONObject(profileJson)) { ok -> promise.resolve(ok) }
    } catch (e: Exception) {
      promise.reject("SHIZUKU_APPLY_ERR", e)
    }
  }

  @ReactMethod
  fun revertShizukuProfile(promise: Promise) {
    try {
      ShizukuActions.revert(ctx) { ok -> promise.resolve(ok) }
    } catch (e: Exception) {
      promise.reject("SHIZUKU_REVERT_ERR", e)
    }
  }

  @ReactMethod
  fun listInstalledApps(promise: Promise) {
    try {
      val pm = ctx.packageManager
      val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      val activities = pm.queryIntentActivities(launchable, 0)
      val seen = HashSet<String>()
      val arr = Arguments.createArray()
      for (ri in activities) {
        val pkg = ri.activityInfo.packageName
        if (pkg == ctx.packageName || !seen.add(pkg)) continue
        val m = Arguments.createMap()
        m.putString("packageName", pkg)
        m.putString("label", ri.loadLabel(pm).toString())
        arr.pushMap(m)
      }
      // Apps CantosHub hid are switched off, so Android doesn't list them; the kids screen and
      // the app pickers still need them (a picker that left them out would drop them on save).
      for (pkg in HiddenApps.hidden(ctx)) {
        if (!seen.add(pkg)) continue
        val ai = hiddenAppInfo(pkg) ?: continue
        val m = Arguments.createMap()
        m.putString("packageName", pkg)
        m.putString("label", pm.getApplicationLabel(ai).toString())
        m.putBoolean("hidden", true)
        arr.pushMap(m)
      }
      promise.resolve(arr)
    } catch (e: Exception) {
      promise.reject("LIST_APPS_ERR", e)
    }
  }

  /** A switched-off app's info (plain lookups skip disabled apps); null if uninstalled. */
  private fun hiddenAppInfo(pkg: String): ApplicationInfo? = try {
    ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
  } catch (e: Exception) {
    null
  }

  // --- Library (Phase 3) ---
  @ReactMethod
  fun listGames(extraJson: String, promise: Promise) {
    try {
      // Apps the user added to Games themselves (not tagged as games by Android).
      val extras = try {
        val a = JSONArray(extraJson)
        (0 until a.length()).map { a.optString(it) }.toHashSet()
      } catch (e: Exception) {
        HashSet()
      }
      val pm = ctx.packageManager
      val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      val activities = pm.queryIntentActivities(launchable, 0)
      val usage = weeklyUsage()
      val seen = HashSet<String>()
      val arr = Arguments.createArray()
      for (ri in activities) {
        val ai = ri.activityInfo.applicationInfo
        val pkg = ai.packageName
        if (pkg == ctx.packageName || !seen.add(pkg)) continue
        val isGame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          ai.category == ApplicationInfo.CATEGORY_GAME
        } else {
          @Suppress("DEPRECATION")
          (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        }
        if (!isGame && pkg !in extras) continue
        val m = Arguments.createMap()
        m.putString("packageName", pkg)
        m.putString("label", ri.loadLabel(pm).toString())
        m.putDouble("totalTimeMs", (usage[pkg] ?: 0L).toDouble())
        // Asleep until opened (Samsung puts unused apps there): only the system can change that
        // state, so CantosHub can't hide these - the Home screen's own Hide apps can.
        val state = try { pm.getApplicationEnabledSetting(pkg) } catch (e: Exception) { -1 }
        m.putBoolean("sleeping", state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED)
        arr.pushMap(m)
      }
      // Games CantosHub hid are switched off, so Android no longer lists them; they're still
      // games here, with their playtime.
      for (pkg in HiddenApps.hidden(ctx)) {
        if (!seen.add(pkg)) continue
        val ai = hiddenAppInfo(pkg) ?: continue // uninstalled meanwhile
        val m = Arguments.createMap()
        m.putString("packageName", pkg)
        m.putString("label", pm.getApplicationLabel(ai).toString())
        m.putDouble("totalTimeMs", (usage[pkg] ?: 0L).toDouble())
        m.putBoolean("hidden", true)
        arr.pushMap(m)
      }
      promise.resolve(arr)
    } catch (e: Exception) {
      promise.reject("LIST_GAMES_ERR", e)
    }
  }

  /** Launchable apps first installed after [sinceMs] (for the "new app — add it?" prompt). */
  @ReactMethod
  fun listAppsInstalledSince(sinceMs: Double, promise: Promise) {
    try {
      val pm = ctx.packageManager
      val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      val seen = HashSet<String>()
      val arr = Arguments.createArray()
      for (ri in pm.queryIntentActivities(launchable, 0)) {
        val ai = ri.activityInfo.applicationInfo
        val pkg = ai.packageName
        if (pkg == ctx.packageName || !seen.add(pkg)) continue
        val installed = try {
          pm.getPackageInfo(pkg, 0).firstInstallTime
        } catch (e: Exception) {
          0L
        }
        if (installed <= sinceMs.toLong()) continue
        val m = Arguments.createMap()
        m.putString("packageName", pkg)
        m.putString("label", ri.loadLabel(pm).toString())
        m.putBoolean("isGame", isGameApp(ai))
        arr.pushMap(m)
      }
      promise.resolve(arr)
    } catch (e: Exception) {
      promise.reject("LIST_NEW_ERR", e)
    }
  }

  /**
   * What the Share sheet or the "Add game" shortcut asked for, once:
   * {kind: "pick"} or {kind: "share", packageName?, label?, installed, isGame}. Null if nothing.
   */
  @ReactMethod
  fun takePendingAdd(promise: Promise) {
    try {
      val (kind, text) = AddAppActivity.take(ctx) ?: run {
        promise.resolve(null)
        return
      }
      val m = Arguments.createMap()
      m.putString("kind", kind)
      if (kind == "share") {
        val pkg = AddAppActivity.packageFromText(text)
        val ai = pkg?.let {
          try {
            ctx.packageManager.getApplicationInfo(it, 0)
          } catch (e: Exception) {
            null
          }
        }
        if (pkg != null) m.putString("packageName", pkg)
        m.putBoolean("installed", ai != null)
        if (ai != null) {
          m.putString("label", ctx.packageManager.getApplicationLabel(ai).toString())
          m.putBoolean("isGame", isGameApp(ai))
        }
      }
      promise.resolve(m)
    } catch (e: Exception) {
      promise.resolve(null)
    }
  }

  private fun isGameApp(ai: ApplicationInfo): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      ai.category == ApplicationInfo.CATEGORY_GAME
    } else {
      @Suppress("DEPRECATION")
      (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    }

  @ReactMethod
  fun getGameStats(promise: Promise) {
    try {
      val root = JSONObject(StatsStore.asJson(ctx))
      val m = Arguments.createMap()
      val keys = root.keys()
      while (keys.hasNext()) {
        val pkg = keys.next()
        val o = root.getJSONObject(pkg)
        val fpsCount = o.optInt("fpsCount", 0)
        val fpsSum = o.optDouble("fpsSum", 0.0)
        val stat = Arguments.createMap()
        stat.putInt("sessions", o.optInt("sessions", 0))
        stat.putInt("samples", fpsCount)
        stat.putInt("avgFps", if (fpsCount > 0) (fpsSum / fpsCount).roundToInt() else 0)
        m.putMap(pkg, stat)
      }
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("STATS_ERR", e)
    }
  }

  // --- Cleanup: free RAM (no-root) + clear caches ---
  /**
   * Kills killable background processes of user apps to reclaim RAM. No root, no
   * Shizuku — uses KILL_BACKGROUND_PROCESSES. Android may relaunch apps later, so
   * the headroom is temporary; we report the actual availMem delta, not a guess.
   */
  @ReactMethod
  fun freeRam(promise: Promise) {
    Thread {
      try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val before = mi.availMem
        val targeted = Cleanup.killBackground(ctx, currentForegroundApp())
        Thread.sleep(1000)
        am.getMemoryInfo(mi)
        val after = mi.availMem
        val m = Arguments.createMap()
        m.putDouble("freedBytes", (after - before).coerceAtLeast(0L).toDouble())
        m.putInt("targeted", targeted)
        m.putDouble("availMem", after.toDouble())
        m.putDouble("totalMem", mi.totalMem.toDouble())
        promise.resolve(m)
      } catch (e: Exception) {
        promise.reject("FREE_RAM_ERR", e)
      }
    }.start()
  }

  /**
   * Clears CantosHub's own cache always; with Shizuku, also trims every app's
   * cache system-wide (`pm trim-caches`). Without Shizuku, other apps' caches
   * can't be touched without root, so only our own is cleared.
   */
  @ReactMethod
  fun clearCaches(promise: Promise) {
    Thread {
      try {
        var freed = deleteDirContents(ctx.cacheDir)
        ctx.externalCacheDir?.let { freed += deleteDirContents(it) }
        var systemTrim = false
        if (ShizukuManager.hasPermission()) {
          // Blocking on purpose: this already runs on its own thread (above), and waiting here
          // keeps the reply off the main thread.
          val out = ShizukuManager.execBlocking(ctx, listOf("pm", "trim-caches", "9999999999999"), 8000)
          systemTrim = out != null && !out.startsWith("ERR")
        }
        val m = Arguments.createMap()
        m.putDouble("ownFreedBytes", freed.toDouble())
        m.putBoolean("systemTrim", systemTrim)
        promise.resolve(m)
      } catch (e: Exception) {
        promise.reject("CLEAR_CACHE_ERR", e)
      }
    }.start()
  }

  // --- Library extras: uninstall, quick tile, shortcuts ---
  @ReactMethod
  fun uninstallApp(packageName: String, promise: Promise) {
    try {
      val i = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      ctx.startActivity(i)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("UNINSTALL_ERR", e)
    }
  }

  /**
   * Samsung's Game Optimizing Service (throttles games) + the Game Booster
   * overlay. Blocking them (Shizuku, reversible) stops Samsung throttling and the
   * pop-up panel so CantosHub is in charge.
   */
  // Samsung game bloat we can safely disable (throttler, overlay, launcher).
  // Deliberately NOT the GPU game driver (com.samsung.gamedriver.*) — that's the
  // updatable graphics driver, not bloat.
  private val samsungBooster = listOf(
    "com.samsung.android.game.gos" to "Game Optimizing Service (throttler)",
    "com.samsung.android.game.gametools" to "Game Booster overlay",
    "com.samsung.android.game.gamehome" to "Game Launcher",
  )

  @ReactMethod
  fun getGameBoosterStatus(promise: Promise) {
    try {
      val pm = ctx.packageManager
      var present = false
      var anyEnabled = false
      val components = Arguments.createArray()
      for ((p, label) in samsungBooster) {
        val setting = try {
          pm.getApplicationEnabledSetting(p)
        } catch (e: IllegalArgumentException) {
          continue // not installed on this device
        }
        present = true
        components.pushString(label)
        val disabled = setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
          setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (!disabled && p != "com.samsung.android.game.gamehome") {
          anyEnabled = true
        }
      }
      val m = Arguments.createMap()
      m.putBoolean("present", present)
      m.putBoolean("blocked", present && !anyEnabled)
      m.putArray("components", components)
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("GB_STATUS_ERR", e)
    }
  }

  /**
   * Screen brightness for the kids screen. Kids lock closes the notification shade, which
   * also hid the brightness slider, so the screen could stay too bright or too dim while
   * Kids Mode was on. Uses "Modify system settings" (already granted for boosting).
   * Resolves { level: 0..255, auto, canWrite }.
   */
  @ReactMethod
  fun getScreenBrightness(promise: Promise) {
    val cr = ctx.contentResolver
    val m = Arguments.createMap()
    m.putInt("level", try { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) } catch (e: Exception) { 128 })
    m.putBoolean(
      "auto",
      try {
        Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
      } catch (e: Exception) {
        false
      },
    )
    m.putBoolean("canWrite", Settings.System.canWrite(ctx))
    promise.resolve(m)
  }

  /** [auto] true = adaptive brightness; otherwise manual at [level] (1..255). */
  @ReactMethod
  fun setScreenBrightness(level: Int, auto: Boolean, promise: Promise) {
    if (!Settings.System.canWrite(ctx)) { promise.resolve(false); return }
    try {
      val cr = ctx.contentResolver
      if (auto) {
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
      } else {
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, level.coerceIn(1, 255))
      }
      promise.resolve(true)
    } catch (e: Exception) {
      promise.resolve(false)
    }
  }

  /** Blocked Samsung parts that are still installed (for re-enabling by hand in App info). */
  @ReactMethod
  fun blockedBoosterPackages(promise: Promise) {
    val arr = Arguments.createArray()
    for ((p, _) in samsungBooster) {
      val s = try { ctx.packageManager.getApplicationEnabledSetting(p) } catch (e: Exception) { continue }
      if (s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER || s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
        arr.pushString(p)
      }
    }
    promise.resolve(arr)
  }

  /**
   * Any app's App info page. Without Shizuku this is how a disabled app comes back: Samsung's
   * blocked Game Booster parts and hidden games both show an Enable button there.
   */
  @ReactMethod
  fun openAppInfo(packageName: String, promise: Promise) {
    try {
      ctx.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
      promise.resolve(true)
    } catch (e: Exception) {
      promise.resolve(false)
    }
  }

  /** PRO changes a boost made that are still in place (they need Shizuku to undo). */
  @ReactMethod
  fun getProLeftovers(promise: Promise) {
    val (frozen, res) = ShizukuActions.pending(ctx)
    val m = Arguments.createMap()
    m.putInt("frozenApps", frozen)
    m.putBoolean("resolutionChanged", res)
    promise.resolve(m)
  }

  @ReactMethod
  fun setGameBoosterBlocked(blocked: Boolean, promise: Promise) {
    if (!ShizukuManager.hasPermission()) {
      promise.resolve(false)
      return
    }
    val op = if (blocked) "disable-user --user 0" else "enable --user 0"
    val script = samsungBooster.joinToString("; ") { "pm $op ${it.first}" }
    ShizukuManager.exec(ctx, listOf("sh", "-c", script)) { out ->
      promise.resolve(out != null && !out.startsWith("ERR"))
    }
  }

  /** Hide games from the phone (PRO, pm disable-user; see HiddenApps). Resolves the ones hidden. */
  @ReactMethod
  fun hideApps(packageNames: ReadableArray, promise: Promise) {
    HiddenApps.hide(ctx, packageNames.toArrayList().mapNotNull { it as? String }) { done ->
      promise.resolve(Arguments.fromList(done))
    }
  }

  /** Show hidden games on the phone again for good. Resolves the ones that are back. */
  @ReactMethod
  fun showApps(packageNames: ReadableArray, promise: Promise) {
    HiddenApps.show(ctx, packageNames.toArrayList().mapNotNull { it as? String }) { done ->
      promise.resolve(Arguments.fromList(done))
    }
  }

  /**
   * {out}: hidden games switched on right now because they were opened from CantosHub (they
   * show as installed again but are still hidden as far as the app is concerned). Also takes
   * the app's saved list, for games hidden before CantosHub kept its own.
   */
  @ReactMethod
  fun hiddenState(savedHidden: ReadableArray, promise: Promise) {
    HiddenApps.remember(ctx, savedHidden.toArrayList().mapNotNull { it as? String })
    val m = Arguments.createMap()
    m.putArray("out", Arguments.fromList(HiddenApps.out(ctx).toList()))
    promise.resolve(m)
  }

  /** Games switched back on outside CantosHub: no longer hidden. */
  @ReactMethod
  fun forgetHidden(packageNames: ReadableArray, promise: Promise) {
    HiddenApps.forget(ctx, packageNames.toArrayList().mapNotNull { it as? String })
    promise.resolve(true)
  }

  /** Opens Developer Options (where Wireless debugging lives) for in-app Shizuku setup. */
  @ReactMethod
  fun openDevSettings(promise: Promise) {
    try {
      val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      ctx.startActivity(i)
      promise.resolve(true)
    } catch (e: Exception) {
      try {
        val fallback = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(fallback)
        promise.resolve(true)
      } catch (e2: Exception) {
        promise.reject("DEV_SETTINGS_ERR", e2)
      }
    }
  }

  @ReactMethod
  fun setQuickTileProfile(profileJson: String, promise: Promise) {
    try {
      QuickPrefs.setFavorite(ctx, JSONObject(profileJson))
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("QUICK_ERR", e)
    }
  }

  /** Prompt the user to add the CantosHub Quick Settings tile (Android 13+). */
  @ReactMethod
  fun requestAddTile(promise: Promise) {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val sbm = ctx.getSystemService(android.app.StatusBarManager::class.java)
        val exec = Executor { it.run() }
        sbm.requestAddTileService(
          android.content.ComponentName(ctx, BoostTileService::class.java),
          "Game Boost",
          android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_tile_boost),
          exec,
        ) { }
        promise.resolve(true)
      } else {
        promise.resolve(false)
      }
    } catch (e: Exception) {
      promise.reject("ADD_TILE_ERR", e)
    }
  }

  @ReactMethod
  fun setGameShortcuts(jsonArray: String, promise: Promise) {
    try {
      val arr = JSONArray(jsonArray)
      val list = ArrayList<ShortcutInfoCompat>()
      // 3 games + the static "Add game" shortcut fit every launcher's long-press menu.
      for (i in 0 until minOf(arr.length(), 3)) {
        list.add(buildShortcut(arr.getJSONObject(i)))
      }
      ShortcutManagerCompat.setDynamicShortcuts(ctx, list)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("SHORTCUTS_ERR", e)
    }
  }

  @ReactMethod
  fun pinGameShortcut(json: String, promise: Promise) {
    try {
      if (!ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) {
        promise.resolve(false)
        return
      }
      val ok = ShortcutManagerCompat.requestPinShortcut(ctx, buildShortcut(JSONObject(json)), null)
      promise.resolve(ok)
    } catch (e: Exception) {
      promise.reject("PIN_ERR", e)
    }
  }

  private fun buildShortcut(o: JSONObject): ShortcutInfoCompat {
    val id = o.optString("id", "boost")
    val label = o.optString("label", "Boost")
    val pkg = o.optString("packageName", "")
    val profileId = try {
      JSONObject(o.optString("profile", "{}")).optString("id", "")
    } catch (e: Exception) {
      ""
    }
    // Just the id: the profile is looked up when tapped, so later edits reach the shortcut.
    val intent = Intent(ctx, BoostShortcutActivity::class.java).apply {
      action = Intent.ACTION_VIEW
      putExtra(BoostShortcutActivity.EXTRA_PROFILE_ID, profileId)
      putExtra(BoostShortcutActivity.EXTRA_LAUNCH_PKG, pkg)
    }
    return ShortcutInfoCompat.Builder(ctx, id)
      .setShortLabel(label)
      .setLongLabel("Boost & Play $label")
      .setIcon(shortcutIcon(pkg))
      .setIntent(intent)
      .build()
  }

  private fun shortcutIcon(pkg: String): IconCompat {
    return try {
      IconCompat.createWithBitmap(drawableToBitmap(ctx.packageManager.getApplicationIcon(pkg), 144))
    } catch (e: Exception) {
      IconCompat.createWithResource(ctx, R.drawable.ic_tile_boost)
    }
  }

  private fun deleteDirContents(dir: java.io.File): Long {
    val files = dir.listFiles() ?: return 0L
    var total = 0L
    for (f in files) {
      total += if (f.isDirectory) {
        val sub = deleteDirContents(f)
        f.delete()
        sub
      } else {
        val s = f.length()
        if (f.delete()) s else 0L
      }
    }
    return total
  }

  @ReactMethod
  fun getAppIcon(packageName: String, promise: Promise) {
    try {
      // Through its ApplicationInfo so a hidden (switched-off) app still has its icon.
      val icon = hiddenAppInfo(packageName)?.let { ctx.packageManager.getApplicationIcon(it) }
        ?: ctx.packageManager.getApplicationIcon(packageName)
      val bmp = drawableToBitmap(icon, 96)
      val baos = ByteArrayOutputStream()
      bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
      val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
      promise.resolve("data:image/png;base64,$b64")
    } catch (e: Exception) {
      promise.resolve(null)
    }
  }

  private fun drawableToBitmap(drawable: Drawable, size: Int): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
      return Bitmap.createScaledBitmap(drawable.bitmap, size, size, true)
    }
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    return bmp
  }

  /** Open an app; a game CantosHub hid is switched on first (HiddenApps). */
  @ReactMethod
  fun launchApp(packageName: String, promise: Promise) {
    HiddenApps.launch(ctx, packageName) { promise.resolve(it) }
  }

  // --- In-app updater ---
  @ReactMethod
  fun getVersionInfo(promise: Promise) {
    try {
      val pInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
      val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pInfo.longVersionCode.toInt()
      } else {
        @Suppress("DEPRECATION")
        pInfo.versionCode
      }
      val m = Arguments.createMap()
      m.putInt("versionCode", code)
      m.putString("versionName", pInfo.versionName ?: "")
      promise.resolve(m)
    } catch (e: Exception) {
      promise.reject("VERSION_ERR", e)
    }
  }

  /** Downloads the APK (emitting progress) and launches the system installer. */
  @ReactMethod
  fun installUpdate(url: String, promise: Promise) {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        !ctx.packageManager.canRequestPackageInstalls()
      ) {
        val i = Intent(
          Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
          Uri.parse("package:${ctx.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        promise.resolve("NEEDS_PERMISSION")
        return
      }
      // One download at a time: a second tap used to write into the same file under the first.
      if (!updating.compareAndSet(false, true)) {
        promise.resolve("BUSY")
        return
      }
      Thread {
        try {
          val file = downloadApk(url)
          launchInstall(file)
          promise.resolve("INSTALLING")
        } catch (e: Exception) {
          promise.reject("UPDATE_DOWNLOAD_ERR", e)
        } finally {
          updating.set(false)
        }
      }.start()
    } catch (e: Exception) {
      promise.reject("UPDATE_ERR", e)
    }
  }

  private val updating = java.util.concurrent.atomic.AtomicBoolean(false)

  /** Downloads into update.apk.part and renames it only when complete. */
  private fun downloadApk(url: String): java.io.File {
    val file = java.io.File(ctx.getExternalFilesDir(null), "update.apk")
    val part = java.io.File(ctx.getExternalFilesDir(null), "update.apk.part")
    part.delete()
    val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    conn.instanceFollowRedirects = true
    conn.connectTimeout = 30000
    conn.readTimeout = 30000
    conn.connect()
    if (conn.responseCode != 200) {
      conn.disconnect()
      throw java.io.IOException("Update download failed (HTTP ${conn.responseCode})")
    }
    val total = conn.contentLength
    var sum = 0L
    conn.inputStream.use { input ->
      java.io.FileOutputStream(part).use { output ->
        val buf = ByteArray(8192)
        var read: Int
        var lastPct = -1
        while (input.read(buf).also { read = it } != -1) {
          output.write(buf, 0, read)
          sum += read
          if (total > 0) {
            val pct = (sum * 100 / total).toInt()
            if (pct != lastPct) {
              lastPct = pct
              emitProgress(pct)
            }
          }
        }
      }
    }
    conn.disconnect()
    if (total > 0 && sum != total.toLong()) {
      part.delete()
      throw java.io.IOException("Update download was cut short")
    }
    file.delete()
    if (!part.renameTo(file)) throw java.io.IOException("Couldn't save the update")
    return file
  }

  private fun launchInstall(file: java.io.File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(
      ctx,
      "${ctx.packageName}.fileprovider",
      file,
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "application/vnd.android.package-archive")
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(intent)
  }

  private fun emitProgress(pct: Int) {
    try {
      ctx.getJSModule(
        com.facebook.react.modules.core.DeviceEventManagerModule.RCTDeviceEventEmitter::class.java,
      ).emit("CantosHubUpdateProgress", pct)
    } catch (e: Exception) {
    }
  }

  private fun weeklyUsage(): Map<String, Long> {
    return try {
      val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
      val now = System.currentTimeMillis()
      val start = now - 7L * 24 * 60 * 60 * 1000
      val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_WEEKLY, start, now)
        ?: return emptyMap()
      val map = HashMap<String, Long>()
      for (s in stats) {
        map[s.packageName] = (map[s.packageName] ?: 0L) + s.totalTimeInForeground
      }
      map
    } catch (e: Exception) {
      emptyMap()
    }
  }

  // --- helpers ---
  private fun hasUsageAccess(): Boolean {
    val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    } else {
      @Suppress("DEPRECATION")
      appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    }
    return mode == AppOpsManager.MODE_ALLOWED
  }

  private fun hasDndAccess(): Boolean {
    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    return nm.isNotificationPolicyAccessGranted
  }

  private fun isIgnoringBattery(): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
  }

  private fun hasNotifications(): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  private fun currentForegroundApp(): String? {
    if (!hasUsageAccess()) return null
    // Last MOVE_TO_FOREGROUND event (the lastTimeUsed heuristic picked the wrong app
    // whenever another app had a newer event than a game that stayed on screen).
    return try {
      val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
      val now = System.currentTimeMillis()
      val events = usm.queryEvents(now - 6 * 60 * 60 * 1000L, now)
      val ev = android.app.usage.UsageEvents.Event()
      var last: String? = null
      while (events.hasNextEvent()) {
        events.getNextEvent(ev)
        if (ev.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) last = ev.packageName
      }
      last
    } catch (e: Exception) {
      null
    }
  }
}

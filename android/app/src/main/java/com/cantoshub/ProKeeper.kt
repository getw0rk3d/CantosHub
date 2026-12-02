package com.cantoshub

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import rikka.shizuku.Shizuku

/**
 * Keeps PRO on until the phone restarts.
 *
 * CantosHub's own connection (AdbShell) rides on Wireless debugging, and Android switches that
 * off every time the phone leaves its Wi-Fi network: PRO paused in the car, on mobile data and
 * on every other Wi-Fi, and getting it back popped Android's "Wireless debugging connected"
 * alert again. The Shizuku app's helper, once started, keeps running until a restart whatever
 * the network. So when the Shizuku app is installed, CantosHub starts that helper itself over
 * its own connection - with Shizuku's own documented "start with adb" command, the same one a
 * computer would run - as soon as CantosHub is opened on Wi-Fi, then lets go of Wireless
 * debugging: the alert goes away and PRO stays on until the next restart. Shizuku asks once
 * whether CantosHub may use it. The user can switch this off ([setAutoStart]).
 *
 * Everything here runs only while CantosHub is on screen or the user tapped a button.
 */
object ProKeeper {
  const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
  private const val TAG = "CantosHubPro"
  private const val PREFS = "cantoshub_pro"
  private const val KEY_AUTO = "auto_shizuku"
  private const val PERM_REQ = 4101
  private const val START_WAIT_MS = 10_000L

  private val busy = AtomicBoolean(false)
  private val main = Handler(Looper.getMainLooper())
  @Volatile private var appCtx: Context? = null
  @Volatile private var askedThisRun = false

  /** For the app: idle, connecting, starting, started, failed (Shizuku didn't come up). */
  @Volatile
  var state = "idle"
    private set

  private fun sp(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** From Application.onCreate: follow Shizuku coming, going and saying yes. */
  fun init(ctx: Context) {
    appCtx = ctx.applicationContext
    try {
      Shizuku.addBinderReceivedListener {
        ShizukuManager.onShizukuChanged()
        AdbShell.onChange?.invoke()
      }
      Shizuku.addBinderDeadListener {
        if (state == "started") state = "idle"
        ShizukuManager.onShizukuChanged()
        AdbShell.onChange?.invoke()
      }
      Shizuku.addRequestPermissionResultListener { _, result ->
        val c = appCtx
        if (result == PackageManager.PERMISSION_GRANTED && c != null) {
          letGoOfBuiltIn()
          MainApplication.onShellReady(c)
        }
        AdbShell.onChange?.invoke()
      }
    } catch (e: Exception) {
    }
  }

  fun shizukuInstalled(ctx: Context): Boolean = try {
    ctx.packageManager.getApplicationInfo(SHIZUKU_PKG, 0)
    true
  } catch (e: Exception) {
    false
  }

  /** Start Shizuku by itself when CantosHub opens (on unless the user switched it off). */
  fun autoStart(ctx: Context) = sp(ctx).getBoolean(KEY_AUTO, true)

  fun setAutoStart(ctx: Context, on: Boolean) {
    sp(ctx).edit().putBoolean(KEY_AUTO, on).apply()
  }

  /** CantosHub's screen came to the front. Never blocks the caller. */
  fun onAppInFront(ctx: Context) {
    val app = ctx.applicationContext
    Thread({ bringUp(app, force = false, startShizuku = autoStart(app)) }, "cantoshub-pro")
      .apply { isDaemon = true }
      .start()
  }

  /**
   * Make PRO available now. Blocking (run it off the main thread). Shizuku first: when it's
   * running and CantosHub is allowed, the built-in connection is let go. Otherwise connect the
   * built-in way and, if [startShizuku] and the Shizuku app is installed, start Shizuku over it.
   * Then catch up on work a missing shell left owed (MainApplication.onShellReady).
   *
   * Resolves: "shizuku" (PRO until restart), "builtin" (PRO on this Wi-Fi), "needsPermission"
   * (Shizuku is up, waiting for the user's yes), "notPaired", "noWifi", "failed", "busy".
   */
  fun bringUp(ctx: Context, force: Boolean, startShizuku: Boolean): String {
    if (!busy.compareAndSet(false, true)) return "busy"
    try {
      if (ShizukuManager.shizukuGranted()) {
        letGoOfBuiltIn()
        MainApplication.onShellReady(ctx)
        return "shizuku"
      }
      if (ShizukuManager.shizukuRunning()) {
        askPermission(force)
        // Until the user says yes in Shizuku, PRO goes through the built-in connection.
        if (AdbShell.connect(ctx, force)) MainApplication.onShellReady(ctx)
        return "needsPermission"
      }
      if (!AdbShell.isPaired(ctx)) return "notPaired"
      if (!AdbShell.isConnected() && !AdbShell.onWifi(ctx)) return "noWifi"
      state = "connecting"
      if (!AdbShell.connect(ctx, force)) {
        state = "idle"
        return "failed"
      }
      state = "idle"
      if (startShizuku && shizukuInstalled(ctx)) start(ctx)
      val result = when {
        ShizukuManager.shizukuGranted() -> {
          letGoOfBuiltIn()
          "shizuku"
        }
        ShizukuManager.shizukuRunning() -> {
          waitForFront(1_500)
          askPermission(force)
          "needsPermission"
        }
        else -> "builtin"
      }
      MainApplication.onShellReady(ctx)
      return result
    } finally {
      busy.set(false)
      AdbShell.onChange?.invoke()
    }
  }

  /**
   * Run Shizuku's own starter (lib/<abi>/libshizuku.so inside the Shizuku app, the command its
   * "Start with adb" screen shows) over the built-in connection, then wait for Shizuku to say
   * hello. The helper it starts is Shizuku's, lives until a restart, and Shizuku's app can stop it.
   */
  private fun start(ctx: Context): Boolean {
    val path = starterPath(ctx) ?: run {
      Log.w(TAG, "Shizuku starter not found")
      state = "failed"
      return false
    }
    state = "starting"
    // Already running - started a moment ago, or in Shizuku's own app while CantosHub was in the
    // background - just without its connection handed to CantosHub yet. Running the starter
    // again would kill it and start another (it did, every time CantosHub opened).
    val pid = AdbShell.exec(ctx, listOf("sh", "-c", "pidof shizuku_server; true"), timeoutMs = 10_000, retry = false)
    if (pid.isNullOrBlank() || pid.startsWith("ERR")) {
      val out = AdbShell.exec(ctx, listOf(path), timeoutMs = 30_000, retry = false)
      Log.i(TAG, "Shizuku starter: ${out?.takeLast(300)?.replace('\n', ' ')}")
    } else {
      Log.i(TAG, "Shizuku already running (pid ${pid.trim()})")
    }
    val began = System.currentTimeMillis()
    var kicked = false
    while (!ShizukuManager.shizukuRunning() && System.currentTimeMillis() - began < START_WAIT_MS) {
      // Shizuku hands its connection over when an app newly shows a screen; CantosHub's was
      // already up. A moment of an invisible screen in another process does it now.
      if (!kicked && System.currentTimeMillis() - began > 1_000 && MainActivity.resumed) {
        kicked = true
        kick(ctx)
      }
      try {
        Thread.sleep(250)
      } catch (e: InterruptedException) {
        break
      }
    }
    val ok = ShizukuManager.shizukuRunning()
    Log.i(TAG, if (ok) "Shizuku connection received" else "no Shizuku connection after start")
    state = if (ok) "started" else "failed"
    return ok
  }

  private fun kick(ctx: Context) {
    try {
      ctx.startActivity(
        android.content.Intent(ctx, ShizukuKickActivity::class.java).addFlags(
          android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION,
        ),
      )
    } catch (e: Exception) {
    }
  }

  /** Up to [ms] for CantosHub's screen to be in front again (after the kick screen). */
  private fun waitForFront(ms: Long) {
    val until = System.currentTimeMillis() + ms
    while (!MainActivity.resumed && System.currentTimeMillis() < until) {
      try {
        Thread.sleep(100)
      } catch (e: InterruptedException) {
        return
      }
    }
  }

  private fun starterPath(ctx: Context): String? = try {
    val dir = ctx.packageManager.getApplicationInfo(SHIZUKU_PKG, 0).nativeLibraryDir
    if (dir.isNullOrEmpty()) null else File(dir, "libshizuku.so").absolutePath
  } catch (e: Exception) {
    null
  }

  /**
   * Shizuku's own "Allow CantosHub?" dialog - once per app run unless the user asked ([force]),
   * and only with CantosHub on screen.
   */
  private fun askPermission(force: Boolean) {
    if (!force && (askedThisRun || !MainActivity.resumed)) return
    askedThisRun = true
    main.post {
      try {
        if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED &&
          !Shizuku.shouldShowRequestPermissionRationale()
        ) {
          Shizuku.requestPermission(PERM_REQ)
        }
      } catch (e: Exception) {
      }
    }
  }

  /**
   * Shizuku runs PRO now: close the built-in connection so Android's "Wireless debugging
   * connected" alert goes away. Queued behind any command still running on it.
   */
  private fun letGoOfBuiltIn() {
    if (!AdbShell.isConnected()) return
    ShizukuManager.afterQueued {
      if (ShizukuManager.shizukuGranted()) AdbShell.disconnect()
    }
  }
}

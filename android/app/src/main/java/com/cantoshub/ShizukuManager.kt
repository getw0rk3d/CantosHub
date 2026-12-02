package com.cantoshub

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/**
 * Thin wrapper over the Shizuku API. Handles availability/permission and lazily
 * binds a persistent (daemon) [UserService] so we can run shell-level commands.
 *
 * No root anywhere — Shizuku itself is started by the owner (wireless debugging
 * or a one-off ADB command) and every privileged action stays at shell level.
 */
object ShizukuManager {
  private val lock = Any()
  private var service: IUserService? = null
  private var binding = false
  private val pending = ArrayList<(IUserService?) -> Unit>()

  private val connection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
      val svc = if (binder != null && binder.pingBinder()) {
        IUserService.Stub.asInterface(binder)
      } else {
        null
      }
      val copy = synchronized(lock) {
        service = svc
        binding = false
        val c = ArrayList(pending)
        pending.clear()
        c
      }
      copy.forEach { it(svc) }
    }

    override fun onServiceDisconnected(name: ComponentName?) {
      synchronized(lock) { service = null }
    }
  }

  /** The Shizuku app's server is running. */
  fun shizukuRunning(): Boolean = try {
    Shizuku.pingBinder()
  } catch (e: Exception) {
    false
  }

  /** Shizuku is running and CantosHub is allowed in it. */
  fun shizukuGranted(): Boolean = try {
    shizukuRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
  } catch (e: Exception) {
    false
  }

  fun isAvailable(): Boolean = shizukuRunning() || AdbShell.ready()

  /**
   * A shell is ready for PRO features: Shizuku (granted) or CantosHub's own Wireless
   * debugging connection (AdbShell; it connects when a command needs it). Shizuku wins when
   * both are there.
   */
  fun hasPermission(): Boolean = shizukuGranted() || AdbShell.ready()

  /** Which one runs the commands: "shizuku", "builtin" or null. */
  fun via(): String? = when {
    shizukuGranted() -> "shizuku"
    AdbShell.ready() -> "builtin"
    else -> null
  }

  /**
   * Shell commands can run: Shizuku is granted, or our own shell service is still alive (it
   * outlives a stopped Shizuku server). For undoing things - a Kids top bar or frozen apps
   * shouldn't stay stuck just because the Shizuku server went away first.
   */
  fun canRun(): Boolean = hasPermission() || try {
    synchronized(lock) { service }?.asBinder()?.pingBinder() == true
  } catch (e: Exception) {
    false
  }

  private fun appVersion(ctx: Context): Int = try {
    @Suppress("DEPRECATION")
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
  } catch (e: Exception) {
    1
  }

  private fun userServiceArgs(ctx: Context): Shizuku.UserServiceArgs =
    Shizuku.UserServiceArgs(ComponentName(ctx.packageName, UserService::class.java.name))
      .daemon(true)
      .processNameSuffix("shizuku")
      .debuggable(false)
      // Per app version: after an update Shizuku replaces the running service (a daemon, it
      // outlives the app) instead of reusing the old one with the old code.
      .version(appVersion(ctx))

  private fun withService(ctx: Context, cb: (IUserService?) -> Unit) {
    val current = synchronized(lock) { service }
    val alive = try {
      current?.asBinder()?.pingBinder() == true
    } catch (e: Exception) {
      false
    }
    if (current != null && alive) {
      cb(current)
      return
    }
    // Its process died (Shizuku stopped and restarted, or Android killed it): bind a new one
    // instead of handing out a dead service that fails every command.
    if (current != null) synchronized(lock) { if (service === current) service = null }
    if (!shizukuGranted()) {
      cb(null)
      return
    }
    val doBind = synchronized(lock) {
      pending.add(cb)
      if (!binding) {
        binding = true
        true
      } else {
        false
      }
    }
    if (doBind) {
      try {
        Shizuku.bindUserService(userServiceArgs(ctx.applicationContext), connection)
      } catch (e: Exception) {
        val copy = synchronized(lock) {
          binding = false
          val c = ArrayList(pending)
          pending.clear()
          c
        }
        copy.forEach { it(null) }
      }
    }
  }

  /**
   * Shell commands run HERE, one at a time and in order (a resolution change is size then
   * density). They used to run on whichever thread asked - including the main thread when
   * the user service connected - and a slow one (cache trim, app freeze, gfxinfo) froze the
   * app: the ANR of 2026-10-21, "Input dispatching timed out" with the main thread inside
   * IUserService.exec.
   */
  @Volatile private var workerThread: Thread? = null
  private val worker = Executors.newSingleThreadExecutor { r ->
    Thread(r, "cantoshub-shizuku").apply { isDaemon = true }.also { workerThread = it }
  }

  /**
   * The user service, binding it first if needed (on the worker only: it waits for the bind,
   * whose reply comes on the main thread). Null without Shizuku.
   */
  private fun awaitService(ctx: Context): IUserService? {
    val latch = CountDownLatch(1)
    var svc: IUserService? = null
    withService(ctx) { s ->
      svc = s
      latch.countDown()
    }
    if (!latch.await(10_000, TimeUnit.MILLISECONDS)) {
      // The service never started, so its callback never comes: "binding" stayed true for good
      // and every later command waited the full 10 s for nothing. Let go, and run commands
      // directly in Shizuku for a while (execInShizuku).
      synchronized(lock) {
        pending.clear() // only this worker thread ever waits here
        binding = false
      }
      serviceDownUntil = System.currentTimeMillis() + SERVICE_RETRY_MS
    }
    return svc
  }

  private const val SERVICE_RETRY_MS = 5 * 60_000L
  @Volatile private var serviceDownUntil = 0L

  /** Shizuku (re)started: its user service may start now. */
  fun onShizukuChanged() {
    serviceDownUntil = 0L
  }

  /**
   * The Shizuku APP (not its helper) is switched off or asleep. Samsung puts apps nobody opens
   * "to sleep" (disabled until used) - and with CantosHub starting Shizuku itself, nobody opens
   * the Shizuku app. Its helper runs fine, but a user service can't start then ("provider is
   * null": it reaches the helper through the app) and quits at once.
   */
  fun shizukuAppAsleep(ctx: Context): Boolean = try {
    when (ctx.packageManager.getApplicationEnabledSetting(ProKeeper.SHIZUKU_PKG)) {
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
      PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
      -> true
      else -> false
    }
  } catch (e: Exception) {
    false
  }

  // Shizuku's own newProcess: runs a command right inside the Shizuku helper, without the
  // Shizuku app. The API keeps it private (it prefers user services), so it's reached by name.
  private val newProcess: java.lang.reflect.Method? by lazy {
    try {
      Shizuku::class.java.getDeclaredMethod(
        "newProcess",
        Array<String>::class.java,
        Array<String>::class.java,
        String::class.java,
      ).apply { isAccessible = true }
    } catch (e: Throwable) {
      null
    }
  }

  private val killer = Executors.newSingleThreadScheduledExecutor { r ->
    Thread(r, "cantoshub-shizuku-watchdog").apply { isDaemon = true }
  }

  /** Same output as UserService.exec ("ERR: " in front when it exits non-zero); null on failure. */
  private fun execInShizuku(command: List<String>, timeoutMs: Long = 60_000): String? {
    val m = newProcess ?: return null
    return try {
      val p = m.invoke(null, command.toTypedArray(), null, null) as Process
      // A command that never ends must not hold up every command queued after it.
      val watchdog = killer.schedule({ p.destroy() }, timeoutMs, TimeUnit.MILLISECONDS)
      try {
        val err = StringBuilder()
        val errReader = Thread {
          try {
            err.append(p.errorStream.bufferedReader().readText())
          } catch (e: Exception) {
          }
        }.apply { start() }
        val out = p.inputStream.bufferedReader().readText()
        errReader.join(5_000)
        val code = p.waitFor()
        val combined = (out + err).trim()
        if (code != 0) "ERR: $combined" else combined
      } finally {
        watchdog.cancel(false)
      }
    } catch (e: Throwable) {
      null
    }
  }

  /**
   * Where commands go: the Shizuku service (granted, or our own service still alive after the
   * Shizuku server stopped); straight into Shizuku when that service can't start; else the
   * built-in connection - connecting it first if it's paired and CantosHub is on screen
   * (AdbShell rate-limits the tries). Null when none is there. Worker only (it blocks).
   */
  private fun awaitShell(ctx: Context): ((List<String>) -> String?)? {
    val cached = synchronized(lock) { service }
    val cachedAlive = try {
      cached?.asBinder()?.pingBinder() == true
    } catch (e: Exception) {
      false
    }
    val granted = shizukuGranted()
    val serviceCanStart = granted && System.currentTimeMillis() > serviceDownUntil && !shizukuAppAsleep(ctx)
    if (cachedAlive || serviceCanStart) {
      awaitService(ctx)?.let { svc ->
        return { cmd ->
          try {
            svc.exec(ArrayList(cmd))
          } catch (e: Exception) {
            null
          }
        }
      }
    }
    if (granted && newProcess != null) {
      if (!loggedDirect) {
        loggedDirect = true
        android.util.Log.i("CantosHubPro", "commands run in Shizuku directly (its user service can't start)")
      }
      return { cmd -> execInShizuku(cmd) }
    }
    if (AdbShell.connect(ctx)) return { cmd -> AdbShell.exec(ctx, cmd) }
    return null
  }

  @Volatile private var loggedDirect = false

  private fun execNow(ctx: Context, command: List<String>): String? = awaitShell(ctx)?.invoke(command)

  // Everything queues on the worker as soon as it's asked for - waiting for the bind there, not
  // before - so commands run in exactly the order they were requested.
  private fun run(ctx: Context, command: List<String>, deliver: (Runnable) -> Unit, cb: (String?) -> Unit) {
    worker.execute {
      val out = execNow(ctx, command)
      deliver(Runnable { cb(out) })
    }
  }

  /** Run [block] on the shell queue after every command already asked for. */
  fun afterQueued(block: () -> Unit) {
    worker.execute {
      try {
        block()
      } catch (e: Exception) {
      }
    }
  }

  /** Runs commands inside a [submit] job, one after another; null on failure. */
  class Shell internal constructor(private val run: (List<String>) -> String?) {
    fun exec(command: List<String>): String? = run(command)
  }

  /**
   * Run [job] as ONE task on the worker (shell is null without Shizuku), then hand its result
   * to the caller's looper. Jobs never interleave and run in the order submitted, so a revert
   * queued before an apply has finished - and saved its record - when the apply starts. With
   * separate callbacks the two used to cross: on an Auto game-to-game switch the old game's
   * revert wiped the new game's freeze record, leaving those apps frozen for good.
   */
  fun <T> submit(ctx: Context, job: (Shell?) -> T, cb: (T) -> Unit, needsShell: () -> Boolean = { true }) {
    val replyTo = Handler(Looper.myLooper() ?: Looper.getMainLooper())
    worker.execute {
      val result = try {
        // Checked here, in queue order: no shell (and no connection) for a job with nothing
        // to do - the built-in one pops Android's alert every time it connects.
        job(if (needsShell()) awaitShell(ctx)?.let { Shell(it) } else null)
      } catch (e: Exception) {
        return@execute
      }
      replyTo.post { cb(result) }
    }
  }

  /**
   * Run a shell command (argv) off the main thread and deliver the combined output (null on
   * failure) back on the calling thread's looper (the main thread if it has none), so
   * callers keep the threading they had.
   */
  fun exec(ctx: Context, command: List<String>, cb: (String?) -> Unit) {
    val replyTo = Handler(Looper.myLooper() ?: Looper.getMainLooper())
    run(ctx, command, { replyTo.post(it) }, cb)
  }

  /** Blocking variant for callers already off the main thread; null on failure or timeout. */
  fun execBlocking(ctx: Context, command: List<String>, timeoutMs: Long): String? {
    // On the worker itself (inside a job), queueing would wait on ourselves forever.
    if (Thread.currentThread() === workerThread) return execNow(ctx, command)
    val latch = CountDownLatch(1)
    var result: String? = null
    run(ctx, command, { it.run() }) { out ->
      result = out
      latch.countDown()
    }
    latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    return result
  }
}

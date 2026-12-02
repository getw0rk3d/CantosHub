/**
 * Release notes shown in the "What's new" dialog after an update installs.
 * Keyed by versionName. Bundled in-app so it works offline and always matches
 * the installed build.
 */
export const CHANGELOG: Record<string, string> = {
  '1.3.9':
    '• PRO now stays on until you restart the phone. If the free Shizuku app is installed, CantosHub starts it for you when you open CantosHub on Wi-Fi (nothing to set up in Shizuku; it asks once if CantosHub may use it). PRO then keeps working on mobile data and on any Wi-Fi, and the “Wireless debugging connected” alert goes away. You can switch this off in Access → PRO access.' +
    '\n• No more Wireless debugging pop-ups when your phone joins another Wi-Fi (car, work, a friend’s). CantosHub never reconnects in the background now, only when you open it.' +
    '\n• Boosts and games whose profile has nothing PRO in it (no lower resolution, no frozen apps) no longer open PRO access at all.' +
    '\n• Auto by game and the overlay HUD switch over right away during a boost. No more stop and start.' +
    '\n• The PRO badge says what you have: ON · UNTIL RESTART (Shizuku) or ON · THIS WI-FI.',
  '1.3.8':
    '• Hidden apps keep their notifications. When you hide games or Kids apps you now choose: Keep notifications (recommended) hides them with your Home screen’s own Hide apps, so they stay switched on and their notifications, messages and Play Store updates keep coming, or Switch off, the stricter hide from before (no notifications while hidden). They live in CantosHub either way.' +
    '\n• Apps CantosHub switched off can get their notifications back: tap Turn notifications on (Games tab, Kids tab, or a game’s More menu). They’re switched back on and you hide them on your Home screen in one step.' +
    '\n• Hidden games show HIDDEN, and HIDDEN · NO ALERTS when they’re switched off. Hiding through the Home screen works without PRO, and opens the right settings for your Home app (One UI Home, Nova and others).',
  '1.3.7':
    '• NEW: Hide Kids apps from your phone (Kids tab, PRO). Choose all of them or just some: they disappear from your Home screen and app drawer but stay on the kids screen and open from there. Untick one to show it on your phone again.' +
    '\n• The “Wireless debugging connected” alert now pops up just once: CantosHub connects the first time a PRO feature needs it and stays connected, instead of letting go after a minute and popping up again for every boost, game and Kids Mode. It comes back only after a new connection (a restart or a new Wi-Fi).',
  '1.3.6':
    '• NEW: Hide all games (Games tab, PRO). One tap takes your games off the Home screen and app drawer so they live in CantosHub. Play one and it’s switched on until you close it, then hidden again. Show all on phone brings them back.' +
    '\n• Kids Mode: YouTube and other video apps no longer float picture-in-picture over the kids screen, and they close when your kid leaves them (PRO; with Kids lock alone a floating video is closed).' +
    '\n• Kids Mode: when you unlock, the apps your kid used are closed and cleared from Recents (PRO).' +
    '\n• Fixed: unlocking Kids Mode made the Samsung Wallet card slide up by itself.' +
    '\n• Fewer “Wireless debugging connected” pop-ups: built-in PRO access now connects only while CantosHub is actually doing something and lets go about a minute later, instead of reconnecting after every Wi-Fi blip. (Android shows that alert itself and doesn’t let apps or you silence it.)' +
    '\n• Playing on mobile data? The PRO access screen now explains it: the built-in connection works on Wi-Fi, and the Shizuku app keeps PRO working on 5G once you start it on Wi-Fi. The Boost tab tells you when PRO is paused because there’s no Wi-Fi.' +
    '\n• Fixed: the Close button on the PRO access screen showed no text.',
  '1.3.5':
    '• NEW: PRO access without the Shizuku app. In Access → Set up PRO access, CantosHub pairs once with your phone’s Wireless debugging (type the code in its notification). After a restart it turns Wireless debugging back on and reconnects by itself whenever you’re on Wi-Fi. Shizuku still works if you use it.' +
    '\n• Security: other apps can no longer start a boost through CantosHub (they could freeze apps or change your resolution with CantosHub’s Shizuku access). Home-screen shortcuts and the Quick tile now always use your profiles as they are today.' +
    '\n• Fixed: switching straight from one game to another in Auto could leave the second game’s frozen apps frozen for good. PRO changes from the previous game or profile are now undone before the next one starts.' +
    '\n• Fixed: Play in the Games tab quietly turned Auto mode into a single-profile boost. Edits to the profile in use (quick toggles, resolution, frozen apps) now apply right away, in Auto and Manual.' +
    '\n• Fixed: Do Not Disturb. A profile without DND no longer turns your own DND off, and a boost no longer leaves DND on after a Bedtime schedule.' +
    '\n• Fixed: the overlay HUD blocked taps on the game under it.' +
    '\n• Free RAM tells the truth: Android 14 and newer only let CantosHub close other apps with Shizuku (PRO), so it says so instead of “Cleared 47 apps”.' +
    '\n• An update or a Shizuku restart now undoes whatever a boost left on, and Settings, Shizuku, Home, phone and keyboard apps can no longer be picked to freeze.' +
    '\n• Kids Mode: a second wrong PIN no longer freezes the PIN pad. After several wrong tries the pad waits before the next one (the phone’s own lock still unlocks), and if Shizuku stopped during Kids Mode the app tells you how to get the top bar back.' +
    '\n• Also: Uninstall game works, the update button shows its progress, ALL APPS opens faster, and the HUD hides FPS for games it can’t measure instead of showing 0.',
  '1.3.4':
    '• Kids Mode: a ☀ button on the kids screen changes the brightness (five easy steps or Auto). Kids lock keeps the notification shade closed, so its brightness slider wasn’t reachable.',
  '1.3.3':
    '• Fixed: in Kids Mode on phones that use swipe gestures, swiping up could not leave a game. Kids Mode no longer takes over the Home app there (Samsung turns its gestures off when another app is Home), so a Home swipe goes straight back to the kids screen, and there’s nothing to switch back when you unlock.' +
    '\n• Fixed: CantosHub could freeze (“not responding”) while a Shizuku command was running. Those now run in the background.' +
    '\n• Fixed: your folders, game bindings and hidden/added games could be wiped if the app failed to read its saved settings at startup. It now never saves over data it couldn’t read, and keeps a backup copy.' +
    '\n• Samsung Game Booster blocked earlier with Shizuku can now be turned back on without it (CantosHub opens each part’s App info so you tap Enable).' +
    '\n• Games tab: when picking a profile for a game you can now choose “No profile” to remove its binding.' +
    '\n• Hidden games can be shown again without Shizuku, and the Boost tab tells you if a boost’s PRO changes (frozen apps, lower resolution) are still waiting for Shizuku to be undone.',
  '1.3.2':
    '• NEW: guided setup (Access tab). One tap walks through every permission: CantosHub opens the right Settings screen, says which switch to turn on and checks it when you come back.' +
    '\n• Kids Mode no longer needs Shizuku for the Home button: Android asks you to make the kids screen your Home app, and after you unlock CantosHub opens the Default home app list so you switch back with one tap.' +
    '\n• Hide games without Shizuku: CantosHub opens your Home screen’s own Hide apps setting.' +
    '\n• Features that only work with Shizuku are now clearly marked PRO.',
  '1.3.1':
    '• Fixed: in the Kids apps / Freeze apps picker, tapping an app while the keyboard was open (after searching) just closed the keyboard instead of selecting it. One tap now selects.' +
    '\n• Kids Mode: the Samsung Wallet swipe-up from the bottom no longer pops up the card while Kids Mode is on (it comes back when you unlock).' +
    '\n• Fixed: CantosHub could stay stuck as the Home screen after Kids Mode (e.g. after a restart), so the app wouldn’t leave or close. It now cleans itself up.' +
    '\n• Fixed: the “Ask a grown-up” screen could stay stuck so “Back to my apps” did nothing.' +
    '\n• NEW: Kids lock (Kids tab) — a strong Kids Mode lock that needs no Shizuku, so it works on mobile data too. It closes the notification shade and the Wallet card and always brings your kid back. Tap Turn on Kids lock and CantosHub opens each Settings screen for you, step by step.' +
    '\n• NEW: quick ways to add apps — CantosHub asks about apps you just installed (Add to Games / Kids apps), you can Share an app from the Play Store or Galaxy Store to CantosHub, and long-pressing the CantosHub icon now has Add game.',
  '1.3.0':
    '• NEW: Kids Mode (Kids tab). Pick any apps, set a PIN, and the phone is locked to just those apps — anything else is covered and your kid is sent back. Calls always come through. With Shizuku it also disables the notification shade and Recents and makes the kids screen the Home screen. Forgot the PIN? Your phone’s own lock screen unlocks it.',
  '1.2.4':
    '• Reliability fixes: reopening the app (or the Boost tab) no longer restarts a running boost and re-runs Free RAM; if Android restarts the boost it resumes your mode instead of killing apps; Quick tile and home-screen shortcuts now apply Shizuku tweaks too; profile edits apply live in Auto mode; the overlay HUD no longer blocks taps in games; stopping a boost restores your exact resolution (Samsung FHD+ stays FHD+) and only undoes what the boost changed.',
  '1.2.3':
    '• Big smoothness fix — CantosHub should no longer cause in-game lag/stutter. It now detects your game reliably (an ad, sign-in popup, or notification could previously make it think you left and re-run the boost mid-game), frees RAM only once per game (targeted, not a 150-app sweep), stopped locking the refresh rate, and moved start-up work off the main thread.',
  '1.2.2':
    '• Fixed: a phone call during a boost (in Auto mode) could leave your volume stuck and mute game audio. CantosHub now holds the boost steady through calls and never touches call-critical apps.',
  '1.2.1':
    '• Block Samsung Game Booster now also covers the Game Launcher, and the card lists exactly which Samsung components it disables. (Your GPU game driver is deliberately left alone.)',
  '1.2.0':
    '• Block Samsung Game Booster (Shizuku) — stop Samsung from throttling your games and hide its pop-up panel so CantosHub is in charge. Fully reversible. (Samsung phones)',
  '1.1.0':
    '• In-app Shizuku setup — live status, a one-tap shortcut to Wireless Debugging, and the full guide right inside the app (Access → Set up Shizuku). Fully in-app pairing (no separate app) is on the way.',
  '1.0.9':
    '• Bug fixes: no more Wi-Fi-lock or overlay leak when starting a boost while one is already running; hardened Shizuku command threading',
  '1.0.8':
    '• Hide games from your phone’s app drawer (Shizuku, no root) — they stay tucked inside CantosHub and re-enable when you play',
  '1.0.7':
    '• Quick Settings tile + home-screen & app-icon shortcuts to boost a game in one tap\n• Game folders to sort your library\n• Uninstall a game from its “More” menu\n• Stop the boost right from its notification',
  '1.0.6':
    '• Boost & Play — one tap in the Games tab launches a game and starts its profile’s boost together',
  '1.0.5':
    '• Auto Free RAM when a game launches in Auto mode\n• Wi-Fi low-latency lock during boost — steadier online play\n• Access tab now refreshes itself after you grant a permission',
  '1.0.4':
    '• Free RAM — kill background apps for more headroom (no root)\n• Clear cache (system-wide with Shizuku)\n• Per-game stats — boost count and average FPS in the Games tab\n• "What\'s new" after an update',
  '1.0.3': '• New CantosHub app icon & branding',
  '1.0.2':
    '• In-app updater — installs new releases in place\n• Live FPS in the overlay (Shizuku)',
  '1.0.1': '• Real app icons in the Games library',
};

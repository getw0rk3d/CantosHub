/**
 * PRO access setup (Access tab). CantosHub pairs once with the phone's own Wireless debugging
 * and runs its shell commands itself (AdbShell / AdbPairingService). That connection only
 * lasts while the phone stays on that Wi-Fi, so when the Shizuku app is installed CantosHub
 * starts Shizuku over it (ProKeeper): PRO then stays on until the phone restarts, on any
 * network. Live status while pairing.
 */
import React, { useEffect, useState } from 'react';
import { Linking, Modal, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Badge, PrimaryButton, ToggleRow } from '../components/ui';
import { CantosHub, ProBringUp } from '../native/CantosHub';
import { useStore } from '../state/store';
import { colors, radius, spacing } from '../theme';

const SHIZUKU_PKG = 'moe.shizuku.privileged.api';

const START_RESULT: Record<ProBringUp, string> = {
  shizuku: '✓ Shizuku is running. PRO stays on until you restart the phone.',
  needsPermission: 'Shizuku is running. Tap Allow in its pop-up so CantosHub can use it.',
  builtin: 'Shizuku didn’t start, so CantosHub is using its own connection for now (this Wi-Fi only). Try again, or start it in the Shizuku app.',
  noWifi: 'Connect to Wi-Fi first. Android only turns Wireless debugging on over Wi-Fi (no internet needed).',
  notPaired: 'Pair CantosHub with Wireless debugging first (above).',
  failed: 'Couldn’t connect to Wireless debugging. Check that Developer options are on, then try again.',
  busy: 'Already on it…',
};

const PAIRING_TEXT: Record<string, string> = {
  searching: 'Waiting for the pairing code… In Wireless debugging tap Pair device with pairing code.',
  ready: 'Found it. Pull down the CantosHub notification and type the 6-digit code.',
  pairing: 'Pairing…',
  connected: '✓ Paired and connected.',
  failed: 'That code didn’t work. Tap Pair device with pairing code again for a new one.',
};

export default function ShizukuSetup({
  visible,
  onClose,
}: {
  visible: boolean;
  onClose: () => void;
}) {
  const store = useStore();
  const { shizuku } = store;
  const b = shizuku?.builtIn;
  const k = shizuku?.keeper;
  const viaShizuku = !!shizuku?.granted && shizuku.via === 'shizuku';
  const [starting, setStarting] = useState(false);
  const [startMsg, setStartMsg] = useState<string | null>(null);

  const onStartShizuku = async () => {
    setStarting(true);
    setStartMsg(null);
    try {
      setStartMsg(START_RESULT[await store.startShizukuNow()]);
    } finally {
      setStarting(false);
    }
  };

  // While open, follow the pairing as it happens in Settings and the notification.
  useEffect(() => {
    if (!visible) return;
    store.refreshShizuku();
    const t = setInterval(() => store.refreshShizuku(), 1500);
    return () => clearInterval(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visible]);

  const status = viaShizuku
    ? { text: 'ON · UNTIL RESTART', color: colors.accent }
    : shizuku?.granted
    ? { text: 'ON · THIS WI-FI', color: colors.accent }
    : b?.paired && !b.wifi
    ? { text: 'PAUSED · NO WI-FI', color: colors.warn }
    : b?.paired
    ? { text: 'NOT CONNECTED', color: colors.warn }
    : { text: 'OFF', color: colors.textDim };

  const pairing = b?.pairing && b.pairing !== 'idle' ? PAIRING_TEXT[b.pairing] : null;

  return (
    <Modal visible={visible} animationType="slide" onRequestClose={onClose}>
      <View style={styles.root}>
        <ScrollView contentContainerStyle={styles.content}>
          <View style={styles.header}>
            <Text style={styles.title}>PRO access</Text>
            <Badge text={status.text} color={status.color} />
          </View>
          <Text style={styles.sub}>
            Unlocks the PRO features (lower resolution, freeze apps, Free RAM, hide games, Kids
            top-bar lock, system-wide cache trim) with <Text style={styles.bold}>no root</Text>.
            CantosHub pairs once with your phone’s Wireless debugging — no other app needed.
          </Text>

          {viaShizuku ? (
            <View style={styles.doneCard}>
              <Text style={styles.doneText}>✓ PRO is on until you restart the phone.</Text>
              <Text style={styles.doneSub}>
                {b?.paired
                  ? 'Shizuku is running, so PRO keeps working on mobile data and on any Wi-Fi, and CantosHub doesn’t need Wireless debugging (no “Wireless debugging connected” alert). After a restart, open CantosHub once on Wi-Fi and it starts Shizuku again.'
                  : 'Shizuku is running, so PRO keeps working on mobile data and on any Wi-Fi. After a restart, start Shizuku again in its app.'}
              </Text>
            </View>
          ) : shizuku?.granted ? (
            <View style={styles.doneCard}>
              <Text style={styles.doneText}>✓ Connected. PRO is on while you stay on this Wi-Fi.</Text>
              <Text style={styles.doneSub}>
                Android turns Wireless debugging off whenever the phone changes network. CantosHub
                then reconnects the next time you open it, never in the background, so Android’s
                “Wireless debugging connected” alert no longer pops up when you join another Wi-Fi.
                To keep PRO on everywhere until a restart, use Shizuku (below).
              </Text>
            </View>
          ) : b?.paired && !b.wifi ? (
            <View style={styles.pausedCard}>
              <Text style={styles.pausedText}>PRO access is paused: no Wi-Fi</Text>
              <Text style={styles.doneSub}>
                The built-in connection uses Wireless debugging, which Android only runs on Wi-Fi.
                Open CantosHub on Wi-Fi and it reconnects. To keep PRO on with mobile data, start
                Shizuku while you’re on Wi-Fi (below): it stays on until the phone restarts.
              </Text>
            </View>
          ) : b?.paired ? (
            <Step n={1} title="Reconnect">
              <Text style={styles.stepText}>
                CantosHub is paired. Tap Reconnect: it turns Wireless debugging on and connects
                {k?.shizukuInstalled && k.autoStart ? ', then starts Shizuku' : ''}.
              </Text>
              <View style={styles.stepBtn}>
                <PrimaryButton
                  title="Reconnect"
                  onPress={async () => {
                    await CantosHub.reconnectBuiltIn();
                    store.refreshShizuku();
                  }}
                />
              </View>
              <View style={styles.stepBtn}>
                <PrimaryButton title="Pair again" variant="outline" onPress={() => CantosHub.startBuiltInPairing()} />
              </View>
            </Step>
          ) : (
            <>
              <Step n={1} title={b?.devOptions ? 'Developer options ✓' : 'Turn on Developer options'}>
                <Text style={styles.stepText}>
                  {b?.devOptions
                    ? 'Developer options are on.'
                    : 'Open Settings → About phone → Software information and tap Build number 7 times (enter your phone’s PIN if asked).'}
                </Text>
                {!b?.devOptions && (
                  <View style={styles.stepBtn}>
                    <PrimaryButton title="Open Settings" variant="outline" onPress={() => CantosHub.openDevSettings()} />
                  </View>
                )}
              </Step>

              <Step n={2} title="Pair (one time)">
                <Text style={styles.stepText}>
                  Tap Start pairing. In <Text style={styles.bold}>Wireless debugging</Text> turn it on
                  (allow your Wi-Fi network), then tap{' '}
                  <Text style={styles.bold}>Pair device with pairing code</Text>. Pull down the
                  CantosHub notification and type the 6-digit code — stay on the code screen while
                  you do. Needs Wi-Fi (any network, no internet needed).
                </Text>
                {!!pairing && <Text style={styles.live}>{pairing}</Text>}
                <View style={styles.stepBtn}>
                  <PrimaryButton
                    title={pairing ? 'Open Wireless debugging again' : 'Start pairing'}
                    onPress={() => CantosHub.startBuiltInPairing()}
                    disabled={!b?.devOptions}
                  />
                </View>
                {!!pairing && b?.pairing !== 'connected' && (
                  <View style={styles.stepBtn}>
                    <PrimaryButton title="Cancel pairing" variant="outline" onPress={() => CantosHub.stopBuiltInPairing()} />
                  </View>
                )}
              </Step>
            </>
          )}

          <View style={styles.alt}>
            <Text style={styles.altTitle}>KEEP PRO ON UNTIL RESTART</Text>
            <Text style={styles.altText}>
              {shizuku?.shizukuGranted
                ? '✓ On. Shizuku is running and CantosHub uses it: PRO works on mobile data and any Wi-Fi until the phone restarts.'
                : shizuku?.shizukuRunning
                ? k?.shizukuAsleep
                  ? 'Shizuku is running, but your phone has put the Shizuku app to sleep, so it can’t ask whether CantosHub may use it. Open Shizuku once from your app list, come back, then tap Allow CantosHub in Shizuku.'
                  : 'Shizuku is running. Allow CantosHub in it (Allow all the time) and PRO stays on until the phone restarts.'
                : k?.shizukuInstalled
                ? b?.paired
                  ? 'CantosHub starts the Shizuku app for you over its own connection. PRO then keeps working on mobile data and on any Wi-Fi until the phone restarts, and the Wireless debugging alert goes away. It needs Wi-Fi once after each restart.'
                  : 'Pair CantosHub above and it starts Shizuku for you. Or start Shizuku in its own app.'
                : 'Install the free Shizuku app. You don’t need to set it up: CantosHub starts it for you, and PRO then keeps working on mobile data and on any Wi-Fi until the phone restarts. Get it from GitHub or F-Droid (not the Play Store, that build is outdated).'}
            </Text>
            {k?.state === 'failed' && !shizuku?.shizukuRunning && (
              <Text style={styles.altWarn}>
                Shizuku didn’t start last time. Open the Shizuku app and start it there, or try again.
              </Text>
            )}
            {!!startMsg && <Text style={styles.live}>{startMsg}</Text>}
            {shizuku?.shizukuRunning && !shizuku.shizukuGranted ? (
              <View style={styles.stepBtn}>
                <PrimaryButton title="Allow CantosHub in Shizuku" variant="outline" onPress={() => store.requestShizuku()} />
              </View>
            ) : !shizuku?.shizukuRunning && k?.shizukuInstalled && b?.paired ? (
              <View style={styles.stepBtn}>
                <PrimaryButton
                  title={b.wifi ? 'Start Shizuku now' : 'Start Shizuku (needs Wi-Fi)'}
                  onPress={onStartShizuku}
                  busy={starting}
                  disabled={starting || !b.wifi}
                />
              </View>
            ) : !k?.shizukuInstalled ? (
              <View style={styles.stepBtn}>
                <PrimaryButton
                  title="Get Shizuku (GitHub)"
                  variant="outline"
                  onPress={() => Linking.openURL('https://github.com/RikkaApps/Shizuku/releases/latest')}
                />
              </View>
            ) : null}
            {k?.shizukuInstalled && !b?.paired && !shizuku?.shizukuRunning && (
              <View style={styles.stepBtn}>
                <PrimaryButton title="Open Shizuku" variant="outline" onPress={() => CantosHub.launchApp(SHIZUKU_PKG)} />
              </View>
            )}
            {k?.shizukuInstalled && !!b?.paired && (
              <ToggleRow
                label="Start Shizuku when I open CantosHub"
                description="After a restart, opening CantosHub on Wi-Fi starts it again by itself"
                value={k.autoStart}
                onValueChange={v => store.setAutoShizuku(v)}
              />
            )}
          </View>

          <View style={{ marginTop: spacing.lg }}>
            <PrimaryButton title="Close" variant="outline" onPress={onClose} />
          </View>
        </ScrollView>
      </View>
    </Modal>
  );
}

function Step({
  n,
  title,
  children,
}: {
  n: number;
  title: string;
  children: React.ReactNode;
}) {
  return (
    <View style={styles.step}>
      <View style={styles.stepHead}>
        <View style={styles.stepNum}>
          <Text style={styles.stepNumText}>{n}</Text>
        </View>
        <Text style={styles.stepTitle}>{title}</Text>
      </View>
      <View style={styles.stepBody}>{children}</View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: colors.bg },
  content: { padding: spacing.lg, paddingBottom: spacing.xl * 2 },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginTop: spacing.xl,
  },
  title: { color: colors.text, fontSize: 24, fontWeight: '900' },
  sub: { color: colors.textDim, fontSize: 14, lineHeight: 21, marginTop: spacing.sm },
  bold: { color: colors.text, fontWeight: '700' },

  doneCard: {
    backgroundColor: 'rgba(0,229,160,0.10)',
    borderColor: colors.accent,
    borderWidth: 1,
    borderRadius: radius.md,
    padding: spacing.lg,
    marginTop: spacing.lg,
  },
  doneText: { color: colors.accent, fontSize: 15, fontWeight: '700' },
  doneSub: { color: colors.textDim, fontSize: 13, lineHeight: 19, marginTop: spacing.sm },
  pausedCard: {
    backgroundColor: 'rgba(255,176,32,0.10)',
    borderColor: colors.warn,
    borderWidth: 1,
    borderRadius: radius.md,
    padding: spacing.lg,
    marginTop: spacing.lg,
  },
  pausedText: { color: colors.warn, fontSize: 15, fontWeight: '700' },
  live: { color: colors.accent2, fontSize: 14, fontWeight: '700', lineHeight: 20, marginTop: spacing.md },

  step: {
    backgroundColor: colors.card,
    borderRadius: radius.md,
    borderWidth: 1,
    borderColor: colors.border,
    padding: spacing.lg,
    marginTop: spacing.lg,
  },
  stepHead: { flexDirection: 'row', alignItems: 'center', marginBottom: spacing.sm },
  stepNum: {
    width: 26,
    height: 26,
    borderRadius: 13,
    backgroundColor: colors.accent,
    alignItems: 'center',
    justifyContent: 'center',
    marginRight: spacing.sm,
  },
  stepNumText: { color: '#06140F', fontWeight: '900' },
  stepTitle: { color: colors.text, fontSize: 16, fontWeight: '700' },
  stepBody: {},
  stepText: { color: colors.textDim, fontSize: 14, lineHeight: 21 },
  stepBtn: { marginTop: spacing.md },

  alt: {
    marginTop: spacing.xl,
    padding: spacing.lg,
    borderRadius: radius.md,
    borderWidth: 1,
    borderColor: colors.border,
    borderStyle: 'dashed',
  },
  altTitle: { color: colors.accent2, fontSize: 13, fontWeight: '800', letterSpacing: 0.5 },
  altText: { color: colors.textDim, fontSize: 13, lineHeight: 20, marginTop: 6 },
  altWarn: { color: colors.warn, fontSize: 13, lineHeight: 19, marginTop: spacing.sm },
});

/** Parent setup for Kids Mode: choose any apps, set a PIN, start the lock. */
import React, { useEffect, useState } from 'react';
import { Alert, Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { AppIcon } from '../components/AppIcon';
import { Icon } from '../components/Icon';
import { PinPad } from '../components/PinPad';
import { PrimaryButton, SectionCard } from '../components/ui';
import { CantosHub } from '../native/CantosHub';
import { useStore } from '../state/store';
import { colors, spacing } from '../theme';
import { AppPickerModal } from './ProfilesScreen';
import { useKidsLockSetup } from './useKidsLockSetup';
import { offerHomeGiveBack } from './homeGiveBack';
import { askHideMode, confirmAsync, HideMode, homeHideGuide, nameList } from './homeHide';

type PinStep = null | 'old' | 'new' | 'confirm';

export default function KidsScreen({ onGoPermissions }: { onGoPermissions: () => void }) {
  const store = useStore();
  const kids = store.kids;
  const allowed = kids?.allowed ?? [];
  const [labels, setLabels] = useState<Record<string, string>>({});
  const [picking, setPicking] = useState(false);
  const [pinStep, setPinStep] = useState<PinStep>(null);
  const [oldPin, setOldPin] = useState('');
  const [newPin, setNewPin] = useState('');
  const [pinError, setPinError] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);
  const { refreshKids } = store;
  const startLockSetup = useKidsLockSetup(refreshKids);

  useEffect(() => {
    store.refreshKids();
    offerHomeGiveBack();   // e.g. Kids Mode was unlocked but the Home picker was dismissed
    CantosHub.listInstalledApps()
      .then(list => setLabels(Object.fromEntries(list.map(a => [a.packageName, a.label]))))
      .catch(() => {});
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const saveAllowed = async (pkgs: string[]) => {
    await CantosHub.kidsSetAllowed(pkgs);
    await store.refreshKids();
  };

  // Hide Kids apps from the phone: they stay on the kids screen, which opens them.
  const [hidePicking, setHidePicking] = useState(false);
  const [hideBusy, setHideBusy] = useState(false);
  // Switched off by CantosHub (PRO): they can't send notifications while hidden.
  const offSet = new Set(kids?.hiddenFromPhone ?? []);
  // Hidden on the Home screen: still switched on, so their notifications keep coming.
  const homeSet = new Set(store.homeHidden.map(h => h.packageName).filter(p => allowed.includes(p)));
  const hiddenSet = new Set([...offSet, ...homeSet]);
  const asleepSet = new Set(kids?.asleep ?? []);
  const nameOf = (p: string) => labels[p] ?? p.split('.').pop() ?? p;
  const asHidden = (p: string) => ({ packageName: p, label: nameOf(p) });

  const openHidePicker = () => setHidePicking(true);

  const saveHidden = async (sel: string[]) => {
    setHidePicking(false);
    const newly = sel.filter(p => !hiddenSet.has(p));
    const unticked = [...hiddenSet].filter(p => !sel.includes(p));
    if (!newly.length && !unticked.length) return;
    const info = await CantosHub.homeHideInfo();
    let mode: HideMode = 'keep';
    if (newly.length) {
      const m = await askHideMode(
        newly.length === 1 ? nameOf(newly[0]) : `${newly.length} Kids apps`,
        newly.length > 1,
        info,
        !!store.shizuku?.granted,
        'Either way they stay on the kids screen and open from there.',
      );
      if (!m) return;
      mode = m;
    }
    setHideBusy(true);
    let failed: string[] = [];
    let toHome: string[] = [];
    const homeOff = [...homeSet].filter(p => !sel.includes(p));
    try {
      // Switched-off apps still ticked stay off; in Switch off mode the new ones join them
      // (not asleep ones: only the system can switch those, so the Home screen hides them).
      const keepOff = [...offSet].filter(p => sel.includes(p));
      const offTarget = mode === 'off' ? [...keepOff, ...newly.filter(p => !asleepSet.has(p))] : keepOff;
      const changed = offTarget.length !== offSet.size || offTarget.some(p => !offSet.has(p));
      const r = changed ? await CantosHub.kidsSetHidden(offTarget) : null;
      failed = r?.failed ?? [];
      store.unmarkHomeHidden(homeOff);
      await store.refreshKids();
      toHome = mode === 'keep' ? newly : [...new Set([...newly.filter(p => asleepSet.has(p)), ...(r?.asleep ?? [])])];
    } finally {
      setHideBusy(false);
    }
    if (toHome.length || homeOff.length) {
      const intro =
        mode === 'off' && toHome.length
          ? `${nameList(toHome.map(nameOf))} ${toHome.length === 1 ? 'is' : 'are'} asleep (Android switches ${toHome.length === 1 ? 'it' : 'them'} on when opened), so CantosHub can’t switch ${toHome.length === 1 ? 'it' : 'them'} off.`
          : '';
      if ((await homeHideGuide(info, toHome.map(nameOf), homeOff.map(nameOf), intro)) && toHome.length) {
        store.markHomeHidden(toHome.map(asHidden));
      }
    }
    if (failed.length) {
      Alert.alert(
        'Some apps didn’t change',
        `${failed.map(nameOf).join(', ')} couldn’t be changed right now. Check that PRO access is on and try again.`,
      );
    }
  };

  /**
   * Kids apps CantosHub switched off can't send notifications. Switch them back on and hide
   * them on the Home screen instead: still hidden, notifications back.
   */
  const kidsNotificationsOn = async () => {
    const list = [...offSet];
    if (!list.length) return;
    if (!store.shizuku?.granted) {
      Alert.alert(
        'Turn notifications on',
        `${list.length === 1 ? 'It was' : 'They were'} switched off with PRO access, which isn’t on right now. Turn it on (Access tab → PRO access) and try again.`,
      );
      return;
    }
    const info = await CantosHub.homeHideInfo();
    const names = nameList(list.map(nameOf));
    const many = list.length > 1;
    const ok = await confirmAsync(
      'Turn notifications on',
      info.kind === 'none'
        ? `${info.label || 'Your Home screen'} can’t hide apps itself, so ${names} will show on your phone again (and stay on the kids screen). Android only lets CantosHub hide an app by switching it off, which is what stops its notifications.`
        : `CantosHub switches ${names} back on, then opens your Home screen’s Hide apps so ${many ? 'they stay' : 'it stays'} hidden there. ${many ? 'They stay' : 'It stays'} on the kids screen.`,
      info.kind === 'none' ? 'Switch on' : 'Continue',
    );
    if (!ok) return;
    setHideBusy(true);
    let shown: string[] = [];
    let failed: string[] = [];
    try {
      const r = await CantosHub.kidsSetHidden([]);
      shown = r.shown;
      failed = r.failed;
      await store.refreshKids();
    } finally {
      setHideBusy(false);
    }
    if (shown.length && info.kind !== 'none') {
      const intro = `${nameList(shown.map(nameOf))} ${shown.length === 1 ? 'is' : 'are'} switched on again, so notifications are back. Now hide ${shown.length === 1 ? 'it' : 'them'} on your Home screen:`;
      if (await homeHideGuide(info, shown.map(nameOf), [], intro)) store.markHomeHidden(shown.map(asHidden));
    }
    if (failed.length) {
      Alert.alert('Some are still switched off', `${failed.map(nameOf).join(', ')} couldn’t be switched back on. Try again.`);
    }
  };

  const onPinComplete = async (pin: string) => {
    if (pinStep === 'old') {
      setOldPin(pin);
      setPinError(null);
      setPinStep('new');
    } else if (pinStep === 'new') {
      setNewPin(pin);
      setPinError(null);
      setPinStep('confirm');
    } else if (pinStep === 'confirm') {
      if (pin !== newPin) {
        setPinError("PINs didn't match — enter the new PIN again");
        setPinStep('new');
        return;
      }
      const ok = await CantosHub.kidsSetPin(oldPin, pin);
      if (ok) {
        setPinStep(null);
        setOldPin('');
        await store.refreshKids();
        Alert.alert('PIN saved', 'You will need this PIN to leave Kids Mode.');
      } else {
        setPinError('Current PIN was wrong');
        setPinStep('old');
      }
    }
  };

  const onStart = () => {
    if (!kids?.strongLock && !kids?.a11yLock) {
      Alert.alert(
        'Notification shade stays open',
        'Without Kids lock (or PRO access) Android lets your kid pull down the notification shade and quick settings. Turn on Kids lock first for a full lock.',
        [
          { text: 'Turn on Kids lock', onPress: startLockSetup },
          { text: 'Start anyway', onPress: withHome },
        ],
      );
      return;
    }
    withHome();
  };

  // Without Shizuku, the Home button is locked the official way: Android's own
  // "set as default Home app" prompt. Unlocking hands Home back to the normal launcher.
  const withHome = () => {
    // Swipe navigation: never take over Home - Samsung switches its swipe gestures off while
    // another app is Home, and a kid couldn't leave a game. Kids lock covers Home instead.
    if (kids?.strongLock || kids?.homeRole || kids?.gestureNav) { doStart(); return; }
    Alert.alert(
      'Lock the Home button too?',
      'Android will ask you to make CantosHub your Home app — choose CantosHub and tap Set as default. Then Home always leads back to the kids screen.\n\nWhen you unlock Kids Mode, CantosHub opens Android’s Default home app list so you can switch back with one tap on One UI Home.',
      [
        { text: 'Skip', style: 'cancel', onPress: () => doStart() },
        { text: 'Continue', onPress: () => doStart(true) },
      ],
    );
  };

  /** [withHomeRole]: also ask Android to make the kids screen the Home app. Asked only AFTER
   *  Kids Mode is on: the app's self-check turns the kids Home off while Kids Mode is off,
   *  which would cancel the choice the moment you come back from Android's prompt. */
  const doStart = async (withHomeRole = false) => {
    setStarting(true);
    try {
      const r = await CantosHub.kidsStart();
      if (r === 'OK') {
        if (store.boostRunning) await store.stopBoost();
        if (withHomeRole) await CantosHub.kidsRequestHomeRole();
        await store.refreshKids();
        return;
      }
      const why: Record<string, string> = {
        NO_PIN: 'Set a PIN first so only you can leave Kids Mode.',
        NO_APPS: 'Choose at least one app for your kid.',
        NO_OVERLAY: 'Kids Mode needs "Display over other apps" (Access tab).',
        NO_USAGE: 'Kids Mode needs "Usage access" (Access tab).',
      };
      Alert.alert("Can't start Kids Mode", why[r] ?? r, [
        { text: 'OK' },
        ...(r === 'NO_OVERLAY' || r === 'NO_USAGE' ? [{ text: 'Open Access', onPress: onGoPermissions }] : []),
      ]);
    } finally {
      setStarting(false);
    }
  };

  const pinTitle =
    pinStep === 'old' ? 'Current PIN' : pinStep === 'new' ? 'New 4-digit PIN' : 'Confirm new PIN';

  return (
    <ScrollView contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled">
      <Text style={styles.title}>Kids Mode</Text>
      <Text style={styles.sub}>
        Lock the phone to the apps you choose — games or anything else. Only your PIN unlocks it.
      </Text>

      <View style={styles.hero}>
        <View style={styles.heroIcon}>
          <Icon name="smile" size={30} color="#1B1446" />
        </View>
        <View style={styles.heroText}>
          <Text style={styles.heroTitle}>
            {allowed.length} app{allowed.length === 1 ? '' : 's'} allowed
          </Text>
          <Text style={styles.heroSub}>
            {kids?.hasPin ? 'PIN set' : 'No PIN yet'} ·{' '}
            {kids?.strongLock && kids?.a11yLock
              ? 'Strong lock (PRO access + Kids lock)'
              : kids?.strongLock
                ? 'Strong lock (PRO access)'
                : kids?.a11yLock
                  ? 'Strong lock (Kids lock)'
                  : 'Standard lock'}
          </Text>
        </View>
      </View>

      <PrimaryButton
        title={starting ? 'Starting…' : 'Start Kids Mode'}
        onPress={onStart}
        busy={starting}
        disabled={!kids?.hasPin || allowed.length === 0}
      />
      {(!kids?.hasPin || allowed.length === 0) && (
        <Text style={styles.hint}>
          {!kids?.hasPin ? 'Set a PIN' : ''}
          {!kids?.hasPin && allowed.length === 0 ? ' and choose apps' : allowed.length === 0 ? 'Choose apps' : ''} to
          start.
        </Text>
      )}

      <SectionCard
        title="Allowed apps"
        right={
          <Pressable onPress={() => setPicking(true)} hitSlop={8}>
            <Text style={styles.link}>{allowed.length ? 'Edit' : 'Choose'}</Text>
          </Pressable>
        }>
        {allowed.length === 0 ? (
          <Text style={styles.dim}>Tap Choose to pick which apps your kid can use.</Text>
        ) : (
          <View style={styles.appGrid}>
            {allowed.map(p => (
              <View key={p} style={styles.appCell}>
                <AppIcon packageName={p} label={labels[p] ?? p} size={48} />
                <Text style={styles.appLabel} numberOfLines={1}>
                  {labels[p] ?? p.split('.').pop()}
                </Text>
                {hiddenSet.has(p) && (
                  // Amber: switched off (no notifications). Green: hidden on the Home screen.
                  <Text style={[styles.hiddenTag, !offSet.has(p) && styles.hiddenTagOn]}>hidden</Text>
                )}
              </View>
            ))}
          </View>
        )}
        {allowed.length > 0 && (
          <View style={styles.hideBox}>
            <View style={styles.hideHead}>
              <Text style={styles.hideTitle}>Hide from your phone</Text>
            </View>
            <Text style={styles.dim}>
              {hiddenSet.size
                ? `${hiddenSet.size} of ${allowed.length} ${hiddenSet.size === 1 ? 'is' : 'are'} hidden from your Home screen and app drawer. They still show on the kids screen and open from there.`
                : 'Keep Kids apps off your Home screen and app drawer, all of them or just some. They still show on the kids screen and open from there, and their notifications keep coming.'}
            </Text>
            {offSet.size > 0 && (
              <>
                <Text style={[styles.dim, styles.warnText]}>
                  {offSet.size === 1
                    ? `${nameOf([...offSet][0])} is switched off, so it can’t send notifications.`
                    : `${offSet.size} of them are switched off, so they can’t send notifications.`}
                </Text>
                <View style={{ marginTop: spacing.sm }}>
                  <PrimaryButton title="Turn notifications on" busy={hideBusy} onPress={kidsNotificationsOn} />
                </View>
              </>
            )}
            <View style={{ marginTop: spacing.md }}>
              <PrimaryButton
                title={hiddenSet.size ? 'Change which are hidden' : 'Choose apps to hide'}
                variant="outline"
                busy={hideBusy}
                onPress={openHidePicker}
              />
            </View>
          </View>
        )}
      </SectionCard>

      <SectionCard title="Kids lock (no PRO needed)">
        <Text style={styles.dim}>
          {kids?.a11yLock
            ? 'On. Works on mobile data too: closes the notification shade and Samsung Wallet’s swipe-up card, and always brings your kid back to their apps.'
            : 'PRO access needs Wi-Fi to start, so on mobile data (or after a restart) the lock can be weaker. Turn on Kids lock for a strong lock anywhere — CantosHub walks you through it. It does nothing while Kids Mode is off.'}
        </Text>
        {!kids?.a11yLock && (
          <View style={{ marginTop: spacing.md }}>
            <PrimaryButton title="Turn on Kids lock" variant="outline" onPress={startLockSetup} />
          </View>
        )}
      </SectionCard>

      <SectionCard title="Parent PIN">
        <Text style={styles.dim}>
          {kids?.hasPin
            ? 'Needed to leave Kids Mode.'
            : 'Choose a 4-digit PIN your kid doesn’t know.'}
          {kids?.deviceSecure ? ' If you forget it, your phone’s own lock screen can unlock Kids Mode.' : ''}
        </Text>
        <View style={{ marginTop: spacing.md }}>
          <PrimaryButton
            title={kids?.hasPin ? 'Change PIN' : 'Set PIN'}
            variant="outline"
            onPress={() => {
              setPinError(null);
              setOldPin('');
              setPinStep(kids?.hasPin ? 'old' : 'new');
            }}
          />
        </View>
      </SectionCard>

      <SectionCard title="How the lock works">
        <Text style={styles.dim}>
          • Any app that isn't allowed is covered right away and your kid is sent back to their
          apps.{'\n'}• Calls always come through.{'\n'}
          {kids?.strongLock
            ? '• PRO access is on: the notification shade and Recents are disabled until you unlock (with button navigation CantosHub also becomes the Home screen).'
            : kids?.a11yLock
              ? '• Kids lock is on: the notification shade, Recents and other apps all lead straight back to the kids screen.'
              : '• For a stronger lock (no notification shade or Recents), turn on Kids lock above.'}
          {kids?.gestureNav
            ? '\n• Home: swiping up to go Home brings your kid straight back to the kids screen.'
            : kids?.strongLock ? '' : '\n• Home button: when you start Kids Mode, CantosHub asks Android to make the kids screen your Home app (you confirm it). After you unlock, CantosHub opens the Default home app list so you can switch back with one tap. No PRO needed.'}
          {kids?.strongLock
            ? '\n• Videos don’t float: YouTube and other video apps can’t go picture-in-picture, and they close when your kid leaves them.\n• When you unlock, the apps your kid used are closed and cleared from Recents.'
            : kids?.a11yLock
              ? '\n• Videos don’t float: a picture-in-picture video is closed when your kid leaves the app. With PRO access, the apps your kid used are also closed and cleared from Recents when you unlock.'
              : ''}
          {'\n'}• Kids Mode stays on after a restart until you unlock it.
        </Text>
      </SectionCard>

      <AppPickerModal
        visible={picking}
        initialSelected={allowed}
        title="Kids apps"
        subtitle="Pick any apps your kid is allowed to use."
        onClose={() => setPicking(false)}
        onSave={sel => {
          setPicking(false);
          saveAllowed(sel);
        }}
      />

      <AppPickerModal
        visible={hidePicking}
        only={allowed}
        // First time: everything ticked, so hiding them all is one tap.
        initialSelected={hiddenSet.size ? [...hiddenSet] : allowed}
        title="Hide from your phone"
        subtitle="Ticked apps disappear from your Home screen and app drawer. They stay on the kids screen and open from there. Untick one to show it on your phone again."
        onClose={() => setHidePicking(false)}
        onSave={saveHidden}
      />

      <PinPad
        visible={pinStep !== null}
        title={pinTitle}
        error={pinError}
        onComplete={onPinComplete}
        onCancel={() => setPinStep(null)}
      />
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  content: { padding: spacing.lg, paddingBottom: spacing.xl * 2 },
  title: { color: colors.text, fontSize: 26, fontWeight: '900' },
  sub: { color: colors.textDim, fontSize: 13, marginTop: 4, marginBottom: spacing.lg, lineHeight: 19 },
  hero: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: '#1B1446',
    borderRadius: 16,
    padding: spacing.lg,
    marginBottom: spacing.md,
  },
  heroIcon: { width: 52, height: 52, borderRadius: 26, backgroundColor: '#FFD43B', alignItems: 'center', justifyContent: 'center' },
  heroText: { marginLeft: spacing.md, flex: 1 },
  heroTitle: { color: '#FFFFFF', fontSize: 18, fontWeight: '800' },
  heroSub: { color: '#C9C3FF', fontSize: 13, marginTop: 2 },
  hint: { color: colors.textDim, fontSize: 12, textAlign: 'center', marginTop: spacing.sm },
  link: { color: colors.accent2, fontWeight: '700', fontSize: 14 },
  dim: { color: colors.textDim, fontSize: 13, lineHeight: 20 },
  appGrid: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.md },
  appCell: { width: 64, alignItems: 'center' },
  appLabel: { color: colors.text, fontSize: 11, marginTop: 4 },
  hiddenTag: { color: colors.warn, fontSize: 10, fontWeight: '700' },
  hiddenTagOn: { color: colors.accent },
  warnText: { color: colors.warn, marginTop: spacing.sm },
  hideBox: { marginTop: spacing.lg, paddingTop: spacing.md, borderTopWidth: 1, borderTopColor: colors.border },
  hideHead: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm, marginBottom: 4 },
  hideTitle: { color: colors.text, fontSize: 15, fontWeight: '700' },
});

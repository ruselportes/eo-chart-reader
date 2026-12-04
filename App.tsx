import { useEffect, useState } from 'react';
import { StatusBar } from 'expo-status-bar';
import {
  AppState, Linking, Pressable, ScrollView, StyleSheet, Text, TextInput, View,
} from 'react-native';
import * as Updates from 'expo-updates';
import ChartReader, { Reading } from './modules/chart-reader/src/ChartReaderModule';

const C = { bg: '#10141c', card: '#1b2130', line: '#2c3446', text: '#eef1f6', dim: '#9aa3b5', accent: '#3d9bff', warn: '#f0b44c' };

function num(s: string, fallback: number) {
  const v = Number(s.replace(',', '.'));
  return Number.isFinite(v) && v > 0 ? v : fallback;
}

export default function App() {
  const [overlayOk, setOverlayOk] = useState(false);
  const [running, setRunning] = useState(false);
  const [candle, setCandle] = useState('5');
  const [trade, setTrade] = useState('30');
  const [payout, setPayout] = useState('90');
  const [reading, setReading] = useState<Reading | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [update, setUpdate] = useState<string | null>(null);

  const refresh = () => {
    if (!ChartReader) return;
    setOverlayOk(ChartReader.canDrawOverlays());
    setRunning(ChartReader.isRunning());
  };

  useEffect(() => {
    refresh();
    const app = AppState.addEventListener('change', (s) => s === 'active' && refresh());
    const sub = ChartReader?.addListener('onReading', (r) => {
      setReading(r);
      setRunning(r.status !== 'stopped');
    });
    return () => { app.remove(); sub?.remove(); };
  }, []);

  async function checkUpdate() {
    if (__DEV__ || !Updates.isEnabled) { setUpdate('Updates work only in an installed build.'); return; }
    try {
      setUpdate('Checking…');
      const r = await Updates.checkForUpdateAsync();
      if (!r.isAvailable) { setUpdate('You have the latest version.'); return; }
      await Updates.fetchUpdateAsync();
      await Updates.reloadAsync();
    } catch (e) {
      setUpdate('Update check failed: ' + String(e));
    }
  }

  async function start() {
    setError(null);
    try {
      const ok = await ChartReader!.start(num(candle, 5), num(trade, 30), num(payout, 90) / 100);
      if (!ok) setError('Screen capture was not allowed.');
      else setRunning(true);
    } catch (e: any) {
      setError(e?.message ?? String(e));
    }
  }

  if (!ChartReader) {
    return (
      <View style={[s.screen, s.center]}>
        <Text style={s.h1}>Chart reader</Text>
        <Text style={s.p}>This needs the installed app (APK from EAS Build). Expo Go cannot capture the screen.</Text>
      </View>
    );
  }

  const be = 1 / (1 + num(payout, 90) / 100);
  return (
    <ScrollView style={s.screen} contentContainerStyle={{ padding: 18, paddingTop: 54, gap: 14 }}>
      <StatusBar style="light" />
      <Text style={s.h1}>Chart reader</Text>
      <Text style={s.p}>
        Floats over ExpertOption, reads the candles on screen once a second, and keeps a track record of three
        simple rules against the break-even win rate. Everything stays on the phone.
      </Text>

      <View style={s.card}>
        <Text style={s.h2}>1. Allow the floating panel</Text>
        <Text style={s.p}>{overlayOk ? 'Allowed.' : 'Needed: Android setting "Display over other apps".'}</Text>
        {!overlayOk && <Btn label="Open setting" onPress={() => ChartReader?.openOverlaySettings()} />}
      </View>

      <View style={s.card}>
        <Text style={s.h2}>2. Match ExpertOption</Text>
        <Field label="Candle length (seconds)" value={candle} onChange={setCandle} />
        <Field label="Trade length (seconds)" value={trade} onChange={setTrade} />
        <Field label="Payout (%)" value={payout} onChange={setPayout} />
        <Text style={s.p}>
          A {trade || '?'}s trade spans {Math.max(1, Math.round(num(trade, 30) / num(candle, 5)))} candles.
          At {payout || '?'}% payout you must win {(be * 100).toFixed(1)}% of trades just to break even.
        </Text>
      </View>

      <View style={s.card}>
        <Text style={s.h2}>3. Start</Text>
        {running ? (
          <Btn label="Stop reader" onPress={() => { ChartReader?.stop(); setRunning(false); }} />
        ) : (
          <Btn label="Start reader" disabled={!overlayOk} onPress={start} />
        )}
        <Text style={s.p}>
          Android will ask to share your screen; choose ExpertOption or the entire screen. Then switch to
          ExpertOption. Tap the panel to shrink it, drag it to move it, long-press to restart the record.
        </Text>
        {error && <Text style={[s.p, { color: C.warn }]}>{error}</Text>}
      </View>

      {reading?.rules && (
        <View style={s.card}>
          <Text style={s.h2}>Track record this session</Text>
          <Text style={s.p}>
            {reading.status === 'reading' ? `Reading · last candles ${reading.recent}` : `Waiting: ${reading.message ?? ''}`}
          </Text>
          {reading.notice && <Text style={[s.p, { color: C.warn }]}>{reading.notice}</Text>}
          {reading.rules.map((r) => {
            const n = r.wins + r.losses;
            return (
              <View key={r.id} style={s.row}>
                <Text style={[s.p, { flex: 1, color: C.text }]}>{r.label}</Text>
                <Text style={[s.p, { width: 120 }]}>
                  {r.wins}W {r.losses}L {n ? `${Math.round((100 * r.wins) / n)}%` : '–'}
                </Text>
                <Text style={[s.p, { width: 120 }]}>{r.verdict}</Text>
              </View>
            );
          })}
          <Text style={s.small}>
            Wins need the price higher (or lower) at the close {reading.candlesPerTrade} candles later; equal
            closes count as ties (stake back). Under 30 trades nothing can be judged; even a good record can be luck.
          </Text>
        </View>
      )}

      <View style={s.card}>
        <Text style={s.h2}>App updates</Text>
        <Btn label="Check for update" onPress={checkUpdate} />
        {update && <Text style={s.p}>{update}</Text>}
        <Text style={s.small}>
          Version {Updates.runtimeVersion ?? 'dev'} · update {Updates.updateId?.slice(0, 8) ?? 'built-in'}
        </Text>
      </View>

      <Text style={s.small}>
        Not financial advice. Fixed-time trades pay less than they cost to lose, so a rule must win more than
        break-even over many trades before it is worth anything. Most do not.
      </Text>
      <Pressable onPress={() => Linking.openSettings()}><Text style={[s.small, { color: C.accent }]}>App settings</Text></Pressable>
    </ScrollView>
  );
}

function Btn({ label, onPress, disabled }: { label: string; onPress: () => void; disabled?: boolean }) {
  return (
    <Pressable
      accessibilityRole="button"
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [s.btn, disabled && { opacity: 0.4 }, pressed && { opacity: 0.7 }]}
    >
      <Text style={s.btnText}>{label}</Text>
    </Pressable>
  );
}

function Field({ label, value, onChange }: { label: string; value: string; onChange: (v: string) => void }) {
  return (
    <View style={s.row}>
      <Text style={[s.p, { flex: 1 }]}>{label}</Text>
      <TextInput
        style={s.input}
        value={value}
        onChangeText={onChange}
        keyboardType="decimal-pad"
        accessibilityLabel={label}
      />
    </View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: C.bg },
  center: { alignItems: 'center', justifyContent: 'center', padding: 24, gap: 12 },
  h1: { color: C.text, fontSize: 26, fontWeight: '700' },
  h2: { color: C.text, fontSize: 17, fontWeight: '600' },
  p: { color: C.dim, fontSize: 14, lineHeight: 20 },
  small: { color: C.dim, fontSize: 12, lineHeight: 17 },
  card: { backgroundColor: C.card, borderColor: C.line, borderWidth: 1, borderRadius: 14, padding: 14, gap: 10 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  input: {
    color: C.text, borderColor: C.line, borderWidth: 1, borderRadius: 10, minWidth: 80, minHeight: 44,
    paddingHorizontal: 12, fontSize: 16, textAlign: 'right',
  },
  btn: { backgroundColor: C.accent, borderRadius: 12, minHeight: 48, alignItems: 'center', justifyContent: 'center' },
  btnText: { color: '#fff', fontSize: 16, fontWeight: '600' },
});

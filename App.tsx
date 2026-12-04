import { useCallback, useEffect, useMemo, useState } from 'react';
import { StatusBar } from 'expo-status-bar';
import { Alert, AppState, Pressable, ScrollView, Share, StyleSheet, Text, TextInput, View } from 'react-native';
import * as Updates from 'expo-updates';
import ChartReader, { Config, Reading, Result, RuleChoice, Trade } from './modules/chart-reader/src/ChartReaderModule';
import { equityCurve, followKey, groupBy, MIN_TRADES, summarize, VERDICT_TEXT } from './src/stats';

const C = {
  bg: '#10141c', card: '#1b2130', line: '#2c3446', text: '#eef1f6', dim: '#9aa3b5',
  accent: '#3d9bff', warn: '#f0b44c', up: '#22b07d', down: '#e0575b',
};

const RULES: { id: RuleChoice; label: string; help: string }[] = [
  { id: 'AUTO', label: 'Auto (best measured)', help: 'Use whichever rule has won most convincingly on this chart so far. The confidence range is widened to allow for picking the best of three.' },
  { id: 'MOMENTUM', label: 'Follow last', help: 'Call the same direction as the last finished candle.' },
  { id: 'REVERSAL', label: 'Fade last', help: 'Call the opposite direction to the last finished candle.' },
  { id: 'STREAK3', label: 'Fade 3-streak', help: 'After three candles of one color, call the opposite. Otherwise no call.' },
];

const DEFAULTS: Config = { asset: 'EUR/USD', stake: 100, payout: 0.9, candleSeconds: 5, tradeSeconds: 30, rule: 'AUTO' };

function num(s: string, fallback: number) {
  const v = Number(s.replace(',', '.'));
  return Number.isFinite(v) && v > 0 ? v : fallback;
}
function signalText(r: Reading) {
  const g = r.signal;
  if (!g) return 'Reading the chart · no signal now';
  const conf = g.rate == null ? 'no record yet' :
    `confidence ${(g.rate * 100).toFixed(0)}% (${((g.low ?? 0) * 100).toFixed(0)}–${((g.high ?? 0) * 100).toFixed(0)}%)`;
  return `${g.decision} ${g.call === 'up' ? '▲ UP' : '▼ DOWN'} · ${conf} · ${g.label}, ${g.reason}, n=${g.n}`;
}

const money = (v: number) => (v < 0 ? '-$' : '+$') + Math.abs(v).toFixed(2);
const pct = (v: number | null) => (v == null ? '–' : (v * 100).toFixed(1) + '%');

export default function App() {
  const [tab, setTab] = useState<'reader' | 'trades'>('reader');
  if (!ChartReader) {
    return (
      <View style={[s.screen, s.center]}>
        <Text style={s.h1}>Chart reader</Text>
        <Text style={s.p}>This needs the installed app (APK from EAS Build). Expo Go cannot capture the screen.</Text>
      </View>
    );
  }
  return (
    <View style={s.screen}>
      <StatusBar style="light" />
      <View style={s.tabs} accessibilityRole="tablist">
        {(['reader', 'trades'] as const).map((t) => (
          <Pressable
            key={t}
            accessibilityRole="tab"
            accessibilityState={{ selected: tab === t }}
            onPress={() => setTab(t)}
            style={[s.tab, tab === t && s.tabOn]}
          >
            <Text style={[s.tabText, tab === t && { color: C.text }]}>{t === 'reader' ? 'Reader' : 'My trades'}</Text>
          </Pressable>
        ))}
      </View>
      {tab === 'reader' ? <ReaderTab /> : <TradesTab />}
    </View>
  );
}

// ---------------------------------------------------------------- Reader tab

function ReaderTab() {
  const R = ChartReader!;
  const [overlayOk, setOverlayOk] = useState(false);
  const [running, setRunning] = useState(false);
  const [cfg, setCfg] = useState<Config>(DEFAULTS);
  const [form, setForm] = useState({ asset: '', stake: '', payout: '', candle: '', trade: '' });
  const [reading, setReading] = useState<Reading | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [update, setUpdate] = useState<string | null>(null);

  const refresh = () => { setOverlayOk(R.canDrawOverlays()); setRunning(R.isRunning()); };

  useEffect(() => {
    const c = { ...DEFAULTS, ...R.getConfig() };
    setCfg(c);
    setForm({
      asset: c.asset, stake: String(c.stake), payout: String(Math.round(c.payout * 100)),
      candle: String(c.candleSeconds), trade: String(c.tradeSeconds),
    });
    refresh();
    const app = AppState.addEventListener('change', (st) => st === 'active' && refresh());
    const sub = R.addListener('onReading', (r) => { setReading(r); setRunning(r.status !== 'stopped'); });
    return () => { app.remove(); sub.remove(); };
  }, []);

  function save(next: Partial<typeof form>, rule = cfg.rule) {
    const f = { ...form, ...next };
    setForm(f);
    const c: Config = {
      asset: f.asset.trim() || 'Unknown',
      stake: num(f.stake, cfg.stake),
      payout: Math.min(num(f.payout, cfg.payout * 100), 200) / 100,
      candleSeconds: Math.round(num(f.candle, cfg.candleSeconds)),
      tradeSeconds: Math.round(num(f.trade, cfg.tradeSeconds)),
      rule,
    };
    setCfg(c);
    R.configure(c.asset, c.stake, c.payout, c.candleSeconds, c.tradeSeconds, c.rule);
  }

  async function start() {
    setError(null);
    try {
      const ok = await R.start();
      if (!ok) setError('Screen capture was not allowed.');
      else setRunning(true);
    } catch (e: any) {
      setError(e?.message ?? String(e));
    }
  }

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

  const be = 1 / (1 + cfg.payout);
  const k = Math.max(1, Math.round(cfg.tradeSeconds / cfg.candleSeconds));
  return (
    <ScrollView contentContainerStyle={s.page}>
      <Text style={s.h1}>Chart reader</Text>
      <Text style={s.p}>
        The panel floats over ExpertOption and shows the call from the rule you pick. You place the trade in
        ExpertOption, then tap "I took UP / DOWN" on the panel so it is recorded. The result is read from the
        chart, and you confirm it.
      </Text>

      <View style={s.card}>
        <Text style={s.h2}>1. Allow the floating panel</Text>
        <Text style={s.p}>{overlayOk ? 'Allowed.' : 'Needed: Android setting "Display over other apps".'}</Text>
        {!overlayOk && <Btn label="Open setting" onPress={() => R.openOverlaySettings()} />}
      </View>

      <View style={s.card}>
        <Text style={s.h2}>2. Your trade settings</Text>
        <Field label="Asset" value={form.asset} onChange={(v) => save({ asset: v })} text />
        <Field label="Investment ($)" value={form.stake} onChange={(v) => save({ stake: v })} />
        <Field label="Payout (%)" value={form.payout} onChange={(v) => save({ payout: v })} />
        <Field label="Trade length (seconds)" value={form.trade} onChange={(v) => save({ trade: v })} />
        <Field label="Candle length (seconds)" value={form.candle} onChange={(v) => save({ candle: v })} />
        <Text style={s.p}>
          Change these when you change them in ExpertOption, so each logged trade is recorded with the right
          asset, amount and payout. Trade and candle length take effect the next time you start the reader.
        </Text>
        <Text style={[s.p, { color: C.text }]}>
          At {Math.round(cfg.payout * 100)}% payout you must win {(be * 100).toFixed(1)}% of trades to break even.
          A {cfg.tradeSeconds}s trade spans {k} candle{k > 1 ? 's' : ''}.
        </Text>
      </View>

      <View style={s.card}>
        <Text style={s.h2}>3. Rule for the call</Text>
        {RULES.map((r) => (
          <Pressable
            key={r.id}
            accessibilityRole="radio"
            accessibilityState={{ checked: cfg.rule === r.id }}
            onPress={() => save({}, r.id)}
            style={[s.option, cfg.rule === r.id && s.optionOn]}
          >
            <Text style={s.optionTitle}>{cfg.rule === r.id ? '● ' : '○ '}{r.label}</Text>
            <Text style={s.small}>{r.help}</Text>
          </Pressable>
        ))}
        <Text style={s.small}>
          Confidence = how often the signal has won on this chart so far, with a range. The panel says TAKE only
          when the whole range is above break-even after at least 30 signals; otherwise SKIP. Expect SKIP most of
          the time: that is the honest answer for most charts. Your own record on "My trades" is the final judge.
        </Text>
      </View>

      <View style={s.card}>
        <Text style={s.h2}>4. Start</Text>
        {running ? (
          <Btn label="Stop reader" onPress={() => { R.stop(); setRunning(false); }} />
        ) : (
          <Btn label="Start reader" disabled={!overlayOk} onPress={start} />
        )}
        <Text style={s.p}>
          Android asks to share your screen: choose the entire screen (or ExpertOption), then switch to
          ExpertOption. On the panel, drag the text to move it, tap it to shrink it.
        </Text>
        {error && <Text style={[s.p, { color: C.warn }]}>{error}</Text>}
        {reading && reading.status !== 'stopped' && (
          <Text style={s.p}>
            {reading.status === 'reading'
              ? signalText(reading)
              : `Waiting: ${reading.message ?? ''}`}
          </Text>
        )}
      </View>

      <View style={s.card}>
        <Text style={s.h2}>App updates</Text>
        <Btn label="Check for update" onPress={checkUpdate} secondary />
        {update && <Text style={s.p}>{update}</Text>}
        <Text style={s.small}>
          Version {Updates.runtimeVersion ?? 'dev'} · update {Updates.updateId?.slice(0, 8) ?? 'built-in'}
        </Text>
      </View>
      <Text style={s.small}>
        Not financial advice. A win pays less than a loss costs, so you need more wins than losses just to stay
        even. Most strategies don't manage it over many trades.
      </Text>
    </ScrollView>
  );
}

// ---------------------------------------------------------------- My trades tab

function TradesTab() {
  const R = ChartReader!;
  const [trades, setTrades] = useState<Trade[]>([]);
  const [range, setRange] = useState<'today' | 'all'>('all');
  const load = useCallback(() => setTrades(R.getTrades()), []);

  useEffect(() => {
    load();
    const sub = R.addListener('onTrades', load);
    const app = AppState.addEventListener('change', (st) => st === 'active' && load());
    return () => { sub.remove(); app.remove(); };
  }, []);

  const shown = useMemo(() => {
    if (range === 'all') return trades;
    const d = new Date(); d.setHours(0, 0, 0, 0);
    return trades.filter((t) => t.openedAt >= d.getTime());
  }, [trades, range]);
  const sum = summarize(shown);
  const curve = equityCurve(shown);
  const byFollow = groupBy(shown, followKey);
  const byAsset = groupBy(shown, (t) => t.asset);
  const byDecision = groupBy(shown, (t) => (t.decision ? `Signal said ${t.decision}` : 'No signal at the time'));
  const newestFirst = [...shown].sort((a, b) => b.openedAt - a.openedAt);

  function setResult(t: Trade, r: Result) { R.setResult(t.id, r); load(); }
  function remove(t: Trade) {
    Alert.alert('Delete this trade?', `${new Date(t.openedAt).toLocaleString()} ${t.direction.toUpperCase()} ${t.asset}`, [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Delete', style: 'destructive', onPress: () => { R.deleteTrade(t.id); load(); } },
    ]);
  }
  function clearAll() {
    Alert.alert('Delete all trades?', 'This cannot be undone. Export them first if you want a copy.', [
      { text: 'Cancel', style: 'cancel' },
      { text: 'Delete all', style: 'destructive', onPress: () => { R.clearTrades(); load(); } },
    ]);
  }

  return (
    <ScrollView contentContainerStyle={s.page}>
      <Text style={s.h1}>My trades</Text>
      <View style={s.segment}>
        {(['today', 'all'] as const).map((r) => (
          <Pressable
            key={r}
            accessibilityRole="button"
            accessibilityState={{ selected: range === r }}
            onPress={() => setRange(r)}
            style={[s.segBtn, range === r && s.segOn]}
          >
            <Text style={[s.tabText, range === r && { color: C.text }]}>{r === 'today' ? 'Today' : 'All time'}</Text>
          </Pressable>
        ))}
      </View>

      <View style={s.card}>
        <View style={s.tiles}>
          <Tile label="Profit / loss" value={money(sum.profit)} tone={sum.profit > 0 ? 'up' : sum.profit < 0 ? 'down' : undefined} />
          <Tile label="Win rate" value={pct(sum.winRate)} sub={`need ${pct(sum.breakEven)}`} />
          <Tile label="Trades" value={String(sum.trades)} sub={`${sum.wins}W ${sum.losses}L ${sum.ties}T`} />
        </View>
        <Text style={[s.p, { color: sum.verdict === 'losing' ? C.warn : C.text }]}>{VERDICT_TEXT[sum.verdict]}</Text>
        {sum.trades > 0 && sum.wins + sum.losses < MIN_TRADES && (
          <Text style={s.small}>{MIN_TRADES - sum.wins - sum.losses} more decided trades until a first judgement.</Text>
        )}
        {sum.returnPerTrade != null && (
          <Text style={s.small}>
            Average result per trade: {(sum.returnPerTrade * 100).toFixed(1)}% of the amount staked
            (${sum.staked.toFixed(0)} staked in total).
          </Text>
        )}
        {sum.unconfirmed > 0 && (
          <Text style={[s.small, { color: C.warn }]}>
            {sum.unconfirmed} result{sum.unconfirmed > 1 ? 's are' : ' is'} only estimated from the chart. Confirm
            them below against ExpertOption's trade history.
          </Text>
        )}
        {sum.pending > 0 && <Text style={s.small}>{sum.pending} trade{sum.pending > 1 ? 's' : ''} running or missing a result.</Text>}
      </View>

      {curve.length > 1 && (
        <View style={s.card}>
          <Text style={s.h2}>Running profit</Text>
          <Curve values={curve} />
          <Text style={s.small}>
            After each finished trade, oldest on the left. From {money(curve[0])} to {money(curve[curve.length - 1])};
            lowest {money(Math.min(...curve))}, highest {money(Math.max(...curve))}.
          </Text>
        </View>
      )}

      {sum.trades > 0 && (
        <View style={s.card}>
          <Text style={s.h2}>Breakdown</Text>
          <Text style={s.small}>Did following the call help? Small groups prove nothing either way.</Text>
          {[...byFollow, ...byDecision, ...(byAsset.length > 1 ? byAsset : [])].map((g, i) => (
            <View key={i + g.key} style={s.row}>
              <Text style={[s.p, { flex: 1, color: C.text }]}>{g.key}</Text>
              <Text style={[s.p, { width: 92 }]}>{g.summary.wins}W {g.summary.losses}L</Text>
              <Text style={[s.p, { width: 60 }]}>{pct(g.summary.winRate)}</Text>
              <Text style={[s.p, { width: 80, textAlign: 'right' }]}>{money(g.summary.profit)}</Text>
            </View>
          ))}
        </View>
      )}

      <View style={s.card}>
        <Text style={s.h2}>Trades</Text>
        {newestFirst.length === 0 && (
          <Text style={s.p}>
            None yet. Start the reader, place a trade in ExpertOption, then tap "I took UP" or "I took DOWN" on the panel.
          </Text>
        )}
        {newestFirst.map((t) => (
          <TradeRow key={t.id} t={t} onResult={(r) => setResult(t, r)} onDelete={() => remove(t)} />
        ))}
      </View>

      <View style={[s.row, { gap: 10 }]}>
        <View style={{ flex: 1 }}>
          <Btn label="Export CSV" secondary onPress={() => Share.share({ message: R.exportCsv(), title: 'trades.csv' })} />
        </View>
        <View style={{ flex: 1 }}>
          <Btn label="Delete all" secondary onPress={clearAll} disabled={trades.length === 0} />
        </View>
      </View>
    </ScrollView>
  );
}

function TradeRow({ t, onResult, onDelete }: { t: Trade; onResult: (r: Result) => void; onDelete: () => void }) {
  const up = t.direction === 'up';
  const status =
    t.status === 'open' ? 'running…' :
    t.status === 'estimated' ? 'chart estimate: please confirm' :
    t.status === 'unknown' ? 'needs your result' : 'confirmed';
  const followed = (!t.ruleCall ? 'no call' : t.ruleCall === t.direction ? 'followed call' : 'against call') +
    (t.decision ? ` (${t.decision}${t.confidence != null ? ' ' + Math.round(t.confidence * 100) + '%' : ''})` : '');
  return (
    <View style={s.trade}>
      <View style={s.row}>
        <Text style={[s.dir, { color: up ? C.up : C.down }]}>{up ? '▲ UP' : '▼ DOWN'}</Text>
        <Text style={[s.p, { flex: 1, color: C.text }]}>{t.asset}</Text>
        <Text style={[s.p, { color: t.profit > 0 ? C.up : t.profit < 0 ? C.down : C.dim, fontWeight: '600' }]}>
          {t.result ? money(t.profit) : '–'}
        </Text>
      </View>
      <Text style={s.small}>
        {new Date(t.openedAt).toLocaleString()} · ${t.stake} · {Math.round(t.payout * 100)}% · {t.tradeSeconds}s ·
        {' '}{t.rule}, {followed}
      </Text>
      <Text style={[s.small, t.status !== 'confirmed' && { color: C.warn }]}>
        {t.result ? t.result.toUpperCase() : 'No result'} · {status}
      </Text>
      <View style={[s.row, { gap: 6 }]}>
        {(['win', 'loss', 'tie'] as const).map((r) => (
          <Pressable
            key={r}
            accessibilityRole="button"
            accessibilityState={{ selected: t.result === r && t.status === 'confirmed' }}
            onPress={() => onResult(r)}
            style={[s.chip, t.result === r && t.status === 'confirmed' && s.chipOn]}
          >
            <Text style={s.chipText}>{r === 'win' ? 'Won' : r === 'loss' ? 'Lost' : 'Tie'}</Text>
          </Pressable>
        ))}
        <View style={{ flex: 1 }} />
        <Pressable accessibilityRole="button" accessibilityLabel="Delete trade" onPress={onDelete} style={s.chip}>
          <Text style={[s.chipText, { color: C.dim }]}>Delete</Text>
        </Pressable>
      </View>
    </View>
  );
}

/** Running profit as columns above or below the zero line (the last 120 trades). */
function Curve({ values }: { values: number[] }) {
  const last = values.slice(-120);
  const max = Math.max(...last, 0);
  const min = Math.min(...last, 0);
  const span = max - min || 1;
  const H = 120;
  const zero = (max / span) * H;
  return (
    <View
      accessible
      accessibilityLabel={`Running profit from ${money(values[0])} to ${money(values[values.length - 1])}`}
      style={{ height: H, flexDirection: 'row', gap: 1 }}
    >
      <View style={{ position: 'absolute', left: 0, right: 0, top: zero, height: 1, backgroundColor: C.line }} />
      {last.map((v, i) => {
        const h = Math.max(2, (Math.abs(v) / span) * H);
        return (
          <View key={i} style={{ flex: 1 }}>
            <View
              style={{
                position: 'absolute', left: 0, right: 0, height: h, borderRadius: 2,
                top: v >= 0 ? zero - h : zero, backgroundColor: v >= 0 ? C.up : C.down,
              }}
            />
          </View>
        );
      })}
    </View>
  );
}

function Tile({ label, value, sub, tone }: { label: string; value: string; sub?: string; tone?: 'up' | 'down' }) {
  return (
    <View style={s.tile}>
      <Text style={s.small}>{label}</Text>
      <Text style={[s.tileValue, tone && { color: tone === 'up' ? C.up : C.down }]}>{value}</Text>
      {sub && <Text style={s.small}>{sub}</Text>}
    </View>
  );
}

function Btn({ label, onPress, disabled, secondary }: { label: string; onPress: () => void; disabled?: boolean; secondary?: boolean }) {
  return (
    <Pressable
      accessibilityRole="button"
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [s.btn, secondary && s.btnSecondary, disabled && { opacity: 0.4 }, pressed && { opacity: 0.7 }]}
    >
      <Text style={s.btnText}>{label}</Text>
    </Pressable>
  );
}

function Field({ label, value, onChange, text }: { label: string; value: string; onChange: (v: string) => void; text?: boolean }) {
  return (
    <View style={s.row}>
      <Text style={[s.p, { flex: 1 }]}>{label}</Text>
      <TextInput
        style={[s.input, text && { minWidth: 140 }]}
        value={value}
        onChangeText={onChange}
        keyboardType={text ? 'default' : 'decimal-pad'}
        autoCapitalize="characters"
        accessibilityLabel={label}
      />
    </View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: C.bg },
  center: { alignItems: 'center', justifyContent: 'center', padding: 24, gap: 12 },
  page: { padding: 18, gap: 14, paddingBottom: 40 },
  tabs: { flexDirection: 'row', paddingTop: 48, paddingHorizontal: 12, gap: 6, borderBottomWidth: 1, borderColor: C.line },
  tab: { flex: 1, minHeight: 48, alignItems: 'center', justifyContent: 'center', borderBottomWidth: 3, borderColor: 'transparent' },
  tabOn: { borderColor: C.accent },
  tabText: { color: C.dim, fontSize: 15, fontWeight: '600' },
  segment: { flexDirection: 'row', backgroundColor: C.card, borderRadius: 12, padding: 4, gap: 4 },
  segBtn: { flex: 1, minHeight: 40, alignItems: 'center', justifyContent: 'center', borderRadius: 9 },
  segOn: { backgroundColor: C.line },
  h1: { color: C.text, fontSize: 26, fontWeight: '700' },
  h2: { color: C.text, fontSize: 17, fontWeight: '600' },
  p: { color: C.dim, fontSize: 14, lineHeight: 20 },
  small: { color: C.dim, fontSize: 12, lineHeight: 17 },
  card: { backgroundColor: C.card, borderColor: C.line, borderWidth: 1, borderRadius: 14, padding: 14, gap: 10 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  tiles: { flexDirection: 'row', gap: 8 },
  tile: { flex: 1, backgroundColor: C.bg, borderRadius: 10, padding: 10, gap: 2 },
  tileValue: { color: C.text, fontSize: 20, fontWeight: '700', fontVariant: ['tabular-nums'] },
  input: {
    color: C.text, borderColor: C.line, borderWidth: 1, borderRadius: 10, minWidth: 80, minHeight: 44,
    paddingHorizontal: 12, fontSize: 16, textAlign: 'right',
  },
  option: { borderColor: C.line, borderWidth: 1, borderRadius: 10, padding: 10, gap: 2, minHeight: 48 },
  optionOn: { borderColor: C.accent, backgroundColor: '#1f2a40' },
  optionTitle: { color: C.text, fontSize: 15, fontWeight: '600' },
  btn: { backgroundColor: C.accent, borderRadius: 12, minHeight: 48, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 12 },
  btnSecondary: { backgroundColor: C.line },
  btnText: { color: '#fff', fontSize: 16, fontWeight: '600' },
  trade: { borderTopWidth: 1, borderColor: C.line, paddingTop: 10, gap: 4 },
  dir: { fontSize: 15, fontWeight: '700', width: 76 },
  chip: { borderColor: C.line, borderWidth: 1, borderRadius: 8, minHeight: 36, minWidth: 56, paddingHorizontal: 10, alignItems: 'center', justifyContent: 'center' },
  chipOn: { backgroundColor: C.accent, borderColor: C.accent },
  chipText: { color: C.text, fontSize: 13, fontWeight: '600' },
});

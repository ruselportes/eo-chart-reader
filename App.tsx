import { useCallback, useEffect, useMemo, useState } from 'react';
import { StatusBar } from 'expo-status-bar';
import { Alert, AppState, Pressable, ScrollView, Share, StatusBar as RNStatusBar, Text, View } from 'react-native';
import * as Updates from 'expo-updates';
import ChartReader, { Config, Reading, Result, RuleChoice, Trade } from './modules/chart-reader/src/ChartReaderModule';
import { equityCurve, followKey, groupBy, MIN_TRADES, summarize, VERDICT_TEXT } from './src/stats';
import {
  Btn, C, Card, Chip, Field, Label, money, Pill, ProfitColumns, pct, RangeBar, Segmented, Stat, u,
} from './src/ui';

const RULES: { id: RuleChoice; label: string; help: string }[] = [
  { id: 'AUTO', label: 'Auto', help: 'Uses whichever rule has won most convincingly on this chart so far. The confidence range is widened to allow for picking the best of three.' },
  { id: 'MOMENTUM', label: 'Follow last', help: 'Calls the same direction as the last finished candle.' },
  { id: 'REVERSAL', label: 'Fade last', help: 'Calls the opposite direction to the last finished candle.' },
  { id: 'STREAK3', label: 'Fade 3-streak', help: 'After three candles of one color, calls the opposite. Otherwise no signal.' },
];

const DEFAULTS: Config = { asset: 'EUR/USD', stake: 100, payout: 0.9, candleSeconds: 5, tradeSeconds: 30, rule: 'AUTO' };

function num(s: string, fallback: number) {
  const v = Number(s.replace(',', '.'));
  return Number.isFinite(v) && v > 0 ? v : fallback;
}

function startOfToday() {
  const d = new Date();
  d.setHours(0, 0, 0, 0);
  return d.getTime();
}

/** Trades from the native store, kept fresh. */
function useTrades() {
  const [trades, setTrades] = useState<Trade[]>([]);
  const load = useCallback(() => ChartReader && setTrades(ChartReader.getTrades()), []);
  useEffect(() => {
    load();
    const sub = ChartReader?.addListener('onTrades', load);
    const app = AppState.addEventListener('change', (st) => st === 'active' && load());
    return () => { sub?.remove(); app.remove(); };
  }, []);
  return { trades, load };
}

export default function App() {
  const [tab, setTab] = useState<'reader' | 'trades'>('reader');
  const [reading, setReading] = useState<Reading | null>(null);
  const [running, setRunning] = useState(false);

  useEffect(() => {
    if (!ChartReader) return;
    setRunning(ChartReader.isRunning());
    const sub = ChartReader.addListener('onReading', (r) => { setReading(r); setRunning(r.status !== 'stopped'); });
    const app = AppState.addEventListener('change', (st) => st === 'active' && setRunning(ChartReader!.isRunning()));
    return () => { sub.remove(); app.remove(); };
  }, []);

  if (!ChartReader) {
    return (
      <View style={{ flex: 1, backgroundColor: C.bg, alignItems: 'center', justifyContent: 'center', padding: 24, gap: 12 }}>
        <Text style={u.h1}>Chart Reader</Text>
        <Text style={[u.p, { textAlign: 'center' }]}>This needs the installed app (APK from EAS Build). Expo Go cannot capture the screen.</Text>
      </View>
    );
  }

  const status = !running ? { label: 'Off', tone: 'dim' as const }
    : reading?.status === 'reading' ? { label: '● Reading chart', tone: 'up' as const }
    : { label: '● Waiting for chart', tone: 'warn' as const };

  return (
    <View style={{ flex: 1, backgroundColor: C.bg }}>
      <StatusBar style="light" />
      <View style={{ paddingTop: (RNStatusBar.currentHeight ?? 24) + 10, paddingHorizontal: 18, paddingBottom: 6, backgroundColor: C.bg }}>
        <View style={[u.row, { justifyContent: 'space-between' }]}>
          <View style={u.row}>
            <Logo />
            <Text style={u.h1}>Chart Reader</Text>
          </View>
          <Pill label={status.label} tone={status.tone} />
        </View>
        <View style={{ marginTop: 14 }}>
          <Segmented
            value={tab}
            onChange={setTab}
            options={[{ id: 'reader', label: 'Signal' }, { id: 'trades', label: 'My trades' }]}
          />
        </View>
      </View>
      {tab === 'reader'
        ? <ReaderTab reading={reading} running={running} setRunning={setRunning} />
        : <TradesTab />}
    </View>
  );
}

/** The app icon in miniature: three candles. */
function Logo() {
  const bar = (h: number, top: number, color: string) => (
    <View style={{ width: 5, height: 22, justifyContent: 'flex-start' }}>
      <View style={{ marginTop: top, height: h, width: 5, borderRadius: 1.5, backgroundColor: color }} />
    </View>
  );
  return (
    <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants"
      style={{ width: 34, height: 34, borderRadius: 9, backgroundColor: C.card, borderWidth: 1, borderColor: C.line, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 3 }}>
      {bar(11, 8, C.up)}{bar(9, 5, C.down)}{bar(10, 2, C.up)}
    </View>
  );
}

// ---------------------------------------------------------------- Signal tab

function ReaderTab({ reading, running, setRunning }: { reading: Reading | null; running: boolean; setRunning: (v: boolean) => void }) {
  const R = ChartReader!;
  const [overlayOk, setOverlayOk] = useState(true);
  const [cfg, setCfg] = useState<Config>(DEFAULTS);
  const [form, setForm] = useState({ asset: '', stake: '', payout: '', candle: '', trade: '' });
  const [error, setError] = useState<string | null>(null);
  const [update, setUpdate] = useState<string | null>(null);
  const [showHelp, setShowHelp] = useState(false);
  const { trades } = useTrades();

  useEffect(() => {
    const c = { ...DEFAULTS, ...R.getConfig() };
    setCfg(c);
    setForm({
      asset: c.asset, stake: String(c.stake), payout: String(Math.round(c.payout * 100)),
      candle: String(c.candleSeconds), trade: String(c.tradeSeconds),
    });
    setOverlayOk(R.canDrawOverlays());
    const app = AppState.addEventListener('change', (st) => st === 'active' && setOverlayOk(R.canDrawOverlays()));
    return () => app.remove();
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
      if (!ok) setError('Screen capture was not allowed. Tap Start again and choose "Start now".');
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
      setUpdate('Downloading…');
      await Updates.fetchUpdateAsync();
      await Updates.reloadAsync();
    } catch (e) {
      setUpdate('Update check failed: ' + String(e));
    }
  }

  const be = 1 / (1 + cfg.payout);
  const k = Math.max(1, Math.round(cfg.tradeSeconds / cfg.candleSeconds));
  const today = summarize(trades.filter((t) => t.openedAt >= startOfToday()));
  const rule = RULES.find((r) => r.id === cfg.rule) ?? RULES[0];

  return (
    <ScrollView contentContainerStyle={{ padding: 18, gap: 14, paddingBottom: 48 }} keyboardShouldPersistTaps="handled">
      {!overlayOk && (
        <Card tone="warn">
          <Text style={u.h2}>One permission needed</Text>
          <Text style={u.p}>Allow "Display over other apps" so the signal panel can float over ExpertOption.</Text>
          <Btn label="Open setting" onPress={() => R.openOverlaySettings()} />
        </Card>
      )}

      <SignalCard reading={reading} running={running} breakEven={be} />

      {running ? (
        <Btn label="Stop reader" kind="secondary" onPress={() => { R.stop(); setRunning(false); }} />
      ) : (
        <View style={{ gap: 8 }}>
          <Btn label="Start reader" big disabled={!overlayOk} onPress={start} />
          <Text style={[u.small, { textAlign: 'center' }]}>
            Android asks to share your screen: choose "Entire screen", then open ExpertOption. Trade there as usual:
            your trades and results are read from the screen.
          </Text>
        </View>
      )}
      {error && <Text style={[u.p, { color: C.warn }]}>{error}</Text>}

      <Card>
        <View style={[u.row, { justifyContent: 'space-between' }]}>
          <Label>Today</Label>
          <Text style={u.tiny}>{today.trades} trade{today.trades === 1 ? '' : 's'}</Text>
        </View>
        <View style={u.row}>
          <Stat label="Profit / loss" value={money(today.profit)} tone={today.profit > 0 ? 'up' : today.profit < 0 ? 'down' : undefined} />
          <Stat label="Win rate" value={pct(today.winRate, 0)} sub={`need ${pct(today.breakEven)}`} />
          <Stat label="W / L / T" value={`${today.wins}/${today.losses}/${today.ties}`} />
        </View>
      </Card>

      <Card>
        <Label>Your trade settings</Label>
        <Text style={u.small}>Keep these the same as in ExpertOption, so every trade is recorded correctly.</Text>
        <Field label="Asset" value={form.asset} onChange={(v) => save({ asset: v })} text />
        <View style={u.row}>
          <Field label="Investment" prefix="$" value={form.stake} onChange={(v) => save({ stake: v })} />
          <Field label="Payout" suffix="%" value={form.payout} onChange={(v) => save({ payout: v })} />
        </View>
        <View style={u.row}>
          <Field label="Trade length" suffix="s" value={form.trade} onChange={(v) => save({ trade: v })} />
          <Field label="Candle length" suffix="s" value={form.candle} onChange={(v) => save({ candle: v })} />
        </View>
        <View style={[u.row, { backgroundColor: C.bg, borderRadius: 10, padding: 12 }]}>
          <Text style={[u.p, { flex: 1 }]}>
            Break-even win rate <Text style={{ color: C.text, fontWeight: '700' }}>{pct(be)}</Text>
            {'  ·  '}{k} candle{k > 1 ? 's' : ''} per trade
          </Text>
        </View>
        {running && <Text style={u.tiny}>Trade and candle length apply the next time you start the reader.</Text>}
      </Card>

      <Card>
        <Label>Signal rule</Label>
        <View style={[u.row, { flexWrap: 'wrap', gap: 8 }]}>
          {RULES.map((r) => (
            <Chip key={r.id} label={r.label} on={cfg.rule === r.id} onPress={() => save({}, r.id)} a11y="radio" />
          ))}
        </View>
        <Text style={u.p}>{rule.help}</Text>
        <Pressable accessibilityRole="button" onPress={() => setShowHelp(!showHelp)} style={{ minHeight: 32, justifyContent: 'center' }}>
          <Text style={[u.small, { color: C.accent, fontWeight: '600' }]}>{showHelp ? 'Hide' : 'How is confidence worked out?'}</Text>
        </Pressable>
        {showHelp && (
          <Text style={u.small}>
            Confidence is how often the signal has actually won on this chart while the reader watched, with a range
            of what that rate could really be. The signal says TAKE only after at least {MIN_TRADES} past signals and
            only when the whole range is above break-even. Expect SKIP most of the time; on a random chart that is the
            honest answer. Your own record under "My trades" is the final judge.
          </Text>
        )}
      </Card>

      <Card>
        <View style={[u.row, { justifyContent: 'space-between' }]}>
          <View style={{ flex: 1, gap: 2 }}>
            <Label>App</Label>
            <Text style={u.tiny}>
              Version {Updates.runtimeVersion ?? 'dev'} · update {Updates.updateId?.slice(0, 8) ?? 'built-in'}
            </Text>
          </View>
          <Chip label="Check for update" onPress={checkUpdate} />
        </View>
        {update && <Text style={u.small}>{update}</Text>}
      </Card>

      <Text style={[u.tiny, { textAlign: 'center', lineHeight: 16 }]}>
        Not financial advice. A win pays less than a loss costs, so you need more wins than losses just to stay even.
      </Text>
    </ScrollView>
  );
}

function SignalCard({ reading, running, breakEven }: { reading: Reading | null; running: boolean; breakEven: number }) {
  if (!running) {
    return (
      <Card>
        <Label>Live signal</Label>
        <Text style={[u.h2, { color: C.dim }]}>Reader is off</Text>
        <Text style={u.p}>
          Start the reader, then open ExpertOption. The signal appears here and on the floating panel.
        </Text>
      </Card>
    );
  }
  if (!reading || reading.status !== 'reading') {
    return (
      <Card>
        <Label>Live signal</Label>
        <Text style={[u.h2, { color: C.warn }]}>Waiting for the chart</Text>
        <Text style={u.p}>{reading?.message ? `${cap(reading.message)}. ` : ''}Open an ExpertOption chart with candles.</Text>
      </Card>
    );
  }
  const g = reading.signal;
  const be = reading.breakEven ?? breakEven;
  const take = g?.decision === 'TAKE';
  const up = g?.call === 'up';
  return (
    <Card tone={take ? 'accent' : undefined}>
      <View style={[u.row, { justifyContent: 'space-between' }]}>
        <Label>Live signal</Label>
        {reading.closesIn != null && <Text style={u.tiny}>next signal in {reading.closesIn}s</Text>}
      </View>
      {g ? (
        <>
          <View style={[u.row, { gap: 14 }]}>
            <View style={{
              width: 64, height: 64, borderRadius: 16, alignItems: 'center', justifyContent: 'center',
              backgroundColor: up ? C.upSoft : C.downSoft,
            }}>
              <Text style={{ fontSize: 30, color: up ? C.up : C.down }}>{up ? '▲' : '▼'}</Text>
            </View>
            <View style={{ flex: 1, gap: 4 }}>
              <Text style={{ color: C.text, fontSize: 26, fontWeight: '800' }}>{up ? 'UP' : 'DOWN'}</Text>
              <View style={u.row}>
                <Pill label={g.decision} tone={take ? 'accent' : 'dim'} />
                <Text style={u.small}>{g.reason}</Text>
              </View>
            </View>
            <View style={{ alignItems: 'flex-end' }}>
              <Text style={u.tiny}>confidence</Text>
              <Text style={{ color: C.text, fontSize: 24, fontWeight: '800', fontVariant: ['tabular-nums'] }}>
                {g.rate == null ? '–' : pct(g.rate, 0)}
              </Text>
            </View>
          </View>
          <RangeBar rate={g.rate} low={g.low} high={g.high} breakEven={be} />
          <Text style={u.small}>
            {g.label} · {g.n} past signal{g.n === 1 ? '' : 's'} on this chart
            {g.rate != null && g.low != null && g.high != null ? ` · likely ${pct(g.low, 0)}–${pct(g.high, 0)}` : ''}
          </Text>
        </>
      ) : (
        <>
          <Text style={[u.h2, { color: C.dim }]}>No signal right now</Text>
          <Text style={u.p}>The chosen rule has nothing to say about the last candle. Wait for the next one.</Text>
        </>
      )}
      {reading.recent ? <Text style={[u.tiny, { letterSpacing: 2 }]}>Last candles {reading.recent}</Text> : null}
      {reading.notice ? <Text style={[u.small, { color: C.warn }]}>{reading.notice}</Text> : null}
    </Card>
  );
}

const cap = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

// ---------------------------------------------------------------- My trades tab

function TradesTab() {
  const R = ChartReader!;
  const { trades, load } = useTrades();
  const [range, setRange] = useState<'today' | 'all'>('all');

  const shown = useMemo(
    () => (range === 'all' ? trades : trades.filter((t) => t.openedAt >= startOfToday())),
    [trades, range],
  );
  const sum = summarize(shown);
  const curve = equityCurve(shown);
  const groups = [
    { title: 'By the signal', rows: groupBy(shown, (t) => (t.decision ? `Signal said ${t.decision}` : 'No signal at the time')) },
    { title: 'Followed or not', rows: groupBy(shown, followKey) },
    ...(new Set(shown.map((t) => t.asset)).size > 1 ? [{ title: 'By asset', rows: groupBy(shown, (t) => t.asset) }] : []),
  ];
  const needAttention = shown.filter((t) => t.status === 'estimated' || t.status === 'unknown');
  const newestFirst = [...shown].sort((a, b) => b.openedAt - a.openedAt);

  function setResult(t: Trade, r: Result) { R.setResult(t.id, r); load(); }
  function remove(t: Trade) {
    Alert.alert('Delete this trade?', `${new Date(t.openedAt).toLocaleString()} · ${t.direction.toUpperCase()} · ${t.asset}`, [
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

  const verdictTone = sum.verdict === 'beating' ? 'accent' : sum.verdict === 'losing' ? 'warn' : 'dim';
  const verdictLabel = { none: 'NO TRADES', 'too-few': 'TOO FEW TO JUDGE', beating: 'BEATING BREAK-EVEN', 'above-luck': 'NOT PROVEN', losing: 'LOSING' }[sum.verdict];

  return (
    <ScrollView contentContainerStyle={{ padding: 18, gap: 14, paddingBottom: 48 }}>
      <Segmented value={range} onChange={setRange} options={[{ id: 'today', label: 'Today' }, { id: 'all', label: 'All time' }]} />

      <Card>
        <Label>Profit / loss</Label>
        <Text style={{
          fontSize: 38, fontWeight: '800', fontVariant: ['tabular-nums'],
          color: sum.profit > 0 ? C.up : sum.profit < 0 ? C.down : C.text,
        }}>
          {money(sum.profit)}
        </Text>
        <Pill label={verdictLabel} tone={verdictTone} />
        <Text style={u.p}>{VERDICT_TEXT[sum.verdict]}</Text>
        <View style={u.row}>
          <Stat label="Win rate" value={pct(sum.winRate, 1)} sub={`need ${pct(sum.breakEven)}`} />
          <Stat label="Trades" value={String(sum.trades)} sub={`${sum.wins}W ${sum.losses}L ${sum.ties}T`} />
          <Stat
            label="Per trade"
            value={sum.returnPerTrade == null ? '–' : `${sum.returnPerTrade >= 0 ? '+' : ''}${(sum.returnPerTrade * 100).toFixed(1)}%`}
            sub="of stake"
          />
        </View>
        {sum.trades > 0 && sum.wins + sum.losses < MIN_TRADES && (
          <Progress done={sum.wins + sum.losses} total={MIN_TRADES} />
        )}
      </Card>

      {needAttention.length > 0 && (
        <Card tone="warn">
          <Text style={u.h2}>{needAttention.length} result{needAttention.length > 1 ? 's' : ''} to check</Text>
          <Text style={u.p}>
            These were estimated from the chart or could not be read. Compare with ExpertOption's trade history and
            tap Won, Lost or Tie.
          </Text>
          {needAttention.slice(0, 5).map((t) => (
            <TradeRow key={t.id} t={t} onResult={(r) => setResult(t, r)} onDelete={() => remove(t)} compact />
          ))}
        </Card>
      )}

      {curve.length > 1 && (
        <Card>
          <Label>Running profit</Label>
          <ProfitColumns values={curve} />
          <View style={[u.row, { justifyContent: 'space-between' }]}>
            <Text style={u.tiny}>oldest</Text>
            <Text style={u.tiny}>low {money(Math.min(...curve))} · high {money(Math.max(...curve))}</Text>
            <Text style={u.tiny}>latest</Text>
          </View>
        </Card>
      )}

      {sum.trades > 0 && (
        <Card>
          <Label>Breakdown</Label>
          {groups.map((g) => (
            <View key={g.title} style={{ gap: 6 }}>
              <Text style={[u.small, { color: C.faint }]}>{g.title}</Text>
              {g.rows.map((r) => (
                <View key={r.key} style={[u.row, { backgroundColor: C.bg, borderRadius: 10, paddingHorizontal: 12, paddingVertical: 10 }]}>
                  <Text style={[u.p, { flex: 1, color: C.text }]} numberOfLines={1}>{r.key}</Text>
                  <Text style={[u.small, { width: 64 }]}>{r.summary.wins}W {r.summary.losses}L</Text>
                  <Text style={[u.small, { width: 48, textAlign: 'right' }]}>{pct(r.summary.winRate, 0)}</Text>
                  <Text style={[u.small, {
                    width: 78, textAlign: 'right', fontWeight: '700',
                    color: r.summary.profit > 0 ? C.up : r.summary.profit < 0 ? C.down : C.dim,
                  }]}>{money(r.summary.profit)}</Text>
                </View>
              ))}
            </View>
          ))}
          <Text style={u.tiny}>Small groups prove nothing either way.</Text>
        </Card>
      )}

      <Card>
        <View style={[u.row, { justifyContent: 'space-between' }]}>
          <Label>Trades</Label>
          <Text style={u.tiny}>newest first</Text>
        </View>
        {newestFirst.length === 0 ? (
          <Text style={u.p}>
            None yet. Start the reader and trade in ExpertOption as usual: your trades and their results are read
            from the screen and appear here.
          </Text>
        ) : (
          newestFirst.map((t) => <TradeRow key={t.id} t={t} onResult={(r) => setResult(t, r)} onDelete={() => remove(t)} />)
        )}
      </Card>

      <View style={u.row}>
        <View style={{ flex: 1 }}>
          <Btn label="Export CSV" kind="secondary" disabled={trades.length === 0}
            onPress={() => Share.share({ message: R.exportCsv(), title: 'trades.csv' })} />
        </View>
        <View style={{ flex: 1 }}>
          <Btn label="Delete all" kind="danger" onPress={clearAll} disabled={trades.length === 0} />
        </View>
      </View>
    </ScrollView>
  );
}

function Progress({ done, total }: { done: number; total: number }) {
  return (
    <View style={{ gap: 6 }} accessible accessibilityLabel={`${done} of ${total} trades needed for a first judgement`}>
      <View style={{ height: 6, borderRadius: 3, backgroundColor: C.bg, overflow: 'hidden' }}>
        <View style={{ width: `${(done / total) * 100}%`, height: 6, backgroundColor: C.accent }} />
      </View>
      <Text style={u.tiny}>{done} of {total} decided trades before a first judgement</Text>
    </View>
  );
}

function TradeRow({ t, onResult, onDelete, compact }: { t: Trade; onResult: (r: Result) => void; onDelete: () => void; compact?: boolean }) {
  const up = t.direction === 'up';
  const needs = t.status !== 'confirmed';
  const statusText =
    t.status === 'open' ? 'Running…' :
    t.status === 'estimated' ? `Chart says ${t.result?.toUpperCase()}` :
    t.status === 'unknown' ? 'Result needed' :
    (t.result === 'win' ? 'Won' : t.result === 'loss' ? 'Lost' : 'Tie') + (t.resultSource === 'screen' ? ' · read from ExpertOption' : '');
  const followed = !t.ruleCall ? 'no signal' : t.ruleCall === t.direction ? 'followed signal' : 'against signal';
  const time = new Date(t.openedAt);
  return (
    <View style={{ flexDirection: 'row', backgroundColor: C.bg, borderRadius: 12, overflow: 'hidden' }}>
      <View style={{ width: 4, backgroundColor: up ? C.up : C.down }} />
      <View style={{ flex: 1, padding: 12, gap: 6 }}>
        <View style={u.row}>
          <Text style={{ color: up ? C.up : C.down, fontWeight: '800', fontSize: 15, width: 70 }}>{up ? '▲ UP' : '▼ DOWN'}</Text>
          <Text style={[u.p, { flex: 1, color: C.text }]} numberOfLines={1}>{t.asset}</Text>
          <Text style={{
            fontWeight: '800', fontSize: 15, fontVariant: ['tabular-nums'],
            color: t.profit > 0 ? C.up : t.profit < 0 ? C.down : C.dim,
          }}>
            {t.result ? money(t.profit) : '–'}
          </Text>
        </View>
        <Text style={u.tiny}>
          {time.toLocaleDateString()} {time.toLocaleTimeString()} · {t.source === 'manual' ? 'logged by hand · ' : ''}${t.stake} · {Math.round(t.payout * 100)}% · {t.tradeSeconds}s
          {compact ? '' : ` · ${followed}${t.decision ? ` (${t.decision}${t.confidence != null ? ' ' + Math.round(t.confidence * 100) + '%' : ''})` : ''}`}
        </Text>
        <View style={[u.row, { gap: 6 }]}>
          <Text style={[u.small, { flex: 1, color: needs ? C.warn : C.dim, fontWeight: needs ? '700' : '400' }]}>{statusText}</Text>
          {(['win', 'loss', 'tie'] as const).map((r) => {
            const on = t.result === r && t.status === 'confirmed';
            return (
              <Pressable
                key={r}
                accessibilityRole="button"
                accessibilityLabel={`Mark as ${r}`}
                accessibilityState={{ selected: on }}
                onPress={() => onResult(r)}
                hitSlop={4}
                style={{
                  minHeight: 34, minWidth: 48, paddingHorizontal: 8, borderRadius: 8, alignItems: 'center', justifyContent: 'center',
                  borderWidth: 1, borderColor: on ? C.accent : C.line, backgroundColor: on ? C.accent : 'transparent',
                }}
              >
                <Text style={{ color: on ? '#fff' : C.dim, fontSize: 12, fontWeight: '700' }}>
                  {r === 'win' ? 'Won' : r === 'loss' ? 'Lost' : 'Tie'}
                </Text>
              </Pressable>
            );
          })}
          {!compact && (
            <Pressable accessibilityRole="button" accessibilityLabel="Delete trade" onPress={onDelete} hitSlop={4}
              style={{ minHeight: 34, minWidth: 34, alignItems: 'center', justifyContent: 'center' }}>
              <Text style={{ color: C.faint, fontSize: 16 }}>✕</Text>
            </Pressable>
          )}
        </View>
      </View>
    </View>
  );
}

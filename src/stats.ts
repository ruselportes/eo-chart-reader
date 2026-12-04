import type { Trade } from '../modules/chart-reader/src/ChartReaderModule';

/** ln C(n, k) */
function lnChoose(n: number, k: number) {
  let s = 0;
  for (let i = 1; i <= k; i++) s += Math.log((n - k + i) / i);
  return s;
}

/** One-sided exact binomial test: chance of at least `wins` in `n` if the true win rate were `p`. */
export function pAtLeast(wins: number, n: number, p: number) {
  if (n === 0) return 1;
  let total = 0;
  for (let x = wins; x <= n; x++) total += Math.exp(lnChoose(n, x) + x * Math.log(p) + (n - x) * Math.log(1 - p));
  return Math.min(1, total);
}

export type Summary = {
  trades: number;      // with a known result
  wins: number;
  losses: number;
  ties: number;
  pending: number;     // running or waiting for your result
  unconfirmed: number; // result only estimated from the chart
  winRate: number | null;
  breakEven: number;   // from the average payout of decided trades
  profit: number;
  staked: number;
  returnPerTrade: number | null; // profit / staked
  pValue: number;
  verdict: 'none' | 'too-few' | 'beating' | 'above-luck' | 'losing';
};

export const MIN_TRADES = 30;

export function summarize(trades: Trade[]): Summary {
  let wins = 0, losses = 0, ties = 0, pending = 0, unconfirmed = 0, profit = 0, staked = 0, payoutSum = 0;
  for (const t of trades) {
    if (!t.result) { pending++; continue; }
    if (t.status === 'estimated') unconfirmed++;
    staked += t.stake;
    profit += t.result === 'win' ? t.stake * t.payout : t.result === 'loss' ? -t.stake : 0;
    if (t.result === 'win') wins++;
    else if (t.result === 'loss') losses++;
    else ties++;
    if (t.result !== 'tie') payoutSum += t.payout;
  }
  const n = wins + losses;
  const breakEven = n ? 1 / (1 + payoutSum / n) : 1 / 1.9;
  const pValue = pAtLeast(wins, n, breakEven);
  const winRate = n ? wins / n : null;
  let verdict: Summary['verdict'] = 'none';
  if (n > 0) verdict = n < MIN_TRADES ? 'too-few' : pValue < 0.05 ? 'beating' : winRate! > breakEven ? 'above-luck' : 'losing';
  return {
    trades: n + ties, wins, losses, ties, pending, unconfirmed, winRate, breakEven, profit, staked,
    returnPerTrade: staked ? profit / staked : null, pValue, verdict,
  };
}

export const VERDICT_TEXT: Record<Summary['verdict'], string> = {
  'none': 'No finished trades yet.',
  'too-few': `Too few trades to judge. You need at least ${MIN_TRADES}; luck dominates short runs.`,
  'beating': 'Beating break-even by more than luck would usually give (p < 0.05). Keep logging: it must hold up.',
  'above-luck': 'Above break-even, but a run like this happens by luck often. Not proven.',
  'losing': 'At or below break-even: this is losing money.',
};

/** Running profit after each finished trade, oldest first. */
export function equityCurve(trades: Trade[]) {
  const done = trades.filter((t) => t.result).sort((a, b) => a.openedAt - b.openedAt);
  let total = 0;
  return done.map((t) => (total += t.profit));
}

/** Split trades by a key, e.g. asset, or whether you followed the call. */
export function groupBy(trades: Trade[], key: (t: Trade) => string) {
  const m = new Map<string, Trade[]>();
  for (const t of trades) {
    const k = key(t);
    if (!m.has(k)) m.set(k, []);
    m.get(k)!.push(t);
  }
  return [...m.entries()].map(([k, list]) => ({ key: k, summary: summarize(list) }));
}

export function followKey(t: Trade) {
  if (!t.ruleCall) return 'No call (your own)';
  return t.ruleCall === t.direction ? 'Followed the call' : 'Against the call';
}

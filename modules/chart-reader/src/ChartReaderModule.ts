import { NativeModule, requireOptionalNativeModule } from 'expo';

export type RuleId = 'MOMENTUM' | 'REVERSAL' | 'STREAK3';
export type Call = 'up' | 'down' | null;
export type Result = 'win' | 'loss' | 'tie';

export type RuleState = {
  id: RuleId;
  label: string;
  call: Call;
  wins: number;
  losses: number;
  ties: number;
  verdict: string;
};

export type Reading = {
  status: 'reading' | 'waiting' | 'stopped';
  message?: string;
  candles?: number;
  breakEven?: number;
  payout?: number;
  candlesPerTrade?: number;
  recent?: string;
  notice?: string | null;
  rule?: RuleId;
  call?: Call;
  rules?: RuleState[];
};

export type Config = {
  asset: string;
  stake: number;
  payout: number; // 0.9 = 90%
  candleSeconds: number;
  tradeSeconds: number;
  rule: RuleId;
};

export type Trade = {
  id: number;
  openedAt: number;
  asset: string;
  direction: 'up' | 'down';
  stake: number;
  payout: number;
  tradeSeconds: number;
  rule: string;
  ruleCall: Call;
  /** open: running · estimated: read from the chart · confirmed: set by you · unknown: needs your result */
  status: 'open' | 'estimated' | 'confirmed' | 'unknown';
  result: Result | null;
  estimate: Result | null;
  profit: number;
};

declare class ChartReaderModule extends NativeModule<{
  onReading: (r: Reading) => void;
  onTrades: (e: { version: number }) => void;
}> {
  canDrawOverlays(): boolean;
  openOverlaySettings(): void;
  isRunning(): boolean;
  getConfig(): Config;
  configure(asset: string, stake: number, payout: number, candleSeconds: number, tradeSeconds: number, rule: RuleId): void;
  getTrades(): Trade[];
  setResult(id: number, result: Result | null): void;
  deleteTrade(id: number): void;
  clearTrades(): void;
  exportCsv(): string;
  start(): Promise<boolean>;
  stop(): void;
}

/** null when running somewhere without the native code (Expo Go, web). */
export default requireOptionalNativeModule<ChartReaderModule>('ChartReader');

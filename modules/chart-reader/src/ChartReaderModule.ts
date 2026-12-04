import { NativeModule, requireOptionalNativeModule } from 'expo';

export type RuleState = {
  id: 'MOMENTUM' | 'REVERSAL' | 'STREAK3';
  label: string;
  call: 'up' | 'down' | null;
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
  rules?: RuleState[];
};

declare class ChartReaderModule extends NativeModule<{ onReading: (r: Reading) => void }> {
  canDrawOverlays(): boolean;
  openOverlaySettings(): void;
  isRunning(): boolean;
  start(candleSeconds: number, tradeSeconds: number, payout: number): Promise<boolean>;
  stop(): void;
}

/** null when running somewhere without the native code (Expo Go, web). */
export default requireOptionalNativeModule<ChartReaderModule>('ChartReader');

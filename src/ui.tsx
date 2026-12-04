import { ReactNode } from 'react';
import { Pressable, StyleSheet, Text, TextInput, View, ViewStyle } from 'react-native';

export const C = {
  bg: '#0d1118',
  card: '#161c27',
  raised: '#1e2533',
  line: '#283041',
  text: '#eef1f6',
  dim: '#98a1b3',
  faint: '#6b7487',
  accent: '#3d9bff',
  accentSoft: '#16304f',
  warn: '#f0b44c',
  warnSoft: '#3a2e17',
  up: '#22b07d',
  upSoft: '#10342a',
  down: '#e0575b',
  downSoft: '#3b1b1d',
};

export const money = (v: number) => (v < 0 ? '-$' : '+$') + Math.abs(v).toFixed(2);
export const pct = (v: number | null | undefined, digits = 1) => (v == null ? '–' : (v * 100).toFixed(digits) + '%');

export function Card({ children, style, tone }: { children: ReactNode; style?: ViewStyle; tone?: 'warn' | 'accent' }) {
  return (
    <View
      style={[
        u.card,
        tone === 'warn' && { borderColor: C.warn, backgroundColor: C.warnSoft },
        tone === 'accent' && { borderColor: C.accent },
        style,
      ]}
    >
      {children}
    </View>
  );
}

export function Label({ children }: { children: ReactNode }) {
  return <Text style={u.label}>{children}</Text>;
}

export function Btn({
  label, onPress, disabled, kind = 'primary', big,
}: { label: string; onPress: () => void; disabled?: boolean; kind?: 'primary' | 'secondary' | 'danger'; big?: boolean }) {
  return (
    <Pressable
      accessibilityRole="button"
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        u.btn,
        big && { minHeight: 56 },
        kind === 'secondary' && { backgroundColor: C.raised, borderWidth: 1, borderColor: C.line },
        kind === 'danger' && { backgroundColor: 'transparent', borderWidth: 1, borderColor: C.line },
        disabled && { opacity: 0.4 },
        pressed && { opacity: 0.75 },
      ]}
    >
      <Text style={[u.btnText, big && { fontSize: 17 }, kind === 'danger' && { color: C.down }]}>{label}</Text>
    </Pressable>
  );
}

export function Chip({ label, on, onPress, a11y }: { label: string; on?: boolean; onPress: () => void; a11y?: 'radio' | 'button' }) {
  return (
    <Pressable
      accessibilityRole={a11y ?? 'button'}
      accessibilityState={a11y === 'radio' ? { checked: !!on } : { selected: !!on }}
      onPress={onPress}
      style={({ pressed }) => [u.chip, on && u.chipOn, pressed && { opacity: 0.75 }]}
    >
      <Text style={[u.chipText, on && { color: '#fff' }]}>{label}</Text>
    </Pressable>
  );
}

export function Segmented<T extends string>({ value, options, onChange }: {
  value: T; options: { id: T; label: string }[]; onChange: (v: T) => void;
}) {
  return (
    <View style={u.segment}>
      {options.map((o) => (
        <Pressable
          key={o.id}
          accessibilityRole="button"
          accessibilityState={{ selected: value === o.id }}
          onPress={() => onChange(o.id)}
          style={[u.segBtn, value === o.id && u.segOn]}
        >
          <Text style={[u.segText, value === o.id && { color: C.text }]}>{o.label}</Text>
        </Pressable>
      ))}
    </View>
  );
}

export function Field({ label, value, onChange, suffix, prefix, text, style }: {
  label: string; value: string; onChange: (v: string) => void; suffix?: string; prefix?: string; text?: boolean; style?: ViewStyle;
}) {
  return (
    <View style={[{ flex: 1, gap: 6 }, style]}>
      <Text style={u.fieldLabel}>{label}</Text>
      <View style={u.inputWrap}>
        {prefix && <Text style={u.affix}>{prefix}</Text>}
        <TextInput
          style={u.input}
          value={value}
          onChangeText={onChange}
          keyboardType={text ? 'default' : 'decimal-pad'}
          autoCapitalize={text ? 'characters' : 'none'}
          accessibilityLabel={label}
          placeholderTextColor={C.faint}
          selectTextOnFocus
        />
        {suffix && <Text style={u.affix}>{suffix}</Text>}
      </View>
    </View>
  );
}

export function Stat({ label, value, sub, tone }: { label: string; value: string; sub?: string; tone?: 'up' | 'down' }) {
  return (
    <View style={u.stat}>
      <Text style={u.fieldLabel}>{label}</Text>
      <Text style={[u.statValue, tone && { color: tone === 'up' ? C.up : C.down }]} numberOfLines={1} adjustsFontSizeToFit>
        {value}
      </Text>
      {sub ? <Text style={u.small}>{sub}</Text> : null}
    </View>
  );
}

export function Pill({ label, tone }: { label: string; tone: 'up' | 'down' | 'accent' | 'warn' | 'dim' }) {
  const bg = { up: C.upSoft, down: C.downSoft, accent: C.accentSoft, warn: C.warnSoft, dim: C.raised }[tone];
  const fg = { up: C.up, down: C.down, accent: C.accent, warn: C.warn, dim: C.dim }[tone];
  return (
    <View style={[u.pill, { backgroundColor: bg }]}>
      <Text style={[u.pillText, { color: fg }]}>{label}</Text>
    </View>
  );
}

/**
 * Win-rate range on a 30–80% track, with a tick at break-even. The filled band is the plausible range, the dot is
 * the measured rate. Reads at a glance: band entirely right of the tick = above break-even.
 */
export function RangeBar({ rate, low, high, breakEven }: { rate: number | null; low: number | null; high: number | null; breakEven: number }) {
  const lo = 0.3, hi = 0.8;
  const x = (v: number) => `${Math.max(0, Math.min(1, (v - lo) / (hi - lo))) * 100}%` as const;
  const clear = low != null && low > breakEven;
  return (
    <View
      accessible
      accessibilityLabel={
        rate == null ? 'No measured win rate yet' :
          `Measured win rate ${pct(rate, 0)}, likely between ${pct(low, 0)} and ${pct(high, 0)}. Break-even ${pct(breakEven)}.`
      }
      style={{ gap: 4 }}
    >
      <View style={u.track}>
        {rate != null && low != null && high != null && (
          <View style={[u.band, { left: x(low), width: `${Math.max(1, ((Math.min(high, hi) - Math.max(low, lo)) / (hi - lo)) * 100)}%`, backgroundColor: clear ? C.accent : '#4a5468' }]} />
        )}
        <View style={[u.tick, { left: x(breakEven) }]} />
        {rate != null && <View style={[u.dot, { left: x(rate) }]} />}
      </View>
      <View style={{ height: 16 }}>
        <Text style={[u.tiny, { position: 'absolute', left: 0 }]}>30%</Text>
        <Text style={[u.tiny, { position: 'absolute', left: x(breakEven), transform: [{ translateX: -40 }], width: 80, textAlign: 'center', color: C.text }]}>
          need {pct(breakEven)}
        </Text>
        <Text style={[u.tiny, { position: 'absolute', right: 0 }]}>80%</Text>
      </View>
    </View>
  );
}

/** Running profit as thin columns around a zero line (last 120 trades). */
export function ProfitColumns({ values }: { values: number[] }) {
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
      style={{ height: H, flexDirection: 'row', gap: last.length > 60 ? 1 : 2 }}
    >
      <View style={{ position: 'absolute', left: 0, right: 0, top: zero, height: 1, backgroundColor: C.line }} />
      {last.map((v, i) => {
        const h = Math.max(2, (Math.abs(v) / span) * H);
        return (
          <View key={i} style={{ flex: 1, maxWidth: 14 }}>
            <View
              style={{
                position: 'absolute', left: 0, right: 0, height: h,
                borderTopLeftRadius: v >= 0 ? 3 : 0, borderTopRightRadius: v >= 0 ? 3 : 0,
                borderBottomLeftRadius: v < 0 ? 3 : 0, borderBottomRightRadius: v < 0 ? 3 : 0,
                top: v >= 0 ? zero - h : zero, backgroundColor: v >= 0 ? C.up : C.down,
              }}
            />
          </View>
        );
      })}
    </View>
  );
}

export const u = StyleSheet.create({
  card: { backgroundColor: C.card, borderColor: C.line, borderWidth: 1, borderRadius: 16, padding: 16, gap: 12 },
  label: { color: C.faint, fontSize: 12, fontWeight: '700', letterSpacing: 0.8, textTransform: 'uppercase' },
  h1: { color: C.text, fontSize: 22, fontWeight: '700' },
  h2: { color: C.text, fontSize: 16, fontWeight: '600' },
  p: { color: C.dim, fontSize: 14, lineHeight: 20 },
  small: { color: C.dim, fontSize: 12, lineHeight: 17 },
  tiny: { color: C.faint, fontSize: 11 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  btn: { backgroundColor: C.accent, borderRadius: 12, minHeight: 48, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 16 },
  btnText: { color: '#fff', fontSize: 15, fontWeight: '700' },
  chip: { borderColor: C.line, borderWidth: 1, borderRadius: 999, minHeight: 40, paddingHorizontal: 14, alignItems: 'center', justifyContent: 'center', backgroundColor: C.raised },
  chipOn: { backgroundColor: C.accent, borderColor: C.accent },
  chipText: { color: C.dim, fontSize: 13, fontWeight: '600' },
  segment: { flexDirection: 'row', backgroundColor: C.card, borderRadius: 12, padding: 4, gap: 4, borderWidth: 1, borderColor: C.line },
  segBtn: { flex: 1, minHeight: 40, alignItems: 'center', justifyContent: 'center', borderRadius: 9 },
  segOn: { backgroundColor: C.raised },
  segText: { color: C.dim, fontSize: 14, fontWeight: '600' },
  fieldLabel: { color: C.dim, fontSize: 12, fontWeight: '600' },
  inputWrap: { flexDirection: 'row', alignItems: 'center', backgroundColor: C.bg, borderColor: C.line, borderWidth: 1, borderRadius: 10, minHeight: 46, paddingHorizontal: 12 },
  input: { flex: 1, color: C.text, fontSize: 16, paddingVertical: 8 },
  affix: { color: C.faint, fontSize: 15 },
  stat: { flex: 1, backgroundColor: C.bg, borderRadius: 12, padding: 12, gap: 3 },
  statValue: { color: C.text, fontSize: 20, fontWeight: '700', fontVariant: ['tabular-nums'] },
  pill: { borderRadius: 999, paddingHorizontal: 10, paddingVertical: 4, alignSelf: 'flex-start' },
  pillText: { fontSize: 12, fontWeight: '700', letterSpacing: 0.3 },
  track: { height: 14, borderRadius: 7, backgroundColor: C.bg, borderWidth: 1, borderColor: C.line, justifyContent: 'center' },
  band: { position: 'absolute', top: 2, bottom: 2, borderRadius: 5 },
  tick: { position: 'absolute', top: -5, bottom: -5, width: 2, marginLeft: -1, backgroundColor: C.text },
  dot: { position: 'absolute', width: 12, height: 12, marginLeft: -6, borderRadius: 6, backgroundColor: '#fff', borderWidth: 2, borderColor: C.bg },
});

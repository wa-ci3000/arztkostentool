export function parseAmount(value: string): number | null {
  const clean = value.trim().replace(/\s*(?:€|EUR)$/i, '').replace(/[ \u00a0\u202f](?=\d{3}(?:[ ,.\u00a0\u202f]|$))/g, '.');
  // A comma alone is always decimal. Never silently turn extra decimals into euros.
  if (!/^(?:[0-9]+|[0-9]*[,.][0-9]{1,2}|[0-9]{1,3}(?:\.[0-9]{3})+(?:,[0-9]{1,2})?|[0-9]{1,3}(?:,[0-9]{3})+\.[0-9]{1,2})$/.test(clean)) return null;
  const fraction = clean.match(/[,.]([0-9]{1,2})$/);
  const whole = fraction ? clean.slice(0, fraction.index) : clean;
  const cents = Number(whole.replace(/[,.]/g, '')) * 100 + Number((fraction?.[1] ?? '').padEnd(2, '0'));
  return cents <= 1_000_000_000 ? cents : null;
}
export function splitCents(cents: number, beihilfePercent: number) {
  if (!Number.isInteger(cents) || cents < 0 || !Number.isFinite(beihilfePercent) || beihilfePercent < 0 || beihilfePercent > 100) throw new Error('Ungültige Beträge');
  const beihilfe = Math.round(cents * beihilfePercent / 100);
  return { beihilfe, pkv: cents - beihilfe };
}
export const euro = (cents: number) => (cents / 100).toLocaleString('de-DE', { style: 'currency', currency: 'EUR' });
export function detectAmount(text: string): number | null {
  const lines = text.split(/\r?\n/);
  const candidates: { cents: number; score: number }[] = [];
  lines.forEach((line, i) => {
    const regex = /(?:^|[^\d])((?:\d{1,3}(?:[. ]\d{3})+|\d+),\d{2})(?!\d)/g;
    for (const match of line.matchAll(regex)) {
      const cents = parseAmount(match[1]);
      if (cents === null) continue;
      const context = lines.slice(Math.max(0, i - 1), Math.min(lines.length, i + 2)).join(' ').toLowerCase();
      let score = cents / 1_000_000_001;
      if (/gesamtbetrag|rechnungsbetrag|zu zahlen|zahlbetrag|endbetrag/i.test(line)) score += 20;
      if (/gesamtbetrag|rechnungsbetrag|zu zahlen|zahlbetrag|endbetrag|summe|gesamt/.test(context)) score += 10;
      if (/iban|bic|ust|mwst|steuer|telefon|konto/.test(context)) score -= 5;
      candidates.push({ cents, score });
    }
  });
  candidates.sort((a, b) => b.score - a.score);
  return candidates[0]?.cents ?? null;
}

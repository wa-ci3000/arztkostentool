export function parseAmount(value: string): number | null {
  const cleaned = value.replace(/[^\d,.-]/g, '').trim();
  if (!cleaned) return null;
  const comma = cleaned.lastIndexOf(',');
  const dot = cleaned.lastIndexOf('.');
  let normalized = cleaned;
  if (comma >= 0 && dot >= 0) {
    const decimal = comma > dot ? ',' : '.';
    const grouping = decimal === ',' ? /\\./g : /,/g;
    normalized = cleaned.replace(grouping, '').replace(decimal, '.');
  } else if (comma >= 0) {
    const decimals = cleaned.length - comma - 1;
    normalized = decimals >= 1 && decimals <= 2 ? cleaned.replace(',', '.') : cleaned.replace(/,/g, '');
  } else if (dot >= 0) {
    const decimals = cleaned.length - dot - 1;
    normalized = decimals >= 1 && decimals <= 2 ? cleaned : cleaned.replace(/\\./g, '');
  }
  const n = Number(normalized);
  return Number.isFinite(n) && n >= 0 ? Math.round(n * 100) : null;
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
      let score = cents / 100000000;
      if (/gesamtbetrag|rechnungsbetrag|zu zahlen|zahlbetrag|endbetrag|summe|gesamt/.test(context)) score += 10;
      if (/iban|bic|ust|mwst|steuer|telefon|konto/.test(context)) score -= 5;
      candidates.push({ cents, score });
    }
  });
  candidates.sort((a, b) => b.score - a.score);
  return candidates[0]?.cents ?? null;
}

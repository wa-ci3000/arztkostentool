const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const ts = require('typescript');
const vm = require('node:vm');
const src = fs.readFileSync('src/money.ts','utf8');
const js = ts.transpileModule(src,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText;
const sandboxExports = {}; vm.runInNewContext(js,{exports:sandboxExports,Intl,Number,Math,RegExp});
test('50:50 mit Rundung',()=>assert.deepEqual(JSON.parse(JSON.stringify(sandboxExports.splitCents(10001,50))),{beihilfe:5001,pkv:5000}));
test('Betrag in deutscher Schreibweise',()=>assert.equal(sandboxExports.parseAmount('1.234,56 €'),123456));
test('Betrag mit Dezimalpunkt',()=>assert.equal(sandboxExports.parseAmount('1234.56'),123456));
test('Betrag mit deutschem Dezimalkomma ohne Tausenderpunkt',()=>assert.equal(sandboxExports.parseAmount('1234,56'),123456));
test('OCR bevorzugt Rechnungsbetrag',()=>assert.equal(sandboxExports.detectAmount('Leistung 25,00\nGesamtbetrag 150,00 EUR'),15000));

test('Tausenderpunkt ohne Dezimalstellen',()=>assert.equal(sandboxExports.parseAmount('1.234'),123400));

test('Ungültige Eingaben bleiben ungültig', () => {
  for (const input of ['12,3456', '12,345', '12,,34', '1.23,45', '1,', '1e3', '-1', '12abc34', '10000000,01', '9'.repeat(400)]) {
    assert.equal(sandboxExports.parseAmount(input), null, input);
  }
});
test('Centgenaue Eingabe mit verschiedenen Trennzeichen', () => {
  for (const [input, cents] of [['0,01', 1], [',5', 50], ['12,3', 1230], ['1 234,56', 123456], ['1,234.56', 123456], ['10.000.000,00', 1000000000]]) {
    assert.equal(sandboxExports.parseAmount(input), cents, input);
  }
});
test('OCR erkennt Endbetrag nach Abzug', () => {
  assert.equal(sandboxExports.detectAmount('Honorar 250,00\nZu zahlen 125,00'), 12500);
});
test('Aufteilung verliert keine Cent', () => {
  for (const share of [0, 33.3, 50, 70, 100]) {
    const { beihilfe, pkv } = sandboxExports.splitCents(12345, share);
    assert.equal(beihilfe + pkv, 12345);
  }
});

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

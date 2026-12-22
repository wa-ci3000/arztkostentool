import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Image, KeyboardAvoidingView, Platform, SafeAreaView, ScrollView, StyleSheet, Text, TextInput, TouchableOpacity, View } from 'react-native';
import * as ImagePicker from 'expo-image-picker';
import * as FileSystem from 'expo-file-system/legacy';
import { extractTextFromImage } from 'expo-text-extractor';
import { addInvoice, deleteInvoice, Invoice, listInvoices, setPaid } from './src/storage';
import { detectAmount, euro, parseAmount, splitCents } from './src/money';

const today = () => {
  const d = new Date();
  const local = new Date(d.getTime() - d.getTimezoneOffset() * 60000);
  return local.toISOString().slice(0, 10);
};
const formatDate = (date: string) => {
  const [y,m,d] = date.split('-');
  return `${d}.${m}.${y}`;
};
const validDate = (value: string) => {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const d = new Date(value + 'T12:00:00Z');
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === value;
};
function Action({ label, onPress, secondary = false }: { label: string; onPress: () => void; secondary?: boolean }) {
  return <TouchableOpacity accessibilityRole="button" style={[styles.button, secondary && styles.secondary]} onPress={onPress}><Text style={[styles.buttonText, secondary && styles.secondaryText]}>{label}</Text></TouchableOpacity>;
}
export default function App() {
  const [invoices, setInvoices] = useState<Invoice[]>([]);
  const [editing, setEditing] = useState(false);
  const [title, setTitle] = useState('');
  const [amount, setAmount] = useState('');
  const [percent, setPercent] = useState('50');
  const [date, setDate] = useState(today());
  const [imageUri, setImageUri] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const refresh = useCallback(async () => {
    try { setInvoices(await listInvoices()); }
    catch { Alert.alert('Fehler', 'Die Rechnungen konnten nicht geladen werden.'); }
  }, []);
  useEffect(() => { void refresh(); }, [refresh]);
  const reset = () => { setTitle(''); setAmount(''); setPercent('50'); setDate(today()); setImageUri(null); setEditing(false); };
  const scan = async (camera: boolean) => {
    try {
      const permission = camera ? await ImagePicker.requestCameraPermissionsAsync() : await ImagePicker.requestMediaLibraryPermissionsAsync();
      if (!permission.granted) { Alert.alert('Berechtigung erforderlich', 'Bitte erlaube den Zugriff in den Geräteeinstellungen.'); return; }
      const result = camera
        ? await ImagePicker.launchCameraAsync({ mediaTypes: ['images'], quality: 0.85 })
        : await ImagePicker.launchImageLibraryAsync({ mediaTypes: ['images'], quality: 0.85 });
      if (result.canceled || !result.assets[0]) return;
      const uri = result.assets[0].uri;
      setImageUri(uri);
      setBusy(true);
      try {
        const extracted = await extractTextFromImage(uri);
        const text = Array.isArray(extracted) ? extracted.join('\n') : String(extracted ?? '');
        const cents = detectAmount(text);
        if (cents !== null) setAmount(current => current || (cents / 100).toFixed(2).replace('.', ','));
        else Alert.alert('Kein Betrag erkannt', 'Bitte gib den Rechnungsbetrag manuell ein.');
      } catch {
        Alert.alert('Texterkennung nicht verfügbar', 'Bitte gib den Rechnungsbetrag manuell ein.');
      } finally { setBusy(false); }
    } catch { Alert.alert('Fehler', 'Das Foto konnte nicht geöffnet werden.'); }
  };
  const save = async () => {
    const cents = parseAmount(amount);
    const share = Number(percent.replace(',', '.'));
    if (cents === null || cents <= 0) return Alert.alert('Ungültiger Betrag', 'Bitte einen positiven Rechnungsbetrag eingeben.');
    if (!Number.isFinite(share) || share < 0 || share > 100 || !percent.trim()) return Alert.alert('Ungültiger Anteil', 'Bitte 0 bis 100 Prozent eingeben.');
    if (!validDate(date)) return Alert.alert('Ungültiges Datum', 'Bitte YYYY-MM-DD verwenden.');
    setBusy(true);
    let savedPhoto: string | null = null;
    try {
      if (imageUri) {
        const folder = FileSystem.documentDirectory + 'rechnungen/';
        await FileSystem.makeDirectoryAsync(folder, { intermediates: true });
        const extension = imageUri.toLowerCase().split('?')[0].endsWith('.png') ? '.png' : '.jpg';
        savedPhoto = folder + Date.now() + '-' + Math.random().toString(36).slice(2) + extension;
        await FileSystem.copyAsync({ from: imageUri, to: savedPhoto });
      }
      await addInvoice({ title: title.trim() || 'Arztrechnung', cents, beihilfePercent: share, submittedAt: date, imageUri: savedPhoto });
      reset();
      await refresh();
    } catch {
      if (savedPhoto) await FileSystem.deleteAsync(savedPhoto, { idempotent: true }).catch(() => {});
      Alert.alert('Fehler', 'Die Rechnung konnte nicht gespeichert werden.');
    } finally { setBusy(false); }
  };
  const toggle = async (invoice: Invoice, payer: 'pkv' | 'beihilfe') => {
    try { await setPaid(invoice.id, payer, !(payer === 'pkv' ? invoice.pkvPaid : invoice.beihilfePaid)); await refresh(); }
    catch { Alert.alert('Fehler', 'Status konnte nicht geändert werden.'); }
  };
  const remove = (invoice: Invoice) => Alert.alert('Rechnung löschen?', 'Der Eintrag wird dauerhaft gelöscht.', [
    { text: 'Abbrechen', style: 'cancel' },
    { text: 'Löschen', style: 'destructive', onPress: async () => {
      try {
        await deleteInvoice(invoice.id);
        if (invoice.imageUri) await FileSystem.deleteAsync(invoice.imageUri, { idempotent: true }).catch(() => {});
        await refresh();
      } catch { Alert.alert('Fehler', 'Rechnung konnte nicht gelöscht werden.'); }
    }}
  ]);
  const totals = invoices.reduce((acc, inv) => {
    const split = splitCents(inv.cents, inv.beihilfePercent);
    acc.total += inv.cents;
    acc.beihilfePaid += inv.beihilfePaid ? split.beihilfe : 0;
    acc.pkvPaid += inv.pkvPaid ? split.pkv : 0;
    acc.beihilfeOpen += inv.beihilfePaid ? 0 : split.beihilfe;
    acc.pkvOpen += inv.pkvPaid ? 0 : split.pkv;
    return acc;
  }, { total: 0, beihilfePaid: 0, pkvPaid: 0, beihilfeOpen: 0, pkvOpen: 0 });
  const previewCents = parseAmount(amount);
  const previewShare = Number(percent.replace(',', '.'));
  const preview = previewCents !== null && percent.trim() && Number.isFinite(previewShare) && previewShare >= 0 && previewShare <= 100
    ? splitCents(previewCents, previewShare) : null;
  return <SafeAreaView style={styles.root}><KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === 'ios' ? 'padding' : undefined}><ScrollView contentContainerStyle={styles.container} keyboardShouldPersistTaps="handled">
    <Text style={styles.heading}>Arztkosten</Text>
    <Text style={styles.subtitle}>PKV & Beihilfe im Blick</Text>
    {!editing ? <>
      <View style={styles.summary}>
        <Text style={styles.summaryTitle}>Erstattungsübersicht</Text>
        <Text style={styles.muted}>Rechnungsvolumen: {euro(totals.total)}</Text>
        <View style={styles.line}><Text>Bereits erstattet</Text><Text style={styles.positive}>{euro(totals.beihilfePaid + totals.pkvPaid)}</Text></View>
        <View style={styles.line}><Text>Insgesamt offen</Text><Text style={styles.negative}>{euro(totals.beihilfeOpen + totals.pkvOpen)}</Text></View>
        <View style={styles.divider}/>
        <View style={styles.line}><Text>Beihilfe offen</Text><Text style={styles.bold}>{euro(totals.beihilfeOpen)}</Text></View>
        <View style={styles.line}><Text>Beihilfe erstattet</Text><Text>{euro(totals.beihilfePaid)}</Text></View>
        <View style={styles.line}><Text>PKV offen</Text><Text style={styles.bold}>{euro(totals.pkvOpen)}</Text></View>
        <View style={styles.line}><Text>PKV erstattet</Text><Text>{euro(totals.pkvPaid)}</Text></View>
      </View>
      <Action label="+ Rechnung erfassen" onPress={() => setEditing(true)} />
      <Text style={styles.section}>Rechnungen ({invoices.length})</Text>
      {invoices.length === 0 && <Text style={styles.muted}>Noch keine Rechnungen erfasst.</Text>}
      {invoices.map(inv => {
        const split = splitCents(inv.cents, inv.beihilfePercent);
        return <View style={styles.card} key={inv.id}>
          <View style={styles.line}><Text style={styles.cardTitle}>{inv.title}</Text><Text style={styles.cardTitle}>{euro(inv.cents)}</Text></View>
          <Text style={styles.muted}>Eingereicht am {formatDate(inv.submittedAt)} · Beihilfe {inv.beihilfePercent} %</Text>
          <TouchableOpacity style={styles.statusRow} onPress={() => void toggle(inv, 'beihilfe')}>
            <Text>Beihilfe · {euro(split.beihilfe)}</Text><Text style={inv.beihilfePaid ? styles.positive : styles.negative}>{inv.beihilfePaid ? '✓ Erstattet' : '○ Offen'}</Text>
          </TouchableOpacity>
          <TouchableOpacity style={styles.statusRow} onPress={() => void toggle(inv, 'pkv')}>
            <Text>PKV · {euro(split.pkv)}</Text><Text style={inv.pkvPaid ? styles.positive : styles.negative}>{inv.pkvPaid ? '✓ Erstattet' : '○ Offen'}</Text>
          </TouchableOpacity>
          {inv.imageUri && <Image source={{ uri: inv.imageUri }} style={styles.thumbnail} resizeMode="contain" />}
          <TouchableOpacity onPress={() => remove(inv)}><Text style={styles.delete}>Rechnung löschen</Text></TouchableOpacity>
        </View>;
      })}
    </> : <>
      <Text style={styles.section}>Neue Rechnung</Text>
      <View style={styles.row}><View style={{ flex: 1 }}><Action label="Foto aufnehmen" onPress={() => !busy && void scan(true)} secondary /></View><View style={{ flex: 1 }}><Action label="Bild wählen" onPress={() => !busy && void scan(false)} secondary /></View></View>
      {imageUri && <Image source={{ uri: imageUri }} style={styles.photo} resizeMode="contain" />}
      {busy && <Text style={styles.muted}>Bitte warten …</Text>}
      <Text style={styles.label}>Bezeichnung (optional)</Text>
      <TextInput style={styles.input} value={title} onChangeText={setTitle} placeholder="z. B. Zahnarzt" />
      <Text style={styles.label}>Rechnungsbetrag in €</Text>
      <TextInput style={styles.input} value={amount} onChangeText={setAmount} placeholder="z. B. 125,80" keyboardType="default" />
      <Text style={styles.hint}>Automatisch erkannte Beträge bitte prüfen.</Text>
      <Text style={styles.label}>Beihilfeanteil in % (PKV erhält den Rest)</Text>
      <TextInput style={styles.input} value={percent} onChangeText={setPercent} keyboardType="default" />
      {preview && <View style={styles.preview}><Text>Beihilfe: {euro(preview.beihilfe)}</Text><Text>PKV: {euro(preview.pkv)}</Text></View>}
      <Text style={styles.label}>Einreichdatum (JJJJ-MM-TT)</Text>
      <TextInput style={styles.input} value={date} onChangeText={setDate} placeholder="2026-11-21" autoCapitalize="none" />
      <Text style={styles.hint}>Das Datum dokumentiert die Einreichung; die App versendet keine Rechnung.</Text>
      <Action label={busy ? 'Bitte warten …' : 'Rechnung speichern'} onPress={() => { if (!busy) void save(); }} />
      <Action label="Abbrechen" secondary onPress={() => { if (!busy) reset(); }} />
    </>}
  </ScrollView></KeyboardAvoidingView></SafeAreaView>;
}
const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#f5f7fb' }, container: { padding: 20, paddingBottom: 48 },
  heading: { fontSize: 31, fontWeight: '800', color: '#132744', marginTop: 14 },
  subtitle: { fontSize: 15, color: '#64748b', marginBottom: 22 },
  summary: { backgroundColor: '#e9f0ff', borderRadius: 18, padding: 18, marginBottom: 16 },
  summaryTitle: { fontSize: 19, fontWeight: '700', color: '#132744', marginBottom: 10 },
  line: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: 8, marginVertical: 5 },
  divider: { height: 1, backgroundColor: '#cbd5e1', marginVertical: 10 },
  muted: { color: '#64748b', fontSize: 13 }, bold: { fontWeight: '700', color: '#142a49' },
  positive: { color: '#147d52', fontWeight: '700' }, negative: { color: '#ad4b21', fontWeight: '700' },
  button: { backgroundColor: '#2356bd', borderRadius: 12, padding: 14, alignItems: 'center', marginVertical: 6 },
  buttonText: { color: 'white', fontWeight: '700', fontSize: 15 },
  secondary: { backgroundColor: '#e4eaf5' }, secondaryText: { color: '#214a91' },
  section: { fontSize: 21, fontWeight: '700', color: '#132744', marginTop: 22, marginBottom: 12 },
  card: { backgroundColor: 'white', borderRadius: 16, padding: 16, marginBottom: 12 },
  cardTitle: { fontSize: 16, fontWeight: '700', color: '#142a49', flexShrink: 1 },
  statusRow: { flexDirection: 'row', justifyContent: 'space-between', gap: 8, paddingVertical: 12, borderBottomWidth: 1, borderBottomColor: '#edf1f7' },
  delete: { color: '#ad4b21', marginTop: 13, fontSize: 13 },
  thumbnail: { height: 140, width: '100%', marginTop: 12, backgroundColor: '#f6f7fa' },
  row: { flexDirection: 'row', gap: 10 },
  photo: { width: '100%', height: 220, marginVertical: 12 },
  label: { fontWeight: '700', color: '#253b57', marginTop: 17, marginBottom: 7 },
  input: { backgroundColor: 'white', borderColor: '#cbd5e1', borderWidth: 1, borderRadius: 10, padding: 13, fontSize: 16 },
  hint: { fontSize: 12, color: '#64748b', marginTop: 6 },
  preview: { backgroundColor: '#e9f0ff', padding: 14, borderRadius: 12, marginTop: 12, gap: 5 }
});

import * as SQLite from 'expo-sqlite';
export type Invoice = {
  id: number; title: string; cents: number; beihilfePercent: number; submittedAt: string;
  imageUri: string | null; beihilfePaid: number; pkvPaid: number;
};
let dbPromise: Promise<SQLite.SQLiteDatabase> | undefined;
async function database() {
  if (!dbPromise) dbPromise = SQLite.openDatabaseAsync('arztkosten.db').then(async db => {
    await db.execAsync(`CREATE TABLE IF NOT EXISTS invoices (
      id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, cents INTEGER NOT NULL,
      beihilfePercent REAL NOT NULL, submittedAt TEXT NOT NULL, imageUri TEXT,
      beihilfePaid INTEGER NOT NULL DEFAULT 0, pkvPaid INTEGER NOT NULL DEFAULT 0
    );`);
    return db;
  });
  return dbPromise;
}
export async function listInvoices(): Promise<Invoice[]> {
  return (await database()).getAllAsync<Invoice>('SELECT * FROM invoices ORDER BY submittedAt DESC, id DESC');
}
export async function addInvoice(item: Omit<Invoice, 'id' | 'beihilfePaid' | 'pkvPaid'>) {
  const db = await database();
  await db.runAsync('INSERT INTO invoices (title,cents,beihilfePercent,submittedAt,imageUri) VALUES (?,?,?,?,?)',
    item.title, item.cents, item.beihilfePercent, item.submittedAt, item.imageUri);
}
export async function setPaid(id: number, payer: 'pkv' | 'beihilfe', paid: boolean) {
  const db = await database();
  await db.runAsync(`UPDATE invoices SET ${payer === 'pkv' ? 'pkvPaid' : 'beihilfePaid'} = ? WHERE id = ?`, paid ? 1 : 0, id);
}
export async function deleteInvoice(id: number) {
  const db = await database();
  await db.runAsync('DELETE FROM invoices WHERE id = ?', id);
}

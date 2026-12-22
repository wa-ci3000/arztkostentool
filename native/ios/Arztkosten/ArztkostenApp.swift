import SwiftUI
import Vision
import PhotosUI
import UIKit
import UserNotifications
import LocalAuthentication

private enum BrandStyle {
    static let navy = Color(uiColor: .label)
    static let hero = Color(red: 17/255, green: 31/255, blue: 55/255)
    static let teal = Color(red: 16/255, green: 164/255, blue: 160/255)
    static let subtle = Color(uiColor: .secondaryLabel)
    static let paper = Color(uiColor: .systemGroupedBackground)
    static let surface = Color(uiColor: .secondarySystemGroupedBackground)
    static let border = Color(uiColor: .separator)
    static let orange = Color.orange
}

private struct WABox<Content: View>: View {
    let content: Content
    init(@ViewBuilder content: () -> Content) { self.content = content() }
    var body: some View {
        content
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(BrandStyle.surface, in: RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).stroke(BrandStyle.border, lineWidth: 1))
    }
}

struct Invoice: Codable, Identifiable {
    var id = UUID()
    var title: String
    var cents: Int
    var beihilfePercent: Double
    var submittedAt: Date
    var photoName: String?
    var beihilfeReceived: Int = 0
    var pkvReceived: Int = 0
    var beihilfeClaim: Int { Int((Double(cents) * beihilfePercent / 100).rounded()) }
    var pkvClaim: Int { cents - beihilfeClaim }
    var beihilfeOpen: Int { max(0, beihilfeClaim - beihilfeReceived) }
    var pkvOpen: Int { max(0, pkvClaim - pkvReceived) }
}

// Lokale iOS-Erinnerungen ohne Push-Server oder externe API.
// iOS begrenzt die Zahl ausstehender Benachrichtigungen; die nächsten 60
// Termine werden beim Öffnen und bei Datenänderungen abgeglichen.
@MainActor private final class ReminderCenter {
    static let shared = ReminderCenter()
    private let center = UNUserNotificationCenter.current()
    private let prefix = "arztkosten-erstattung-"

    private func id(_ invoice: Invoice, _ payer: String) -> String {
        "\(prefix)\(invoice.id.uuidString)-\(payer)"
    }
    private func dueDate(_ invoice: Invoice) -> Date {
        let calendar = Calendar.current
        let initial = calendar.startOfDay(for: invoice.submittedAt)
        let nextMonth = calendar.date(byAdding: .month, value: 1, to: initial) ?? initial
        return calendar.date(bySettingHour: 10, minute: 0, second: 0, of: nextMonth) ?? nextMonth
    }
    private var queued: [Invoice]?
    private var syncing = false

    // Coalesce updates while awaiting the notification center.
    func sync(invoices: [Invoice]) async {
        queued = invoices
        guard !syncing else { return }
        syncing = true
        defer { syncing = false }
        while let snapshot = queued {
            queued = nil
            await reconcile(snapshot)
        }
    }

    private func reconcile(_ invoices: [Invoice]) async {
        let settings = await center.notificationSettings()
        var permitted = settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
        if settings.authorizationStatus == .notDetermined {
            permitted = (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        }

        // Alles zur App Gehörige prüfen, nicht Benachrichtigungen anderer Apps löschen.
        let pending = await center.pendingNotificationRequests()
        let delivered = await center.deliveredNotifications()
        let existingIds = Set(invoices.flatMap { invoice in
            ["beihilfe", "pkv"].compactMap { payer in
                let stillOpen = payer == "beihilfe" ? invoice.beihilfeOpen > 0 : invoice.pkvOpen > 0
                return stillOpen ? id(invoice, payer) : nil
            }
        })
        let obsolete = (pending.map(\.identifier) + delivered.map { $0.request.identifier })
            .filter { $0.hasPrefix(prefix) && !existingIds.contains($0) }
        center.removePendingNotificationRequests(withIdentifiers: obsolete)
        center.removeDeliveredNotifications(withIdentifiers: obsolete)

        // Bei abgeschlossener Erstattung eine vorherige Registrierung zurücksetzen.
        for invoice in invoices {
            for payer in ["beihilfe", "pkv"] {
                let open = payer == "beihilfe" ? invoice.beihilfeOpen : invoice.pkvOpen
                if open == 0 { UserDefaults.standard.removeObject(forKey: id(invoice, payer)) }
            }
        }
        guard permitted else { return }

        // Bereits ausgelieferte Termine nicht erneut eintragen, sonst gäbe es Duplikate.
        let candidates = invoices.flatMap { invoice -> [(id: String, due: Date, payer: String)] in
            ["beihilfe", "pkv"].compactMap { payer in
                let open = payer == "beihilfe" ? invoice.beihilfeOpen : invoice.pkvOpen
                guard open > 0 else { return nil }
                return (id: id(invoice, payer), due: dueDate(invoice), payer: payer)
            }
        }.sorted { $0.due < $1.due }

        let existingPending = Set(pending.map(\.identifier))
        var remaining = max(0, 60 - existingPending.subtracting(obsolete).count)
        for candidate in candidates {
            guard remaining > 0 else { break }
            if existingPending.contains(candidate.id) || UserDefaults.standard.bool(forKey: candidate.id) { continue }
            let content = UNMutableNotificationContent()
            content.title = "Arztkosten – Erstattung offen"
            content.body = candidate.payer == "beihilfe"
                ? "Hast du das Geld von der Beihilfe für diesen Beleg bereits erhalten?"
                : "Hast du das Geld von der Krankenkasse für diesen Beleg bereits erhalten?"
            content.sound = .default
            let trigger: UNNotificationTrigger
            if candidate.due <= Date() {
                trigger = UNTimeIntervalNotificationTrigger(timeInterval: 5, repeats: false)
            } else {
                let components = Calendar.current.dateComponents(
                    [.year, .month, .day, .hour, .minute], from: candidate.due)
                trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: false)
            }
            do {
                try await center.add(UNNotificationRequest(
                    identifier: candidate.id, content: content, trigger: trigger))
                remaining -= 1
                UserDefaults.standard.set(true, forKey: candidate.id)
            } catch {
                // Bei fehlender Erlaubnis/Fehler später erneut versuchen.
            }
        }
    }
}

@MainActor final class InvoiceStore: ObservableObject {
    @Published var invoices: [Invoice] = []
    private var file: URL { URL.documentsDirectory.appending(path: "invoices.json") }
    @Published var storageError: String?
    private(set) var loadFailed = false
    init() {
        do {
            invoices = try JSONDecoder().decode([Invoice].self, from: Data(contentsOf: file))
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
            // First launch
        } catch {
            loadFailed = true
            storageError = "Rechnungen konnten nicht geladen werden. Speichern ist zum Schutz der Datei gesperrt. Bitte App erneut öffnen."
        }
    }
    private func persist(_ next: [Invoice]) -> Bool {
        guard !loadFailed else { return false }
        do {
            try JSONEncoder().encode(next).write(to: file, options: .atomic)
            invoices = next
            refreshReminders()
            return true
        } catch {
            storageError = "Änderung konnte nicht gespeichert werden. Bitte Speicherplatz prüfen."
            return false
        }
    }
    func refreshReminders() {
        guard !loadFailed else { return }
        let snapshot = invoices
        Task { await ReminderCenter.shared.sync(invoices: snapshot) }
    }
    func add(_ invoice: Invoice) -> Bool { persist([invoice] + invoices) }
    func update(_ invoice: Invoice) -> Bool {
        guard let i = invoices.firstIndex(where: { $0.id == invoice.id }) else { return false }
        if invoices[i].beihilfeReceived == invoice.beihilfeReceived && invoices[i].pkvReceived == invoice.pkvReceived { return true }
        var next = invoices
        next[i] = invoice
        return persist(next)
    }
    @discardableResult func delete(_ invoice: Invoice) -> Bool {
        guard persist(invoices.filter { $0.id != invoice.id }) else { return false }
        if let photo = invoice.photoName { try? FileManager.default.removeItem(at: URL.documentsDirectory.appending(path: photo)) }
        return true
    }
}

private let germanDateFormatter: DateFormatter = {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "de_DE")
    formatter.calendar = Calendar(identifier: .gregorian)
    formatter.dateFormat = "dd.MM.yyyy"
    return formatter
}()
func germanDate(_ date: Date) -> String { germanDateFormatter.string(from: date) }
func money(_ cents: Int) -> String { (Double(cents) / 100).formatted(.currency(code: "EUR").locale(Locale(identifier: "de_DE"))) }
func parseCents(_ value: String) -> Int? {
    let clean = value.trimmingCharacters(in: .whitespacesAndNewlines)
        .replacingOccurrences(of: #"\s*(?:€|EUR)$"#, with: "", options: [.regularExpression, .caseInsensitive])
        .replacingOccurrences(of: #"[ \u00a0\u202f](?=\d{3}(?:[ ,.\u00a0\u202f]|$))"#, with: ".", options: .regularExpression)
    guard clean.range(of: #"^(?:[0-9]+|[0-9]*[,.][0-9]{1,2}|[0-9]{1,3}(?:\.[0-9]{3})+(?:,[0-9]{1,2})?|[0-9]{1,3}(?:,[0-9]{3})+\.[0-9]{1,2})$"#, options: .regularExpression) != nil else { return nil }
    let fraction = clean.range(of: #"[,.][0-9]{1,2}$"#, options: .regularExpression)
    let whole = String(clean[..<(fraction?.lowerBound ?? clean.endIndex)].filter { $0.isNumber })
    let digits = fraction.map { String(clean[$0].dropFirst()) } ?? ""
    guard let euros = Int(whole.isEmpty ? "0" : whole), euros <= 10_000_000,
          let minor = Int((digits + "00").prefix(2)) else { return nil }
    let cents = euros * 100 + minor
    return cents <= 1_000_000_000 ? cents : nil
}
func detectedCents(_ text: String) -> Int? {
    let lines = text.components(separatedBy: .newlines)
    let regex = try! NSRegularExpression(pattern: #"\b\d{1,3}(?:\.\d{3})*,\d{2}\b|\b\d+,\d{2}\b"#)
    var candidates: [(Int, Double)] = []
    for (index, line) in lines.enumerated() {
        let range = NSRange(line.startIndex..., in: line)
        let context = lines[max(0,index-1)...min(lines.count-1,index+1)].joined(separator: " ").lowercased()
        for match in regex.matches(in: line, range: range) {
            if let r = Range(match.range, in: line), let cents = parseCents(String(line[r])) {
                let direct = ["gesamtbetrag", "rechnungsbetrag", "zu zahlen", "zahlbetrag", "endbetrag"].contains(where: line.lowercased().contains)
                let bonus = direct ? 3e9 : ["gesamtbetrag", "rechnungsbetrag", "zu zahlen", "zahlbetrag", "endbetrag", "summe", "gesamt"].contains(where: context.contains) ? 1.1e9 : 0.0
                candidates.append((cents, bonus + Double(cents)))
            }
        }
    }
    return candidates.max(by: { $0.1 < $1.1 })?.0
}

struct CameraPicker: UIViewControllerRepresentable {
    var onImage: (UIImage) -> Void
    @Environment(\.dismiss) private var dismiss
    func makeUIViewController(context: Context) -> UIImagePickerController { let picker = UIImagePickerController(); picker.sourceType = .camera; picker.delegate = context.coordinator; return picker }
    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }
    final class Coordinator: NSObject, UINavigationControllerDelegate, UIImagePickerControllerDelegate {
        let parent: CameraPicker
        init(parent: CameraPicker) { self.parent = parent }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) { if let image = info[.originalImage] as? UIImage { parent.onImage(image) }; parent.dismiss() }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { parent.dismiss() }
    }
}

struct NewInvoiceView: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var store: InvoiceStore
    @State private var title = ""
    @State private var amount = ""
    @State private var percent = "50"
    @State private var date = Date()
    @State private var photo: UIImage?
    @State private var selectedPhoto: PhotosPickerItem?
    @State private var showCamera = false
    @State private var warning: String?
    private var cents: Int? { parseCents(amount) }
    private var share: Double? { Double(percent.replacingOccurrences(of: ",", with: ".")) }
    var body: some View {
        NavigationStack {
            Form {
                Section("01  ·  Rechnungsfoto") {
                    HStack {
                        Button("Kamera") { showCamera = true }.disabled(!UIImagePickerController.isSourceTypeAvailable(.camera))
                        Spacer()
                        PhotosPicker("Fotomediathek", selection: $selectedPhoto, matching: .images)
                    }
                    if let photo { Image(uiImage: photo).resizable().scaledToFit().frame(maxHeight: 180) }
                    Label("Lokale Texterkennung ohne Cloud-KI · Betrag bitte prüfen", systemImage: "lock.shield").font(.caption).foregroundStyle(BrandStyle.subtle)
                }
                Section("02  ·  Rechnungsdaten") {
                    TextField("Bezeichnung", text: $title).foregroundStyle(.primary)
                    TextField("Rechnungsbetrag (€)", text: $amount).foregroundStyle(.primary).keyboardType(.numbersAndPunctuation)
                    TextField("Beihilfeanteil (%)", text: $percent).foregroundStyle(.primary).keyboardType(.numbersAndPunctuation)
                    DatePicker("Einreichdatum", selection: $date, displayedComponents: .date)
                        .environment(\.locale, Locale(identifier: "de_DE"))
                    Text("Gewählt: \(germanDate(date))")
                        .font(.caption)
                        .foregroundStyle(BrandStyle.subtle)
                    if let cents, let share, (0...100).contains(share) {
                        let bh = Int((Double(cents) * share / 100).rounded())
                        Text("Beihilfe: \(money(bh)) · PKV: \(money(cents - bh))")
                    }
                }
                if let warning { Text(warning).foregroundStyle(.red) }
            }
            .navigationTitle("Neue Rechnung")
            .scrollContentBackground(.hidden)
            .background(BrandStyle.paper)
            .tint(BrandStyle.teal)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Speichern") { save() } }
            }
            .sheet(isPresented: $showCamera) { CameraPicker { image in selectedPhoto = nil; photo = image; recognize(image) } }
            .onChange(of: selectedPhoto) { _, selection in
                Task {
                    guard let selection, let data = try? await selection.loadTransferable(type: Data.self),
                          selectedPhoto == selection, let image = UIImage(data: data) else { return }
                    photo = image
                    recognize(image)
                }
            }
        }
    }
    private func recognize(_ image: UIImage) {
        guard let cgImage = image.cgImage else { return }
        Task.detached {
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.recognitionLanguages = ["de-DE", "en-US"]
            try? VNImageRequestHandler(cgImage: cgImage).perform([request])
            let text = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
            let found = detectedCents(text)
            await MainActor.run {
                guard photo === image, amount.isEmpty else { return }
                if let found { amount = String(format: "%.2f", Double(found)/100).replacingOccurrences(of: ".", with: ",") } else { warning = "Kein Betrag erkannt. Bitte manuell eingeben." } }
        }
    }
    private func save() {
        guard let cents, cents > 0, let share, share.isFinite, (0...100).contains(share) else { warning = "Bitte gültigen Betrag und Prozentwert eingeben."; return }
        var photoName: String?
        if let data = photo?.jpegData(compressionQuality: 0.85) {
            let name = UUID().uuidString + ".jpg"
            do { try data.write(to: URL.documentsDirectory.appending(path: name), options: .atomic); photoName = name }
            catch { warning = "Foto konnte nicht gespeichert werden."; return }
        }
        guard store.add(Invoice(title: title.isEmpty ? "Arztrechnung" : title, cents: cents, beihilfePercent: share, submittedAt: date, photoName: photoName)) else {
            if let photoName { try? FileManager.default.removeItem(at: URL.documentsDirectory.appending(path: photoName)) }
            warning = store.storageError ?? "Speichern gesperrt. Bitte App erneut öffnen."
            store.storageError = nil
            return
        }
        dismiss()
    }
}

struct PaymentRow: View {
    let name: String
    let claim: Int
    @Binding var received: Int
    @State private var input = ""
    @State private var error = false
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack { Text(name).bold(); Spacer(); Text("Anspruch \(money(claim))") }
            HStack { Text("Erhalten \(money(received))"); Spacer(); Text("Offen \(money(max(0, claim - received)))").foregroundStyle(.orange) }
            if received < claim {
                Button {
                    received = claim
                    input = ""
                    error = false
                } label: {
                    Label("Gesamten Betrag von \(name) erhalten", systemImage: "checkmark.circle.fill")
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .buttonStyle(.borderedProminent)
                HStack {
                    TextField("Zahlung in €", text: $input).keyboardType(.numbersAndPunctuation)
                    Button("Zahlung buchen") {
                        if let cents = parseCents(input), cents > 0, cents <= claim - received { received += cents; input = ""; error = false }
                        else { error = true }
                    }.buttonStyle(.borderedProminent)
                }
                if error { Text("Betrag muss positiv sein und darf den offenen Anspruch nicht übersteigen.").font(.caption).foregroundStyle(.red) }
            } else {
                Label(claim == 0 ? "Kein Anspruch" : "Vollständig erhalten", systemImage: "checkmark.circle")
            }
            if received > 0 { Button("Zahlungen zurücksetzen", role: .destructive) { received = 0; input = ""; error = false }.font(.caption) }
        }
    }
}

struct InvoiceDetailView: View {
    @EnvironmentObject var store: InvoiceStore
    @Environment(\.dismiss) private var dismiss
    @State private var confirmingDelete = false
    @State var invoice: Invoice
    var body: some View {
        Form {
            Section("Rechnung") {
                LabeledContent("Betrag", value: money(invoice.cents))
                LabeledContent("Einreichdatum", value: germanDate(invoice.submittedAt))
                LabeledContent("Beihilfeanteil", value: "\(invoice.beihilfePercent.formatted()) %")
                if let photoName = invoice.photoName, let image = UIImage(contentsOfFile: URL.documentsDirectory.appending(path: photoName).path) { Image(uiImage: image).resizable().scaledToFit() }
            }
            Section("Beihilfe") { PaymentRow(name: "Beihilfe", claim: invoice.beihilfeClaim, received: $invoice.beihilfeReceived) }
            Section("PKV") { PaymentRow(name: "PKV", claim: invoice.pkvClaim, received: $invoice.pkvReceived) }
            Section {
                Button("Rechnung dauerhaft löschen", role: .destructive) { confirmingDelete = true }
            }
        }
        .confirmationDialog("Rechnung unwiderruflich löschen?", isPresented: $confirmingDelete, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) { if store.delete(invoice) { dismiss() } }
        }
        .navigationTitle(invoice.title)
        .scrollContentBackground(.hidden)
        .background(BrandStyle.paper)
        .tint(BrandStyle.teal)
        .onChange(of: invoice.beihilfeReceived) { old, _ in
            if !store.update(invoice) { invoice.beihilfeReceived = old }
        }
        .onChange(of: invoice.pkvReceived) { old, _ in
            if !store.update(invoice) { invoice.pkvReceived = old }
        }
    }
}

struct ContentView: View {
    @StateObject private var store = InvoiceStore()
    @State private var showNew = false
    @State private var invoiceToDelete: Invoice?
    @State private var confirmingListDelete = false
    @AppStorage("wa_ci_dark_mode") private var darkMode = false
    private var paid: Int { store.invoices.reduce(0) { $0 + $1.beihilfeReceived + $1.pkvReceived } }
    private var beihilfeOpen: Int { store.invoices.reduce(0) { $0 + $1.beihilfeOpen } }
    private var pkvOpen: Int { store.invoices.reduce(0) { $0 + $1.pkvOpen } }
    private var invoiceTotal: Int { store.invoices.reduce(0) { $0 + $1.cents } }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack(alignment: .center) {
                        Text("WA—CI  /  ARZTKOSTEN")
                            .font(.caption2.weight(.bold))
                            .tracking(1.8)
                            .foregroundStyle(BrandStyle.teal)
                        Spacer(minLength: 8)
                        Button { darkMode.toggle() } label: {
                            Label(darkMode ? "LIGHT" : "DARK",
                                  systemImage: darkMode ? "sun.max.fill" : "moon.stars.fill")
                                .font(.caption.weight(.bold))
                                .padding(.horizontal, 12)
                                .padding(.vertical, 10)
                                .background(BrandStyle.surface, in: Capsule())
                        }
                        .accessibilityLabel(darkMode ? "Hellen Modus aktivieren" : "Dunklen Modus aktivieren")
                    }
                    Text("Deine Erstattungen")
                        .font(.system(size: 32, weight: .bold, design: .rounded))
                        .foregroundStyle(BrandStyle.navy)
                    Text("Alle Rechnungen. Ein klarer Überblick.")
                        .font(.subheadline)
                        .foregroundStyle(BrandStyle.subtle)

                    VStack(alignment: .leading, spacing: 14) {
                        Text("NOCH OFFEN")
                            .font(.caption.weight(.semibold))
                            .tracking(1.5)
                            .foregroundStyle(.white.opacity(0.7))
                        Text(money(beihilfeOpen + pkvOpen))
                            .font(.system(size: 37, weight: .bold, design: .rounded))
                            .minimumScaleFactor(0.7)
                            .foregroundStyle(.white)
                        Text("Aus \(store.invoices.count) erfassten Rechnungen")
                            .font(.footnote)
                            .foregroundStyle(.white.opacity(0.75))
                        Rectangle().frame(height: 1).foregroundStyle(.white.opacity(0.2))
                        HStack {
                            Label("Erstattet", systemImage: "checkmark.circle.fill")
                                .foregroundStyle(Color(red: 0.7, green: 0.96, blue: 0.9))
                            Spacer()
                            Text(money(paid)).fontWeight(.bold).foregroundStyle(.white)
                        }
                        .font(.subheadline)
                    }
                    .padding(22)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(BrandStyle.hero, in: RoundedRectangle(cornerRadius: 22))

                    WABox {
                        VStack(alignment: .leading, spacing: 14) {
                            Text("Erstattungen nach Träger")
                                .font(.headline)
                                .foregroundStyle(BrandStyle.navy)
                            HStack {
                                Text("Beihilfe offen").foregroundStyle(BrandStyle.subtle)
                                Spacer()
                                Text(money(beihilfeOpen)).bold().foregroundStyle(BrandStyle.orange)
                            }
                            HStack {
                                Text("PKV offen").foregroundStyle(BrandStyle.subtle)
                                Spacer()
                                Text(money(pkvOpen)).bold().foregroundStyle(BrandStyle.orange)
                            }
                            Divider()
                            HStack {
                                Text("Rechnungsvolumen").foregroundStyle(BrandStyle.subtle)
                                Spacer()
                                Text(money(invoiceTotal)).bold().foregroundStyle(BrandStyle.navy)
                            }
                        }
                        .font(.subheadline)
                    }

                    Button { showNew = true } label: {
                        Label("Neue Rechnung erfassen", systemImage: "plus.circle.fill")
                            .frame(maxWidth: .infinity)
                            .padding(17)
                            .font(.headline)
                    }
                    .buttonStyle(.plain)
                    .background(BrandStyle.hero, in: RoundedRectangle(cornerRadius: 15))
                    .foregroundStyle(.white)

                    Text("DEINE RECHNUNGEN")
                        .font(.caption.weight(.bold))
                        .tracking(1.3)
                        .foregroundStyle(BrandStyle.subtle)
                        .padding(.top, 12)

                    if store.invoices.isEmpty {
                        WABox {
                            VStack(alignment: .leading, spacing: 8) {
                                Label("Noch keine Rechnungen", systemImage: "doc.text.viewfinder")
                                    .font(.headline)
                                    .foregroundStyle(BrandStyle.navy)
                                Text("Fotografiere deine erste Rechnung oder wähle ein Bild aus der Galerie.")
                                    .font(.subheadline)
                                    .foregroundStyle(BrandStyle.subtle)
                            }
                        }
                    }
                    ForEach(store.invoices) { invoice in
                        VStack(spacing: 8) {
                        NavigationLink {
                            InvoiceDetailView(invoice: invoice)
                        } label: {
                            WABox {
                                VStack(alignment: .leading, spacing: 9) {
                                    HStack(alignment: .firstTextBaseline) {
                                        Text(invoice.title)
                                            .font(.headline)
                                            .lineLimit(1)
                                        Spacer()
                                        Text(money(invoice.cents)).font(.headline)
                                    }
                                    .foregroundStyle(BrandStyle.navy)
                                    Text("Eingereicht \(invoice.submittedAt.formatted(date: .numeric, time: .omitted))  ·  Beihilfe \(invoice.beihilfePercent.formatted()) %")
                                        .font(.caption)
                                        .foregroundStyle(BrandStyle.subtle)
                                    let remaining = invoice.beihilfeOpen + invoice.pkvOpen
                                    Label(remaining == 0 ? "Vollständig erstattet" : "Noch offen: \(money(remaining))",
                                          systemImage: remaining == 0 ? "checkmark.circle.fill" : "clock")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(remaining == 0 ? BrandStyle.teal : BrandStyle.orange)
                                    HStack {
                                        Spacer()
                                        Text("Details öffnen")
                                            .font(.footnote.weight(.semibold))
                                            .foregroundStyle(BrandStyle.teal)
                                        Image(systemName: "chevron.right")
                                            .font(.footnote.weight(.semibold))
                                            .foregroundStyle(BrandStyle.teal)
                                    }
                                    .padding(.top, 4)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                        Button(role: .destructive) {
                            invoiceToDelete = invoice
                            confirmingListDelete = true
                        } label: {
                            Label("Rechnung löschen", systemImage: "trash")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 12)
                                .background(BrandStyle.surface, in: RoundedRectangle(cornerRadius: 12))
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(.red)
                        }
                    }
                    Text("Privat und lokal – keine Cloud-Übertragung der Rechnungen.")
                        .font(.caption)
                        .foregroundStyle(BrandStyle.subtle)
                        .padding(.top, 6)
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 28)
                .padding(.top, 14)
            }
            .background(BrandStyle.paper)
            .toolbar(.hidden, for: .navigationBar)
            .tint(BrandStyle.teal)
            .sheet(isPresented: $showNew) { NewInvoiceView().environmentObject(store) }
            .confirmationDialog("Rechnung unwiderruflich löschen?", isPresented: $confirmingListDelete, titleVisibility: .visible) {
                Button("Löschen", role: .destructive) {
                    if let invoice = invoiceToDelete { store.delete(invoice) }
                    invoiceToDelete = nil
                }
                Button("Abbrechen", role: .cancel) { invoiceToDelete = nil }
            } message: {
                Text("Die Rechnung und das gespeicherte Foto werden dauerhaft gelöscht.")
            }
        }
        .environmentObject(store)
        .disabled(store.loadFailed)
        .alert("Rechnungsspeicher", isPresented: Binding(
            get: { store.storageError != nil },
            set: { if !$0 { store.storageError = nil } }
        )) { Button("OK") { store.storageError = nil } } message: { Text(store.storageError ?? "") }
        .preferredColorScheme(darkMode ? .dark : .light)
        .onAppear { store.refreshReminders() }
    }
}

// Der Systemdialog prüft Face ID / Touch ID bzw. den Gerätecode.
@MainActor private final class AppUnlock: ObservableObject {
    @Published var unlocked = false
    @Published var message = "Entsperre die App mit Face ID, Touch ID oder deinem Gerätecode."
    @Published var inProgress = false

    func lock() {
        unlocked = false
        inProgress = false
        message = "Entsperre die App mit Face ID, Touch ID oder deinem Gerätecode."
    }

    func authenticate() {
        guard !unlocked && !inProgress else { return }
        let context = LAContext()
        context.localizedCancelTitle = "Abbrechen"
        var authError: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &authError) else {
            message = "Bitte richte Face ID, Touch ID oder einen Gerätecode in den iOS-Einstellungen ein."
            return
        }
        inProgress = true
        context.evaluatePolicy(.deviceOwnerAuthentication,
            localizedReason: "Schütze deine vertraulichen Arztrechnungen") { [weak self] success, error in
            Task { @MainActor in
                guard let self else { return }
                self.inProgress = false
                if success {
                    self.unlocked = true
                    self.message = ""
                } else {
                    self.message = "Nicht entsperrt. Erneut versuchen oder Gerätecode verwenden."
                }
            }
        }
    }
}

private struct ProtectedApp: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var lock = AppUnlock()

    var body: some View {
        Group {
            if lock.unlocked {
                ContentView()
                    .privacySensitive()
            } else {
                ZStack {
                    BrandStyle.paper.ignoresSafeArea()
                    VStack(spacing: 22) {
                        Image(systemName: "lock.shield.fill")
                            .font(.system(size: 52))
                            .foregroundStyle(BrandStyle.teal)
                        Text("WA-CI Arztkosten")
                            .font(.title.bold())
                        Text(lock.message)
                            .multilineTextAlignment(.center)
                            .foregroundStyle(BrandStyle.subtle)
                        Button {
                            lock.authenticate()
                        } label: {
                            Label(lock.inProgress ? "Authentifizierung läuft …" : "Entsperren",
                                  systemImage: "faceid")
                                .frame(maxWidth: .infinity)
                                .padding(16)
                        }
                        .disabled(lock.inProgress)
                        .buttonStyle(.borderedProminent)
                    }
                    .padding(30)
                }
            }
        }
        .onAppear { if scenePhase == .active { lock.authenticate() } }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .background:
                lock.lock()
            case .active:
                lock.authenticate()
            default:
                break
            }
        }
    }
}

@main struct ArztkostenApp: App { var body: some Scene { WindowGroup { ProtectedApp() } } }
package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface CustomerCardRepository extends JpaRepository<CustomerCard, String> {

    @EntityGraph(attributePaths = {"card", "card.shop", "customer"})
    Optional<CustomerCard> findById(String id);

    Optional<CustomerCard> findByCustomerAndCard(Customer customer, Card card);

    // Kundenkarte ueber die beiden IDs aus dem QR-Code. Karte und Kunde werden
    // mitgeladen, weil der Aufrufer beide braucht und open-in-view aus ist.
    @EntityGraph(attributePaths = {"card", "card.shop", "customer"})
    Optional<CustomerCard> findByCustomer_IdAndCard_Id(String customerId, String cardId);

    // Kartenseite der Guthabenkarte (GuthabenService.karteZuSeite), aus demselben Grund mit allem.
    @EntityGraph(attributePaths = {"card", "card.shop", "customer"})
    @Query("select cc from CustomerCard cc where cc.id = :id")
    Optional<CustomerCard> findMitAllemById(@org.springframework.data.repository.query.Param("id") String id);

    List<CustomerCard> findByCustomer(Customer customer);

    /** type darf leer sein (alte Stempelkarten). */
    @Query("select cc from CustomerCard cc where cc.customer = :customer and (cc.card.type is null "
            + "or cc.card.type <> com.example.stemplekarte.model.CardType.BALANCE)")
    List<CustomerCard> findOhneGuthabenkarten(@org.springframework.data.repository.query.Param("customer") Customer customer);

    // Dasselbe mit Karte und Laden, fuer Aufrufer ohne Transaktion
    // (Mail-Links): open-in-view ist aus, der Laden kaeme sonst nicht mit.
    @EntityGraph(attributePaths = {"card", "card.shop", "customer"})
    List<CustomerCard> findByCustomer_Id(String customerId);
    List<CustomerCard> findByCard(Card card);
    Optional<CustomerCard> findByAuthTokenAndCard(String authToken, Card card);
    int countByCard_Shop(Shop shop);

    // Anzahl UNTERSCHIEDLICHER Personen eines Ladens (ueber alle Karten, aktiv
    // wie inaktiv). countByCard_Shop zaehlt customer_card-Zeilen - bei Laeden
    // mit mehreren Karten also dieselbe Person mehrfach.
    @Query("select count(distinct cc.customer.id) from CustomerCard cc where cc.card.shop = :shop")
    long countDistinctCustomersByShop(Shop shop);

    // Personen, die mindestens einmal eine Belohnung eingeloest haben (fuer die
    // Einloese-Quote - customer_card-Zeilen zu zaehlen kann bei Mehrfachkarten
    // ueber 100% gehen).
    @Query("select count(distinct cc.customer.id) from CustomerCard cc "
            + "where cc.card.shop = :shop and cc.totalRewards > 0")
    long countDistinctCustomersWithRewardByShop(Shop shop);

    // Newsletter: alle Karten eines Ladens, deren Kunde Werbung zugestimmt hat.
    // card wird mitgeladen, weil die Mail den Stempelstand nennt und
    // open-in-view aus ist - sonst knallt der Zugriff spaeter.
    @EntityGraph(attributePaths = {"customer", "card"})
    List<CustomerCard> findByCard_ShopAndMarketingConsentTrue(Shop shop);

    // Rueckhol-Nachricht: aktive Karten eines Ladens, deren Kunde seit vor der
    // Grenze nicht da war und seitdem keine Nachricht bekommen hat. Laengste
    // Pause zuerst. Dieselbe Regel steht als CustomerCard#rueckholFaellig.
    //
    // Gesperrte Karten (Willkommensgeschenk offen) muessen HIER raus, nicht
    // erst im Java-Filter danach: die Abfrage holt nur eine Seite, aelteste
    // zuerst. Ein Stapel nie eingeloester Willkommenskarten saesse sonst
    // dauerhaft vorne und schoebe echte Stammkunden aus jeder Seite.
    @EntityGraph(attributePaths = {"card", "card.shop", "customer"})
    @Query("select cc from CustomerCard cc where cc.card.shop = :shop and cc.card.active = true "
            + "and coalesce(cc.lastVisitAt, cc.updatedAt) < :grenze "
            + "and (cc.winbackSentAt is null or cc.winbackSentAt < coalesce(cc.lastVisitAt, cc.updatedAt)) "
            + "and (cc.welcomePending is null or cc.welcomePending = false) "
            + "order by coalesce(cc.lastVisitAt, cc.updatedAt)")
    List<CustomerCard> findRueckholKandidaten(Shop shop, java.time.Instant grenze,
                                              org.springframework.data.domain.Pageable seite);

    // Kampagnen-Ergebnis: zu Kundenkarten-IDs die Personen-IDs, ohne die
    // Entities zu laden (ScanLog kennt nur die Personen-ID).
    @Query("select cc.id, cc.customer.id from CustomerCard cc where cc.id in :ids")
    List<Object[]> kundenIdsVon(java.util.Collection<String> ids);

    // Welche dieser Kunden haben (irgendwo) eine Karte dieses Typs?
    @Query("select distinct cc.customer.id from CustomerCard cc "
            + "where cc.customer.id in :kundenIds and cc.card.type = :typ")
    java.util.Set<String> kundenMitKartentyp(java.util.Collection<String> kundenIds,
                                             com.example.stemplekarte.model.CardType typ);

    // Dashboard "Neu dabei": die juengsten Kundenkarten mit Name und Karte.
    @EntityGraph(attributePaths = {"card", "customer"})
    List<CustomerCard> findTop5ByCard_ShopOrderByCreatedAtDesc(Shop shop);

    // Kundenliste: aktive Karten eines Ladens, Suche in Name und E-Mail
    // (q = "%suchwort%" in Kleinbuchstaben, "%" = alles), zuletzt gesehene
    // zuerst. Immer ein Muster uebergeben statt ":q is null" - Postgres
    // kann den Typ eines Parameters, der nur mit null verglichen wird,
    // nicht bestimmen.
    @EntityGraph(attributePaths = {"card", "customer"})
    @Query("select cc from CustomerCard cc where cc.card.shop = :shop and cc.card.active = true "
            + "and (lower(cc.customer.name) like :q or lower(cc.customer.email) like :q) "
            + "order by coalesce(cc.lastVisitAt, cc.updatedAt) desc")
    org.springframework.data.domain.Page<CustomerCard> findKunden(
            Shop shop, String q, org.springframework.data.domain.Pageable seite);

    // Kundenliste mit Gruppenfilter: alle aktiven Karten des Ladens, die
    // Gruppe wird in Java bestimmt (service.Kundengruppe), danach gesucht
    // und seitenweise geschnitten. Gleiche Sortierung wie findKunden.
    @EntityGraph(attributePaths = {"card", "customer"})
    @Query("select cc from CustomerCard cc where cc.card.shop = :shop and cc.card.active = true "
            + "order by coalesce(cc.lastVisitAt, cc.updatedAt) desc")
    List<CustomerCard> findAlleKunden(Shop shop);

    // Kampagne: die Grundmenge, aus der die Zielgruppe in Java gefiltert wird
    // (service.Zielgruppe). Aktive Karten, Geschenk nicht offen - eine
    // gesperrte Karte hat noch nichts gesammelt, "Praemie wartet" oder
    // "30 Tage nicht da" ergeben dort keinen Sinn.
    @EntityGraph(attributePaths = {"card", "card.shop", "customer"})
    @Query("select cc from CustomerCard cc where cc.card.shop = :shop and cc.card.active = true "
            + "and (cc.welcomePending is null or cc.welcomePending = false) "
            + "order by cc.createdAt")
    List<CustomerCard> findKampagnenBasis(Shop shop);

    // CSV-Export (KundenExportService): ALLE Kundenkarten des Ladens, auch
    // auf ausgeschalteten Karten, aelteste zuerst. Als Stream von
    // Projektionen mit fetchSize: Postgres schickt die Zeilen dann in
    // Paketen (nur innerhalb einer Transaktion - der Aufrufer muss eine
    // offen halten und den Stream schliessen), statt alle auf einmal in den
    // Heap zu laden.
    String EXPORT_FELDER = "c.name, c.email, c.emailConfirmed, cc.phone, cc.birthday, cd.name, cd.type, cd.active, "
            + "cc.stamps, cc.pointsX100, cc.paketRest, cc.totalRewards, cc.createdAt, cc.lastVisitAt, "
            + "cc.marketingConsent, cc.consentAt, c.language";
    String EXPORT_VON = " from CustomerCard cc join cc.customer c join cc.card cd "
            + "where cd.shop.id = :shopId order by cc.createdAt, cc.id";

    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(
            name = org.hibernate.jpa.HibernateHints.HINT_FETCH_SIZE, value = "500"))
    @Query("select new com.example.stemplekarte.repository.KundenExportZeile(" + EXPORT_FELDER + ")" + EXPORT_VON)
    java.util.stream.Stream<KundenExportZeile> streamExport(String shopId);

    // Wie oben, fuer Ketten zusaetzlich die Filiale des ERSTEN Scans dieser
    // Kundenkarte - dieselbe Regel wie "Neue Kunden je Filiale" in der
    // Ketten-Statistik (ScanLogRepository.neueKundenJeFiliale). Der erste
    // Zeitpunkt steht extra dabei, weil ortId null zweierlei heisst: nie
    // gescannt oder am Hauptstandort. Index idx_scanlog_kunde traegt beide
    // Unterabfragen. Mehrere Scans mit demselben ersten Zeitpunkt: min ueber
    // coalesce(ortId, '') - der Hauptstandort ('') gewinnt, sonst die
    // kleinste Ort-ID, also immer dasselbe Ergebnis.
    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(
            name = org.hibernate.jpa.HibernateHints.HINT_FETCH_SIZE, value = "500"))
    @Query("select new com.example.stemplekarte.repository.KundenExportZeile(" + EXPORT_FELDER + ", "
            + "(select min(e.scannedAt) from ScanLog e "
            + "   where e.shopId = :shopId and e.customerId = c.id and e.cardId = cd.id), "
            + "(select min(coalesce(s.ortId, '')) from ScanLog s "
            + "   where s.shopId = :shopId and s.customerId = c.id and s.cardId = cd.id "
            + "   and s.scannedAt = (select min(e2.scannedAt) from ScanLog e2 "
            + "       where e2.shopId = :shopId and e2.customerId = c.id and e2.cardId = cd.id)))"
            + EXPORT_VON)
    java.util.stream.Stream<KundenExportZeile> streamExportKette(String shopId);

    // Willkommensgeschenk einloesen. Gesperrt, damit zwei Kassen, die
    // dieselbe Karte im selben Moment scannen, nicht beide den Gratis-Artikel
    // freigeben: die zweite wartet und sieht danach "schon eingeloest".
    //
    // Bewusst OHNE @EntityGraph: der laedt per LEFT JOIN, und Postgres lehnt
    // FOR UPDATE auf der nullbaren Seite eines Outer Joins ab. Der Aufrufer
    // laedt Karte und Kunde vorher selbst in derselben Transaktion - die
    // Beziehungen zeigen dann auf diese schon geladenen Objekte.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select cc from CustomerCard cc where cc.customer.id = :customerId and cc.card.id = :cardId")
    Optional<CustomerCard> findZumEinloesen(String customerId, String cardId);

    // Was der Aushang gebracht hat - im Karten-Editor des Ladens.
    long countByCardAndWelcomePendingTrue(Card card);
    long countByCardAndWelcomeRedeemedAtIsNotNull(Card card);

    // Gesperrte Karten, deren Pass nach einer Design-Aenderung neu muss.
    List<CustomerCard> findByCardAndWelcomePendingTrue(Card card);

    // Selbst-Stempeln am Tablet (KioskService.stempeln): die Zeile der
    // Kundenkarte sperren, OHNE sie zu laden. Zwei Tablets, dieselbe Karte,
    // derselbe Moment: das zweite wartet hier, bis das erste fertig ist,
    // liest danach dessen Scan im Protokoll und meldet die Sperrzeit statt
    // noch einmal zu stempeln.
    //
    // Nativ und nur die ID: eine JPA-Sperre laedt die Entity, und die laege
    // dann veraltet in der Sitzung, waehrend das andere Tablet schreibt.
    // Gibt es die Zeile noch nicht (erste Karte), gibt es nichts zu sperren;
    // das Anlegen schuetzt die eindeutige Spalte Kunde+Karte.
    @Query(value = "select id from customer_cards where id = :id for update", nativeQuery = true)
    Optional<String> sperrePerId(String id);

    @Query(value = "select id from customer_cards where customer_id = :customerId and card_id = :cardId for update",
            nativeQuery = true)
    Optional<String> sperrePerKundeUndKarte(String customerId, String cardId);

    // Stilles Wallet-Update (wallet.StillesUpdateService): NUR updatedAt
    // anheben, damit passesUpdatedSince die Karte liefert und der Pass-Cache
    // neu baut. Wie CustomerCard#passAuffrischen, aber als eine UPDATE-Zeile:
    // laden + speichern koennte einen Stempel ueberschreiben, der zwischen
    // beiden am Tresen gebucht wurde. Stempel, Punkte und alle Nachrichten-
    // Merker (kampagneAm = Tageslimit) bleiben unberuehrt; lastVisitAt wird
    // bei alten Zeilen festgehalten, sonst saehe der neue updatedAt wie ein
    // Besuch aus. Rueckgabe 0 = Karte unbekannt oder schon neuer.
    @Modifying
    @Transactional
    @Query("update CustomerCard cc set cc.lastVisitAt = coalesce(cc.lastVisitAt, cc.updatedAt), "
            + "cc.updatedAt = :jetzt where cc.id = :id and cc.updatedAt < :jetzt")
    int passStillAuffrischen(String id, java.time.Instant jetzt);

    // Nach einer Guthaben-Buchung (GuthabenService): updatedAt hoch, damit das
    // iPhone den neuen Stand holt; beim Abbuchen zaehlt es auch als Besuch.
    // Eine UPDATE-Zeile statt laden + speichern, aus demselben Grund wie oben.
    @Modifying
    @Query("update CustomerCard cc set cc.lastVisitAt = :jetzt, cc.updatedAt = :jetzt where cc.id = :id")
    int guthabenBesuch(@org.springframework.data.repository.query.Param("id") String id,
                       @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    @Modifying
    @Query("update CustomerCard cc set cc.lastVisitAt = coalesce(cc.lastVisitAt, cc.updatedAt), "
            + "cc.updatedAt = :jetzt where cc.id = :id")
    int guthabenGeaendert(@org.springframework.data.repository.query.Param("id") String id,
                          @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    // Karte vom Laden deaktiviert (WalletEntwertung#karteDeaktiviert): updatedAt
    // aller Kundenkarten anheben, damit passesUpdatedSince sie meldet und das
    // iPhone den ungueltigen Pass holt. Sonst wie passStillAuffrischen.
    @Modifying
    @Query("update CustomerCard cc set cc.lastVisitAt = coalesce(cc.lastVisitAt, cc.updatedAt), "
            + "cc.updatedAt = :jetzt where cc.card = :card")
    int passAuffrischenFuerKarte(@org.springframework.data.repository.query.Param("card") Card card,
                                 @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    // Guthabenkarte ersetzen (GuthabenErsatz): dieselbe Kundenkarte mit neuer ID
    // und neuem Apple-Schluessel. Nativ, weil JPA einen Primaerschluessel nie
    // aendert; keine andere Tabelle verweist mit einem Fremdschluessel hierher.
    // google_geholt false: das neue Objekt gibt es bei Google noch nicht -
    // deshalb auch keine Rueckmeldung dazu (google_gespeichert...).
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "update customer_cards set id = :neu, auth_token = :token, google_geholt = false, "
            + "google_gespeichert = null, google_gespeichert_am = null, google_meldung_ablauf = null, "
            + "updated_at = :jetzt where id = :alt", nativeQuery = true)
    int umziehen(@org.springframework.data.repository.query.Param("alt") String alt,
                 @org.springframework.data.repository.query.Param("neu") String neu,
                 @org.springframework.data.repository.query.Param("token") String authToken,
                 @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    @Query("select cc.id from CustomerCard cc where cc.card = :card")
    List<String> idsVonKarte(@org.springframework.data.repository.query.Param("card") Card card);

    // Wie idsVonKarte, ohne die Karten, von denen Google nie etwas bekommen
    // hat (CustomerCard.googleGeholt). null = Altbestand, also dabei.
    @Query("select cc.id from CustomerCard cc where cc.card = :card "
            + "and (cc.googleGeholt is null or cc.googleGeholt = true)")
    List<String> idsVonKarteFuerGoogle(@org.springframework.data.repository.query.Param("card") Card card);

    // Kunde hat "Zu Google Wallet" gedrueckt. Eine UPDATE-Zeile statt laden +
    // speichern: sonst ginge ein Stempel verloren, der gerade gebucht wird.
    @Modifying
    @Transactional
    @Query("update CustomerCard cc set cc.googleGeholt = true where cc.id = :id")
    int googleGeholt(@org.springframework.data.repository.query.Param("id") String id);

    // Rueckmeldung von Google: gespeichert (true) oder geloescht (false), siehe
    // CustomerCard.googleGespeichert. Eine UPDATE-Zeile wie bei googleGeholt.
    // Nur wenn diese Meldung juenger ist als die zuletzt uebernommene (Google
    // stellt eine Meldung bei Stoerungen auch spaeter noch einmal zu).
    // 0 = Karte unbekannt oder schon eine neuere Meldung da.
    @Modifying
    @Transactional
    @Query("update CustomerCard cc set cc.googleGespeichert = :gespeichert, cc.googleGespeichertAm = :jetzt, "
            + "cc.googleMeldungAblauf = :ablauf where cc.id = :id "
            + "and (cc.googleMeldungAblauf is null or cc.googleMeldungAblauf <= :ablauf)")
    int googleRueckmeldung(@org.springframework.data.repository.query.Param("id") String id,
                           @org.springframework.data.repository.query.Param("gespeichert") boolean gespeichert,
                           @org.springframework.data.repository.query.Param("ablauf") java.time.Instant ablauf,
                           @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    // Einmal-Lauf GoogleNamenLauf: Karten von vor dem Google-Merker, die noch
    // nicht dran waren, der Reihe nach ab der zuletzt behandelten.
    @Query("select cc.id from CustomerCard cc where cc.googleGeholt is null and cc.googleAltlastAm is null "
            + "and cc.id > :nach order by cc.id")
    List<String> googleAltlasten(@org.springframework.data.repository.query.Param("nach") String nach,
                                 org.springframework.data.domain.Pageable seite);

    // 0 = der Kunde hat inzwischen "Zu Google Wallet" gedrueckt (oder die Karte ist weg).
    @Modifying
    @Transactional
    @Query("update CustomerCard cc set cc.googleAltlastAm = :jetzt where cc.id = :id and cc.googleGeholt is null")
    int googleAltlastErledigt(@org.springframework.data.repository.query.Param("id") String id,
                              @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    // Wie passStillAuffrischen, fuer ALLE Kundenkarten einer Karte in einer Zeile
    // (KartenPaesseAuffrischer, Wallet-Name geaendert). Laeuft synchron im
    // Request: geht der Server vor dem verzoegerten Push neu an, ist
    // updatedAt trotzdem schon oben, und der naechste Abgleich des iPhones
    // (z. B. nach dem naechsten Stempel) bringt den neuen Namen mit.
    @Modifying
    @Transactional
    @Query("update CustomerCard cc set cc.lastVisitAt = coalesce(cc.lastVisitAt, cc.updatedAt), "
            + "cc.updatedAt = :jetzt where cc.card.id = :cardId and cc.updatedAt < :jetzt")
    int passStillAuffrischenFuerKarte(String cardId, java.time.Instant jetzt);

    // Loeschen eines Ladens (LadenLoeschung): wer hatte hier eine Karte?
    @org.springframework.data.jpa.repository.Query("select distinct cc.customer.id from CustomerCard cc where cc.card.shop = :shop")
    List<String> kundenIdsVonLaden(@org.springframework.data.repository.query.Param("shop") Shop shop);

    // Hat der Kunde noch Karten (bei anderen Laeden)?
    long countByCustomer_Id(String customerId);
}

package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Shop;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface ShopRepository extends JpaRepository<Shop, String> {
    Optional<Shop> findByEmail(String email);
    boolean existsByEmail(String email);

    // Reihenfolge des Admin-Panels. Name als zweites Kriterium, damit Laeden
    // mit gleichem sortOrder (Bestandslaeden stehen alle auf 0) wenigstens
    // stabil und lesbar sortiert sind statt in Datenbank-Reihenfolge.
    java.util.List<Shop> findAllByOrderBySortOrderAscNameAsc();

    // Archiv im Admin-Panel (Shop.archiviertAm): die normale Liste ohne die
    // archivierten, das Archiv zuletzt archiviert zuerst.
    java.util.List<Shop> findByArchiviertAmIsNullOrderBySortOrderAscNameAsc();

    java.util.List<Shop> findByArchiviertAmIsNotNullOrderByArchiviertAmDesc();

    @org.springframework.data.jpa.repository.Query("select s.id from Shop s where s.archiviertAm is not null")
    java.util.Set<String> archivierteIds();

    // Archivieren/Zurueckholen: nur dieses eine Feld. Gezielt statt
    // save(shop), damit ein gleichzeitiger Webhook von Stripe (Zahlung) nicht
    // von einem veralteten Laden ueberschrieben wird. 1 = gesetzt, 0 = kein Laden.
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.archiviertAm = :am where s.id = :id")
    int archivSetzen(@org.springframework.data.repository.query.Param("id") String id,
                     @org.springframework.data.repository.query.Param("am") java.time.Instant am);

    // Neues Passwort: alle Logins von vorher gelten nicht mehr (Shop.tokenVersion).
    // 1 = gesetzt, 0 = kein Laden.
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.passwordHash = :hash, "
            + "s.tokenVersion = coalesce(s.tokenVersion, 0) + 1, s.updatedAt = :jetzt where s.id = :id")
    int passwortSetzen(@org.springframework.data.repository.query.Param("id") String id,
                       @org.springframework.data.repository.query.Param("hash") String passwordHash,
                       @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    // Demo-Laeden fuer die Website (DemoService).
    java.util.List<Shop> findByDemoTrue();

    java.util.List<Shop> findByTestBisNotNull();

    // Zahlung ueber Stripe (ZahlungBuchung): Laden zu einem Abo oder Kunden.
    // Bewusst nur die Kennung: der Laden selbst wird danach mit ladeMitSperre
    // geladen. Ein vorher geladener Laden bliebe im Speicher der Transaktion
    // und waere nach dem Warten auf die Sperre veraltet.
    @org.springframework.data.jpa.repository.Query("select s.id from Shop s where s.stripeSubscriptionId = :abo")
    java.util.List<String> idsZuStripeAbo(@org.springframework.data.repository.query.Param("abo") String abo);

    @org.springframework.data.jpa.repository.Query("select s.id from Shop s where s.stripeCustomerId = :kunde")
    java.util.List<String> idsZuStripeKunde(@org.springframework.data.repository.query.Param("kunde") String kunde);

    // Laden mit Zeilensperre laden (AboService): zwei Zahlungen fuer denselben
    // Laden zur selben Zeit rechnen nacheinander, keine geht verloren.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from Shop s where s.id = :id")
    Optional<Shop> ladeMitSperre(@org.springframework.data.repository.query.Param("id") String id);

    /** Bis zu welchem Tag die Tagesmail zum Guthaben verschickt ist (GuthabenAuffaellig). */
    @org.springframework.data.jpa.repository.Query("select s.guthabenMailBis from Shop s where s.id = :id")
    Optional<java.time.LocalDate> guthabenMailBis(@org.springframework.data.repository.query.Param("id") String id);

    /** 1 = jetzt vorgemerkt. Von zwei gleichzeitigen Laeufen gewinnt einer. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.guthabenMailBis = :tag "
            + "where s.id = :id and (s.guthabenMailBis is null or s.guthabenMailBis < :tag)")
    int guthabenMailVormerken(@org.springframework.data.repository.query.Param("id") String id,
                              @org.springframework.data.repository.query.Param("tag") java.time.LocalDate tag);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.guthabenMailBis = :tag where s.id = :id")
    int guthabenMailZurueck(@org.springframework.data.repository.query.Param("id") String id,
                            @org.springframework.data.repository.query.Param("tag") java.time.LocalDate tag);

    /** Wie StaffTokenRepository.grenzMailAm, fuer die Grenze des Ladens. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.guthabenGrenzMailAm = :heute "
            + "where s.id = :id and (s.guthabenGrenzMailAm is null or s.guthabenGrenzMailAm <> :heute)")
    int guthabenGrenzMailAm(@org.springframework.data.repository.query.Param("id") String id,
                            @org.springframework.data.repository.query.Param("heute") java.time.LocalDate heute);

    // LoeschAufraeumer: Laeden, deren Loeschung vor der Grenze beantragt wurde.
    java.util.List<Shop> findByLoeschungBeantragtAmBefore(java.time.Instant grenze);

    // Loeschung nach Vertragsende (LadenLoeschService): Laeden mit beendetem Abo.
    java.util.List<Shop> findByStripeStatusIn(java.util.Collection<String> status);

    // Loeschung ohne Zahlung (NichtzahlerLoeschung): alles mit Testphase oder
    // Zahlungsfrist, dazu Laeden mit einem alten Mail-Vermerk. Genauer prueft der Dienst.
    @org.springframework.data.jpa.repository.Query("select s from Shop s where s.testBis is not null "
            + "or s.zahlungGesperrtAb is not null or s.nichtzahlerMailAm is not null")
    java.util.List<Shop> nichtzahlerKandidaten();

    // Dazu im Trockenlauf: Altlaeden mit vereinbartem Preis ohne "bezahlt bis".
    java.util.List<Shop> findByFesterPreisCentGreaterThanAndPaidUntilIsNull(int cent);

    // Loeschung nach Vertragsende: nur den Mail-Vermerk setzen, und nur wenn
    // das Vertragsende noch dasselbe ist wie in der Mail. Gezielt statt
    // save(shop): ein ganzer, veralteter Laden wuerde eine Meldung von Stripe
    // ueberschreiben, die inzwischen kam. 1 = gesetzt, 0 = Stand hat sich geaendert.
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.loeschMailAm = :am "
            + "where s.id = :id and s.vertragEndeAm = :ende and s.loeschMailAm is null")
    int loeschMailVermerken(@org.springframework.data.repository.query.Param("id") String id,
                            @org.springframework.data.repository.query.Param("ende") java.time.Instant ende,
                            @org.springframework.data.repository.query.Param("am") java.time.Instant am);

    // Selbst-Anmeldung mit einer E-Mail, die schon einen Laden hat: die
    // Hinweis-Mail hoechstens einmal je Abstand. Gezielt und in einem Schritt:
    // 1 = vermerkt, Mail darf raus; 0 = kam schon. Zwei gleichzeitige Anfragen
    // bekommen so nicht beide eine 1.
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.anmeldeHinweisAm = :jetzt where s.email = :email "
            + "and (s.anmeldeHinweisAm is null or s.anmeldeHinweisAm < :grenze)")
    int anmeldeHinweisVermerken(@org.springframework.data.repository.query.Param("email") String email,
                                @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt,
                                @org.springframework.data.repository.query.Param("grenze") java.time.Instant grenze);

    // Reihenfolge im Admin-Panel (AdminController#updateShopOrder): nur diese
    // Spalte. Vorher lud der Endpunkt alle Laeden und schrieb sie ganz zurueck
    // (saveAll) - ein gleichzeitiges Archivieren oder ein Stripe-Webhook ging
    // dabei verloren.
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Shop s set s.sortOrder = :pos where s.id = :id")
    int sortierungSetzen(@org.springframework.data.repository.query.Param("id") String id,
                         @org.springframework.data.repository.query.Param("pos") int pos);

    @org.springframework.data.jpa.repository.Query("select s.id from Shop s order by s.sortOrder asc, s.name asc")
    java.util.List<String> idsNachSortierung();
}

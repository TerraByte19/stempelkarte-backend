package com.example.stemplekarte.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/**
 * Transaktionen fuer alles, was Geld bewegt.
 *
 * Warum nicht @Transactional: verletzen zwei gleichzeitige Anfragen mit
 * demselben Vorgangs-Schluessel die Unique-Regel, ist in Postgres die GANZE
 * Transaktion unbrauchbar ("current transaction is aborted"). Nachsehen, was
 * der andere gebucht hat, geht nur in einer NEUEN Transaktion - also muss
 * die Wiederholung aussen herum liegen. Beim zweiten Versuch steht der
 * Schluessel des anderen in der Datenbank, und es kommt sein Ergebnis oder
 * ein 409 heraus, aber nie ein 500 und nie eine zweite Buchung.
 *
 * Dasselbe gilt fuer eine Verklemmung (Deadlock): eine Seite bricht die
 * Datenbank ab, und da noch nichts festgeschrieben ist, darf sie neu laufen.
 */
@Component
public class GuthabenTx {

    private static final Logger log = LoggerFactory.getLogger(GuthabenTx.class);
    private static final int VERSUCHE = 3;

    private final TransactionTemplate schreiben;
    private final TransactionTemplate lesen;

    public GuthabenTx(PlatformTransactionManager manager) {
        this.schreiben = new TransactionTemplate(manager);
        this.lesen = new TransactionTemplate(manager);
        this.lesen.setReadOnly(true);
    }

    /** danach laeuft nach dem Commit, null = nichts. */
    public record Ergebnis<T>(T wert, Runnable danach) {
        public static <T> Ergebnis<T> von(T wert) { return new Ergebnis<>(wert, null); }
    }

    public <T> T schreiben(Supplier<Ergebnis<T>> arbeit) {
        boolean aussen = TransactionSynchronizationManager.isActualTransactionActive();
        Ergebnis<T> e = ausfuehren(arbeit, aussen);
        if (e.danach() != null) {
            if (aussen) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() { sicher(e.danach()); }
                });
            } else {
                sicher(e.danach());
            }
        }
        return e.wert();
    }

    private <T> Ergebnis<T> ausfuehren(Supplier<Ergebnis<T>> arbeit, boolean aussen) {
        for (int versuch = 1; ; versuch++) {
            try {
                return schreiben.execute(status -> arbeit.get());
            } catch (DataIntegrityViolationException | PessimisticLockingFailureException
                     | OptimisticLockingFailureException e) {
                // In einer fremden Transaktion hilft kein neuer Versuch: sie ist schon verloren.
                if (aussen || versuch >= VERSUCHE) throw e;
                log.info("[GUTHABEN] gleichzeitige Anfrage, Versuch {}: {}", versuch + 1, e.getClass().getSimpleName());
            }
        }
    }

    public <T> T lesen(Supplier<T> arbeit) {
        return lesen.execute(status -> arbeit.get());
    }

    /** Gebucht ist gebucht: was danach schiefgeht (Push, Statistik), steht nur im Log. */
    private static void sicher(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.warn("[GUTHABEN] Nach der Buchung fehlgeschlagen (nicht kritisch): {}", e.toString());
        }
    }
}

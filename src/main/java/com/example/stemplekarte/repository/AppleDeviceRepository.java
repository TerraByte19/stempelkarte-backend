package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.AppleDeviceRegistration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;

public interface AppleDeviceRepository extends JpaRepository<AppleDeviceRegistration, AppleDeviceRegistration.PK> {
    List<AppleDeviceRegistration> findBySerialNumber(String serialNumber);
    List<AppleDeviceRegistration> findByDeviceLibraryIdentifier(String deviceId);
    void deleteByDeviceLibraryIdentifierAndSerialNumber(String deviceId, String serialNumber);
    // Eigene Transaktion: ApnsPushService ruft das bewusst OHNE umschliessende
    // Transaktion auf (keine DB-Verbindung ueber den HTTP-Aufruf an Apple halten).
    @org.springframework.transaction.annotation.Transactional
    void deleteByPushToken(String pushToken);
    void deleteBySerialNumber(String serialNumber);

    /** Welche dieser Karten haben mindestens ein registriertes iPhone? (WalletEntwertung) */
    @Query("select distinct r.serialNumber from AppleDeviceRegistration r where r.serialNumber in :serials")
    List<String> findSerialsMitGeraet(@org.springframework.data.repository.query.Param("serials")
                                      java.util.Collection<String> serials);

    /** Alle Karten mit mindestens einem registrierten iPhone (stilles Wallet-Update). */
    @Query("select distinct r.serialNumber from AppleDeviceRegistration r order by r.serialNumber")
    List<String> findAlleSerials();

    /** Kundenkarten einer Karte mit mindestens einem registrierten iPhone (KartenPaesseAuffrischer). */
    @Query("select distinct r.serialNumber from AppleDeviceRegistration r "
            + "where r.serialNumber in (select cc.id from CustomerCard cc where cc.card.id = :cardId) "
            + "order by r.serialNumber")
    List<String> findSerialsFuerKarte(@org.springframework.data.repository.query.Param("cardId") String cardId);
}
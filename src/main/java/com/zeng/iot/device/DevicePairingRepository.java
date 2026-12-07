package com.zeng.iot.device;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;

public interface DevicePairingRepository extends JpaRepository<DevicePairing, Long> {

    Optional<DevicePairing> findBySn(String sn);

    Optional<DevicePairing> findByPairingCode(String pairingCode);

    boolean existsByPairingCode(String pairingCode);

    long deleteByExpiresAtBefore(Instant time);
}

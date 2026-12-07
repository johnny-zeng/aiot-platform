package com.zeng.iot.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiSettingsRepository extends JpaRepository<AiSettings, Long> {

    Optional<AiSettings> findByOwnerId(Long ownerId);
}

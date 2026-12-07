package com.zeng.iot.device;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DeviceRepository extends JpaRepository<Device, Long> {

    List<Device> findByOwnerIdOrderByIdAsc(Long ownerId);

    Optional<Device> findByOwnerIdAndDeviceId(Long ownerId, String deviceId);

    Optional<Device> findByIdAndOwnerId(Long id, Long ownerId);

    Optional<Device> findByDeviceId(String deviceId);

    /** 老数据：加密钥字段之前入库的设备 */
    List<Device> findByStatusIsNull();

    boolean existsByDeviceId(String deviceId);

    long countByOwnerId(Long ownerId);
}

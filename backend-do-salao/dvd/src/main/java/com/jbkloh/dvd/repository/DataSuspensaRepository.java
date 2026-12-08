package com.jbkloh.dvd.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.transaction.annotation.Transactional;

import com.jbkloh.dvd.model.DataSuspensaEntity;

public interface DataSuspensaRepository extends JpaRepository<DataSuspensaEntity, Long> {

    boolean existsByDataSuspensa(LocalDate dataSuspensa);

    Optional<DataSuspensaEntity> findByDataSuspensa(LocalDate dataSuspensa);

    List<DataSuspensaEntity> findAllByOrderByDataSuspensaAsc();

    List<DataSuspensaEntity> findByDataSuspensaGreaterThanEqualOrderByDataSuspensaAsc(LocalDate dataInicial);

    @Modifying
    @Transactional
    long deleteByDataSuspensa(LocalDate dataSuspensa);
}

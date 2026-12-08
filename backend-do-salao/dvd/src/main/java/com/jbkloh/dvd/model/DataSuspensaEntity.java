package com.jbkloh.dvd.model;

import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Data bloqueada pelo administrador: nenhum agendamento pode existir nela.
 * A coluna data_suspensa é UNIQUE, então duas suspensões simultâneas da mesma
 * data nunca chegam a ser gravadas (a segunda falha no banco).
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "data_suspensa")
public class DataSuspensaEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "data_suspensa_id")
    private Long dataSuspensaId;

    @Column(name = "data_suspensa", nullable = false, unique = true)
    private LocalDate dataSuspensa;

    public DataSuspensaEntity(LocalDate dataSuspensa) {
        this.dataSuspensa = dataSuspensa;
    }
}

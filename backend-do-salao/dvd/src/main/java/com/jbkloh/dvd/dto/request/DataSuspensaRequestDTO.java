package com.jbkloh.dvd.dto.request;

import java.time.LocalDate;

import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotNull;

public record DataSuspensaRequestDTO(
    @NotNull(message = "A data a ser suspensa é obrigatória")
    @FutureOrPresent(message = "Não é possível suspender uma data que já passou")
    LocalDate data
) {
}

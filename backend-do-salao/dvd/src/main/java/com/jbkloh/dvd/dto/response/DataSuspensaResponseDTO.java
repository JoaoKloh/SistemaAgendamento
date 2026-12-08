package com.jbkloh.dvd.dto.response;

import java.time.LocalDate;

public record DataSuspensaResponseDTO(
    LocalDate dataSuspensa,
    Integer agendamentosCancelados
) {
}

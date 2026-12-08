package com.jbkloh.dvd.dto.response;

import java.time.LocalDate;

/** Item de GET /admin/datas-suspensas: uma data bloqueada para agendamento. */
public record DataSuspensaItemResponseDTO(
    LocalDate dataSuspensa
) {
}

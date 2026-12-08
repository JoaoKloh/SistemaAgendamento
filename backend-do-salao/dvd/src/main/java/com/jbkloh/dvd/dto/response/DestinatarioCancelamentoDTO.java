package com.jbkloh.dvd.dto.response;

/**
 * Projeção da consulta de clientes afetados pela suspensão de uma data:
 * apenas o necessário para o aviso por e-mail (sem carregar entidades).
 */
public record DestinatarioCancelamentoDTO(
    String email,
    String nome
) {
}

package com.jbkloh.dvd.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.jbkloh.dvd.dto.response.DestinatarioCancelamentoDTO;
import com.resend.Resend;
import com.resend.core.exception.ResendException;
import com.resend.services.emails.Emails;
import com.resend.services.emails.model.CreateEmailOptions;

/**
 * Envio dos avisos de cancelamento por suspensão de data: um e-mail por
 * destinatário, sem que a falha de um interrompa os demais. O cliente do
 * Resend é substituído por mock, então nenhuma chamada HTTP real é feita.
 */
class EmailServiceTest {

    private static final LocalDate DATA = LocalDate.of(2030, 1, 10);

    private EmailService emailService;

    private static DestinatarioCancelamentoDTO dest(String email) {
        return new DestinatarioCancelamentoDTO(email, "Cliente");
    }
    private Emails emails;

    @BeforeEach
    void setUp() {
        emailService = new EmailService();
        Resend resend = mock(Resend.class);
        emails = mock(Emails.class);
        when(resend.emails()).thenReturn(emails);

        ReflectionTestUtils.setField(emailService, "resend", resend);
        ReflectionTestUtils.setField(emailService, "emailFrom", "onboarding@resend.dev");
        ReflectionTestUtils.setField(emailService, "intervaloEnvioMs", 0L);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        emailService.encerrarFilaEmails();
    }

    private static boolean destinatario(CreateEmailOptions options, String email) {
        return options != null && options.getTo().contains(email);
    }

    @Test
    void falhaNoResendParaUmDestinatario_naoDeveInterromperOsDemais() throws ResendException {
        when(emails.send(argThat((CreateEmailOptions o) -> destinatario(o, "b@teste.com"))))
            .thenThrow(new ResendException(500, "erro no provedor"));

        emailService.processarEmailsCancelamentoPorSuspensao(
            List.of(dest("a@teste.com"), dest("b@teste.com"), dest("c@teste.com")), DATA);

        verify(emails, times(3)).send(any(CreateEmailOptions.class));
        verify(emails).send(argThat((CreateEmailOptions o) -> destinatario(o, "c@teste.com")));
    }

    @Test
    void falhaInesperadaEmTempoDeExecucao_tambemNaoDeveInterromperOsDemais() throws ResendException {
        when(emails.send(argThat((CreateEmailOptions o) -> destinatario(o, "a@teste.com"))))
            .thenThrow(new IllegalStateException("timeout de rede"));

        emailService.processarEmailsCancelamentoPorSuspensao(List.of(dest("a@teste.com"), dest("b@teste.com")), DATA);

        verify(emails, times(2)).send(any(CreateEmailOptions.class));
    }

    @Test
    void emailDeCancelamento_deveConterAssuntoDataEMotivo() throws ResendException {
        assertThat(emailService.enviarEmailCancelamentoPorSuspensao(
            new DestinatarioCancelamentoDTO("a@teste.com", "Maria Silva"), DATA)).isTrue();

        ArgumentCaptor<CreateEmailOptions> captor = ArgumentCaptor.forClass(CreateEmailOptions.class);
        verify(emails).send(captor.capture());
        CreateEmailOptions enviado = captor.getValue();

        assertThat(enviado.getTo()).containsExactly("a@teste.com");
        assertThat(enviado.getSubject()).startsWith("Cancelamento do seu agendamento");
        assertThat(enviado.getHtml())
            .contains("Olá, Maria Silva!")
            .contains("10/01/2030")
            .contains("Data suspensa pelo salão")
            .contains("escolha outra data disponível")
            .doesNotContain("{{");
    }

    @Test
    void enfileirar_deveProcessarEmOutraThreadSemBloquearQuemChamou() throws ResendException {
        emailService.enfileirarEmailsCancelamentoPorSuspensao(List.of(dest("a@teste.com"), dest("b@teste.com")), DATA);

        verify(emails, timeout(2000).times(2)).send(any(CreateEmailOptions.class));
    }

    @Test
    void enfileirar_listaVazia_naoDeveChamarResend() throws ResendException {
        emailService.enfileirarEmailsCancelamentoPorSuspensao(List.of(), DATA);

        verify(emails, never()).send(any(CreateEmailOptions.class));
    }

    @Test
    void saudacao_deveUsarNome_escaparHtml_eTerFallbackSemNome() {
        assertThat(EmailService.montarSaudacao("  Maria  ")).isEqualTo("Olá, Maria!");
        assertThat(EmailService.montarSaudacao("<b>Ana</b>")).isEqualTo("Olá, &lt;b&gt;Ana&lt;/b&gt;!");
        assertThat(EmailService.montarSaudacao(null)).isEqualTo("Olá!");
        assertThat(EmailService.montarSaudacao("   ")).isEqualTo("Olá!");
    }

    @Test
    void mascararEmail_naoDeveExporEnderecoCompleto() {
        assertThat(EmailService.mascararEmail("maria.silva@gmail.com")).isEqualTo("ma***@gmail.com");
        assertThat(EmailService.mascararEmail("a@x.com")).isEqualTo("a***@x.com");
    }
}

package com.jbkloh.dvd.service;

import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value; // IMPORT CORRETO
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import com.jbkloh.dvd.dto.response.AgendamentoDetalhadoResponseDTO;
import com.jbkloh.dvd.dto.response.DestinatarioCancelamentoDTO;
import com.resend.Resend;
import com.resend.core.exception.ResendException;
import com.resend.services.emails.model.CreateEmailOptions;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.mail.MessagingException;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class EmailService {

    @Value("${resend.api.key}")
    private String resendApiKey;

    @Value("${resend.api.email.from}")
    private String emailFrom;

    // Pausa entre chamadas consecutivas ao Resend no envio em lote, para
    // respeitar o limite de requisições por segundo da API.
    @Value("${resend.api.intervalo-envio-ms:600}")
    private long intervaloEnvioMs;

    private Resend resend;

    /**
     * Fila em memória dos avisos em lote: um executor de thread única processa
     * um lote por vez, na ordem de chegada (a fila interna do executor é a
     * própria fila). Não há persistência: um reinício do servidor descarta o
     * que ainda não foi enviado. Segue o mesmo padrão de executor dedicado do
     * SseEmiterManager, sem criar um bean Executor (que desligaria o executor
     * padrão do Spring Boot usado pelo async do MVC/SSE).
     */
    private final ExecutorService filaEmails = Executors.newSingleThreadExecutor(
        Thread.ofPlatform().name("fila-emails").daemon(true).factory()
    );

    private static final DateTimeFormatter DATA_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter HORA_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final NumberFormat MOEDA_FORMATTER = NumberFormat.getCurrencyInstance(Locale.of("pt", "BR"));

    // Paleta espelhada de app/globals.css (frontend): tokens oklch convertidos
    // para hex, já que clientes de e-mail não suportam oklch()/CSS custom
    // properties.
    private static final String COR_BACKGROUND = "#f4f1ec";
    private static final String COR_CARD = "#ffffff";
    private static final String COR_BORDER = "#e1ddd8";
    private static final String COR_FOREGROUND = "#13110f";
    private static final String COR_MUTED_FOREGROUND = "#656360";
    private static final String COR_PRIMARY = "#171614";
    private static final String COR_PRIMARY_FOREGROUND = "#faf8f5";
    private static final String COR_ACCENT = "#e9e0d0";
    private static final String COR_ACCENT_FOREGROUND = "#2d2824";
    private static final String COR_SECONDARY = "#f2eee6";
    private static final String FONT_STACK =
        "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

    @PostConstruct
    public void init() {
        this.resend = new Resend(resendApiKey);
    }

    @PreDestroy
    public void encerrarFilaEmails() throws InterruptedException {
        filaEmails.shutdown();
        if (!filaEmails.awaitTermination(10, TimeUnit.SECONDS)) {
            filaEmails.shutdownNow();
        }
    }

    public void enviarCodigoOtp(String para, String codigo) throws MessagingException, ResendException {
        String htmlContent = OTP_TEMPLATE.replace("{{CODIGO}}", codigo);

        CreateEmailOptions emailOptions = CreateEmailOptions.builder()
            .from(emailFrom)
            .to(para)
            .subject("Seu código de verificação")
            .html(htmlContent)
            .build();

        resend.emails().send(emailOptions);
    }

    /**
     * Disparado após o commit do agendamento no banco (ver
     * AgendamentoService#criarAgendamento). Falha de envio não deve afetar o
     * agendamento já confirmado, por isso o erro fica só registrado em log.
     */
    public void enviarEmailAgendamentoConfirmado(AgendamentoDetalhadoResponseDTO agendamento) {
        try {
            String htmlContent = AGENDAMENTO_CONFIRMADO_TEMPLATE
                .replace("{{NOME}}", agendamento.clienteNome())
                .replace("{{SERVICOS}}", String.join(", ", agendamento.itens()))
                .replace("{{DATA}}", agendamento.dataAgendamento().format(DATA_FORMATTER))
                .replace("{{HORA}}", agendamento.horaAgendamento().format(HORA_FORMATTER))
                .replace("{{VALOR}}", MOEDA_FORMATTER.format(agendamento.valorTotal()));

            CreateEmailOptions emailOptions = CreateEmailOptions.builder()
                .from(emailFrom)
                .to(agendamento.clienteEmail())
                .subject("Agendamento confirmado · Salão Ideal")
                .html(htmlContent)
                .build();

            resend.emails().send(emailOptions);
        } catch (ResendException e) {
            log.error("Falha ao enviar e-mail de confirmação de agendamento para {}", agendamento.clienteEmail(), e);
        }
    }

    /**
     * Coloca na fila em memória o aviso de cancelamento por suspensão de data
     * e retorna imediatamente (não bloqueia a thread da requisição). Deve ser
     * chamado somente após o commit da suspensão (ver
     * AgendamentoService#suspenderData).
     */
    public void enfileirarEmailsCancelamentoPorSuspensao(List<DestinatarioCancelamentoDTO> lista, LocalDate data) {
        if (lista == null || lista.isEmpty()) {
            return;
        }

        List<DestinatarioCancelamentoDTO> destinatarios = List.copyOf(lista);
        try {
            filaEmails.execute(() -> processarEmailsCancelamentoPorSuspensao(destinatarios, data));
        } catch (RejectedExecutionException e) {
            log.error("Fila de e-mails indisponível: {} aviso(s) de cancelamento da data {} não serão enviados",
                destinatarios.size(), data);
        }
    }

    /**
     * Envia um e-mail por destinatário, em sequência e com pausa entre as
     * chamadas. A falha de um destinatário é registrada e não interrompe os
     * demais.
     */
    void processarEmailsCancelamentoPorSuspensao(List<DestinatarioCancelamentoDTO> destinatarios, LocalDate data) {
        int enviados = 0;

        for (int i = 0; i < destinatarios.size(); i++) {
            if (i > 0 && !aguardarIntervaloEntreEnvios()) {
                log.warn("Envio dos avisos de cancelamento da data {} interrompido: {} de {} não enviados",
                    data, destinatarios.size() - i, destinatarios.size());
                return;
            }
            if (enviarEmailCancelamentoPorSuspensao(destinatarios.get(i), data)) {
                enviados++;
            }
        }

        log.info("Avisos de cancelamento da data {}: {} de {} enviados", data, enviados, destinatarios.size());
    }

    /**
     * Aviso individual de cancelamento por suspensão da data. Retorna false
     * em caso de falha (já registrada em log, com o e-mail mascarado).
     */
    boolean enviarEmailCancelamentoPorSuspensao(DestinatarioCancelamentoDTO destinatario, LocalDate data) {
        String para = destinatario.email();
        try {
            String htmlContent = AGENDAMENTO_CANCELADO_SUSPENSAO_TEMPLATE
                .replace("{{DATA}}", data.format(DATA_FORMATTER))
                .replace("{{SAUDACAO}}", montarSaudacao(destinatario.nome()));

            CreateEmailOptions emailOptions = CreateEmailOptions.builder()
                .from(emailFrom)
                .to(para)
                .subject("Cancelamento do seu agendamento · Salão Ideal")
                .html(htmlContent)
                .build();

            resend.emails().send(emailOptions);
            return true;
        } catch (ResendException | RuntimeException e) {
            log.error("Falha ao enviar aviso de cancelamento da data {} para {}: {}",
                data, mascararEmail(para), e.getMessage());
            return false;
        }
    }

    // "Olá, Maria!" ou, sem nome cadastrado, "Olá!". O nome é digitado pelo
    // próprio cliente, por isso é escapado antes de entrar no HTML.
    static String montarSaudacao(String nome) {
        if (nome == null || nome.isBlank()) {
            return "Olá!";
        }
        return "Olá, " + HtmlUtils.htmlEscape(nome.strip()) + "!";
    }

    private boolean aguardarIntervaloEntreEnvios() {
        if (intervaloEnvioMs <= 0) {
            return true;
        }
        try {
            Thread.sleep(intervaloEnvioMs);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // "maria.silva@gmail.com" -> "ma***@gmail.com": identifica o caso no log
    // sem expor o endereço completo.
    static String mascararEmail(String email) {
        if (email == null) {
            return "(sem e-mail)";
        }
        int arroba = email.indexOf('@');
        if (arroba <= 0) {
            return "***";
        }
        return email.substring(0, Math.min(2, arroba)) + "***" + email.substring(arroba);
    }

    private static final String OTP_TEMPLATE = """
            <div style="background-color:{{BG}};padding:40px 16px;font-family:{{FONT}};">
              <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:420px;margin:0 auto;">
                <tr>
                  <td style="background-color:{{CARD}};border:1px solid {{BORDER}};border-radius:20px;padding:40px 32px;text-align:center;">
                    <p style="margin:0 0 28px;font-size:11px;font-weight:600;letter-spacing:3px;text-transform:uppercase;color:{{MUTED}};">
                      David Rabello
                    </p>
                    <h1 style="margin:0 0 8px;font-size:20px;font-weight:600;color:{{FG}};">
                      Código de verificação
                    </h1>
                    <p style="margin:0 0 28px;font-size:14px;line-height:1.6;color:{{MUTED}};">
                      Use o código abaixo para confirmar seu acesso.
                    </p>
                    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="margin:0 0 28px;">
                      <tr>
                        <td style="background-color:{{PRIMARY}};border-radius:14px;padding:18px 0;text-align:center;">
                          <span style="font-size:32px;font-weight:700;letter-spacing:10px;color:{{PRIMARY_FG}};">{{CODIGO}}</span>
                        </td>
                      </tr>
                    </table>
                    <p style="margin:0;font-size:12px;line-height:1.6;color:{{MUTED}};">
                      Este código expira em 10 minutos. Se você não solicitou, ignore este e-mail.
                    </p>
                  </td>
                </tr>
              </table>
            </div>
            """
        .replace("{{BG}}", COR_BACKGROUND)
        .replace("{{CARD}}", COR_CARD)
        .replace("{{BORDER}}", COR_BORDER)
        .replace("{{FG}}", COR_FOREGROUND)
        .replace("{{MUTED}}", COR_MUTED_FOREGROUND)
        .replace("{{PRIMARY}}", COR_PRIMARY)
        .replace("{{PRIMARY_FG}}", COR_PRIMARY_FOREGROUND)
        .replace("{{FONT}}", FONT_STACK);

    private static final String AGENDAMENTO_CONFIRMADO_TEMPLATE = """
            <div style="background-color:{{BG}};padding:40px 16px;font-family:{{FONT}};">
              <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:440px;margin:0 auto;">
                <tr>
                  <td style="background-color:{{CARD}};border:1px solid {{BORDER}};border-radius:20px;padding:40px 32px;text-align:center;">
                    <table role="presentation" cellpadding="0" cellspacing="0" style="margin:0 auto 20px;">
                      <tr>
                        <td style="width:56px;height:56px;border-radius:9999px;background-color:{{ACCENT}};text-align:center;vertical-align:middle;">
                          <span style="font-size:24px;line-height:56px;color:{{ACCENT_FG}};">&#10003;</span>
                        </td>
                      </tr>
                    </table>
                    <h1 style="margin:0 0 8px;font-size:22px;font-weight:600;color:{{FG}};">
                      Agendamento confirmado!
                    </h1>
                    <p style="margin:0 0 28px;font-size:14px;line-height:1.6;color:{{MUTED}};">
                      Tudo certo, {{NOME}}. Seu horário com o David no Salão Ideal está reservado.
                    </p>
                    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="border:1px solid {{BORDER}};border-radius:16px;text-align:left;">
                      <tr>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;color:{{MUTED}};">Serviço</td>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;font-weight:600;color:{{FG}};text-align:right;">{{SERVICOS}}</td>
                      </tr>
                      <tr>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;color:{{MUTED}};">Data</td>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;font-weight:600;color:{{FG}};text-align:right;">{{DATA}}</td>
                      </tr>
                      <tr>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;color:{{MUTED}};">Horário</td>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;font-weight:600;color:{{FG}};text-align:right;">{{HORA}}</td>
                      </tr>
                      <tr>
                        <td style="padding:14px 20px;font-size:13px;color:{{MUTED}};">Valor</td>
                        <td style="padding:14px 20px;font-size:13px;font-weight:600;color:{{FG}};text-align:right;">{{VALOR}}</td>
                      </tr>
                    </table>
                    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="margin-top:16px;">
                      <tr>
                        <td style="background-color:{{SECONDARY}};border-radius:12px;padding:12px 16px;font-size:12px;line-height:1.6;color:{{MUTED}};text-align:left;">
                          Shopping Center Dom Pedro II — Rua do Imperador, 288, Loja 14, Centro, Petrópolis - RJ
                        </td>
                      </tr>
                    </table>
                  </td>
                </tr>
              </table>
            </div>
            """
        .replace("{{BG}}", COR_BACKGROUND)
        .replace("{{CARD}}", COR_CARD)
        .replace("{{BORDER}}", COR_BORDER)
        .replace("{{FG}}", COR_FOREGROUND)
        .replace("{{MUTED}}", COR_MUTED_FOREGROUND)
        .replace("{{ACCENT}}", COR_ACCENT)
        .replace("{{ACCENT_FG}}", COR_ACCENT_FOREGROUND)
        .replace("{{SECONDARY}}", COR_SECONDARY)
        .replace("{{FONT}}", FONT_STACK);

    private static final String AGENDAMENTO_CANCELADO_SUSPENSAO_TEMPLATE = """
            <div style="background-color:{{BG}};padding:40px 16px;font-family:{{FONT}};">
              <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:440px;margin:0 auto;">
                <tr>
                  <td style="background-color:{{CARD}};border:1px solid {{BORDER}};border-radius:20px;padding:40px 32px;text-align:center;">
                    <table role="presentation" cellpadding="0" cellspacing="0" style="margin:0 auto 20px;">
                      <tr>
                        <td style="width:56px;height:56px;border-radius:9999px;background-color:{{ACCENT}};text-align:center;vertical-align:middle;">
                          <span style="font-size:24px;line-height:56px;color:{{ACCENT_FG}};">&#10005;</span>
                        </td>
                      </tr>
                    </table>
                    <h1 style="margin:0 0 8px;font-size:22px;font-weight:600;color:{{FG}};">
                      Agendamento cancelado
                    </h1>
                    <p style="margin:0 0 28px;font-size:14px;line-height:1.6;color:{{MUTED}};">
                      {{SAUDACAO}} Informamos que o seu agendamento com o David no Salão Ideal foi cancelado, pois a agenda deste dia foi suspensa pelo salão.
                    </p>
                    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="border:1px solid {{BORDER}};border-radius:16px;text-align:left;">
                      <tr>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;color:{{MUTED}};">Data</td>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;font-weight:600;color:{{FG}};text-align:right;">{{DATA}}</td>
                      </tr>
                      <tr>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;color:{{MUTED}};">Situação</td>
                        <td style="padding:14px 20px;border-bottom:1px solid {{BORDER}};font-size:13px;font-weight:600;color:{{FG}};text-align:right;">Cancelado</td>
                      </tr>
                      <tr>
                        <td style="padding:14px 20px;font-size:13px;color:{{MUTED}};">Motivo</td>
                        <td style="padding:14px 20px;font-size:13px;font-weight:600;color:{{FG}};text-align:right;">Data suspensa pelo salão</td>
                      </tr>
                    </table>
                    <p style="margin:24px 0 0;font-size:14px;line-height:1.6;color:{{MUTED}};">
                      Pedimos desculpas pelo transtorno. Se desejar, acesse novamente o site e escolha outra data disponível para fazer um novo agendamento.
                    </p>
                    <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="margin-top:16px;">
                      <tr>
                        <td style="background-color:{{SECONDARY}};border-radius:12px;padding:12px 16px;font-size:12px;line-height:1.6;color:{{MUTED}};text-align:left;">
                          Shopping Center Dom Pedro II — Rua do Imperador, 288, Loja 14, Centro, Petrópolis - RJ
                        </td>
                      </tr>
                    </table>
                  </td>
                </tr>
              </table>
            </div>
            """
        .replace("{{BG}}", COR_BACKGROUND)
        .replace("{{CARD}}", COR_CARD)
        .replace("{{BORDER}}", COR_BORDER)
        .replace("{{FG}}", COR_FOREGROUND)
        .replace("{{MUTED}}", COR_MUTED_FOREGROUND)
        .replace("{{ACCENT}}", COR_ACCENT)
        .replace("{{ACCENT_FG}}", COR_ACCENT_FOREGROUND)
        .replace("{{SECONDARY}}", COR_SECONDARY)
        .replace("{{FONT}}", FONT_STACK);
}

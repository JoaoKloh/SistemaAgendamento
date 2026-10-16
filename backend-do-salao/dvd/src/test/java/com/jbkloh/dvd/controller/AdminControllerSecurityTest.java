package com.jbkloh.dvd.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;


import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.jbkloh.dvd.config.CacheConfig;
import com.jbkloh.dvd.config.LimitRequest;
import com.jbkloh.dvd.config.RSAKeyProperties;
import com.jbkloh.dvd.config.RateLimiterService;
import com.jbkloh.dvd.config.SegurancaConfig;
import com.jbkloh.dvd.config.SseEmiterManager;
import com.jbkloh.dvd.repository.UsuarioRepository;
import com.jbkloh.dvd.service.AgendamentoService;
import com.jbkloh.dvd.service.PortfolioService;
import com.jbkloh.dvd.service.ServicoPrestadoService;
import com.jbkloh.dvd.service.SseService;

import jakarta.servlet.http.Cookie;

/**
 * Teste de regressão para a falha crítica encontrada na revisão de arquitetura:
 * o {@code @PreAuthorize("hasRole('ADMIN')")} do {@link AdminController} não
 * tinha efeito porque nenhuma classe declarava {@code @EnableMethodSecurity}.
 * Sem essa anotação, o Spring Security 6 ignora silenciosamente a anotação e
 * qualquer usuário autenticado (mesmo com ROLE_USER) conseguia chamar rotas
 * administrativas. Este teste garante que a autorização por papel volte a ser
 * aplicada de fato.
 */
@Import({
    SegurancaConfig.class,
    RSAKeyProperties.class,
    LimitRequest.class,
    CacheConfig.class,
    RateLimiterService.class
})
@WebMvcTest(AdminController.class)
@TestPropertySource(properties = {
    "url.frontend=http://localhost:3000",
    "RSA_PUBLIC_KEY_PATH=src/test/resources/keys/public.pem",
    "RSA_PRIVATE_KEY_PATH=src/test/resources/keys/private.pem"
})class AdminControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;


   @MockitoBean
private AgendamentoService agendamentoService;

@MockitoBean
private ServicoPrestadoService servicoPrestadoService;

@MockitoBean
private UsuarioRepository usuarioRepository;

@MockitoBean
private SseEmiterManager sseEmiterManager;

@MockitoBean
private SseService sseService;

@MockitoBean
private PortfolioService portfolioService;

    
    @Test
    void semAutenticacao_deveSerRejeitado() throws Exception {
        mockMvc.perform(get("/admin/agendamentos"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "USER")
    void usuarioComum_naoDeveAcessarRotaDeAdmin() throws Exception {
        mockMvc.perform(get("/admin/agendamentos"))
            .andExpect(status().isForbidden());
    }

    @Autowired
    private JwtEncoder jwtEncoder;

    // Pelo caminho real (cookie + filtro JWT), papel insuficiente é 403 e não
    // 401: é o que impede o frontend de tentar renovar a sessão nesse caso.
    @Test
    void usuarioComumComAccessTokenValidoEmCookie_deveReceber403() throws Exception {
        Instant agora = Instant.now();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(JwtClaimsSet.builder()
            .issuer("marieeanne-auth-server")
            .issuedAt(agora)
            .expiresAt(agora.plus(1, ChronoUnit.HOURS))
            .subject("cliente@teste.com")
            .claim("roles", List.of("ROLE_USER"))
            .build())).getTokenValue();

        mockMvc.perform(get("/admin/agendamentos").cookie(new Cookie("accessToken", token)))
            .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void admin_deveAcessarRotaDeAdmin() throws Exception {
        when(agendamentoService.retornarAgendamentos()).thenReturn(List.of());

        mockMvc.perform(get("/admin/agendamentos"))
            .andExpect(status().isOk());
    }

    private static final String AGENDAMENTO_ADMIN = """
        {"nome":"Cliente","email":"cliente@teste.com","data":"2030-01-10","horario":"10:00","servicoProdutoIds":[1,2]}
        """;

    @Test
    void semAutenticacao_naoDeveCriarAgendamentoAdmin() throws Exception {
        mockMvc.perform(post("/admin/agendamento/criar").contentType(MediaType.APPLICATION_JSON).content(AGENDAMENTO_ADMIN))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "USER")
    void usuarioComum_naoDeveCriarAgendamentoAdmin() throws Exception {
        mockMvc.perform(post("/admin/agendamento/criar").contentType(MediaType.APPLICATION_JSON).content(AGENDAMENTO_ADMIN))
            .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void admin_deveCriarAgendamento() throws Exception {
        mockMvc.perform(post("/admin/agendamento/criar").contentType(MediaType.APPLICATION_JSON).content(AGENDAMENTO_ADMIN))
            .andExpect(status().isCreated());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void admin_semEmail_deveRetornarBadRequest() throws Exception {
        mockMvc.perform(post("/admin/agendamento/criar").contentType(MediaType.APPLICATION_JSON)
                .content("{\"nome\":\"Cliente\",\"data\":\"2030-01-10\",\"horario\":\"10:00\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void admin_semItens_deveRetornarBadRequest() throws Exception {
        mockMvc.perform(post("/admin/agendamento/criar").contentType(MediaType.APPLICATION_JSON)
                .content("{\"nome\":\"Cliente\",\"email\":\"cliente@teste.com\",\"data\":\"2030-01-10\",\"horario\":\"10:00\",\"servicoProdutoIds\":[]}"))
            .andExpect(status().isBadRequest());
    }
}

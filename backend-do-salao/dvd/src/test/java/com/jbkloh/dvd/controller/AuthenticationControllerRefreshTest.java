package com.jbkloh.dvd.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jbkloh.dvd.config.CacheConfig;
import com.jbkloh.dvd.config.LimitRequest;
import com.jbkloh.dvd.config.RSAKeyProperties;
import com.jbkloh.dvd.config.RateLimitInterceptor;
import com.jbkloh.dvd.config.SegurancaConfig;
import com.jbkloh.dvd.model.PermissoesUsuarioEntity;
import com.jbkloh.dvd.model.RefreshTokenEntity;
import com.jbkloh.dvd.model.UsuarioEntity;
import com.jbkloh.dvd.repository.RefreshTokenRepository;
import com.jbkloh.dvd.repository.RoleRepository;
import com.jbkloh.dvd.repository.UsuarioRepository;
import com.jbkloh.dvd.service.AutenticationService;
import com.jbkloh.dvd.service.EmailService;
import com.jbkloh.dvd.service.OptService;
import com.jbkloh.dvd.service.TokenRefreshService;
import com.jbkloh.dvd.service.TokenService;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

import jakarta.servlet.http.Cookie;

/**
 * Exercita POST /login/refreshToken pela cadeia real do Spring Security
 * (resolver de cookie + filtro JWT) e pelos serviços reais de token; só os
 * repositórios são simulados.
 */
@Import({
    SegurancaConfig.class,
    RSAKeyProperties.class,
    LimitRequest.class,
    CacheConfig.class,
    AutenticationService.class,
    TokenService.class,
    TokenRefreshService.class
})
@WebMvcTest(AuthenticationController.class)
@TestPropertySource(properties = {
    "APPLICATION_NAME=dvd",
    "url.frontend=http://localhost:3000",
    "api.security.refresh.expiration-days=7",
    "RSA_PUBLIC_KEY_PATH=src/test/resources/keys/public.pem",
    "RSA_PRIVATE_KEY_PATH=src/test/resources/keys/private.pem"
})
class AuthenticationControllerRefreshTest {

    private static final String ROTA = "/login/refreshToken";
    private static final String EMAIL = "cliente@teste.com";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @MockitoBean
    private RefreshTokenRepository refreshTokenRepository;

    @MockitoBean
    private UsuarioRepository usuarioRepository;

    @MockitoBean
    private RoleRepository roleRepository;

    @MockitoBean
    private OptService otpService;

    @MockitoBean
    private EmailService emailService;

    // O bucket real (10 req/min por IP) tornaria a suíte instável.
    @MockitoBean
    private RateLimitInterceptor rateLimitInterceptor;

    private UsuarioEntity usuario;
    private String refreshToken;

    @BeforeEach
    void setUp() throws Exception {
        when(rateLimitInterceptor.preHandle(any(), any(), any())).thenReturn(true);

        usuario = usuario(1L, EMAIL, "ROLE_USER");
        refreshToken = UUID.randomUUID().toString();

        RefreshTokenEntity registro = new RefreshTokenEntity();
        registro.setToken(refreshToken);
        registro.setUser(usuario);
        registro.setRevogado(false);
        registro.setDataExpiracao(LocalDateTime.now().plusDays(7));

        when(refreshTokenRepository.findByToken(refreshToken)).thenReturn(Optional.of(registro));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
    }

    @Test
    void refreshValido_semAccessToken_deveEmitirNovoAccessTokenEmCookie() throws Exception {
        MvcResult result = mockMvc.perform(post(ROTA).cookie(new Cookie("refreshToken", refreshToken)))
            .andExpect(status().isNoContent())
            .andExpect(content().string(""))
            .andReturn();

        List<String> setCookies = result.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(setCookies).hasSize(2);

        String access = setCookies.stream().filter(c -> c.startsWith("accessToken=")).findFirst().orElseThrow();
        assertThat(access)
            .contains("Path=/", "Max-Age=3600", "Secure", "HttpOnly", "SameSite=None")
            .doesNotStartWith("accessToken=;");

        String apoio = setCookies.stream().filter(c -> c.startsWith("is-authenticated=")).findFirst().orElseThrow();
        assertThat(apoio).startsWith("is-authenticated=true").doesNotContain("HttpOnly");

        // Sem rotação: o refresh token não é reemitido nem substituído.
        assertThat(setCookies).noneMatch(c -> c.startsWith("refreshToken="));
        verify(refreshTokenRepository, never()).save(any());
        verify(refreshTokenRepository, never()).deleteByUserId(anyLong());
    }

    @Test
    void accessTokenExpirado_eRefreshValido_deveRenovar() throws Exception {
        mockMvc.perform(post(ROTA)
                .cookie(new Cookie("accessToken", jwt(jwtEncoder, EMAIL, true)))
                .cookie(new Cookie("refreshToken", refreshToken)))
            .andExpect(status().isNoContent())
            .andExpect(header().exists(HttpHeaders.SET_COOKIE));
    }

    @Test
    void accessTokenValido_deveRecusarComConflitoSemEmitirCookies() throws Exception {
        mockMvc.perform(post(ROTA)
                .cookie(new Cookie("accessToken", jwt(jwtEncoder, EMAIL, false)))
                .cookie(new Cookie("refreshToken", refreshToken)))
            .andExpect(status().isConflict())
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        verify(refreshTokenRepository, never()).findByToken(any());
    }

    @Test
    void semRefreshToken_deveRetornar401() throws Exception {
        mockMvc.perform(post(ROTA))
            .andExpect(status().isUnauthorized())
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void refreshInexistente_deveRetornar401() throws Exception {
        mockMvc.perform(post(ROTA).cookie(new Cookie("refreshToken", UUID.randomUUID().toString())))
            .andExpect(status().isUnauthorized())
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void refreshExpirado_deveRetornar401() throws Exception {
        RefreshTokenEntity expirado = new RefreshTokenEntity();
        expirado.setToken(refreshToken);
        expirado.setUser(usuario);
        expirado.setRevogado(false);
        expirado.setDataExpiracao(LocalDateTime.now().minusMinutes(1));
        when(refreshTokenRepository.findByToken(refreshToken)).thenReturn(Optional.of(expirado));

        mockMvc.perform(post(ROTA).cookie(new Cookie("refreshToken", refreshToken)))
            .andExpect(status().isUnauthorized())
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void accessTokenExpiradoDeOutroUsuario_deveRetornar401() throws Exception {
        mockMvc.perform(post(ROTA)
                .cookie(new Cookie("accessToken", jwt(jwtEncoder, "outro@teste.com", true)))
                .cookie(new Cookie("refreshToken", refreshToken)))
            .andExpect(status().isUnauthorized())
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void accessTokenComAssinaturaInvalida_deveRetornar401() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var par = generator.generateKeyPair();
        RSAKey jwk = new RSAKey.Builder((RSAPublicKey) par.getPublic()).privateKey((RSAPrivateKey) par.getPrivate()).build();
        JwtEncoder outroEncoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));

        mockMvc.perform(post(ROTA)
                .cookie(new Cookie("accessToken", jwt(outroEncoder, EMAIL, false)))
                .cookie(new Cookie("refreshToken", refreshToken)))
            .andExpect(status().isUnauthorized())
            .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void accessTokenExpiradoEmOutraRotaDeLogin_continuaBarradoPeloFiltro() throws Exception {
        // O ajuste do resolver vale só para /login/refreshToken.
        mockMvc.perform(post("/login/gerarcodigo")
                .cookie(new Cookie("accessToken", jwt(jwtEncoder, EMAIL, true)))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + EMAIL + "\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void loginOtp_continuaEmitindoOsTresCookies() throws Exception {
        PermissoesUsuarioEntity role = new PermissoesUsuarioEntity();
        role.setRole("ROLE_USER");
        when(roleRepository.findByRole("ROLE_USER")).thenReturn(Optional.of(role));
        when(usuarioRepository.findByEmail(EMAIL)).thenReturn(Optional.of(usuario));
        when(refreshTokenRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        MvcResult result = mockMvc.perform(post("/login/verificarcodigo")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + EMAIL + "\",\"codigo\":\"123456\"}"))
            .andExpect(status().isOk())
            .andReturn();

        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
            .anyMatch(c -> c.startsWith("accessToken=") && c.contains("HttpOnly"))
            .anyMatch(c -> c.startsWith("refreshToken=") && c.contains("HttpOnly"))
            .anyMatch(c -> c.startsWith("is-authenticated=true"));
        verify(otpService).validarCodigoOtp("123456", EMAIL);
    }

    private static String jwt(JwtEncoder encoder, String email, boolean expirado) {
        Instant emissao = expirado ? Instant.now().minus(3, ChronoUnit.HOURS) : Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer("marieeanne-auth-server")
            .issuedAt(emissao)
            .expiresAt(emissao.plus(1, ChronoUnit.HOURS))
            .subject(email)
            .claim("roles", List.of("ROLE_USER"))
            .build();
        return encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    private static UsuarioEntity usuario(Long id, String email, String role) {
        PermissoesUsuarioEntity permissao = new PermissoesUsuarioEntity();
        permissao.setRole(role);
        UsuarioEntity u = new UsuarioEntity();
        u.setId(id);
        u.setEmail(email);
        u.setPermissoes(new java.util.HashSet<>(Set.of(permissao)));
        return u;
    }
}

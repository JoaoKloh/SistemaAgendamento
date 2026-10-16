package com.jbkloh.dvd.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.BadJwtException;

import com.jbkloh.dvd.exception.AppException;
import com.jbkloh.dvd.model.PermissoesUsuarioEntity;
import com.jbkloh.dvd.model.RefreshTokenEntity;
import com.jbkloh.dvd.model.UsuarioEntity;
import com.jbkloh.dvd.repository.RoleRepository;
import com.jbkloh.dvd.repository.UsuarioRepository;

/**
 * Regras de negócio de {@link AutenticationService#renovarAccessToken}: cada
 * cenário de rejeição deve falhar sem emitir um novo access token.
 */
@ExtendWith(MockitoExtension.class)
class AutenticationServiceRefreshTest {

    private static final String EMAIL = "cliente@teste.com";

    @Mock
    private TokenService tokenService;

    @Mock
    private TokenRefreshService tokenRefreshService;

    @Mock
    private RoleRepository roleRepository;

    @Mock
    private UsuarioRepository usuarioRepository;

    @InjectMocks
    private AutenticationService service;

    private String refreshToken;
    private UsuarioEntity usuario;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        refreshToken = UUID.randomUUID().toString();
        usuario = usuario(1L, EMAIL, "ROLE_USER");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void refreshValido_deveEmitirCookiesDeAcessoSemRotacionar() {
        RefreshTokenEntity entity = registro(refreshToken, usuario);
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(entity);
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(tokenService.gerarToken(usuario)).thenReturn("novo-access");

        List<ResponseCookie> cookies = service.renovarAccessToken(refreshToken, null);

        assertThat(cookies).extracting(ResponseCookie::getName).containsExactly("accessToken", "is-authenticated");
        ResponseCookie access = cookies.get(0);
        assertThat(access.getValue()).isEqualTo("novo-access");
        assertThat(access.isHttpOnly()).isTrue();
        assertThat(access.isSecure()).isTrue();
        assertThat(access.getSameSite()).isEqualTo("None");
        assertThat(access.getPath()).isEqualTo("/");
        verify(tokenRefreshService, never()).criarRefreshToken(any());
    }

    @Test
    void deveGerarTokenComPermissoesAtuaisDoBanco() {
        UsuarioEntity desatualizado = usuario(1L, EMAIL, "ROLE_USER");
        UsuarioEntity atual = usuario(1L, EMAIL, "ROLE_ADMIN");
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, desatualizado));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(atual));
        when(tokenService.gerarToken(atual)).thenReturn("novo-access");

        service.renovarAccessToken(refreshToken, null);

        verify(tokenService).gerarToken(atual);
        verify(tokenService, never()).gerarToken(desatualizado);
    }

    @Test
    void refreshAusente_deveSerRejeitado() {
        assertUnauthorized(() -> service.renovarAccessToken(null, null));
        assertUnauthorized(() -> service.renovarAccessToken("  ", null));
        verifyNoInteractions(tokenRefreshService, tokenService);
    }

    @Test
    void refreshMalformado_ouDeOutraFinalidade_deveSerRejeitadoSemConsultarBanco() {
        assertUnauthorized(() -> service.renovarAccessToken("nao-e-um-uuid", null));
        // Um JWT de acesso no lugar do refresh token não é aceito.
        assertUnauthorized(() -> service.renovarAccessToken("eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.assinatura", null));
        verifyNoInteractions(tokenRefreshService, tokenService);
    }

    @Test
    void refreshInexistenteRevogadoOuExpirado_deveSerRejeitado() {
        for (String mensagem : List.of(
                "Refresh Token inválido ou não encontrado.",
                "Este token foi revogado.",
                "Refresh Token expirado. Faça login novamente.")) {
            doThrow(new AppException(mensagem, HttpStatus.UNAUTHORIZED))
                .when(tokenRefreshService).validarRefreshToken(refreshToken);
            assertUnauthorized(() -> service.renovarAccessToken(refreshToken, null));
        }
        verify(tokenService, never()).gerarToken(any());
    }

    @Test
    void usuarioInexistente_deveSerRejeitado() {
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, usuario));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.empty());

        assertUnauthorized(() -> service.renovarAccessToken(refreshToken, null));
        verify(tokenService, never()).gerarToken(any());
    }

    @Test
    void registroSemUsuario_deveSerRejeitado() {
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, null));

        assertUnauthorized(() -> service.renovarAccessToken(refreshToken, null));
        verify(tokenService, never()).gerarToken(any());
    }

    @Test
    void usuarioSemPermissoes_deveSerRejeitado() {
        UsuarioEntity semRoles = usuario(1L, EMAIL);
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, semRoles));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(semRoles));

        assertUnauthorized(() -> service.renovarAccessToken(refreshToken, null));
        verify(tokenService, never()).gerarToken(any());
    }

    @Test
    void accessTokenExpiradoDoMesmoUsuario_devePermitirRenovacao() {
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, usuario));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(tokenService.extrairSubjectIgnorandoExpiracao("access-expirado")).thenReturn(EMAIL);
        when(tokenService.gerarToken(usuario)).thenReturn("novo-access");

        assertThat(service.renovarAccessToken(refreshToken, "access-expirado")).hasSize(2);
    }

    @Test
    void refreshDeOutroUsuario_deveSerRejeitado() {
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, usuario));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(tokenService.extrairSubjectIgnorandoExpiracao("access-de-outro")).thenReturn("outro@teste.com");

        assertUnauthorized(() -> service.renovarAccessToken(refreshToken, "access-de-outro"));
        verify(tokenService, never()).gerarToken(any());
    }

    @Test
    void accessTokenComAssinaturaInvalida_deveSerRejeitado() {
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, usuario));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(tokenService.extrairSubjectIgnorandoExpiracao(anyString())).thenThrow(new BadJwtException("assinatura"));

        assertUnauthorized(() -> service.renovarAccessToken(refreshToken, "forjado"));
        verify(tokenService, never()).gerarToken(any());
    }

    @Test
    void comAutenticacaoRealNoContexto_deveRecusarSemGerarToken() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(EMAIL, null, AuthorityUtils.createAuthorityList("ROLE_USER")));

        assertThatThrownBy(() -> service.renovarAccessToken(refreshToken, null))
            .isInstanceOf(AppException.class)
            .extracting(e -> ((AppException) e).getHttpStatus())
            .isEqualTo(HttpStatus.CONFLICT);
        verifyNoInteractions(tokenRefreshService, tokenService);
    }

    @Test
    void comContextoAnonimo_deveProsseguirComValidacao() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
            "chave", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, usuario));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(tokenService.gerarToken(usuario)).thenReturn("novo-access");

        assertThat(service.renovarAccessToken(refreshToken, null)).hasSize(2);
    }

    @Test
    void comAutenticacaoNaoConfirmada_deveProsseguirComValidacao() {
        // Token de autenticação ainda não autenticado (isAuthenticated=false).
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(EMAIL, null));
        when(tokenRefreshService.validarRefreshToken(refreshToken)).thenReturn(registro(refreshToken, usuario));
        when(usuarioRepository.findById(1L)).thenReturn(Optional.of(usuario));
        when(tokenService.gerarToken(usuario)).thenReturn("novo-access");

        assertThat(service.renovarAccessToken(refreshToken, null)).hasSize(2);
    }

    private static void assertUnauthorized(org.assertj.core.api.ThrowableAssert.ThrowingCallable chamada) {
        assertThatThrownBy(chamada)
            .isInstanceOf(AppException.class)
            .extracting(e -> ((AppException) e).getHttpStatus())
            .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static UsuarioEntity usuario(Long id, String email, String... roles) {
        UsuarioEntity u = new UsuarioEntity();
        u.setId(id);
        u.setEmail(email);
        Set<PermissoesUsuarioEntity> permissoes = new java.util.HashSet<>();
        for (String role : roles) {
            PermissoesUsuarioEntity p = new PermissoesUsuarioEntity();
            p.setRole(role);
            permissoes.add(p);
        }
        u.setPermissoes(permissoes);
        return u;
    }

    private static RefreshTokenEntity registro(String token, UsuarioEntity usuario) {
        RefreshTokenEntity entity = new RefreshTokenEntity();
        entity.setToken(token);
        entity.setUser(usuario);
        entity.setDataExpiracao(java.time.LocalDateTime.now().plusDays(1));
        entity.setRevogado(false);
        return entity;
    }
}

package com.jbkloh.dvd.service;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jbkloh.dvd.dto.response.TokenResponseDTO;
import com.jbkloh.dvd.exception.AppException;
import com.jbkloh.dvd.model.PermissoesUsuarioEntity;
import com.jbkloh.dvd.model.RefreshTokenEntity;
import com.jbkloh.dvd.model.UsuarioEntity;
import com.jbkloh.dvd.repository.RoleRepository;
import com.jbkloh.dvd.repository.UsuarioRepository;


import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AutenticationService {

    private static final AuthenticationTrustResolver TRUST_RESOLVER = new AuthenticationTrustResolverImpl();

    private final TokenService tokenService;
    private final TokenRefreshService tokenRefreshService;
    private final RoleRepository roleRepository;
    private final UsuarioRepository usuarioRepository;

    @Transactional
    public UsuarioEntity getUserOrCreate(String email){
        PermissoesUsuarioEntity rolePadrao = roleRepository.findByRole("ROLE_USER")
                    .orElseGet(() -> {
                        PermissoesUsuarioEntity novaRole = new PermissoesUsuarioEntity();
                        novaRole.setRole("ROLE_USER");
                        return roleRepository.save(novaRole);
                    });
        Set<PermissoesUsuarioEntity> permissoes = new HashSet<>();
        permissoes.add(rolePadrao);
        return usuarioRepository.findByEmail(email)
            .orElseGet(() -> {
                UsuarioEntity newUser = new UsuarioEntity();
                newUser.setEmail(email);
                newUser.setPermissoes(permissoes);
                return usuarioRepository.save(newUser);
            });
    }

    @Transactional
    public TokenResponseDTO refreshToken(String refreshToken) {
        RefreshTokenEntity refreshTokenEntity = tokenRefreshService.validarRefreshToken(refreshToken);
        UsuarioEntity user = refreshTokenEntity.getUser();

        String novoAccessToken = tokenService.gerarToken(user);
        var novoRefreshToken = tokenRefreshService.criarRefreshToken(user);

        return new TokenResponseDTO(novoAccessToken, novoRefreshToken.getToken(), "Bearer");
    }

    /**
     * Emite um novo access token a partir do refresh token do cookie.
     *
     * Não há rotação: o refresh token mantém a expiração definida no login,
     * então a sessão não se estende indefinidamente e abas concorrentes não
     * invalidam umas às outras (só existe um refresh token por usuário).
     *
     * Sem @Transactional de propósito: validarRefreshToken roda na própria
     * transação, assim a remoção de um token expirado é efetivada mesmo
     * quando a renovação é rejeitada.
     */
    public List<ResponseCookie> renovarAccessToken(String refreshTokenStr, String accessTokenAtual) {
        if (possuiAutenticacaoValida()) {
            throw new AppException("A sessão atual ainda é válida; renovação não necessária.", HttpStatus.CONFLICT);
        }

        if (!formatoRefreshTokenValido(refreshTokenStr)) {
            throw new AppException("Refresh Token ausente ou inválido.", HttpStatus.UNAUTHORIZED);
        }

        RefreshTokenEntity refreshTokenEntity = tokenRefreshService.validarRefreshToken(refreshTokenStr);

        // Recarrega o usuário para gerar o token com as permissões atuais do
        // banco, e não com o que estava no registro/JWT anterior.
        UsuarioEntity usuario = Optional.ofNullable(refreshTokenEntity.getUser())
            .map(UsuarioEntity::getId)
            .flatMap(usuarioRepository::findById)
            .filter(u -> u.getEmail() != null && u.getPermissoes() != null && !u.getPermissoes().isEmpty())
            .orElseThrow(() -> new AppException("Usuário não elegível para renovação.", HttpStatus.UNAUTHORIZED));

        if (accessTokenAtual != null && !accessTokenAtual.isBlank()) {
            validarDonoDoAccessToken(accessTokenAtual, usuario);
        }

        return List.of(gerarCookieToken(usuario), gerarCookieApoioAutenticacao());
    }

    // O filtro JWT só deixa uma autenticação real no contexto quando o access
    // token é válido; anônimo ou não autenticado não bloqueiam a renovação.
    private boolean possuiAutenticacaoValida() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null
            && authentication.isAuthenticated()
            && !TRUST_RESOLVER.isAnonymous(authentication);
    }

    // Refresh tokens são UUIDs (ver TokenRefreshService); qualquer outro
    // formato, como um JWT de acesso, é rejeitado sem consultar o banco.
    private boolean formatoRefreshTokenValido(String refreshTokenStr) {
        if (refreshTokenStr == null || refreshTokenStr.isBlank()) {
            return false;
        }
        try {
            return UUID.fromString(refreshTokenStr).toString().equals(refreshTokenStr);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // Se o navegador ainda enviou o access token expirado, ele precisa ter
    // assinatura válida e pertencer ao mesmo dono do refresh token.
    private void validarDonoDoAccessToken(String accessToken, UsuarioEntity usuario) {
        String subject;
        try {
            subject = tokenService.extrairSubjectIgnorandoExpiracao(accessToken);
        } catch (JwtException e) {
            throw new AppException("Access Token inválido.", HttpStatus.UNAUTHORIZED);
        }
        if (subject == null || !subject.equalsIgnoreCase(usuario.getEmail())) {
            throw new AppException("Refresh Token não corresponde ao usuário da sessão.", HttpStatus.UNAUTHORIZED);
        }
    }

    @Transactional
    public void logout(String refreshTokenStr) {
        if (refreshTokenStr == null || refreshTokenStr.isEmpty()) {
            throw new AppException("Refresh Token inválido", HttpStatus.BAD_REQUEST);
        }
        tokenRefreshService.deletarPeloToken(refreshTokenStr);
    }

    public UsuarioEntity getUser(String email){
        return usuarioRepository.findByEmail(email)
            .orElseThrow(()-> new AppException("Não foi possível encontrar o usuario pelo email inserido.", HttpStatus.NOT_FOUND));
    }

    public ResponseCookie gerarCookieToken(UsuarioEntity usuario) {
        String token = tokenService.gerarToken(usuario);
        return ResponseCookie.from("accessToken", token)
            .httpOnly(true)                     
            .secure(true)                      
            .path("/")          
            .sameSite("None")  
            .maxAge(Duration.ofHours(1))           
            .build();
    }
    public ResponseCookie gerarCookieRefresh(UsuarioEntity usuario) {
        var refreshToken = tokenRefreshService.criarRefreshToken(usuario);
        return ResponseCookie.from("refreshToken", refreshToken.getToken())
            .httpOnly(true)
            .secure(true)            
            .path("/")
            .sameSite("None")
            .maxAge(Duration.ofDays(7))  
            .build();
    }
    public ResponseCookie gerarCookieApoioAutenticacao() {
    return ResponseCookie.from("is-authenticated", "true")
        .httpOnly(false)     
        .secure(true)       
        .path("/")
        .sameSite("None")
        .maxAge(Duration.ofHours(1))
        .build();
    }
    public List<ResponseCookie> limparCookiesLogout() {
        return List.of(
            criarCookieLimpo("accessToken", true),
            criarCookieLimpo("refreshToken", true),
            criarCookieLimpo("is-authenticated", false)
        );
    }

    private ResponseCookie criarCookieLimpo(String nome, boolean httpOnly) {
    return ResponseCookie.from(nome, "")
        .path("/")
        .httpOnly(httpOnly)
        .secure(true)
        .sameSite("None")
        .maxAge(0) 
        .build();
    }
}
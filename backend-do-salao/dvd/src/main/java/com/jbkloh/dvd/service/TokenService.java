package com.jbkloh.dvd.service;


import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Service;

import com.jbkloh.dvd.config.RSAKeyProperties;
import com.jbkloh.dvd.model.UsuarioEntity;

@Service
public class TokenService {

    private static final String ISSUER = "marieeanne-auth-server";

    private final JwtEncoder jwtEncoder;
    private final JwtDecoder jwtDecoder;

    // Mesmo par de chaves do decoder principal, mas sem o validador de
    // tempo: usado apenas na renovação para confirmar a assinatura e o dono
    // de um access token já expirado. Nunca serve para autenticar requisições.
    private final NimbusJwtDecoder decoderIgnorandoExpiracao;

    public TokenService(JwtEncoder jwtEncoder, JwtDecoder jwtDecoder, RSAKeyProperties keys) {
        this.jwtEncoder = jwtEncoder;
        this.jwtDecoder = jwtDecoder;
        this.decoderIgnorandoExpiracao = NimbusJwtDecoder.withPublicKey(keys.getPublicKey()).build();
        this.decoderIgnorandoExpiracao.setJwtValidator(new JwtIssuerValidator(ISSUER));
    }

    public String extrairSubject(String token) {
        return jwtDecoder.decode(token).getSubject();
    }

    /**
     * Valida assinatura e emissor do access token, aceitando-o mesmo expirado.
     * Lança {@link org.springframework.security.oauth2.jwt.JwtException} se o
     * token estiver malformado, assinado por outra chave ou de outro emissor.
     */
    public String extrairSubjectIgnorandoExpiracao(String token) {
        return decoderIgnorandoExpiracao.decode(token).getSubject();
    }

    public String gerarToken(UsuarioEntity user) {
        return criarToken(user.getEmail(), user.getAuthorities());
    }

    public String criarToken(String email, Collection<? extends GrantedAuthority> authorities) {
        Instant agora = Instant.now();
        Instant expiracao = agora.plus(1, ChronoUnit.HOURS); 

        List<String> roles = authorities.stream()
                        .map(GrantedAuthority::getAuthority)
                        .distinct()
                        .collect(Collectors.toList());
                        
        JwtClaimsSet claims = JwtClaimsSet.builder()
                            .issuer(ISSUER)
                            .issuedAt(agora)
                            .expiresAt(expiracao)
                            .subject(email)
                            .claim("roles", roles) 
                            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }
    }

package com.jbkloh.dvd.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.jbkloh.dvd.config.RSAKeyProperties;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/**
 * Usa as chaves reais de src/test/resources para garantir que a validação
 * ignorando expiração ainda exige assinatura e emissor corretos.
 */
class TokenServiceTest {

    private RSAKeyProperties keys;
    private JwtEncoder encoder;
    private TokenService tokenService;

    @BeforeEach
    void setUp() throws Exception {
        keys = new RSAKeyProperties("src/test/resources/keys/public.pem", "src/test/resources/keys/private.pem");
        encoder = encoder(keys.getPublicKey(), keys.getPrivateKey());
        tokenService = new TokenService(encoder, NimbusJwtDecoder.withPublicKey(keys.getPublicKey()).build(), keys);
    }

    @Test
    void tokenExpiradoComAssinaturaValida_deveRetornarSubject() {
        String expirado = token(encoder, "marieeanne-auth-server", Instant.now().minus(2, ChronoUnit.HOURS));

        assertThat(tokenService.extrairSubjectIgnorandoExpiracao(expirado)).isEqualTo("cliente@teste.com");
        // O decoder normal continua recusando o mesmo token.
        assertThatThrownBy(() -> tokenService.extrairSubject(expirado)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenAssinadoPorOutraChave_deveSerRejeitado() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var outroPar = generator.generateKeyPair();
        JwtEncoder outroEncoder = encoder((RSAPublicKey) outroPar.getPublic(), (RSAPrivateKey) outroPar.getPrivate());

        String forjado = token(outroEncoder, "marieeanne-auth-server", Instant.now());

        assertThatThrownBy(() -> tokenService.extrairSubjectIgnorandoExpiracao(forjado)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenDeOutroEmissor_deveSerRejeitado() {
        String outroEmissor = token(encoder, "outro-emissor", Instant.now());

        assertThatThrownBy(() -> tokenService.extrairSubjectIgnorandoExpiracao(outroEmissor)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenMalformado_deveSerRejeitado() {
        assertThatThrownBy(() -> tokenService.extrairSubjectIgnorandoExpiracao("nao.e.jwt")).isInstanceOf(JwtException.class);
    }

    private static JwtEncoder encoder(RSAPublicKey publicKey, RSAPrivateKey privateKey) {
        RSAKey jwk = new RSAKey.Builder(publicKey).privateKey(privateKey).build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
    }

    private static String token(JwtEncoder encoder, String issuer, Instant emissao) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(issuer)
            .issuedAt(emissao)
            .expiresAt(emissao.plus(1, ChronoUnit.HOURS))
            .subject("cliente@teste.com")
            .claim("roles", List.of("ROLE_USER"))
            .build();
        return encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }
}

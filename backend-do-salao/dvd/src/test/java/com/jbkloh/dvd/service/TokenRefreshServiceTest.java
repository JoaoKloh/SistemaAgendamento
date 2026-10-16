package com.jbkloh.dvd.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import com.jbkloh.dvd.exception.AppException;
import com.jbkloh.dvd.model.RefreshTokenEntity;
import com.jbkloh.dvd.repository.RefreshTokenRepository;

@ExtendWith(MockitoExtension.class)
class TokenRefreshServiceTest {

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @InjectMocks
    private TokenRefreshService service;

    @Test
    void tokenValido_deveSerRetornado() {
        RefreshTokenEntity entity = registro(false, LocalDateTime.now().plusDays(1));
        when(refreshTokenRepository.findByToken("abc")).thenReturn(Optional.of(entity));

        assertThat(service.validarRefreshToken("abc")).isSameAs(entity);
    }

    @Test
    void tokenInexistente_deveSerRejeitado() {
        when(refreshTokenRepository.findByToken("abc")).thenReturn(Optional.empty());

        assertUnauthorized("abc");
    }

    @Test
    void tokenRevogado_deveSerRejeitado() {
        RefreshTokenEntity entity = registro(true, LocalDateTime.now().plusDays(1));
        when(refreshTokenRepository.findByToken("abc")).thenReturn(Optional.of(entity));

        assertUnauthorized("abc");
        verify(refreshTokenRepository, never()).delete(entity);
    }

    @Test
    void tokenExpirado_deveSerRejeitadoERemovido() {
        RefreshTokenEntity entity = registro(false, LocalDateTime.now().minusMinutes(1));
        when(refreshTokenRepository.findByToken("abc")).thenReturn(Optional.of(entity));

        assertUnauthorized("abc");
        verify(refreshTokenRepository).delete(entity);
    }

    private void assertUnauthorized(String token) {
        assertThatThrownBy(() -> service.validarRefreshToken(token))
            .isInstanceOf(AppException.class)
            .extracting(e -> ((AppException) e).getHttpStatus())
            .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static RefreshTokenEntity registro(boolean revogado, LocalDateTime expiracao) {
        RefreshTokenEntity entity = new RefreshTokenEntity();
        entity.setToken("abc");
        entity.setRevogado(revogado);
        entity.setDataExpiracao(expiracao);
        return entity;
    }
}

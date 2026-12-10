package services.publix;

import configuration.common.AiProvider;
import configuration.common.AiProxyConfigurationResolver;
import daos.common.StudyResultDao;
import exceptions.common.InternalServerErrorException;
import general.common.JpaTransactions;
import jakarta.persistence.PersistenceException;
import models.common.StudyResult;
import org.junit.Test;
import testutils.publix.JPAMocker;

import java.util.Optional;

import static general.common.ApiEnvelope.ErrorCode.AI_PROXY_ERROR;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AiProxyServiceTest {

    @Test
    public void translatesConfigurationFailuresWithoutExposingTheirDetails() {
        var results = mock(StudyResultDao.class);
        var transactions = mock(JpaTransactions.class);
        var resolver = mock(AiProxyConfigurationResolver.class);
        JPAMocker.mockTransactions(null, transactions);
        var service = new AiProxyService(results, transactions, resolver, mock(services.common.StudyResultUsageService.class));
        var result = new StudyResult();
        when(results.findByUuid("run")).thenReturn(Optional.of(result));
        when(resolver.resolve(result.getStudy(), AiProvider.OPENAI))
                .thenThrow(new IllegalStateException("sensitive details"));

        var error = assertThrows(InternalServerErrorException.class,
                () -> service.resolveConfiguration("run", AiProvider.OPENAI));
        assertEquals(AI_PROXY_ERROR, error.getErrorCode());
        assertEquals(500, error.getHttpStatus());
        assertEquals("AI proxy configuration unavailable", error.getMessage());
        assertNull(error.getCause());

        when(results.findByUuid("run")).thenThrow(new PersistenceException("database details"));
        assertEquals(AI_PROXY_ERROR, assertThrows(InternalServerErrorException.class,
                () -> service.resolveConfiguration("run", AiProvider.OPENAI)).getErrorCode());

        doReturn(Optional.empty()).when(results).findByUuid("run");
        assertThrows(InternalServerErrorException.class,
                () -> service.resolveConfiguration("run", AiProvider.OPENAI));
    }
}

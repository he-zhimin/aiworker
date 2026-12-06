package com.aiworker.cost;

import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.cost.repository.PriceVersionMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PriceVersionServiceTest {

    @Mock PriceVersionMapper mapper;
    @InjectMocks PriceVersionService service;

    @Test
    void resolveQueriesActiveWindowCoveringInstant() {
        when(mapper.selectOne(any())).thenReturn(version(2L,
                "2026-03-01T00:00:00Z", null));

        var resolved = service.resolve("dashscope", "qwen-max",
                Instant.parse("2026-03-15T00:00:00Z"));

        assertEquals(2L, resolved.orElseThrow().getId());
        ArgumentCaptor<Wrapper<PriceVersionEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        org.mockito.Mockito.verify(mapper).selectOne(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("effective_from") && sql.contains("effective_to"), sql);
    }

    @Test
    void resolveReturnsEmptyWhenNoWindowCoversInstant() {
        when(mapper.selectOne(any())).thenReturn(null);

        assertTrue(service.resolve("dashscope", "qwen-max",
                Instant.parse("2026-06-01T00:00:00Z")).isEmpty());
    }

    @Test
    void resolveRejectsBlankProviderWithActualValue() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.resolve(" ", "qwen-max", Instant.now()));

        assertTrue(ex.getMessage().contains("provider="), ex.getMessage());
    }

    @Test
    void overlappingEffectiveWindowsAreRejectedOnCreate() {
        when(mapper.selectList(any())).thenReturn(List.of(version(1L,
                "2026-01-01T00:00:00Z", "2026-04-01T00:00:00Z")));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(draft("2026-03-01T00:00:00Z", null)));

        assertTrue(ex.getMessage().contains("overlaps"), ex.getMessage());
        assertTrue(ex.getMessage().contains("provider=dashscope"), ex.getMessage());
        assertTrue(ex.getMessage().contains("model=qwen-max"), ex.getMessage());
    }

    @Test
    void adjacentWindowDoesNotOverlap() {
        when(mapper.selectList(any())).thenReturn(List.of(version(1L,
                "2026-01-01T00:00:00Z", "2026-03-01T00:00:00Z")));

        var created = service.create(draft("2026-03-01T00:00:00Z", null));

        assertEquals("dashscope", created.getProvider());
        assertEquals(0, created.getDeleted());
        assertTrue(created.getEnabled());
    }

    @Test
    void invalidPriceIsRejectedWithFieldName() {
        PriceVersionDraft bad = new PriceVersionDraft("dashscope", "qwen-max", "CNY",
                new BigDecimal("-1"), BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, Instant.parse("2026-01-01T00:00:00Z"), null, true, null);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.create(bad));

        assertTrue(ex.getMessage().contains("inputPricePerM=-1"), ex.getMessage());
    }

    private PriceVersionDraft draft(String from, String to) {
        return new PriceVersionDraft("dashscope", "qwen-max", "CNY",
                new BigDecimal("2.4"), new BigDecimal("9.6"), new BigDecimal("0.6"),
                new BigDecimal("3.0"), new BigDecimal("1.2"),
                Instant.parse(from), to == null ? null : Instant.parse(to), true, null);
    }

    private static PriceVersionEntity version(long id, String from, String to) {
        PriceVersionEntity v = new PriceVersionEntity();
        v.setId(id);
        v.setProvider("dashscope");
        v.setModel("qwen-max");
        v.setCurrency("CNY");
        v.setEffectiveFrom(Instant.parse(from));
        v.setEffectiveTo(to == null ? null : Instant.parse(to));
        v.setEnabled(true);
        v.setDeleted(0);
        return v;
    }
}

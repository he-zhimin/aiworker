package com.aiworker.common.db;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SlowQueryLoggingInterceptorTest {

    private static Invocation invocation(Executor executor, MappedStatement ms) throws Exception {
        return new Invocation(
                executor,
                Executor.class.getMethod("query",
                        MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class),
                new Object[]{ms, null, RowBounds.DEFAULT, null});
    }

    @Test
    void passesThroughWhenDisabled() throws Throwable {
        Executor executor = mock(Executor.class);
        List<Object> rows = List.of("row");
        when(executor.query(any(MappedStatement.class), any(), any(RowBounds.class), any()))
                .thenReturn(rows);

        Object result = new SlowQueryLoggingInterceptor(0).intercept(invocation(executor, mock(MappedStatement.class)));

        assertSame(rows, result);
    }

    @Test
    void slowPathSurvivesBoundSqlFailure() throws Throwable {
        Executor executor = mock(Executor.class);
        MappedStatement ms = mock(MappedStatement.class);
        when(ms.getId()).thenReturn("com.example.Mapper.slowQuery");
        when(ms.getBoundSql(any())).thenThrow(new IllegalStateException("boom"));
        List<Object> rows = List.of("row");
        when(executor.query(any(MappedStatement.class), any(), any(RowBounds.class), any()))
                .thenReturn(rows);

        Object result = new SlowQueryLoggingInterceptor(1).intercept(invocation(executor, ms));

        assertSame(rows, result);
    }
}
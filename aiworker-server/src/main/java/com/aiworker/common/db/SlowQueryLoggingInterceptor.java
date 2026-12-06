package com.aiworker.common.db;

import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 慢 SQL 日志：只记录语句 id + 单行 SQL 摘要，不记录参数（防敏感信息落盘）。
 * 阈值通过 {@code aiworker.db.slow-query-ms} 配置，<=0 关闭。
 */
@Slf4j
@Component
@Intercepts({
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class,
                        CacheKey.class, org.apache.ibatis.mapping.BoundSql.class})
})
public class SlowQueryLoggingInterceptor implements Interceptor {

    private static final int MAX_SQL_LENGTH = 500;

    private final long thresholdMs;

    public SlowQueryLoggingInterceptor(@Value("${aiworker.db.slow-query-ms:500}") long thresholdMs) {
        this.thresholdMs = thresholdMs;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        long start = System.nanoTime();
        try {
            return invocation.proceed();
        } finally {
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            if (thresholdMs > 0 && elapsedMs >= thresholdMs) {
                logSlow(invocation, elapsedMs);
            }
        }
    }

    private void logSlow(Invocation invocation, long elapsedMs) {
        Object[] args = invocation.getArgs();
        MappedStatement ms = (MappedStatement) args[0];
        String sql = "";
        try {
            Object parameter = args.length > 1 ? args[1] : null;
            sql = ms.getBoundSql(parameter).getSql().replaceAll("\\s+", " ").trim();
            if (sql.length() > MAX_SQL_LENGTH) {
                sql = sql.substring(0, MAX_SQL_LENGTH) + "…";
            }
        } catch (Exception ignored) {
            // 慢日志不能因取 SQL 失败而影响业务
        }
        log.warn("[SLOW-SQL] {} took {}ms (threshold {}ms) sql={}",
                ms.getId(), elapsedMs, thresholdMs, sql);
    }
}
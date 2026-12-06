package com.aiworker.workspace.conversation;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import com.aiworker.workspace.conversation.model.MessageEntity;
import com.aiworker.workspace.conversation.repository.MessageMapper;
import com.aiworker.workspace.conversation.vo.TokenUsageSummaryVO;
import com.aiworker.workspace.conversation.vo.TokenUsageSummaryVO.DateUsageItem;
import com.aiworker.workspace.conversation.vo.TokenUsageSummaryVO.ModelUsageItem;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

/**
 * Token Usage 统计服务
 *
 * <p>聚合在 SQL 层完成（GROUP BY runtime_provider/runtime_model 与 usage_date），
 * 不再把时间窗内的全部 assistant 消息拉进内存。时间下界由调用方传入，
 * 缺省最近 30 天。
 *
 * @author aiworker Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenUsageService {

    private final MessageMapper messageMapper;

    /**
     * 查询指定时间范围内的 token 使用汇总
     */
    public TokenUsageSummaryVO getSummary(LocalDate startDate, LocalDate endDate,
                                          String modelName, String providerId) {
        // 自动交换
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            LocalDate tmp = startDate;
            startDate = endDate;
            endDate = tmp;
        }

        // 默认值
        if (endDate == null) endDate = LocalDate.now();
        if (startDate == null) startDate = endDate.minusDays(30);

        LocalDateTime startTime = startDate.atStartOfDay();
        LocalDateTime endTime = endDate.atTime(LocalTime.MAX);

        List<Map<String, Object>> modelRows = messageMapper.selectMaps(
                aggregateWrapper(startTime, endTime, modelName, providerId)
                        .select(
                                "runtime_provider",
                                "runtime_model",
                                "COALESCE(SUM(prompt_tokens),0) AS prompt_sum",
                                "COALESCE(SUM(completion_tokens),0) AS completion_sum",
                                "COALESCE(SUM(cache_read_tokens),0) AS cache_read_sum",
                                "COALESCE(SUM(cache_write_tokens),0) AS cache_write_sum",
                                "COALESCE(SUM(reasoning_tokens),0) AS reasoning_sum",
                                "COUNT(*) AS msg_count")
                        .groupBy("runtime_provider", "runtime_model"));

        List<Map<String, Object>> dateRows = messageMapper.selectMaps(
                aggregateWrapper(startTime, endTime, modelName, providerId)
                        .select(
                                "CAST(create_time AS DATE) AS usage_date",
                                "COALESCE(SUM(prompt_tokens),0) AS prompt_sum",
                                "COALESCE(SUM(completion_tokens),0) AS completion_sum",
                                "COUNT(*) AS msg_count")
                        .groupBy("CAST(create_time AS DATE)"));

        return buildSummary(modelRows, dateRows);
    }

    private QueryWrapper<MessageEntity> aggregateWrapper(LocalDateTime startTime, LocalDateTime endTime,
                                                         String modelName, String providerId) {
        QueryWrapper<MessageEntity> wrapper = new QueryWrapper<MessageEntity>()
                .eq("role", "assistant")
                .ge("create_time", startTime)
                .le("create_time", endTime)
                .eq("deleted", 0)
                .and(w -> w
                        .isNotNull("token_usage")
                        .or()
                        .gt("prompt_tokens", 0)
                        .or()
                        .gt("completion_tokens", 0));
        if (modelName != null && !modelName.isBlank()) {
            wrapper.eq("runtime_model", modelName);
        }
        if (providerId != null && !providerId.isBlank()) {
            wrapper.eq("runtime_provider", providerId);
        }
        return wrapper;
    }

    private TokenUsageSummaryVO buildSummary(List<Map<String, Object>> modelRows,
                                             List<Map<String, Object>> dateRows) {
        TokenUsageSummaryVO vo = new TokenUsageSummaryVO();

        long totalPrompt = 0;
        long totalCompletion = 0;
        long totalCacheRead = 0;
        long totalCacheWrite = 0;
        long totalReasoning = 0;
        long totalMessages = 0;

        List<ModelUsageItem> byModel = new ArrayList<>();
        for (Map<String, Object> row : modelRows) {
            String provider = asString(pick(row, "runtime_provider"), "");
            String model = asString(pick(row, "runtime_model"), "unknown");
            long prompt = asLong(pick(row, "prompt_sum"));
            long completion = asLong(pick(row, "completion_sum"));
            long count = asLong(pick(row, "msg_count"));

            ModelUsageItem item = new ModelUsageItem();
            item.setRuntimeProvider(provider);
            item.setRuntimeModel(model);
            item.setPromptTokens(prompt);
            item.setCompletionTokens(completion);
            item.setMessageCount(count);
            byModel.add(item);

            totalPrompt += prompt;
            totalCompletion += completion;
            totalCacheRead += asLong(pick(row, "cache_read_sum"));
            totalCacheWrite += asLong(pick(row, "cache_write_sum"));
            totalReasoning += asLong(pick(row, "reasoning_sum"));
            totalMessages += count;
        }
        byModel.sort(Comparator
                .comparing(ModelUsageItem::getRuntimeProvider)
                .thenComparing(ModelUsageItem::getRuntimeModel));

        List<DateUsageItem> byDate = new ArrayList<>();
        for (Map<String, Object> row : dateRows) {
            DateUsageItem item = new DateUsageItem();
            item.setDate(asDateString(pick(row, "usage_date")));
            item.setPromptTokens(asLong(pick(row, "prompt_sum")));
            item.setCompletionTokens(asLong(pick(row, "completion_sum")));
            item.setMessageCount(asLong(pick(row, "msg_count")));
            byDate.add(item);
        }
        byDate.sort(Comparator.comparing(DateUsageItem::getDate));

        vo.setTotalPromptTokens(totalPrompt);
        vo.setTotalCompletionTokens(totalCompletion);
        vo.setTotalCacheReadTokens(totalCacheRead);
        vo.setTotalCacheWriteTokens(totalCacheWrite);
        vo.setTotalReasoningTokens(totalReasoning);
        vo.setTotalMessages(totalMessages);
        vo.setByModel(byModel);
        vo.setByDate(byDate);
        return vo;
    }

    /** 不同数据库返回的列标签大小写不一致（H2 常见全大写），按名不区分大小写取值。 */
    private static Object pick(Map<String, Object> row, String key) {
        if (row == null) return null;
        Object direct = row.get(key);
        if (direct != null) return direct;
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }

    private static long asLong(Object value) {
        if (value instanceof Number n) return n.longValue();
        if (value instanceof byte[] bytes) {
            try {
                return Long.parseLong(new String(bytes).trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        if (value == null) return 0L;
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static String asString(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static String asDateString(Object value) {
        if (value == null) return "unknown";
        if (value instanceof java.time.LocalDate d) return d.toString();
        if (value instanceof java.time.LocalDateTime dt) return dt.toLocalDate().toString();
        if (value instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().toLocalDate().toString();
        String s = String.valueOf(value);
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }
}
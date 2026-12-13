package com.aiworker.workspace.conversation;

import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 服务启动时清理残留的 {@code stream_status=running}。
 *
 * <p>流式运行态只存在于当前进程内存（StreamTracker）。进程被重启或杀掉后，
 * 数据库里仍会保留 running；前端 {@code GET /conversations/{id}/status}
 * 回退到该持久化状态，就会一直认为会话仍在生成，表现为打开/切换会话时
 * 长时间「思考中」、切换员工后又被拉回运行中的旧会话。
 * 启动瞬间进程内必然没有任何活跃 run，因此可安全地把所有 running 归一为 idle。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaleStreamStatusRecovery {

    private final ConversationMapper conversationMapper;

    @EventListener(ApplicationReadyEvent.class)
    public void resetStaleRunningStatus() {
        int updated = conversationMapper.update(null, new LambdaUpdateWrapper<ConversationEntity>()
                .eq(ConversationEntity::getStreamStatus, "running")
                .set(ConversationEntity::getStreamStatus, "idle")
                .set(ConversationEntity::getUpdateTime, LocalDateTime.now()));
        if (updated > 0) {
            log.warn("[conversation] reset {} stale stream_status=running rows to idle after restart", updated);
        }
    }
}

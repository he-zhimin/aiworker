package com.aiworker.workflow.quality;

import java.util.List;

/**
 * 只读端口：按 run 反查关联的需求交付，供 {@code mr} 质量门禁判断是否全部合入。
 * 由需求交付模块实现，门禁模块不反向依赖需求表结构。
 */
public interface RunDeliveryPort {

    List<DeliveryState> deliveriesForRun(long workspaceId, long runId);

    record DeliveryState(long deliveryId, String provider, Integer prNumber, String state, boolean merged) {
    }
}

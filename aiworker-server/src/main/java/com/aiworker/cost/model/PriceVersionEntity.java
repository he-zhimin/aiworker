package com.aiworker.cost.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One immutable price window for a provider/model pair. Prices are quoted
 * per one million tokens; the effective window is half-open
 * [effectiveFrom, effectiveTo) and windows for the same pair must not
 * overlap, so a usage timestamp resolves to at most one version.
 */
@Data
@TableName("aiworker_model_price_version")
public class PriceVersionEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String provider;
    private String model;
    private String currency;
    private BigDecimal inputPricePerM;
    private BigDecimal outputPricePerM;
    private BigDecimal cacheReadPricePerM;
    private BigDecimal cacheWritePricePerM;
    private BigDecimal reasoningPricePerM;
    private Instant effectiveFrom;
    private Instant effectiveTo;
    private Boolean enabled;
    private String note;
    private Long createdBy;
    private Instant createTime;
    private Instant updateTime;

    @TableLogic
    private Integer deleted;
}

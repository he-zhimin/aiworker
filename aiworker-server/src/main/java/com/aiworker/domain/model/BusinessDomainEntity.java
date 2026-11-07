package com.aiworker.domain.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("aiworker_business_domain")
public class BusinessDomainEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    private String slug;
    private String description;
    private Long workspaceId;
    private Long codeKbId;
    private Long requirementKbId;
    private String gitRepoUrl;
    private String baseBranch;
    private Integer concurrency;
    private BigDecimal unitPricePerM;
    private Integer enabled;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private Integer deleted;
}
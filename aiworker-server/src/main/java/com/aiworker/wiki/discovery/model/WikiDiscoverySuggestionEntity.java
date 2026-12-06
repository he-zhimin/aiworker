package com.aiworker.wiki.discovery.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * A reviewable SOP/tool/warning suggestion discovered from a raw material.
 * Nothing becomes executable until a human confirms it.
 */
@Data
@TableName("aiworker_wiki_discovery_suggestion")
public class WikiDiscoverySuggestionEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long workspaceId;

    private Long kbId;

    private Long rawId;

    /** sop | tool | warning */
    private String suggestionType;

    private String title;

    /** pending | confirmed | rejected */
    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String payloadJson;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceRefsJson;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String reason;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
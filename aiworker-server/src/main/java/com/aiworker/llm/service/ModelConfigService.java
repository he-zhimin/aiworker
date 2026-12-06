package com.aiworker.llm.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import com.aiworker.exception.aiworkerException;
import com.aiworker.llm.event.ModelConfigChangedEvent;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.repository.ModelConfigMapper;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ModelConfigService {

    /** A model window below this is not a real context length for any chat model. */
    private static final int MIN_CONTEXT_WINDOW = 1024;
    /** Upper guard against typos (20M tokens is above any shipping chat model). */
    private static final int MAX_CONTEXT_WINDOW = 20_000_000;

    private final ModelConfigMapper modelConfigMapper;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Field injection breaks the ModelProviderService ⇄ ModelConfigService
     * constructor cycle. Null during early bootstrap; treated as "all
     * providers available" so seeding can still resolve a default.
     */
    @Lazy
    @Autowired(required = false)
    private ModelProviderService modelProviderService;

    public ModelConfigEntity getDefaultModel() {
        // 先查找明确标记的默认模型
        ModelConfigEntity defaultMarked = modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getIsDefault, true)
                .and(w -> w.isNull(ModelConfigEntity::getModelType)
                       .or().eq(ModelConfigEntity::getModelType, "chat"))
                .last("LIMIT 1"));

        if (defaultMarked != null && isProviderEnabledAndConfigured(defaultMarked.getProvider())) {
            return defaultMarked;
        }

        // 如果找不到已配置的默认模型，扫描所有启用的聊天模型
        List<ModelConfigEntity> candidates = modelConfigMapper.selectList(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getEnabled, true)
                .and(w -> w.isNull(ModelConfigEntity::getModelType)
                       .or().eq(ModelConfigEntity::getModelType, "chat"))
                .orderByDesc(ModelConfigEntity::getIsDefault)
                .orderByAsc(ModelConfigEntity::getName));

        if (candidates.isEmpty()) {
            // 没有模型配置时返回空对象
            return null;
        }

        for (ModelConfigEntity candidate : candidates) {
            if (isProviderEnabledAndConfigured(candidate.getProvider())) {
                return candidate;
            }
        }

        // 如果所有提供者都未配置
        return null;
    }

    public ModelConfigEntity getDefaultModelByProvider(String providerId) {
        ModelConfigEntity defaultMarked = modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getIsDefault, true)
                .and(w -> w.isNull(ModelConfigEntity::getModelType)
                       .or().eq(ModelConfigEntity::getModelType, "chat"))
                .last("LIMIT 1"));
        return defaultMarked;
    }

    public List<ModelConfigEntity> listModels() {
        return modelConfigMapper.selectList(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getEnabled, true)
                .orderByAsc(ModelConfigEntity::getProvider)
                .orderByDesc(ModelConfigEntity::getIsDefault)
                .orderByAsc(ModelConfigEntity::getName));
    }

    public List<ModelConfigEntity> listModelsByProvider(String providerId) {
        return modelConfigMapper.selectList(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getEnabled, true)
                .orderByDesc(ModelConfigEntity::getIsDefault)
                .orderByAsc(ModelConfigEntity::getName));
    }

    public ModelConfigEntity addModelToProvider(String providerId, String modelId, String modelName, boolean isDefault) {
        ModelConfigEntity entity = new ModelConfigEntity();
        entity.setProvider(providerId);
        entity.setModelName(modelId);
        entity.setName(modelName);
        entity.setEnabled(true);
        entity.setIsDefault(isDefault);
        entity.setModelType("chat");
        modelConfigMapper.insert(entity);
        return entity;
    }

    public void removeModelFromProvider(String providerId, String modelId) {
        modelConfigMapper.delete(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelName, modelId));
    }

    /**
     * Activate one model as THE global default. The flag is unique across
     * providers — previously it was only cleared within the target provider,
     * which left several rows flagged and made {@link #getDefaultModel()}
     * pick an arbitrary one.
     */
    public ModelConfigEntity setDefaultModel(String providerId, String modelId) {
        ModelConfigEntity entity = modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelName, modelId)
                .last("LIMIT 1"));
        if (entity == null) {
            throw new aiworkerException("err.llm.model_not_found",
                    "模型不存在: " + providerId + "/" + modelId);
        }
        if (!Boolean.TRUE.equals(entity.getEnabled())) {
            // Activating a model is an explicit opt-in (e.g. a local Ollama model).
            entity.setEnabled(true);
        }
        clearDefaultFlag();
        entity.setIsDefault(true);
        modelConfigMapper.updateById(entity);
        eventPublisher.publishEvent(new ModelConfigChangedEvent("default-model-updated"));
        return entity;
    }

    /**
     * Persist an explicit input-context window for one model. {@code null} or
     * a non-positive value clears the override (stored as 0), handing budgeting
     * back to the built-in window table / global default.
     */
    public void updateModelContextWindow(String providerId, String modelId, Integer maxInputTokens) {
        ModelConfigEntity entity = modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelName, modelId)
                .last("LIMIT 1"));
        if (entity == null) {
            throw new aiworkerException("err.llm.model_not_found",
                    "模型不存在: " + providerId + "/" + modelId);
        }
        int value = (maxInputTokens == null || maxInputTokens <= 0) ? 0 : maxInputTokens;
        if (value > 0 && (value < MIN_CONTEXT_WINDOW || value > MAX_CONTEXT_WINDOW)) {
            throw new aiworkerException("err.llm.context_window_out_of_range",
                    "上下文窗口需要在 " + MIN_CONTEXT_WINDOW + " ~ " + MAX_CONTEXT_WINDOW
                            + " tokens 之间，当前值: " + value
                            + "（模型: " + providerId + "/" + modelId + "）");
        }
        entity.setMaxInputTokens(value);
        modelConfigMapper.updateById(entity);
        eventPublisher.publishEvent(new ModelConfigChangedEvent("model-context-window-updated"));
    }

    public void deleteModelsByProvider(String providerId) {
        modelConfigMapper.delete(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId));
    }

    public ModelConfigEntity getModel(Long id) {
        if (id == null) return null;
        return modelConfigMapper.selectById(id);
    }

    public List<ModelConfigEntity> listByType(String modelType, String modality) {
        LambdaQueryWrapper<ModelConfigEntity> qw = new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getEnabled, true)
                .eq(ModelConfigEntity::getModelType, modelType);
        if (modality != null && !modality.isBlank()) {
            qw.eq(ModelConfigEntity::getModalities, modality);
        }
        return modelConfigMapper.selectList(qw);
    }

    public List<ModelConfigEntity> listEnabledModels() {
        return modelConfigMapper.selectList(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getEnabled, true)
                .orderByAsc(ModelConfigEntity::getProvider)
                .orderByDesc(ModelConfigEntity::getIsDefault)
                .orderByAsc(ModelConfigEntity::getName));
    }

    public ModelConfigEntity createModel(ModelConfigEntity entity) {
        modelConfigMapper.insert(entity);
        return entity;
    }

    public void updateModel(ModelConfigEntity entity) {
        modelConfigMapper.updateById(entity);
    }

    public void deleteModel(Long id) {
        modelConfigMapper.deleteById(id);
    }

    private boolean isProviderEnabledAndConfigured(String providerId) {
        ModelProviderService svc = this.modelProviderService;
        if (svc == null) {
            // Bootstrap window: provider service not built yet — don't filter.
            return true;
        }
        return svc.isProviderEnabledAndConfigured(providerId);
    }

    private void clearDefaultFlag() {
        modelConfigMapper.update(
                new ModelConfigEntity(),
                new LambdaUpdateWrapper<ModelConfigEntity>()
                        .eq(ModelConfigEntity::getIsDefault, true)
                        .set(ModelConfigEntity::getIsDefault, false));
    }

    public ModelConfigEntity setDefaultModel(Long id) {
        ModelConfigEntity entity = modelConfigMapper.selectById(id);
        if (entity == null) return null;
        clearDefaultFlag();
        entity.setIsDefault(true);
        modelConfigMapper.updateById(entity);
        eventPublisher.publishEvent(new ModelConfigChangedEvent("default-model-updated"));
        return entity;
    }

    public ModelConfigEntity findEnabledModel(String provider, String modelName) {
        return modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, provider)
                .eq(ModelConfigEntity::getModelName, modelName)
                .eq(ModelConfigEntity::getEnabled, true)
                .last("LIMIT 1"));
    }

    public ModelConfigEntity findFirstEnabledEmbedding() {
        return modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getEnabled, true)
                .eq(ModelConfigEntity::getModelType, "embedding")
                .last("LIMIT 1"));
    }

    public ModelConfigEntity getPrimaryChatModelByProvider(String providerId) {
        return modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelType, "chat")
                .eq(ModelConfigEntity::getEnabled, true)
                .orderByDesc(ModelConfigEntity::getIsDefault)
                .orderByAsc(ModelConfigEntity::getName)
                .last("LIMIT 1"));
    }

    public ModelConfigEntity resolveModel(String name) {
        if (name == null || name.isBlank()) {
            return getDefaultModel();
        }
        // Try exact match first (provider:modelName or just modelName)
        List<ModelConfigEntity> candidates = modelConfigMapper.selectList(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getEnabled, true)
                .and(w -> w.eq(ModelConfigEntity::getModelName, name)
                        .or().eq(ModelConfigEntity::getName, name))
                .orderByDesc(ModelConfigEntity::getIsDefault)
                .last("LIMIT 1"));
        return candidates.isEmpty() ? getDefaultModel() : candidates.get(0);
    }
}
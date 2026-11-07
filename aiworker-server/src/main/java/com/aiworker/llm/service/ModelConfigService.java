package com.aiworker.llm.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import com.aiworker.exception.aiworkerException;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.model.ModelProviderEntity;
import com.aiworker.llm.repository.ModelConfigMapper;
import com.aiworker.llm.repository.ModelProviderMapper;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ModelConfigService {

    private final ModelConfigMapper modelConfigMapper;
    private final ModelProviderMapper modelProviderMapper;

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

    public ModelConfigEntity setDefaultModel(String providerId, String modelId) {
        // Clear existing default for this provider
        modelConfigMapper.update(
            new ModelConfigEntity(),
            new LambdaUpdateWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .set(ModelConfigEntity::getIsDefault, false)
        );
        // Set new default
        modelConfigMapper.update(
            new ModelConfigEntity(),
            new LambdaUpdateWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelName, modelId)
                .set(ModelConfigEntity::getIsDefault, true)
        );
        return modelConfigMapper.selectOne(new LambdaQueryWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelName, modelId));
    }

    public void updateModelContextWindow(String providerId, String modelId, Integer maxInputTokens) {
        modelConfigMapper.update(
            new ModelConfigEntity(),
            new LambdaUpdateWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, providerId)
                .eq(ModelConfigEntity::getModelName, modelId)
                .set(ModelConfigEntity::getMaxInputTokens, maxInputTokens)
        );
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
        // Delegate to ModelProviderService for the actual check
        // This is a simplified check - the actual logic is in ModelProviderService
        ModelProviderEntity provider = modelProviderMapper.selectById(providerId);
        return provider != null
                && Boolean.TRUE.equals(provider.getEnabled())
                && (provider.getIsCustom() ||
                    (StringUtils.hasText(provider.getBaseUrl()) || provider.getIsLocal()));
    }

    public ModelConfigEntity setDefaultModel(Long id) {
        ModelConfigEntity entity = modelConfigMapper.selectById(id);
        if (entity == null) return null;
        // Clear existing default for this provider
        modelConfigMapper.update(
            new ModelConfigEntity(),
            new LambdaUpdateWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, entity.getProvider())
                .set(ModelConfigEntity::getIsDefault, false)
        );
        // Set new default
        modelConfigMapper.update(
            new ModelConfigEntity(),
            new LambdaUpdateWrapper<ModelConfigEntity>()
                .eq(ModelConfigEntity::getProvider, entity.getProvider())
                .eq(ModelConfigEntity::getId, id)
                .set(ModelConfigEntity::getIsDefault, true)
        );
        return modelConfigMapper.selectById(id);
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
        return candidates.isEmpty() ? null : candidates.get(0);
    }
}
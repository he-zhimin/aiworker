package com.aiworker.llm.service;

import com.aiworker.config.ConversationWindowProperties;
import com.aiworker.llm.anthropic.oauth.ClaudeCodeOAuthService;
import com.aiworker.llm.failover.AvailableProviderPool;
import com.aiworker.llm.failover.ProviderHealthProperties;
import com.aiworker.llm.failover.ProviderHealthTracker;
import com.aiworker.llm.failover.ProviderInitProbe;
import com.aiworker.llm.model.ModelProtocol;
import com.aiworker.llm.model.ModelProviderEntity;
import com.aiworker.llm.model.ProviderConfigRequest;
import com.aiworker.llm.model.ProviderInfoDTO;
import com.aiworker.llm.probe.ContextProbeProperties;
import com.aiworker.llm.probe.ModelContextWindowResolver;
import com.aiworker.llm.repository.ModelProviderMapper;
import com.aiworker.security.crypto.SecretCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** P0.3: provider API keys are AES-GCM encrypted at rest and only last-4 is echoed. */
class ModelProviderSecretStorageTest {

    private ModelProviderMapper providerMapper;
    private ModelConfigService modelConfigService;
    private ApplicationEventPublisher eventPublisher;
    private ModelProviderService service;
    private SecretCipher cipher;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        providerMapper = mock(ModelProviderMapper.class);
        modelConfigService = mock(ModelConfigService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        ObjectProvider<ClaudeCodeOAuthService> oauthProvider = mock(ObjectProvider.class);
        when(oauthProvider.getIfAvailable()).thenReturn(null);
        ObjectProvider<ProviderInitProbe> initProbeProvider = mock(ObjectProvider.class);
        when(initProbeProvider.getIfAvailable()).thenReturn(mock(ProviderInitProbe.class));
        when(modelConfigService.listModels()).thenReturn(List.of());
        when(modelConfigService.listModelsByProvider(anyString())).thenReturn(List.of());

        cipher = new SecretCipher("", "unit-test-secret-key");
        service = new ModelProviderService(providerMapper, modelConfigService, eventPublisher,
                oauthProvider, new AvailableProviderPool(),
                new ProviderHealthTracker(new ProviderHealthProperties()), initProbeProvider,
                new ModelContextWindowResolver(List.of(), new ContextProbeProperties()),
                new ConversationWindowProperties(), cipher);
    }

    @Test
    @DisplayName("Saving a new key stores ciphertext and returns only the last 4 characters")
    void savingNewKeyEncryptsAndMasks() {
        ModelProviderEntity row = provider("sk-legacy-0000");
        when(providerMapper.selectById("openai")).thenReturn(row);

        ProviderConfigRequest req = new ProviderConfigRequest();
        req.setApiKey("  sk-new-key-abcdef123456  ");
        ProviderInfoDTO dto = service.updateProviderConfig("openai", req);

        ArgumentCaptor<ModelProviderEntity> saved = ArgumentCaptor.forClass(ModelProviderEntity.class);
        verify(providerMapper).updateById(saved.capture());
        String stored = saved.getValue().getApiKey();
        assertTrue(SecretCipher.isEncrypted(stored), "DB value must be ciphertext");
        assertFalse(stored.contains("sk-new-key-abcdef123456"));
        assertEquals("sk-new-key-abcdef123456", cipher.decrypt(stored), "trimmed key must round-trip");

        assertEquals("********3456", dto.getApiKey());
    }

    @Test
    @DisplayName("Saving unrelated fields rewrites the existing key as ciphertext, not plaintext")
    void savingWithoutNewKeyKeepsExistingKeyEncrypted() {
        ModelProviderEntity row = provider(cipher.encrypt("sk-existing-key-9999"));
        when(providerMapper.selectById("openai")).thenReturn(row);

        ProviderConfigRequest req = new ProviderConfigRequest();
        req.setBaseUrl("https://example.com/v1");
        service.updateProviderConfig("openai", req);

        ArgumentCaptor<ModelProviderEntity> saved = ArgumentCaptor.forClass(ModelProviderEntity.class);
        verify(providerMapper).updateById(saved.capture());
        assertTrue(SecretCipher.isEncrypted(saved.getValue().getApiKey()));
        assertEquals("sk-existing-key-9999", cipher.decrypt(saved.getValue().getApiKey()));
    }

    @Test
    @DisplayName("getProviderConfig decrypts rows; legacy plaintext rows still work")
    void readsDecryptStoredValues() {
        when(providerMapper.selectById("openai")).thenReturn(provider(cipher.encrypt("sk-encrypted-1111")));
        when(providerMapper.selectById("legacy")).thenReturn(provider("sk-legacy-2222"));

        assertEquals("sk-encrypted-1111", service.getProviderConfig("openai").getApiKey());
        assertEquals("sk-legacy-2222", service.getProviderConfig("legacy").getApiKey());
    }

    @Test
    @DisplayName("listProviders masks every key down to the last 4 characters")
    void listMasksToLastFour() {
        when(providerMapper.selectList(any())).thenReturn(List.of(
                provider(cipher.encrypt("sk-encrypted-1111")),
                provider("sk-legacy-2222")));

        List<ProviderInfoDTO> providers = service.listProviders();

        assertEquals("********1111", providers.get(0).getApiKey());
        assertEquals("********2222", providers.get(1).getApiKey());
    }

    private static ModelProviderEntity provider(String apiKey) {
        ModelProviderEntity p = new ModelProviderEntity();
        p.setProviderId("openai");
        p.setName("OpenAI");
        p.setChatModel(ModelProtocol.OPENAI_COMPATIBLE.getChatModelClass());
        p.setApiKey(apiKey);
        p.setBaseUrl("https://api.openai.com/v1");
        p.setEnabled(true);
        p.setIsCustom(false);
        p.setIsLocal(false);
        p.setRequireApiKey(true);
        return p;
    }
}
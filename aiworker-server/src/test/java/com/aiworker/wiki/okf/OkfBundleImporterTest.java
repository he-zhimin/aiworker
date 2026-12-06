package com.aiworker.wiki.okf;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.wiki.WikiProperties;
import com.aiworker.wiki.model.WikiPageEntity;
import com.aiworker.wiki.model.WikiRawMaterialEntity;
import com.aiworker.wiki.okf.dto.OkfImportResult;
import com.aiworker.wiki.profile.WikiPageTypeProfileService;
import com.aiworker.wiki.service.WikiPageService;
import com.aiworker.wiki.service.WikiRawMaterialService;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OkfBundleImporterTest {

    private WikiPageService pageService;
    private WikiRawMaterialService rawService;
    private OkfBundleImporter importer;

    @BeforeEach
    void setUp() {
        pageService = mock(WikiPageService.class);
        rawService = mock(WikiRawMaterialService.class);
        WikiPageTypeProfileService profileService = mock(WikiPageTypeProfileService.class);
        when(profileService.resolveLayer(anyLong(), anyString())).thenReturn("fact");

        OkfTypeMapper typeMapper = new OkfTypeMapper(profileService, new ObjectMapper());
        importer = new OkfBundleImporter(pageService, rawService, typeMapper,
                profileService, new WikiProperties());
    }

    @Test
    @DisplayName("parses a zip bundle and skips index/log files")
    void parsesZip() throws Exception {
        byte[] zip = zipOf(
                ("index.md"), "---\nokf_version: \"0.1\"\n---\n# Topic\n",
                ("topics/order.md"), conceptMd("Playbook", "订单取消", "取消订单流程"));

        List<OkfBundleImporter.RawConcept> concepts = importer.parse("bundle.zip", zip);

        assertThat(concepts).hasSize(1);
        assertThat(concepts.get(0).conceptId()).isEqualTo("topics/order");
        assertThat(concepts.get(0).contentMd()).contains("取消订单流程");
    }

    @Test
    @DisplayName("imports a single md and creates a page with provenance raw")
    void importsSingleMarkdown() {
        WikiRawMaterialEntity raw = new WikiRawMaterialEntity();
        raw.setId(9L);
        when(rawService.addAgentAuthored(eq(1L), eq("订单取消"), anyString())).thenReturn(raw);

        WikiPageEntity created = new WikiPageEntity();
        created.setId(100L);
        when(pageService.createPage(eq(1L), eq("order"), eq("订单取消"),
                anyString(), anyString(), eq("[9]"), eq("process"))).thenReturn(created);

        OkfImportResult result = importer.importBundle(1L, "order.md",
                conceptMd("Playbook", "订单取消", "取消订单流程").getBytes(StandardCharsets.UTF_8));

        assertThat(result.created()).isEqualTo(1);
        assertThat(result.updated()).isZero();
        assertThat(result.errors()).isEmpty();
        verify(rawService).updateProcessingStatus(9L, "completed", null);
        verify(pageService).updatePageType(100L, "process", "fact");
        verify(pageService).applyMetadata(eq(100L), anyString(), eq("ok"), isNull(), isNull());
        verify(pageService).markImported(100L);
        verify(pageService).recomputeLinks(1L);
    }

    @Test
    @DisplayName("updates an existing page instead of creating a duplicate")
    void updatesExistingPage() {
        WikiRawMaterialEntity raw = new WikiRawMaterialEntity();
        raw.setId(9L);
        when(rawService.addAgentAuthored(anyLong(), anyString(), anyString())).thenReturn(raw);

        WikiPageEntity existing = new WikiPageEntity();
        existing.setId(55L);
        existing.setSlug("order");
        when(pageService.getBySlug(1L, "order")).thenReturn(existing);

        OkfImportResult result = importer.importBundle(1L, "order.md",
                conceptMd("Playbook", "订单取消", "新版流程").getBytes(StandardCharsets.UTF_8));

        assertThat(result.created()).isZero();
        assertThat(result.updated()).isEqualTo(1);
        verify(pageService).updatePageManually(eq(1L), eq("order"), anyString(), anyString());
    }

    private String conceptMd(String type, String title, String body) {
        return "---\n"
                + "type: " + type + "\n"
                + "title: " + title + "\n"
                + "description: 描述\n"
                + "---\n\n"
                + "# Summary\n\n描述\n\n# Content\n\n" + body + "\n\n"
                + "# Citations\n\n[1] [原文](aiworker://wiki/raw/1)\n";
    }

    private byte[] zipOf(String... namesAndContents) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (int i = 0; i < namesAndContents.length; i += 2) {
                zip.putNextEntry(new ZipEntry(namesAndContents[i]));
                zip.write(namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
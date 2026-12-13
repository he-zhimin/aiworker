package com.aiworker.tool.builtin;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import com.aiworker.workspace.core.service.MemberFileAccess;
import com.aiworker.workspace.core.service.MemberFileIsolation;

/**
 * 内置工具：写入文件
 * <p>
 * 创建新文件或完全覆写已有文件。自动创建不存在的父目录。
 * 创建新文件或完全覆写已有文件。
 * <p>
 * 安全说明：
 * <ul>
 *   <li>写入操作会经过 ToolGuard 安全检查；命中安全规则时会要求用户审批</li>
 *   <li>路径边界由 {@code WorkspacePathGuard} 处理</li>
 * </ul>
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@lombok.RequiredArgsConstructor
public class WriteFileTool {

    private final com.aiworker.i18n.I18nService i18n;

    @com.aiworker.tool.ConcurrencyUnsafe("file write — must serialize with reads/writes on overlapping paths")
    @Tool(description = "Write content to a file. Overwrites if exists, creates if not (auto-creates parent directories). "
            + "Set mode=\"append\" to append instead of overwriting (used to build large files in several calls). "
            + "Returns structured JSON with filePath, bytesWritten. "
            + "May require user approval when security rules flag the write.")
    public String write_file(
            @ToolParam(description = "Absolute or relative file path") String filePath,
            @ToolParam(description = "Content to write to the file") String content,
            @ToolParam(description = "Write mode: \"overwrite\" (default) or \"append\"", required = false) String mode,
            // RFC-063r §2.5: hidden from LLM by JsonSchemaGenerator. Carries the ChatOrigin so member isolation scopes the write.
            @Nullable ToolContext ctx) {

        JSONObject result = new JSONObject();
        result.set("filePath", filePath);

        try {
            if (filePath == null || filePath.isBlank()) {
                return errorResult(filePath, i18n.msg("tool.write_file.error.path_empty"));
            }
            if (content == null) {
                content = "";
            }
            boolean append = mode != null && "append".equalsIgnoreCase(mode.trim());

            Path path;
            try {
                path = com.aiworker.tool.guard.WorkspacePathGuard.validatePath(filePath, ctx);
            } catch (IllegalArgumentException e) {
                return errorResult(filePath, e.getMessage());
            }

            // 如果路径是已有目录，拒绝
            if (Files.isDirectory(path)) {
                return errorResult(filePath, i18n.msg("tool.write_file.error.is_directory", path));
            }

            // 自动创建父目录
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
                log.info("[WriteFile] Created parent directories: {}", parent);
            }

            boolean existed = Files.exists(path);

            // 写入文件（成员隔离模式走防 symlink 的原子写入）
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (MemberFileIsolation.isEnabled()) {
                if (append && existed) {
                    // 追加模式：先读出既有内容，再整体原子写回。
                    byte[] existing = Files.readAllBytes(path);
                    byte[] merged = new byte[existing.length + bytes.length];
                    System.arraycopy(existing, 0, merged, 0, existing.length);
                    System.arraycopy(bytes, 0, merged, existing.length, bytes.length);
                    MemberFileAccess.write(MemberFileIsolation.root(ctx), path, merged, false);
                    bytes = merged;
                } else {
                    MemberFileAccess.write(MemberFileIsolation.root(ctx), path, bytes, false);
                }
            } else if (append && existed) {
                java.io.OutputStream out = Files.newOutputStream(path,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
                try (out) {
                    out.write(bytes);
                }
                // 追加后报告文件总长度，方便调用方核对累计写入进度。
                bytes = Files.readAllBytes(path);
            } else {
                Files.write(path, bytes);
            }

            result.set("bytesWritten", bytes.length);
            result.set("created", !existed);
            result.set("overwritten", existed && !append);
            result.set("appended", existed && append);
            result.set("message", append
                    ? (existed ? "Appended to: " + path + " (total " + bytes.length + " bytes)"
                                : "Created: " + path + " (" + bytes.length + " bytes)")
                    : (existed
                    ? "Overwritten: " + path + " (" + bytes.length + " bytes)"
                    : "Created: " + path + " (" + bytes.length + " bytes)"));

            log.info("[WriteFile] {} file: {} ({} bytes)",
                    append ? (existed ? "Appended to" : "Created") : (existed ? "Overwritten" : "Created"),
                    path, bytes.length);

        } catch (Exception e) {
            log.error("[WriteFile] Failed to write file: {}", e.getMessage(), e);
            return errorResult(filePath, i18n.msg("tool.write_file.error.write_exception", e.getMessage()));
        }

        return JSONUtil.toJsonPrettyStr(result);
    }

    private String errorResult(String filePath, String message) {
        JSONObject result = new JSONObject();
        result.set("filePath", filePath);
        result.set("error", true);
        result.set("message", message);
        return JSONUtil.toJsonPrettyStr(result);
    }
}

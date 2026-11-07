package com.aiworker.agent.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import com.aiworker.exception.aiworkerException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * 头像上传存储（员工头像 + 当前账号头像）。
 *
 * <p>文件分别写入 {@code data/agent-avatars/} 和 {@code data/user-avatars/}，
 * 由 {@code WebMvcConfig} 映射到 {@code /agent-avatars/**} 与
 * {@code /user-avatars/**}。URL 最终保存到 {@code aiworker_agent.icon} /
 * {@code aiworker_user.avatar}。
 *
 * <p>只接受常见位图格式（PNG / JPEG / GIF / WebP），并按文件头校验，
 * 不接收 SVG，避免把可执行脚本作为同源静态资源提供。
 */
@Slf4j
@Service
public class AvatarStorageService {

    /** 头像单文件上限：5 MB。 */
    private static final long MAX_BYTES = 5L * 1024 * 1024;

    private static final Path AGENT_ROOT = Path.of("data", "agent-avatars");
    private static final Path USER_ROOT = Path.of("data", "user-avatars");

    /** 保存员工头像。 */
    public String storeAgentAvatar(MultipartFile file) throws IOException {
        return store(file, AGENT_ROOT, "/agent-avatars/");
    }

    /** 保存当前登录账号的头像。 */
    public String storeUserAvatar(MultipartFile file) throws IOException {
        return store(file, USER_ROOT, "/user-avatars/");
    }

    private String store(MultipartFile file, Path root, String urlPrefix) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new aiworkerException("err.avatar.empty", 400, "头像文件不能为空");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new aiworkerException("err.avatar.too_large", 400, "头像不能超过 5 MB");
        }

        byte[] bytes = file.getBytes();
        String extension = detectExtension(bytes);
        if (extension == null) {
            throw new aiworkerException("err.avatar.unsupported", 400,
                    "仅支持 PNG / JPEG / GIF / WebP 图片");
        }

        Files.createDirectories(root);
        String filename = UUID.randomUUID().toString().replace("-", "") + extension;
        Files.write(root.resolve(filename), bytes, StandardOpenOption.CREATE_NEW);
        log.info("[Avatar] stored {} ({} bytes)", filename, bytes.length);
        return urlPrefix + filename;
    }

    /**
     * 通过文件头判断真实格式，返回扩展名；无法识别时返回 null。
     */
    private String detectExtension(byte[] bytes) {
        if (startsWith(bytes, new int[]{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A})) {
            return ".png";
        }
        if (startsWith(bytes, new int[]{0xFF, 0xD8, 0xFF})) {
            return ".jpg";
        }
        if (startsWith(bytes, new int[]{0x47, 0x49, 0x46, 0x38})) {
            return ".gif";
        }
        if (bytes.length >= 12
                && startsWith(bytes, new int[]{0x52, 0x49, 0x46, 0x46})
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return ".webp";
        }
        return null;
    }

    private boolean startsWith(byte[] bytes, int[] magic) {
        if (bytes.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((bytes[i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }
}
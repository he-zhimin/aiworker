package com.aiworker.tool.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.WaitUntilState;
import com.aiworker.tool.browser.BrowserLauncher;
import com.aiworker.tool.guard.WorkspacePathGuard;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Component
public class HtmlDeckRenderTool {

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final String EXTRACTOR = "/skills/deck-studio/scripts/extract_html_deck.js";

    /** Canary 探针的存活判定时长（秒）。Node 驱动若异常是瞬间退出，几秒足够区分。 */
    private static final int CANARY_TIMEOUT_SEC = 5;

    private final ObjectMapper objectMapper;

    public HtmlDeckRenderTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Tool(description = """
        Render a constrained HTML slide deck to a manifest JSON and per-slide PNG previews.
        The HTML must contain 1280x720 section.slide elements and data-ppt annotations.
        Use this before runSkillScript("deck-studio", "scripts/build_html_deck.py") to create
        a native editable PPTX. Remote resources are blocked. Returns manifest and previewDir paths.
        """)
    public String render_html_deck(
            @ToolParam(description = "Path to the local .html deck inside the workspace") String filePath,
            @ToolParam(description = "Output directory for manifest.json and slide-NN.png; defaults to <html-name>_html next to the HTML", required = false)
            String outputDir,
            @Nullable ToolContext ctx) {
        Playwright playwright = null;
        Browser browser = null;
        try {
            Path html = validateHtml(filePath, ctx);
            Path output = outputDir == null || outputDir.isBlank()
                    ? html.resolveSibling(html.getFileName().toString().replaceFirst("\\.html?$", "") + "_html")
                    : WorkspacePathGuard.validatePath(outputDir, ctx);
            if (Files.exists(output) && !Files.isDirectory(output)) {
                return error("输出目录已存在且不是目录：" + output);
            }
            Files.createDirectories(output);
            List<String> remoteRequests = new CopyOnWriteArrayList<>();
            String extractor;
            try (var stream = getClass().getResourceAsStream(EXTRACTOR)) {
                if (stream == null) {
                    return error("缺少 HTML 提取脚本：" + EXTRACTOR);
                }
                extractor = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }

            playwright = startDriver();
            browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                    .setHeadless(true)
                    .setArgs(BrowserLauncher.chromiumLaunchArgs()));
            try (BrowserContext context = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(WIDTH, HEIGHT)
                    .setDeviceScaleFactor(2.0)
                    .setJavaScriptEnabled(false))) {
                context.route("**/*", route -> {
                    String url = route.request().url();
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        remoteRequests.add(url);
                        route.abort();
                    } else {
                        route.resume();
                    }
                });
                Page page = context.newPage();
                page.setDefaultTimeout(20_000);
                page.navigate(html.toUri().toString(), new Page.NavigateOptions()
                        .setWaitUntil(WaitUntilState.LOAD));
                page.evaluate("() => document.fonts.ready");
                Object extracted = page.evaluate(extractor);
                JsonNode manifest = objectMapper.valueToTree(extracted);
                if (!remoteRequests.isEmpty()) {
                    return error("HTML 尝试加载远程资源，已拦截：" + remoteRequests.getFirst());
                }
                validateImages(manifest, html, ctx);
                ((ObjectNode) manifest).put("source", html.toString());
                Path manifestPath = output.resolve("manifest.json");
                objectMapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);

                JsonNode slides = manifest.path("slides");
                Locator locator = page.locator("section.slide");
                for (int index = 0; index < slides.size(); index++) {
                    Path png = output.resolve("slide-%02d.png".formatted(index + 1));
                    locator.nth(index).screenshot(new Locator.ScreenshotOptions()
                            .setPath(png)
                            .setType(ScreenshotType.PNG));
                }
                ObjectNode summary = objectMapper.createObjectNode();
                summary.put("ok", true);
                summary.put("manifest", manifestPath.toString());
                summary.put("previewDir", output.toString());
                summary.put("slides", slides.size());
                return objectMapper.writeValueAsString(summary);
            }
        } catch (Exception e) {
            log.warn("[HtmlDeckRender] render failed for {}: {}", filePath, e.toString(), e);
            return error(describeFailure(e));
        } finally {
            if (browser != null) {
                try {
                    browser.close();
                } catch (Exception ignored) {
                    // 浏览器可能已在驱动崩溃时失效
                }
            }
            if (playwright != null) {
                try {
                    playwright.close();
                } catch (Exception ignored) {
                    // 同上：驱动进程可能已退出
                }
            }
        }
    }

    /**
     * 构造失败信息：异常消息 + Playwright 驱动子进程的 stderr 与退出码。
     *
     * <p>Java 侧看到的往往只是 “Failed to read message from driver, pipe closed.”，
     * 真正的原因（Node 驱动为什么退出）在子进程 stderr 里，必须显式带回。
     */
    private String describeFailure(Exception e) {
        StringBuilder sb = new StringBuilder();
        sb.append(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        Throwable cause = e.getCause();
        int depth = 0;
        while (cause != null && depth++ < 4) {
            sb.append(" | caused by: ").append(cause.getClass().getSimpleName())
                    .append(": ").append(cause.getMessage());
            cause = cause.getCause();
        }
        Path stderr = NODE_STDERR.get();
        if (stderr != null && Files.isRegularFile(stderr)) {
            String tail = readTail(stderr, 1500);
            if (!tail.isBlank()) {
                sb.append(" | driver stderr: ").append(tail.replace("\r", " ").replace("\n", " ⏎ "));
            }
        }
        Path exitCode = NODE_EXIT_CODE.get();
        if (exitCode != null && Files.isRegularFile(exitCode)) {
            String rc = readTail(exitCode, 32).trim();
            if (!rc.isBlank()) {
                sb.append(" | driver exit code: ").append(rc);
            }
        }
        String canary = NODE_CANARY.get();
        if (canary != null && !canary.isBlank()) {
            sb.append(" | driver canary: ").append(canary.replace("\r", " ").replace("\n", " ⏎ "));
        }
        return sb.toString();
    }

    private String readTail(Path file, int maxChars) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            String text = new String(bytes, StandardCharsets.UTF_8);
            return text.length() <= maxChars ? text : text.substring(text.length() - maxChars);
        } catch (IOException e) {
            return "";
        }
    }

    private Path validateHtml(String filePath, @Nullable ToolContext ctx) throws Exception {
        Path path = WorkspacePathGuard.validatePath(filePath, ctx);
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("HTML 文件不存在：" + path);
        }
        String name = path.getFileName().toString().toLowerCase();
        if (!name.endsWith(".html") && !name.endsWith(".htm")) {
            throw new IllegalArgumentException("文件必须是 .html 或 .htm：" + path);
        }
        return path.toRealPath();
    }

    private void validateImages(JsonNode manifest, Path html, @Nullable ToolContext ctx) throws Exception {
        for (JsonNode slide : manifest.path("slides")) {
            for (JsonNode element : slide.path("elements")) {
                if (!"image".equals(element.path("type").asText())) {
                    continue;
                }
                String where = "第 %s 页元素 '%s'".formatted(slide.path("index").asText(), element.path("id").asText());
                String src = element.path("src").asText("");
                if (src.toLowerCase().startsWith("data:image/")) {
                    if (!src.matches("(?is)^data:image/(png|jpe?g);base64,.+")) {
                        throw new IllegalArgumentException(where + " data URI 不支持：仅允许 PNG/JPEG 栅格图片，禁止 SVG");
                    }
                    continue;
                }
                if (src.startsWith("http:") || src.startsWith("https:") || src.startsWith("//")) {
                    throw new IllegalArgumentException(where + " 不允许远程图片：" + src);
                }
                Path image;
                if (src.startsWith("file:")) {
                    image = Path.of(URI.create(src));
                } else {
                    image = Path.of(src);
                    if (!image.isAbsolute()) {
                        image = html.resolveSibling(image);
                    }
                }
                image = WorkspacePathGuard.validatePath(image.toString(), ctx);
                if (!Files.isRegularFile(image)) {
                    throw new IllegalArgumentException(where + " 图片不存在：" + image);
                }
            }
        }
    }

    private String error(String message) {
        try {
            ObjectNode result = objectMapper.createObjectNode();
            result.put("ok", false);
            result.put("error", message);
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"HTML deck render failed\"}";
        }
    }

    // ==================== Playwright driver bootstrap ====================

    /**
     * Playwright's Java driver normally unpacks itself from the bundled
     * {@code driver-bundle} jar. That path breaks when the application runs
     * from a Spring Boot fat jar: the bundle is then a <em>nested</em> jar and
     * its resource URI becomes {@code jar:nested:...}, which the JDK's
     * {@code FileSystems.newFileSystem} refuses to open ("Provider \"nested\"
     * not installed"). The driver then dies with the opaque
     * {@code Failed to create driver}.
     *
     * <p>Workaround: unpack the driver ourselves and point Playwright at the
     * unpacked directory via {@code playwright.cli.dir} +
     * {@code playwright.driver.impl}. The unpack reads the bundled jar
     * straight out of the running artifact, so it works for a plain
     * classpath, a Spring Boot fat jar, and {@code spring-boot:run} alike.
     */
    private static final String DRIVER_BUNDLE_MARKER = "driver/win32_x64/package/cli.js";
    private static final String PREINSTALLED_DRIVER =
            "com.microsoft.playwright.impl.driver.Driver$PreinstalledDriver";
    private static final AtomicReference<Path> UNPACKED_DRIVER = new AtomicReference<>();
    private static final AtomicReference<Path> NODE_REDIRECT_SCRIPT = new AtomicReference<>();
    private static final AtomicReference<Path> NODE_STDERR = new AtomicReference<>();
    private static final AtomicReference<Path> NODE_EXIT_CODE = new AtomicReference<>();
    private static final AtomicReference<String> NODE_CANARY = new AtomicReference<>();

    /**
     * Ensure a usable Playwright driver directory exists, unpacking the
     * bundled driver once per JVM when needed. Safe to call concurrently.
     *
     * @return the directory holding {@code node.exe} and {@code package/}
     */
    private static synchronized Path ensureDriverUnpacked() throws Exception {
        Path existing = UNPACKED_DRIVER.get();
        if (existing != null && Files.isDirectory(existing)) {
            return existing;
        }
        Path root = Files.createTempDirectory("playwright-driver-");
        root.toFile().deleteOnExit();
        int extracted = unpackBundledDriver(root);
        if (extracted == 0) {
            throw new IllegalStateException("Playwright driver 解压失败：未找到任何驱动文件");
        }
        log.info("Playwright driver unpacked to {} ({} files)", root, extracted);
        UNPACKED_DRIVER.set(root);
        System.setProperty("playwright.cli.dir", root.resolve("driver").resolve(platformDir()).toString());
        System.setProperty("playwright.driver.impl", PREINSTALLED_DRIVER);
        return root;
    }

    /** Playwright's per-platform driver folder name. */
    private static String platformDir() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            return "win32_x64";
        }
        if (os.contains("mac")) {
            return os.contains("aarch64") || os.contains("arm") ? "mac-arm64" : "mac";
        }
        return "linux";
    }

    // ==================== Playwright driver process ====================

    /**
     * 启动一个<b>全新的</b> Playwright 驱动进程。
     *
     * <p>处理要点：
     * <ol>
     *   <li>强制新建驱动实例（{@code PlaywrightImpl.createImpl(options, true)}），
     *       避免复用 JVM 全局的 {@code Driver} 单例——那个单例可能是别的工具在
     *       {@code playwright.cli.dir} 尚未设置时创建的（走 DriverJar 路径），
     *       其 driverDir 与我们解包出来的目录不一致。</li>
     *   <li>Node 驱动必须以 <b>node.exe 本体</b> 启动（{@code PLAYWRIGHT_NODEJS_PATH}），
     *       不能再套一层 {@code .cmd} 批处理：批处理会在 stdout 上插入 shell 自身的
     *       输出，污染 Playwright 的协议通道，表现为 “pipe closed”。stderr 改由
     *       {@code NODE_OPTIONS=--require=redirect-stderr.js} 在 Node 层重定向到文件，
     *       避免子进程写宿主 stderr 时触发 EPIPE 崩溃。</li>
     *   <li>启动前先跑一次 canary：以完全相同的方式拉起 Node 驱动并读取它的退出码
     *       与 stderr。这样“驱动为什么死掉”的真实原因会随错误一起返回，而不是只剩
     *       一句无法定位的 “pipe closed”。</li>
     * </ol>
     */
    private Playwright startDriver() throws Exception {
        Path root = ensureDriverUnpacked();
        Path node = root.resolve("driver").resolve(platformDir()).resolve("node.exe");
        if (!Files.isRegularFile(node)) {
            throw new IllegalStateException("Playwright Node 运行时缺失：" + node);
        }
        Path redirect = nodeStderrRedirect(node);
        String canary = canaryProbe(node, redirect);
        NODE_CANARY.set(canary);
        log.info("[HtmlDeckRender] driver canary: {}", canary);

        Playwright.CreateOptions options = new Playwright.CreateOptions();
        options.setEnv(Map.of(
                "PLAYWRIGHT_NODEJS_PATH", node.toString(),
                "NODE_OPTIONS", "--require=" + redirect));
        try {
            Class<?> impl = Class.forName("com.microsoft.playwright.impl.PlaywrightImpl");
            Method createImpl = impl.getMethod("createImpl", Playwright.CreateOptions.class, boolean.class);
            Playwright created = (Playwright) createImpl.invoke(null, options, true);
            log.info("[HtmlDeckRender] Playwright driver started via node {}", node);
            return created;
        } catch (ReflectiveOperationException e) {
            // Do NOT fall back to Playwright.create() here: that path starts the
            // Node driver with Redirect.INHERIT, so the driver writes straight
            // into the host's stderr and the JVM only ever sees
            // "pipe closed". Surfacing the real cause is the only way to
            // diagnose a broken driver launch.
            Throwable root2 = e;
            while (root2.getCause() != null) root2 = root2.getCause();
            log.warn("[HtmlDeckRender] forced driver instance failed ({}: {}); root cause: {}",
                    e.getClass().getSimpleName(), e.getMessage(),
                    root2.getClass().getName() + ": " + root2.getMessage(), e);
            throw e;
        }
    }

    /**
     * 生成一个 Node 侧的 stderr 重定向脚本：把 {@code process.stderr.write}
     * 改写为写文件，避免 Node 继承宿主 stderr 后触发 EPIPE 崩溃。
     */
    private Path nodeStderrRedirect(Path node) throws Exception {
        Path cached = NODE_REDIRECT_SCRIPT.get();
        if (cached != null && Files.isRegularFile(cached)) {
            return cached;
        }
        Path root = ensureDriverUnpacked();
        Path wrapDir = root.resolve("wrap");
        Files.createDirectories(wrapDir);
        Path stderr = wrapDir.resolve("driver-stderr.log");
        Path exitCode = wrapDir.resolve("driver-exitcode.txt");
        Path script = wrapDir.resolve("redirect-stderr.js");
        Files.writeString(script,
                "const fs=require('fs');\n"
                + "const fd=fs.openSync('" + stderr.toString().replace("\\", "/") + "','a');\n"
                + "process.stderr.write=(c)=>{try{fs.writeSync(fd,Buffer.from(c,'utf8'));}catch(e){}};\n"
                + "process.stderr.on('error',()=>{});\n"
                + "process.on('exit',(c)=>{try{fs.writeFileSync('"
                + exitCode.toString().replace("\\", "/") + "',String(c));}catch(e){}});\n",
                StandardCharsets.UTF_8);
        script.toFile().deleteOnExit();
        NODE_STDERR.set(stderr);
        NODE_EXIT_CODE.set(exitCode);
        NODE_REDIRECT_SCRIPT.set(script);
        return script;
    }

    /**
     * Canary 探针：在真正拉起驱动之前，用同一套环境分别跑几个最小 Node 进程，
     * 记录各自的退出码与 stderr。这样可以区分三类故障：
     * <ul>
     *   <li>{@code node -e} 都起不来 → Node 运行时本身在当前 JVM 环境下有问题；</li>
     *   <li>只有带 {@code --require} 的进程起不来 → 是 stderr 重定向脚本的问题；</li>
     *   <li>只有 {@code cli.js run-driver} 起不来 → 是驱动入口自身的问题。</li>
     * </ul>
     */
    private String canaryProbe(Path node, Path redirect) {
        Path root;
        try {
            root = ensureDriverUnpacked();
        } catch (Exception e) {
            return "unpack failed: " + e;
        }
        Path wrapDir = root.resolve("wrap");
        Path cli = root.resolve("driver").resolve(platformDir()).resolve("package").resolve("cli.js");
        StringBuilder sb = new StringBuilder();
        try {
            Files.createDirectories(wrapDir);
            sb.append(runCanary(root, wrapDir, "c0-node-e", List.of(node.toString(), "-e",
                    "process.stdout.write('NODE_OK')"), null));
            sb.append(" | ");
            sb.append(runCanary(root, wrapDir, "c1-node-require", List.of(node.toString(), "-e",
                    "process.stdout.write('NODE_OK')"), redirect));
            sb.append(" | ");
            sb.append(runCanary(root, wrapDir, "c2-driver", List.of(node.toString(), cli.toString(), "run-driver"),
                    redirect));
        } catch (Exception e) {
            sb.append("canary failed: ").append(e);
        }
        return sb.toString();
    }

    /**
     * 跑一个 canary 子进程：stdout/stderr 落文件，超时后强杀，返回精简结论。
     *
     * <p>超时只需几秒：Node 驱动若有问题是<b>瞬间</b>死亡的（毫秒级退出），
     * 活过几秒即视为健康。
     *
     * @param requireScript 非空时通过 {@code NODE_OPTIONS=--require=...} 注入
     */
    private String runCanary(Path root, Path wrapDir, String tag, List<String> command, Path requireScript) {
        Path out = wrapDir.resolve(tag + "-stdout.log");
        Path err = wrapDir.resolve(tag + "-stderr.log");
        try {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
            ProcessBuilder pb = new ProcessBuilder(command);
            if (requireScript != null) {
                pb.environment().put("NODE_OPTIONS", "--require=" + requireScript);
            } else {
                pb.environment().remove("NODE_OPTIONS");
            }
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(out.toFile()));
            pb.redirectError(ProcessBuilder.Redirect.appendTo(err.toFile()));
            Process p = pb.start();
            boolean alive = p.waitFor(CANARY_TIMEOUT_SEC, java.util.concurrent.TimeUnit.SECONDS);
            String stdout = Files.isRegularFile(out) ? readTail(out, 200) : "";
            String stderr = Files.isRegularFile(err) ? readTail(err, 800) : "";
            if (alive) {
                int rc = p.exitValue();
                return tag + "{rc=" + rc + " stdout=[" + clean(stdout) + "] stderr=[" + clean(stderr) + "]}";
            }
            p.destroyForcibly();
            p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            return tag + "{alive" + CANARY_TIMEOUT_SEC + "s(ok) stdout=[" + clean(stdout)
                    + "] stderr=[" + clean(stderr) + "]}";
        } catch (Exception e) {
            return tag + "{failed: " + e + "}";
        }
    }

    private String clean(String text) {
        return text.replace("\r", " ").replace("\n", " ⏎ ").trim();
    }

    /**
     * Locate the bundled {@code driver-bundle} jar and expand its
     * {@code driver/**} entries into {@code target}.
     *
     * <p>Two layouts are supported: a plain classpath (the bundle sits in a
     * directory on disk) and a Spring Boot fat jar (the bundle is a nested
     * jar stored inside the outer archive). Both are read as ordinary zip
     * files, so the JDK's {@code jar:nested:} limitation never applies.
     */
    private static int unpackBundledDriver(Path target) throws Exception {
        Path bundle = locateDriverBundle();
        if (bundle == null) {
            throw new IllegalStateException("Playwright driver 未随应用分发（找不到 driver-bundle）");
        }
        int written = 0;
        try (var zip = new java.util.zip.ZipFile(bundle.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!name.startsWith("driver/")) {
                    continue;
                }
                Path destination = target.resolve(name.replace('/', File.separatorChar));
                Files.createDirectories(destination.getParent());
                try (var in = zip.getInputStream(entry)) {
                    Files.copy(in, destination, StandardCopyOption.REPLACE_EXISTING);
                }
                destination.toFile().deleteOnExit();
                written++;
            }
        }
        return written;
    }

    /**
     * Find the {@code driver-bundle} jar.
     *
     * <p>The bundle ships either as a directory entry on a plain classpath or
     * as a nested jar inside a Spring Boot fat jar. Classpath resources of
     * a fat jar are addressed through their {@code BOOT-INF/lib/...} path, so
     * the lookup walks the classpath entries and opens any jar that contains
     * the {@code driver/} tree.
     */
    private static Path locateDriverBundle() throws Exception {
        // 1) Plain classpath: the bundle is a directory on the classpath.
        Path directory = findBundleInDirectoryClasspath();
        if (directory != null) {
            return directory;
        }
        // 2) Fat jar: the bundle is a nested jar inside the outer archive.
        Path nested = findBundleInNestedJar();
        if (nested != null) {
            return nested;
        }
        return null;
    }

    /** Case 1: the bundle was exploded into a classpath directory. */
    private static Path findBundleInDirectoryClasspath() {
        ClassLoader loader = HtmlDeckRenderTool.class.getClassLoader();
        URL marker = loader.getResource("driver/win32_x64/package/cli.js");
        if (marker == null) {
            return null;
        }
        // <bundle>/driver/win32_x64/package/cli.js → <bundle>
        String path = marker.toString();
        int idx = path.indexOf("driver/win32_x64/package/cli.js");
        if (idx < 0) {
            return null;
        }
        String base = path.substring(0, idx);
        // Only a plain "file:" URL points at a real directory on disk. Under a
        // Spring Boot fat jar the marker resolves to "jar:nested:..." — passing
        // that to Path.of() throws InvalidPathException ("Illegal char <:>"),
        // which would abort the whole lookup before the nested-jar case runs.
        if (!base.startsWith("file:")) {
            return null;
        }
        base = base.substring("file:".length());
        if (base.isEmpty()) {
            return null;
        }
        try {
            Path candidate = Path.of(base);
            return Files.isDirectory(candidate) ? candidate : null;
        } catch (java.nio.file.InvalidPathException e) {
            log.debug("[HtmlDeckRender] classpath marker is not a local directory ({}), falling back to nested-jar scan",
                    base);
            return null;
        }
    }

    /**
     * Case 2: the bundle is a nested jar inside the running fat jar.
     *
     * <p>The outer archive is located from {@code java.class.path}, which under
     * Spring Boot's {@code JarLauncher} / {@code PropertiesLauncher} is exactly
     * the deployed fat jar. The code source is deliberately <em>not</em> used
     * as the primary probe: Boot's {@code LaunchedClassLoader} reports it as
     * {@code jar:nested:...!/BOOT-INF/classes/!/}, which is not a file path and
     * cannot be opened with {@link java.util.zip.ZipFile}.
     */
    private static Path findBundleInNestedJar() throws Exception {
        for (String classPathEntry : classPathEntries()) {
            Path jar = toLocalPath(classPathEntry);
            if (jar == null || !Files.isRegularFile(jar)) {
                continue;
            }
            if (!jar.getFileName().toString().toLowerCase().endsWith(".jar")) {
                continue;
            }
            try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var nestedEntry = entries.nextElement();
                    if (nestedEntry.isDirectory() || !nestedEntry.getName().endsWith(".jar")) {
                        continue;
                    }
                    if (!nestedEntry.getName().startsWith("BOOT-INF/lib/")) {
                        continue;
                    }
                    Path extracted = Files.createTempFile("driver-bundle-", ".jar");
                    extracted.toFile().deleteOnExit();
                    try (var in = zip.getInputStream(nestedEntry)) {
                        Files.copy(in, extracted, StandardCopyOption.REPLACE_EXISTING);
                    }
                    if (containsDriverTree(extracted)) {
                        return extracted;
                    }
                    Files.deleteIfExists(extracted);
                }
            } catch (java.io.IOException e) {
                log.debug("[HtmlDeckRender] cannot scan classpath entry {}: {}", jar, e.getMessage());
            }
        }
        return null;
    }

    /** The raw {@code java.class.path} entries, split on the platform separator. */
    private static List<String> classPathEntries() {
        String cp = System.getProperty("java.class.path", "");
        if (cp.isBlank()) {
            return List.of();
        }
        return List.of(cp.split(java.io.File.pathSeparator));
    }

    /**
     * Convert a classpath entry to a local file path.
     *
     * <p>Handles plain paths, {@code file:} URLs and Spring Boot's
     * {@code jar:nested:/abs/path/app.jar/!BOOT-INF/lib/x.jar!/} URIs — the
     * latter are reduced to the outer archive path, which is the only file we
     * can open with {@link java.util.zip.ZipFile}.
     */
    private static Path toLocalPath(String entry) {
        if (entry == null || entry.isBlank()) {
            return null;
        }
        String value = entry.trim();
        if (value.startsWith("jar:nested:")) {
            // jar:nested:/abs/app.jar/!BOOT-INF/lib/x.jar!/  →  /abs/app.jar
            String rest = value.substring("jar:nested:".length());
            int bang = rest.indexOf("!/");
            if (bang > 0) {
                rest = rest.substring(0, bang);
            }
            value = rest;
        } else if (value.startsWith("file:")) {
            try {
                return Path.of(URI.create(value));
            } catch (Exception e) {
                value = value.substring("file:".length());
            }
        }
        try {
            return Path.of(value);
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    /** True when the jar holds the Playwright driver tree. */
    private static boolean containsDriverTree(Path jar) {
        try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().startsWith("driver/")) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }
}

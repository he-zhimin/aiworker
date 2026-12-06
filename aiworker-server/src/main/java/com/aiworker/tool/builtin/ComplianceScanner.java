package com.aiworker.tool.builtin;

import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-side hard compliance scan for content bound for 公众号 / 小红书.
 * Model-side self-checks (skills) can be skipped or hallucinated; this is a
 * deterministic backstop that publish paths can enforce.
 *
 * <p>Four categories, roughly ordered by account risk:
 * <ul>
 *   <li>{@code 广告法极限词} — 绝对化用语（最/第一/唯一/国家级/100%…）</li>
 *   <li>{@code 微信诱导} — 诱导分享/关注（集赞/助力/分享解锁/关注才能看…）— WeChat's most account-fatal rule</li>
 *   <li>{@code 承诺收益/效果} — 保本/稳赚/包过/根治…</li>
 *   <li>{@code 医疗功效} — 治愈/抗癌/包瘦/排毒…</li>
 * </ul>
 * The first three are treated as high-risk (a publish path may block on them).
 */
final class ComplianceScanner {

    private ComplianceScanner() {
    }

    /** Category name → matching pattern. Ordered by severity for stable output. */
    private static final Map<String, Pattern> RULES = loadRules();

    /** Categories that a publish path should hard-block on. */
    private static final List<String> HIGH_RISK = loadHighRisk();

    private static Properties loadProperties() {
        Properties props = new Properties();
        ClassPathResource resource = new ClassPathResource("compliance-rules.properties");
        try (InputStream in = resource.getInputStream();
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            throw new IllegalStateException("Missing required compliance config: compliance-rules.properties", e);
        }
        return props;
    }

    private static String prop(Properties props, String key) {
        String override = System.getProperty("aiworker.compliance." + key);
        if (override != null && !override.isBlank()) return override;
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing compliance rule key: " + key);
        }
        return value.trim();
    }

    private static Map<String, Pattern> loadRules() {
        Properties props = loadProperties();
        Map<String, Pattern> rules = new LinkedHashMap<>();
        for (int i = 1; ; i++) {
            String prefix = "category." + i + ".";
            String name = props.getProperty(prefix + "name");
            if (name == null || name.isBlank()) break;
            rules.put(name.trim(), Pattern.compile(prop(props, prefix + "pattern")));
        }
        if (rules.isEmpty()) {
            throw new IllegalStateException("No compliance rules configured");
        }
        return rules;
    }

    private static List<String> loadHighRisk() {
        Properties props = loadProperties();
        List<String> highRisk = new ArrayList<>();
        for (int i = 1; ; i++) {
            String prefix = "category." + i + ".";
            String name = props.getProperty(prefix + "name");
            if (name == null || name.isBlank()) break;
            if (Boolean.parseBoolean(prop(props, prefix + "high-risk"))) {
                highRisk.add(name.trim());
            }
        }
        return List.copyOf(highRisk);
    }

    /** One category's hits. */
    record CategoryHit(String category, List<String> terms, boolean highRisk) {}

    /** Full scan result. */
    record Result(List<CategoryHit> hits) {
        boolean clean() {
            return hits.isEmpty();
        }

        boolean hasHighRisk() {
            return hits.stream().anyMatch(CategoryHit::highRisk);
        }
    }

    /** Scan text for policy violations across all categories. */
    static Result scan(String text) {
        List<CategoryHit> hits = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return new Result(hits);
        }
        for (Map.Entry<String, Pattern> rule : RULES.entrySet()) {
            List<String> terms = new ArrayList<>();
            Matcher m = rule.getValue().matcher(text);
            while (m.find()) {
                String term = m.group();
                if (!terms.contains(term)) {
                    terms.add(term);
                }
            }
            if (!terms.isEmpty()) {
                hits.add(new CategoryHit(rule.getKey(), terms, HIGH_RISK.contains(rule.getKey())));
            }
        }
        return new Result(hits);
    }

    /**
     * Scan with additional user-supplied banned words merged in as a
     * (non-high-risk) {@code 自定义禁用词} category — e.g. the user's
     * {@code banned_words} memory or brand-forbidden terms.
     */
    static Result scan(String text, Collection<String> extraTerms) {
        Result base = scan(text);
        if (extraTerms == null || extraTerms.isEmpty() || text == null || text.isBlank()) {
            return base;
        }
        List<String> hitTerms = new ArrayList<>();
        for (String t : extraTerms) {
            if (t == null) {
                continue;
            }
            String term = t.trim();
            if (!term.isEmpty() && text.contains(term) && !hitTerms.contains(term)) {
                hitTerms.add(term);
            }
        }
        if (hitTerms.isEmpty()) {
            return base;
        }
        List<CategoryHit> all = new ArrayList<>(base.hits());
        all.add(new CategoryHit("自定义禁用词", hitTerms, false));
        return new Result(all);
    }

    /** Render a scan result as a short Chinese report. */
    static String report(Result result) {
        if (result.clean()) {
            return "✅ 合规扫描：未命中极限词 / 诱导词 / 承诺收益 / 功效违禁词。";
        }
        StringBuilder sb = new StringBuilder("⚠️ 合规扫描命中：\n");
        for (CategoryHit h : result.hits()) {
            sb.append("- [").append(h.category()).append(h.highRisk() ? " · 高危" : "")
              .append("] ").append(String.join("、", h.terms())).append('\n');
        }
        sb.append(result.hasHighRisk()
                ? "含高危词，发布前必须替换（尤其微信诱导词，易限流/封号）。"
                : "建议替换后再发布。");
        return sb.toString();
    }
}

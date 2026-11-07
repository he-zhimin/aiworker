// Workflow: rename Lombok boolean isX() -> getX() at compiler-reported call sites — WAVE 3 (TEST sources)
export const meta = {
  name: 'fix-lombok-isget',
  description: 'WAVE 3: rename isX() to getX() at 58 Lombok boolean call sites across 13 test files',
  phases: [
    { title: 'Fix', detail: 'one agent per test file, precise line-level renames' },
  ],
}

// The project uses lombok.config with lombok.getter.noIsPrefix=true
// => boolean field `enabled` gets `getEnabled()`, NOT `isEnabled()`.

const TABLE = `src/test/java/vip/aiworker/memory/service/DreamFlagGuardTest.java	70:isFocusedEnabled,73:isFocusedEnabled,80:isArchiveEnabled,83:isArchiveEnabled
src/test/java/vip/aiworker/skill/lifecycle/SkillCuratorJobTest.java	171:isDryRun,184:isDryRun
src/test/java/vip/aiworker/skill/lifecycle/SkillCuratorReportTest.java	43:isDryRun,65:isDryRun
src/test/java/vip/aiworker/skill/manifest/SkillManifestParserTest.java	108:isLessonsEnabled,230:isLessonsEnabled,232:isMemoryWritesAllowed,258:isRerank
src/test/java/vip/aiworker/skill/runtime/SkillSecurityServiceTest.java	114:isBlocked,129:isPassed,130:isBlocked,158:isPassed,159:isBlocked,176:isPassed,177:isBlocked,189:isPassed,190:isBlocked,229:isBlocked,243:isBlocked,258:isBlocked,273:isPassed,274:isBlocked,40:isPassed,41:isBlocked,57:isPassed,58:isBlocked,72:isBlocked,86:isBlocked
src/test/java/vip/aiworker/skill/template/SkillTemplateRegistryTest.java	99:isRequired
src/test/java/vip/aiworker/stt/provider/OpenAiSttProviderTest.java	106:isSuccess,121:isSuccess,49:isSuccess,71:isSuccess,92:isSuccess
src/test/java/vip/aiworker/team/tool/TeamTasksToolTest.java	209:isRequireApproval
src/test/java/vip/aiworker/tool/browser/BrowserLauncherManualProbe.java	46:isSuccess
src/test/java/vip/aiworker/tool/browser/BrowserPropertiesTest.java	23:isAllowPrivateNetwork,25:isIgnoreHttpsErrors,27:isSsrfCheckEnabled,48:isAllowPrivateNetwork,50:isAllowPrivateNetwork,58:isIgnoreHttpsErrors,60:isIgnoreHttpsErrors
src/test/java/vip/aiworker/tool/browser/PageSnapshotProbe.java	59:isSuccess
src/test/java/vip/aiworker/tool/builtin/SkillManageToolWriteFileTest.java	66:isBlocked
src/test/java/vip/aiworker/tool/service/AvailableToolServiceTest.java	118:isAvailable,119:isAvailable,145:isAvailable,146:isAvailable,64:isAvailable,65:isStale,78:isStale,81:isAvailable,99:isAvailable`

const ROWS = TABLE.trim().split('\n').map((line) => {
  const [path, sites] = line.split('\t')
  return {
    path,
    sites: sites.split(',').map((p) => {
      const [lineNo, method] = p.split(':')
      return { line: Number(lineNo), method }
    }),
  }
})

const FIX_SCHEMA = {
  type: 'object',
  required: ['file', 'actions'],
  additionalProperties: false,
  properties: {
    file: { type: 'string' },
    actions: {
      type: 'array',
      items: {
        type: 'object',
        required: ['line', 'method', 'outcome'],
        additionalProperties: false,
        properties: {
          line: { type: 'integer' },
          method: { type: 'string' },
          outcome: { type: 'string', enum: ['fixed', 'skipped'] },
          reason: { type: 'string' },
        },
      },
    },
  },
}

function buildPrompt(row) {
  const sites = row.sites.map((s) => `${s.line}\t${s.method}`).join('\n')
  return `You are fixing Java compilation errors caused by a project-wide Lombok convention mismatch.

PROJECT CONVENTION: This Spring Boot repo has lombok.config with \`lombok.getter.noIsPrefix=true\` (in the repo root AND in aiworker-server/). Lombok therefore generates \`getX()\` for a boolean field \`x\` — it does NOT generate \`isX()\`. The Java compiler currently reports "cannot find symbol method isX()" at the listed lines in a TEST file; the correct accessor is \`getX()\`.

FILE TO FIX (absolute path — use this exact path for Edit/Read):
D:\\\\projectFile\\\\myProject\\\\AIWorker\\\\{row.path}

COMPILER-REPORTED CALL SITES (line<tab>method to rename):
${sites}

STEP-BY-STEP:
1. Read the file around each listed line (30 lines of context). A listed line is approximate — the call is the nearest occurrence of \`.X()\` or \`::X\` (where X = the is-method) to that line. Some lines may contain multiple calls.
2. Determine the receiver object's declared type. Confirm it is a Lombok-annotated class (@Data, @Getter, @Builder, or @ConfigurationProperties + @Data) holding a primitive boolean field whose name equals the suffix after "is" (e.g. isEnabled -> boolean "enabled"). The generated getter is then getX().
   - The receiver may be produced by a builder or chained accessor (e.g. \`b.assertThat(...).isBlocked()\`, \`props.getPrivacy().isEnabled()\`). Only the LEAF is-method on the Lombok boolean field gets renamed.
   - Sometimes the is-method is an ASSERTION from AssertJ (e.g. \.isEqualTo(), \.isTrue(), \.isEmpty(), \.isNotNull()) — THOSE MUST NOT be renamed. A dangerous hint: if the method also appears on asserts like \`isZero()\`/\`isPresent()\`/Object-style, skip it. Only rename when the receiver is a Lombok domain object (SkillValidationResult, SkillManifest.FeatureDef, BrowserProperties, SttResult, etc.) — NOT a mockito/assertj assertion.
3. If confirmed: Edit ONLY that call — \`isX() -> getX()\` for instance calls, \`Type::isX -> Type::getX\` for method references. Preserve indentation and all surrounding code exactly. Do not reformat.
4. If the receiver is NOT a Lombok boolean getter (a record accessor, interface method, hand-written isX() method, or AssertJ/Matcher assertion), DO NOT EDIT it; record it as skipped with the reason.
5. Do NOT change any other lines. Do NOT run build commands.

REPORT via structured output: one action per listed site with outcome "fixed" or "skipped".`
}

phase('Fix')
const results = await pipeline(
  ROWS,
  (row) => agent(buildPrompt(row), { label: row.path.split('/').pop(), phase: 'Fix', schema: FIX_SCHEMA }),
)
const ok = results.filter((r) => r && Array.isArray(r.actions))
const fixed = ok.flatMap((r) => r.actions.filter((a) => a.outcome === 'fixed'))
const skipped = ok.flatMap((r) => r.actions.filter((a) => a.outcome === 'skipped'))
log(`fixed=${fixed.length} skipped=${skipped.length} of ${ROWS.length} files`)
return { completedFiles: ok.length, fixedCount: fixed.length, skipped }
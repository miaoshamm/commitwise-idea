# CommitWise for IntelliJ IDEA

Use your own model to name Git branches, write commit messages and review code changes in your JetBrains IDE. Keys stay in the IDE PasswordSafe. CommitWise never commits or pushes automatically.

[![JetBrains Marketplace](https://img.shields.io/jetbrains/plugin/v/35543?label=marketplace)](https://plugins.jetbrains.com/plugin/35543-commitwise)
[![Downloads](https://img.shields.io/jetbrains/plugin/d/35543)](https://plugins.jetbrains.com/plugin/35543-commitwise)

**Official site: <https://commitwise.aikio.blog/>**

## Highlights

| Capability | What it does |
|------------|--------------|
| Generate a branch name | Turn a description and the current date into a short English branch name. Search across remotes, edit or copy the result, or create and switch to a local branch. |
| Generate commit message | Generate in the background from the files checked in Commit. Choose a template, stop the request or restore the previous draft from the toolbar. |
| Code review | Review the same selection in the background. Track defects, security, performance, maintainability and test coverage by file and line. |
| Editor markers | Review results show as squiggles on the exact line; `Alt+Enter` offers "Apply suggestion" and "Open report" Quick Fixes. |
| Apply suggestion | Replace the line / insert below / cancel, preview before applying, undoable. |
| Review report | Select an issue for details, double-click to navigate, preview a fix or export Markdown. Re-run the last review with its original repository and paths. |
| Model providers | OpenAI-compatible (DeepSeek / Qwen / Moonshot / GLM / self-hosted gateway), Anthropic, Azure OpenAI, local Ollama. |
| Model list | Auto-fetch `/models` (24h cache + refresh), merged with manual candidates, searchable picker. |
| Context control | Per-file and total char budgets, glob exclusion, secret redaction before sending; oversized files dropped largest-first. |
| History | Last 10 commit messages (ring buffer) with restore / copy / delete. |
| Status bar | See the active model, project task or last issue count. Click for the same shortcuts at any time, including cancellation while busy. |
| Settings | Configure the model first. Expand commit, review, context and privacy, templates or advanced request parameters when needed. |

## Install

| Channel | For | How |
|---|---|---|
| [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/35543-commitwise) | IntelliJ IDEA / WebStorm / PyCharm and other JetBrains IDEs | `Settings → Plugins → Marketplace`, search **CommitWise**, Install |
| Offline `.zip` | Air-gapped machines, pinned versions | Download `commitwise-idea-<version>-signed.zip` from [Releases](https://github.com/miaoshamm/commitwise-idea/releases), then `Settings → Plugins → ⚙ → Install Plugin from Disk…` |
| [VS Code Marketplace](https://marketplace.visualstudio.com/items?itemName=miaosha-ikio.commitwise) / [Open VSX](https://open-vsx.org/extension/miaosha-ikio/commitwise) | VS Code, Cursor, VSCodium | Different edition — see [commitwise-vscode](https://github.com/miaoshamm/commitwise-vscode) |

Requires IntelliJ IDEA 2024.3+ and the bundled Git integration (Git4Idea, enabled by default).

Screenshots, configuration examples and FAQ live on the official site <https://commitwise.aikio.blog/>.

## Usage

1. Open **Tools → CommitWise → 快速配置模型** or **Settings → Tools → CommitWise**. Choose a provider, URL and model and supply a key if required. Refreshing the model list keeps a custom model. **测试连接** uses the form values. Save to make them active. PasswordSafe keys are scoped to a provider and endpoint. Existing keys stay associated with the previously saved endpoint.
2. Open **Commit** and check the files you want to send. Generation and review operate on the selected files in one repository. If several repositories are checked, CommitWise uses the current file’s repository when it matches, or asks you to choose one. If the selection is unavailable, open Commit and check files before retrying. Selection is file-level, so a partially checked file can include other changes in that file.
3. Click **生成提交信息** to use the default template or the adjacent arrow to choose another. Keep editing while the request runs. Use the stop button or the status bar menu to cancel. If the draft or checked files change, choose whether to apply or copy the result. Use **恢复原草稿** to undo a write.
4. Click **审查勾选的变更**. The issue count updates without moving focus. Open **审查结果** from the status bar, select an issue for details or double-click to jump to code. Preview a suggestion before applying it, or use `Alt+Enter` on a marked line. Re-running keeps the previous result visible until the new review succeeds.

Custom keybindings are available under `Settings → Keymap → CommitWise`.

### Name and create a branch

Choose **AI 生成分支名称** from Git, the branch popup, Tools → CommitWise or Find Action. The repository selector appears only for projects with multiple repositories. No pending changes are required.

1. **创建自** defaults to the current branch or detached commit. The popup displays locally known remote branches while querying the servers, and reuses results in the same dialog. Type part of a name, a number or a remote such as `origin/`. Search ignores case and filters locally. Use **刷新** to reload without clearing the search, click or press Enter to select, or press Esc to keep the previous base.
2. Leave the type on **自动识别** or choose `feat`, `fix`, `bugfix`, `hotfix`, `refactor`, `docs`, `test`, `chore` or `perf`. Enter a description. CommitWise inserts the local month and day (MMDD) at generation time. For example, “Fix the login captcha” can produce `fix/1212-login-captcha` on December 12 or `fix/0105-login-captcha` on January 5. Automatic mode uses `fix` for ordinary fixes.
3. Press **Ctrl+Enter** (**Cmd+Enter** on macOS) to generate. Editing the description keeps the suggestion until you regenerate. Changing the base or selecting another ordinary prefix keeps the English text and uses no model request. The name must keep the generated date, any explicitly selected type, and one to four lowercase English words separated by single hyphens. Each word starts with a letter and may contain digits.
4. **复制名称** copies the name without changing Git. **创建并切换** creates a new local branch at the selected commit and switches to it. This requires Git with `switch` support. Before the first local commit, you can still generate and copy names or choose a remote base.

For a release, select **release** and enter `1.2.0` or `v1.2.0`. CommitWise builds `release/v1.2.0` locally without a date or model. Editing a valid release name updates the version field.

**What goes to the model?** Branch naming uses the description, type, repository name, current branch, technology hints and up to 20 module names inferred from tracked paths. It respects context exclusions and the redaction setting. The generated date, file contents, diffs, commit history, absolute paths, remote addresses, remote branch list and selected remote base stay out of this request.

**What does Git change?** The picker uses your Git credentials. Creating from `origin/develop` fetches that branch again, updates its remote-tracking reference and starts the new branch at the fetched commit. Your local `develop` stays in place. If fetching fails, creation stops. CommitWise checks for name collisions and changes to the current checkout, protects ignored files during the switch and never forces a checkout, stashes changes, sets the base as upstream or pushes. If Git reports a conflict, resolve it and retry with the same form.

## Build

The project ships with the Gradle Wrapper, so no local Gradle install is needed — only JDK 21+ (the JBR bundled with IntelliJ IDEA works).

```bash
# Compile
./gradlew compileKotlin

# Unit tests (206 cases across domain + infra + app)
./gradlew test

# Structure check + package (output: build/distributions/commitwise-idea-<version>.zip)
./gradlew verifyPluginStructure buildPlugin

# Compatibility verification (downloads plugin verifier + several IDE distros)
./gradlew verifyPlugin

# Launch a sandbox IDE with the plugin installed
./gradlew runIde
```

Version, since/until build, and platform SDK version live in `gradle.properties`.

### Local build with a slow network

By default the build fetches the IntelliJ Platform distributable (~1 GB) from JetBrains servers. If your network is restricted, set `useLocalIde=true` and point `localIdePath` at an installed IntelliJ IDEA in `gradle.properties` to use it as the compile SDK. Keep `useLocalIde=false` when building a release for the Marketplace.

### Test coverage

The existing unit tests in `src/test/kotlin` cover these areas.

| Test class | Cases | Coverage |
|------------|-------|----------|
| `DiffParserTest` | 11 | multi-file split, hunk line increment, add/delete/rename/binary, quoted paths, lossless patch round-trip |
| `GlobTest` | 7 | `**` / `*` / `?` semantics, anchored vs non-anchored, path normalization |
| `RedactTest` | 10 | ten redaction rules, key names preserved, ordinary code untouched |
| `PrepareDiffTest` | 11 | exclusion rules, binary/empty-hunk skip, per-file truncation, total-budget drop, redaction timing |
| `MessageValidatorTest` | 22 | fence/chitchat/quote cleanup, type validation, length and period warnings, gitmoji prefix, correction prompt |
| `ReviewParserTest` | 12 | fence/prose/trailing-comma/top-array tolerance, alias normalization, malformed entry count |
| `IssueMapperTest` | 12 | line-level anchoring and fallback, renamed old path, suffix match, severity filter/sort/limit |
| `RenderTemplateTest` / `TemplateRegistryTest` | 11 + 7 | variable substitution and missing vars, template validation, fallback rules |
| `ReviewMarkdownTest` | 7 | report header stats, per-file grouping, suggestion code blocks, truncation notice |
| `SseParserTest` / `NdjsonParserTest` | 13 + 4 | cross-chunk event split, `\n\n` and `\r\n\r\n` boundaries, multi-line data, comment frames |
| `DiffCollectorTest` | 11 | real temp repo: unborn HEAD, staged-only collection, delete/rename/binary, log order |
| `ConfigValidatorTest` / `ProviderPresetsTest` | 26 + 13 | URL validation, model backfill, request-param bounds, key warnings, endpoint matching |
| `PromptBuilderTest` | 16 | eleven template variables, truncation/exclusion notes, message assembly |
| `ModelCatalogTest` | 13 | chat vs non-chat detection, preference ordering, dedup, default model pick |

`DiffCollectorTest` actually runs `git init` in a temp directory; it self-skips when git is unavailable (JUnit `Assumptions`).

## Releasing

Two GitHub Actions workflows drive CI and releases:

| Workflow | Trigger | Purpose |
|----------|---------|---------|
| `.github/workflows/build.yml` | push/PR to `main` | `buildPlugin` + unit tests; uploads the `.zip` artifact, and on `main` publishes a **rolling pre-release** to GitHub Releases (tag `latest`) |
| `.github/workflows/release.yml` | tag `v*` or manual dispatch | auto version bump + `verifyPlugin` + `publishPlugin` to JetBrains Marketplace + GitHub Release |

### Version numbering (auto-increment)

The Marketplace accepts each version number **exactly once**. Re-uploading an existing version fails with
`The com.commitwise.idea plugin already contains version X.Y.Z in channel`, so the release workflow never trusts a
hand-written version blindly:

1. **Candidate version** — taken from the `vX.Y.Z` tag, the `workflow_dispatch` input, or `pluginVersion` in
   `gradle.properties` (in that order).
2. **Auto-bump** — `scripts/plugin-version.sh next <candidate>` queries
   `plugins.jetbrains.com/api/.../updates` and bumps the patch number until it lands on a version that has never been
   published. A candidate lower than the highest published version is also pushed to `highest + 1`.
3. **Publish with retry** — `scripts/publish-marketplace.sh` runs `publishPlugin`; if the upload still collides with an
   existing version (e.g. the plugin is not listed publicly yet, so the API cannot enumerate versions), it bumps the
   patch number and retries, up to `MAX_ATTEMPTS` (default 4).

So `v0.5.0` on a Marketplace that already holds `0.5.0` results in `0.5.1` being published, and the GitHub Release reports
both the requested and the actually published version. No manual version edits are required between releases.

You can run the same logic locally:

```bash
bash scripts/plugin-version.sh published        # 线上已发布版本
bash scripts/plugin-version.sh next 0.5.0       # 下一个可用版本
bash scripts/plugin-version.sh bump 0.5.0       # 纯 patch 自增
```

### Rolling pre-release (`latest`)

Every successful build on `main` updates a single pre-release named **Latest build (main)**, tagged `latest`, with the freshly built `.zip` attached. No tagging is needed — grab the newest build from the [Releases page](../../releases) any time.

The rolling release is marked `prerelease` with `make_latest: false`, so it never takes the "Latest" badge away from versioned releases (`v*`). Pull requests only build and upload a short-lived artifact; they never publish.

### Required GitHub Secrets

Configure under **Settings → Secrets and variables → Actions → New repository secret**:

| Secret | Required | Description |
|--------|----------|-------------|
| `PUBLISH_TOKEN` | yes | JetBrains Marketplace Personal Access Token — generate at <https://plugins.jetbrains.com/author/me/tokens>. |
| `CERTIFICATE_CHAIN` | yes | Certificate chain PEM — generate at Marketplace → your plugin → **Signing → Generate certificate chain**. Paste the PEM as-is (multi-line is fine) or its base64 encoding; the workflow accepts both. |
| `PRIVATE_KEY` | yes | The private key returned together with the chain. Paste the PEM as-is or its base64 encoding. |
| `PRIVATE_KEY_PASSWORD` | optional | Password for the private key, if you set one when generating the certificate. |

> **Why signing is required.** Since the 2021.2 release cycle, JetBrains Marketplace rejects unsigned plugin uploads. The `signPlugin` task runs automatically before `publishPlugin` whenever `CERTIFICATE_CHAIN` + `PRIVATE_KEY` are present.

### First-time publishing checklist

1. **Upload the first version manually.** The Marketplace requires the very first version of a new plugin to be uploaded via the web UI — `publishPlugin` only works for plugins that already exist in the Marketplace. Build locally with `./gradlew buildPlugin`, sign it (`./gradlew signPlugin` if you have the env vars set, or use the Marketplace's web upload which signs server-side), then submit at <https://plugins.jetbrains.com> → **Add new plugin**. Approval is reviewed by JetBrains.
2. **Generate the signing certificate** on the plugin's Marketplace page once it exists.
3. **Add the four secrets** listed above to the GitHub repository.
4. **Tag a release** with `git tag v0.5.1 && git push --tags`. The release workflow builds, verifies, signs, publishes and
   creates a GitHub Release with the `.zip` attached. The version number is resolved automatically (see
   [Version numbering](#version-numbering-auto-increment)), so `pluginVersion` in `gradle.properties` does not have to be
   bumped by hand — it only acts as the default candidate when no tag/input is given.

### Manual dispatch

`Actions → Release → Run workflow` lets you publish without creating a tag. Leave the version field empty to use
`pluginVersion` (auto-bumped if taken), or type an explicit SemVer string; there is also an option to skip the Plugin
Verifier for a faster (but less safe) run.

## Code layout

Mirrors the VSCode edition layer by layer; the domain layer has zero IDE dependencies and is fully unit-testable:

```
src/main/kotlin/com/commitwise/idea/
├── domain/                 # pure Kotlin, no IDEA deps
│   ├── diff/               # parseDiff / renderFilePatch / glob / redact / budget
│   ├── branch/             # branch types, local date formatting, release and name validation
│   ├── commit/             # output cleanup, format validation, correction prompt
│   ├── prompt/             # template rendering, six built-in templates, registry
│   └── review/             # JSON-tolerant parse, diff alignment, Markdown report
├── infra/                  # talks to the outside world
│   ├── ai/                 # four adapters (SSE / NDJSON incremental), retry, catalog, cache
│   ├── git/                # Git CLI wrapper, repository discovery, changes, remote lookup and branch creation
│   ├── config/             # provider presets, config validation
│   └── log/
├── app/                    # branch naming, commit generation, code review
├── ui/                     # settings, tool window, report, dialogs, status bar, apply suggestion
├── inspection/             # squiggles + Quick Fix
├── actions/                # actions (Tools menu + commit toolbar + editor popup)
└── services/               # persistence: settings, history, review store, secrets
```

## Differences from the VSCode edition

Feature-equivalent, different medium:

- Settings, history, review results are stored in IDE XML state files (`commitwise.xml` + project-level `PropertiesComponent`) instead of `settings.json` / `globalState`.
- Keys live in PasswordSafe (the system credential store), matching VSCode `SecretStorage` behavior.
- The review report renders as Swing HTML instead of a Webview; button layout is adjusted accordingly.
- Quick Setup merges the VSCode wizard's four sequential inputs into a single form.

## Known limitations

- If CommitWise cannot locate the commit field after opening Commit, use the notification to copy the result. Clipboard contents change only on request.
- Azure OpenAI does not expose a model-list endpoint; the deployment name must be entered manually.
- Editor markers are scoped to the current review result; clearing the result removes the squiggles.

## License

MIT

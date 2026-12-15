# Keep a Changelog -> https://keepachangelog.com
# IntelliJ Platform Gradle Plugin (changelog) reads this file and injects the
# matching version block into plugin.xml <change-notes> at build time.

# Changelog

## [Unreleased]

## [0.7.2] - 2026-12-15

### Fixed
- Anchor the commit template menu to the clicked toolbar arrow. Keyboard shortcuts use the IDE's preferred popup position for the current context.

## [0.7.1] - 2026-12-15

### Fixed
- Restore compatibility with IntelliJ IDEA 2024.3 when reading checked files and locating the commit message field. This release includes the workflow changes from the unreleased 0.7.0 build.

### Changed
- Generate commit messages and review checked files in cancellable background tasks. The Commit toolbar provides a template picker, stop action and draft recovery. Each project has its own task and review status.
- Preserve edits made while waiting for a message. Apply or copy the suggestion explicitly when the draft or selection has changed.
- Open branch naming from Git, the branch popup or Tools. Search local tracking records and live remote branches in one popup. Use Ctrl+Enter (Cmd+Enter on macOS) to generate and change a prefix without losing the description.
- Open the same shortcut menu from the status bar at any time. Review results update without taking focus. Repeating a review keeps the previous report until a new one succeeds.
- Share the model form between Quick Setup and Settings. Test unsaved values, refresh models without losing manual entries, and store credentials separately for each provider and endpoint.

## [0.6.0] - 2026-12-15

### Added
- Generate an editable English branch name from a task description and a project summary with **Tools → CommitWise → 生成分支名称**. No pending changes are required.
- Choose a prefix or use automatic classification. The plugin automatically adds the local month and day (MMDD), including leading zeros. Release names such as `release/v1.2.0` are generated offline.
- Search and refresh branches across remotes, change the base without regenerating, copy the name or create and switch from the current commit or the freshly fetched remote branch.
- Check for checkout changes and local branch collisions. Keep ignored files protected without force, automatic stashing, upstream setup or pushing.
- Apply context exclusions and secret redaction settings to the branch summary. No file contents, diffs, history or remote branch data are sent to the model for branch naming.

## [0.5.2] - 2026-10-29

### Changed
- The plugin's vendor link now points at the official site <https://commitwise.aikio.blog/>
  instead of a GitHub profile URL that no longer resolves (it returned 404 from the
  Marketplace plugin page).
- The Marketplace description ends with a link to the official site, so the plugin
  page, the VSCode edition and the site itself all lead to the same place.
- README gained the website entry, Marketplace version/download badges, and an
  install table covering JetBrains Marketplace, the offline signed `.zip`, and the
  VS Code / Open VSX editions. The old "once published" wording is gone — 0.5.1
  shipped on 2026-10-27.

## [0.5.1] - 2026-10-27

### Changed
- Release pipeline now assigns a fresh version number on every run: if the target
  version already exists on the JetBrains Marketplace, the patch number is bumped
  automatically instead of failing the upload.

## [0.5.0] - 2026-10-27

### Added
- One-click generation of Conventional Commits / Angular / Gitmoji / plain-text
  commit messages from the staged diff or Commit-dialog selected files.
- Five-dimension code review (defect / security / performance / maintainability /
  test) with issues aligned to exact added lines; file-level fallback when the
  line is not in the diff.
- Editor squiggles + `Alt+Enter` Quick Fix to apply a suggestion (replace /
  insert below / cancel) with undo support.
- Standalone review report window + "Copy as Markdown"; tool window grouped by
  file with click-to-jump.
- Four model providers: OpenAI-compatible (DeepSeek / Qwen / Moonshot / GLM /
  self-hosted gateway), Anthropic, Azure OpenAI, Ollama (local).
- Model list auto-fetch from `/models` with 24h cache + refresh, merged with
  manual candidates, searchable picker.
- Context budget control: per-file and total char limits, glob exclusion rules,
  secret-like redaction before sending; oversized files dropped largest-first.
- Commit message history (last 10, ring buffer) with restore / copy / delete.
- Status bar widget showing current model and last review issue count.
- Settings page with six sections: model service / request params / commit /
  code review / context & privacy / custom templates.
- Quick Setup wizard with eight built-in endpoints and connection test.
- Pre-flight config check: missing model or API key triggers a guided notice
  instead of a runtime error.
- Commit-dialog aware: reads checkbox-selected files (IDEA commit flow) rather
  than only `git diff --cached`.
- Flat toolbar buttons in the Commit dialog (not a popup menu).
- 206 unit tests covering diff parsing, redaction, glob, template rendering,
  commit validation, review parsing, issue mapping, SSE/NDJSON streaming, git
  collection, config validation, model catalog, prompt building.

### Fixed
- Gson lenient mode silently accepting prose-prefixed JSON as a string, which
  made the review-response tolerance path unreachable.
- URL scheme case-sensitivity rejecting `HTTPS://` inputs.
- `EndpointPresets` exact-match only, so a DeepSeek base URL without `/v1`
  fell back to an OpenAI model name and failed at runtime.
- Commit history never recording the branch name.

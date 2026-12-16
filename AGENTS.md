# Repository working rules

## Subagent usage and token budget

- Default to completing work in the primary agent. Do not start, resume, or delegate work to subagents unless the repository owner explicitly requests or authorizes subagent use for the current task.
- Task complexity, available concurrency, or a generic skill workflow does not by itself authorize subagent use. Do not repeatedly ask for authorization; continue independently where possible.
- When subagents are explicitly authorized, keep delegation narrowly scoped and avoid duplicate investigation, repeated reviews, and unnecessary context transfer. Reuse existing findings and verification evidence to conserve tokens.

## Build and verification resources

- Avoid repeated or unnecessary tests. Prioritize resources for producing usable builds and completing the requested implementation.
- Select verification according to the files and behavior changed. Run the required checks once; broaden or repeat them only when new changes, failures, or unresolved concerns justify it.
- Reuse successful verification when the relevant source files and build configuration are identical. Record the verified commit, workflow link, and source comparison; do not describe reused results as a new run.
- Documentation-only changes do not require application builds or full regression suites. Check the document and diff instead, and avoid triggering unrelated CI.
- Do not repeatedly rebuild the same APK or other artifact without a concrete change or diagnostic purpose. Avoid duplicate local and CI runs that establish the same result.
- Keep meaningful regression tests and required release checks. Resource conservation must not hide failures, weaken acceptance criteria, or substitute automated results for real-device evidence.

## Temporary resources and evidence

- The repository owner authorizes deletion of resources created solely for temporary testing, including temporary verification branches, disposable fixtures, and local scratch artifacts, once they are no longer needed.
- Confirm that a resource is temporary before deletion. Preserve implementation branches, reusable build dependencies and caches, committed regression tests, release artifacts, user data, and acceptance evidence.
- Record progress and verification evidence in the corresponding GitHub Issues and PRs. Do not create TODO files.
- Write code comments in English and PR descriptions in both Chinese and English.

## Development versions

- Every Android APK offered to the owner for installation must pass `tools/verify-android-signature.py` against the persistent certificate in `tools/android-signing.json`. A temporary debug certificate is not an acceptable delivery substitute. Keep debug/UI fixtures clearly labeled internal; never ask the owner to uninstall or clear data to bypass a certificate mismatch. Keep private signing material inside the existing signing step.

- Read the current development version from `i18n/config.json`; do not reset it to a historical preview series. Preserve published release assets and their original version/source metadata.
- `i18n/config.json` is the release-version and build-number authority for all clients. After changing it, run `python3 tools/version.py --write` and `python3 tools/generate-i18n.py`; verify with `python3 tools/version.py --check`.
- Synchronize this version change into an older implementation branch before building it. Preserve its actual source revision and feature/acceptance boundaries; sharing a version does not imply sharing every platform feature.
- Keep Apple/Windows numeric package versions separate from the full preview identifier, and keep Debian previews ordered below the eventual stable release. Publishing and merging remain separate actions.

## Repository and documentation navigation

- Start at `docs/README.md` and `docs/status.md`; check current source, GitHub PRs and Issues before giving progress or next-step advice. Status snapshots have dates and are not automatically authoritative for later commits.
- Keep historical plans and evidence intact and mark their scope; do not reinterpret old NIM2 or early Mesh notes as current implementation state.
- Keep existing module paths stable unless a task requires migration. Describe ownership and build boundaries in `docs/repository-map.md`; avoid broad moves that break source reuse, workflows or links.
- Local machine inventories and cleanup logs belong outside the tracked source tree. Preserve reusable toolchains/caches, signing material, acceptance evidence, user attachments and delivered packages. Remove only individually identified disposable outputs or verified redundant installers; never use broad cleanup commands as a substitute for inspection.

## 算力预算与测试授权纪律

- 最小授权原则： 严格按照用户指定的任务范围执行，不得擅自扩大工作内容。
- 最小测试原则： 默认只执行与本次修改直接相关、足以验证修改正确性的测试。
- 事前审批制度： 全量测试、跨平台测试、压力测试、性能基准测试、额外探索性测试，必须获得用户明确授权。
- 禁止重复消耗： 已通过的测试不得无理由重复执行。不得为了增加信心而反复验证相同内容。
- 异常停止机制： 如果测试失败，不得无限制地进入修复、测试、再修复的循环。超出原任务范围时，应停止并报告。
- 禁止变相扩大范围： 不得通过子智能体、后台任务、CI 或其他工具规避上述限制。
- 预算优先原则： 算力额度是用户的有限资源。不得擅自以代码质量、工程完整性或最佳实践为由增加消耗。
- 授权解释原则： 用户未明确禁止某项操作，不代表用户已经授权该项操作。

发现额外问题时，可以记录并提出建议，但未经授权不得执行。

# Open-Source Release Checklist (`v3.1.0`)

Use this checklist before tagging or publishing a clean public GitHub release of **Microduck AI Companion**.

---

## 1. Automated Verification Gate
- [ ] **Android JVM Unit Tests:** `cd android && ./gradlew testProdDebugUnitTest` passes with 0 failures.
- [ ] **Android Builds:** `./gradlew assembleProdDebug assembleUitestDebug assembleUitestDebugAndroidTest` succeed cleanly.
- [ ] **Windows Unit Tests:** `cd windows && python -m unittest discover -s tests -p "test_*.py" -v` passes with 0 failures.
- [ ] **Rust Audio Bridge:** `cargo check` and `cargo run --manifest-path duck-audio-bridge-rs/Cargo.toml -- --self-test` pass cleanly.
- [ ] **5-Language i18n Parity:** All 5 files (`de`, `en`, `fr`, `es`, `zh`) in `shared/i18n/` have identical keys, identical `{placeholder}` sets, and valid `help_and_troubleshooting.json`.

---

## 2. Public Export & Privacy Audit
- [ ] Run clean public export builder:
  ```bash
  python tools/export_public_oss.py
  ```
- [ ] Run automated OSS security audit against the export directory:
  ```bash
  python tools/oss_security_audit.py --target dist/microduck-public-oss
  ```
- [ ] Verify audit reports **0 errors**:
  - Zero real API keys (`sk-`, `AIza`, `ghp_`, `hf_`).
  - Zero real 64-hex `md1:` pairing codes.
  - Zero personal local filesystem paths (`C:\Users\...`, private project roots).
  - Zero personal identifiers, private Figma URLs, or hardcoded personal LAN IPs.
  - Zero oversized binaries (> 5 MB) and zero forbidden files (`.litertlm`, `.sqlite3`, `.db`, `local.properties`, `private/`, `Referenz/`).
- [ ] Verify `dist/microduck-public-oss/android/app/build.gradle.kts` defaults to `org.microduck.companion` and safe `DIAGNOSTIC` startup mode.
- [ ] Verify `dist/microduck-public-oss/.git` contains a single clean root commit with no legacy private history.

---

## 3. GitHub Community & Legal Hygiene
- [ ] `LICENSE` (Apache License 2.0) present and intact.
- [ ] `NOTICE` includes Pollen Robotics / Hugging Face / LiteRT-LM / OpenCV SFace / third-party attributions.
- [ ] `CODE_OF_CONDUCT.md` (Contributor Covenant v2.1) present.
- [ ] `SECURITY.md` documents `DIAGNOSTIC` startup default and private vulnerability reporting.
- [ ] `CONTRIBUTING.md` documents safety invariants, 5-language i18n rules, and test commands.
- [ ] `.github/ISSUE_TEMPLATE/` (`bug_report.md`, `feature_request.md`, `config.yml`) and `.github/PULL_REQUEST_TEMPLATE.md` present.
- [ ] `.github/workflows/ci.yml` contains zero personal literals and runs Android, Python, Rust, and `oss_security_audit.py`.

---

## 4. Publishing Steps
1. Inspect `git -C dist/microduck-public-oss status` and `git -C dist/microduck-public-oss log --stat -1`.
2. Add your public GitHub remote inside `dist/microduck-public-oss/`:
   ```bash
   git -C dist/microduck-public-oss remote add origin https://github.com/<org-or-user>/microduck-companion.git
   git -C dist/microduck-public-oss push -u origin main
   ```
3. Enable **Private Vulnerability Reporting** in GitHub (`Settings → Code security → Private vulnerability reporting`).
4. Verify GitHub Actions CI passes green on `main`, then create release tag `v3.1.0`.

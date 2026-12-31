## Summary
Describe what this pull request changes and why.

## Component(s) Touched
- [ ] `android/`
- [ ] `windows/`
- [ ] `duck-audio-bridge-rs/`
- [ ] `shared/contract/` or `shared/i18n/`
- [ ] `docs/` or `tools/`

## Safety, Privacy & Quality Checklist
- [ ] All physical motion commands pass through `SafetyGatekeeper` (no direct LLM-to-motor/shell execution).
- [ ] Startup default remains **Mode 1 (`DIAGNOSTIC` / Rest — motors off)**; walking requires explicit confirmation.
- [ ] Cloud APIs remain strictly opt-in with zero silent fallback when offline.
- [ ] If any UI strings were added or modified, all 5 `shared/i18n/{de,en,fr,es,zh}.json` files have 100% key and `{placeholder}` parity.
- [ ] No secrets, API keys, `md1:` setup codes, local paths, databases, or `.litertlm`/`.onnx` binaries are committed.

## Verification Run
- [ ] Android JVM tests: `./gradlew testProdDebugUnitTest`
- [ ] Windows unit tests: `python -m unittest discover -s tests -p "test_*.py" -v`
- [ ] Rust audio bridge check: `cargo check --manifest-path duck-audio-bridge-rs/Cargo.toml`
- [ ] OSS & i18n audit: `python tools/oss_security_audit.py --target .`

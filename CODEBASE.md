# NOVA codebase guide

This document describes the maintained application source and the purpose of the main directories. It is intended to make the repository easier to navigate without changing runtime behavior.

## Project layout

| Path | Purpose |
| --- | --- |
| `android/` | Native Android application and Gradle build |
| `desktop/` | Windows desktop host, local interface, and launch scripts |
| `.github/workflows/` | APK, desktop, and validation workflows |
| `.github/scripts/` | Shared scripts used by automation |
| `tmp/` | Versioned patch scripts referenced by repository workflows |
| `patches/` | Earlier engine patch files retained as development history |
| `wiki/` | Local wiki dataset used by the wiki workflow |

Do not remove files from automation or data directories based only on their names. Check the workflow references first.

## Android application

The Android app source is under `android/app/src/main/java/org/nova/`.

### Chat and message handling

- `MainActivity.kt` — main chat screen and activity-level coordination, including streaming, conversation actions, document tools, speech interactions, and update UI.
- `MessageAdapter.kt` — renders chat messages in the conversation list.
- `ChatText.kt` — chat text formatting and presentation helpers.
- `ChatStore.kt` — conversation persistence.
- `ChatsActivity.kt` — conversation history and selection.
- `ReplyTextCleaner.kt` — pure reply cleanup and quoted-question checks; Android knowledge-grounding checks remain in `MainActivity.kt`.
- `TextHeuristics.kt` — pure code-response checks, short/repeated reply detection, and typo-distance matching.

`MainActivity.kt` is currently a large coordinator. When adding a feature, prefer a focused class or helper for independent logic rather than adding another unrelated responsibility to this file. Extract existing behavior in small changes and run the Android build after each extraction.

### Model catalogue and inference

- `NovaEngine.kt` — app-scoped inference engine and model-load lifecycle.
- `ModelCatalog.kt` — available models and model metadata.
- `ModelDownloader.kt` — model downloads and imports.
- `ModelsActivity.kt` — model selection and management UI.
- `DeviceCapabilities.kt` — device capability checks used for model recommendations.

Keep model lifecycle and inference coordination in this group. UI screens should observe engine state rather than create competing engine instances.

### Documents, knowledge, and memory

- `PdfDoc.kt` — PDF and document handling.
- `Knowledge.kt` and `KnowledgeActivity.kt` — local knowledge and retrieval features.
- `WikiCore.kt` — wiki lookup support.
- `MemoryActivity.kt` — memory management UI.
- `BackupActivity.kt` — local backup and restore UI.

### Planning and study tools

- `Planner.kt`, `PlannerActivity.kt`, `ReminderStore.kt`, and `ReminderReceiver.kt` — planning and reminder behavior.
- `Study.kt`, `Exams.kt`, and `ExamsActivity.kt` — study and exam tools.
- `ReminderTimeParser.kt` — pure time parsing shared by reminders and scheduled sends.

### Platform and supporting features

- `Settings.kt` and `SettingsActivity.kt` — persisted preferences and settings UI.
- `NovaTheme.kt` and `NovaUi.kt` — shared visual styling and UI helpers.
- `NcieVoice.kt` and `NovaListener.kt` — speech-related features.
- `OsintActivity.kt`, `OsintEngine.kt`, `OsintPreferences.kt`, and `OsintUsernameSources.kt` — OSINT feature implementation.
- `NovaHealth.kt` and `HealthActivity.kt` — diagnostics and health checks.
- `UpdateActivity.kt` — application update UI and related operations.
- `NovaNet.kt` — shared network helpers.

## Windows desktop application

The desktop code is under `desktop/`. The Windows host is in `desktop/windows/`; the local interface is in `desktop/nova-web/`. Read `desktop/README.md` before changing the Windows runtime, WebView host, model paths, or packaging.

## Formatting and verification

- Follow `.editorconfig` for whitespace, line endings, and indentation.
- Android debug build: run `cd android` followed by `./gradlew assembleDebug` (or `gradlew.bat assembleDebug` on Windows).
- Pure helper tests live beside the application source under `android/app/src/test/java/org/nova/` (including `TextHeuristicsTest`, `ReplyTextCleanerTest`, and `ReminderTimeParserTest`).
- Use the repository's GitHub Actions workflows to verify APK, desktop, and automated checks. Inspect the failing job's first real error rather than relying only on the final summary.

## Repository hygiene

Do not commit:

- Local device logs or chat transcripts.
- Decompiled bytecode dumps.
- Old source snapshots or backup copies.
- Downloaded GGUF model files or local build outputs.

Keep the maintained Android and desktop source, CI scripts, and workflow data intact. Before deleting any file used by automation, search the workflow and script references.

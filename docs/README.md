# Libretto documentation

For installation, a first book, and the optional ChatGPT companion, start with the [app overview](../README.md). The [current release notes](releases/current.md) describe the latest published changes. [Unreleased changes](releases/unreleased.md) track work intended for the next release.

## Working on Libretto

| Task | Guide |
| --- | --- |
| Build the app, test a device, or locate stored data | [Android developer guide](../app/README.md) |
| Reproduce the sample library | [Public catalog and book bundle](../README.md#include-the-release-catalog-and-book) |
| Understand what happens after a tap, seek, or recording switch | [Position rules](position-rules.md) |
| Set up the Python tools and inspect data structures | [Tool setup](formats.md#commands) and [file formats](formats.md) |
| Prepare, review, or publish synchronized text | [Downloadable editions](book-packs.md) |
| Check timing by ear | [Checklist 1](checklist.md) is the default. [Checklist 2](checklist-2.md) is an opt-in alternative. |
| Check a signed APK or cut a release | [Release guide](releases.md) |
| Review the current UI and screenshot provenance | [Screenshot guide](demos/README.md) |

The [catalog bundled with the APK](../release/build-data.json) and the [index of downloadable editions](book-packs.md#files-and-trust) change independently. Refreshing the index can add synchronized text for a recording the catalog already knows. It cannot add a recording missing from the catalog.

## Design and research history

The [original proposal](proposal.md) and [Phase 1 mockups](../design/README.md) record design decisions. They include ideas that have since changed or remain unimplemented. For shipped behavior, use the Android guide and the release notes above.

Phase 0 ended on 1 December 2026 without the planned ten-work listening test. The following documents preserve the evidence and the procedure as they stood then.

- [Desk checks](phase0-desk-checks.md) record sources, access limits, and open questions.
- [Test set](phase0-test-set.md), [screening survey](phase0-survey.md), and [exploration set](phase0-exploration.md) describe the selections and automated observations.
- [Test procedure](phase0-test-run.md) describes the planned evaluation and a rehearsal. The rehearsal did not establish timing accuracy for the full catalog.

The evaluation tooling records the checksums of the checklist documents. Preserve those versions when interpreting existing review records.

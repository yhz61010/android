---
name: Git commit and code language rules
description: Commits and code comments in English; Co-Authored-By AI attribution is allowed
type: feedback
---

Git commit messages and code comments must always be written in English, regardless of conversation language.

Appending an AI attribution trailer (`Co-Authored-By: Claude ... <noreply@anthropic.com>`) to a commit message is allowed. The commit author and committer must still be the user's own git identity (`Michael Leo <yhzemail61010@aliyun.com>`); the trailer never replaces it.

**Why:** English keeps the commit history clean and consistent. The earlier ban on AI attribution (confirmed on 2026-09-15) was lifted by the user on 2026-12-17, who stated that all three repositories under `leo_projects` now allow the trailer.

**How to apply:** Write all commits and code comments in English. Keep the harness-provided `Co-Authored-By` trailer instead of stripping it; do not change the commit author or committer identity.

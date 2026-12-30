# Commit & PR rules

- No AI attribution anywhere: no `Co-Authored-By`, no `Claude-Session` trailer, no "Generated with ..." footer in commits, PR descriptions, code, or release notes.
- Commits are authored by the repo owner, not by the tool's default identity. Before the first commit of a session run:

  ```bash
  git config user.name "Arifian Ilham Nur Riandana"
  git config user.email "180601881+arifianilhamnrr@users.noreply.github.com"
  git config commit.gpgsign false
  ```

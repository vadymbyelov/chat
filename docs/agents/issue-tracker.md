# Local Markdown issue tracker

## File layout

- Keep each feature in `.scratch/<feature-slug>/`.
- Save its spec as `spec.md` and each ticket as
  `issues/<NN>-<slug>.md`, starting at `01`.
- Record status near the top of each ticket with a `Status:` line.
  Append discussion under `## Comments`.

## Publishing and fetching

Create the appropriate spec or ticket file to publish it. To fetch a ticket,
read its path or find its number in the relevant feature's `issues/` directory.

## Wayfinding

- Save the map as `.scratch/<effort>/map.md` and use the same ticket layout.
- Record each ticket's `Type:` as `research`, `prototype`, `grilling`, or `task`.
  List dependencies on a `Blocked by:` line.
- Pick the lowest-numbered open, unclaimed ticket whose dependencies are resolved.
  Set `Status: claimed` before starting work.
- To close a ticket, append `## Answer`, set `Status: resolved`, and add a short
  summary and ticket link under Decisions so far in the map.

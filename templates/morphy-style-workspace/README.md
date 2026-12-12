# AntiGem visual workspace starter

This is an example of the portable, file-based workspace model described in docs/antigem-next/morphy-and-github.md.

It is an original AntiGem template inspired by general visual-workspace patterns. It does not contain Morphy source code, assets, branding or private data.

## Contents

- project.json: project identity, kind, root and optional Git remote link.
- canvases/main.canvas: JSON Canvas board that can be opened by compatible canvas tools.
- flows/build-and-verify.flow.json: a typed task flow with an explicit approval step before release.

## Portability

The files are plain JSON, Markdown and JSON Canvas. They can be copied, inspected and version-controlled without AntiGem running. The current Android application does not yet import or render this new template automatically; the Rust workspace schema validates and preserves these formats, and an in-app workspace importer/canvas editor is a later integration milestone.

Replace the sample project ID and names before using this as a real project. The canvas file nodes refer to paths relative to this template folder.

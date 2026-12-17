# DITA-OT Google Doc Plugin

> **Caveat:** This plugin was generated with LLM assistance and is likely
> broken in non-trivial ways. Treat it as a proof of concept rather than
> production-ready software. Contributions and bug reports are welcome.

A DITA Open Toolkit plugin that renders DITA XML content as a Google Doc.

## Requirements

- DITA-OT 4.2 or later
- Java 17 or later
- Google Cloud project with Docs API and Drive API enabled

## Installation

Build the plugin:

    ./gradlew bundlePlugin

Install into DITA-OT:

    dita install build/distributions/redhat.dita.googledoc-1.0.0.zip

## Usage

If you're already logged in with `gcloud`, no extra configuration is needed:

    dita --input=mymap.ditamap --format=googledoc

To update an existing document instead of creating a new one:

    dita --input=mymap.ditamap --format=googledoc \
      --googledoc.doc.id=1BxiMVs0XRA5nFMdKvBdBZjgmUUqptlbs74OgVE2upms

## Running in a container

You can render content without installing Java or DITA OT.
The container builds the plugin, installs it into DITA OT, and prints the Google Doc URL.
You only need `podman` and an authenticated `gcloud` session on the host.

1. Build the image by running the following command:

        podman build -t dita-googledoc .

2. Authenticate with Google by running the following command:

        gcloud auth login --enable-gdrive-access

3. From the directory that holds your DITA content, render a map or topic by running the following command:

        podman run --rm -v "$PWD:/work:z" \
          -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
          dita-googledoc guide.ditamap

    The Google Doc URL prints at the end of the build.
    Any extra arguments pass through to `dita`, for example:

        podman run --rm -v "$PWD:/work:z" \
          -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
          dita-googledoc guide.ditamap --googledoc.doc.id=<doc_id> --filter=prod.ditaval

Alternatively, copy `container/dita-googledoc` to a directory on your `PATH` and run `dita-googledoc guide.ditamap`.
The wrapper fetches the token and mounts the current directory for you.

The container mounts only the current directory, so every file the map references must sit at or below it.
The access token is valid for about 60 minutes.

## Authentication

The plugin authenticates automatically using a cascade of methods (tried in order):

1. **Access token** — uses the `GOOGLE_OAUTH_ACCESS_TOKEN` environment variable if it is set. The container uses this method.
2. **gcloud CLI** (preferred) — uses your existing `gcloud auth` session. No files needed.
3. **Application Default Credentials** — honors the `GOOGLE_APPLICATION_CREDENTIALS` environment variable or credentials configured via `gcloud auth application-default login`.
4. **Interactive login** — if gcloud is installed but no session is active, opens a browser for Google sign-in.
5. **Explicit credentials file** — pass a service account or OAuth client JSON directly.

### Zero-config (gcloud)

If you have the [Google Cloud CLI](https://cloud.google.com/sdk/docs/install) installed and authenticated:

    gcloud auth login --enable-gdrive-access
    dita --input=mymap.ditamap --format=googledoc

### Service account (CI/CD)

    dita --input=mymap.ditamap --format=googledoc \
      --googledoc.auth.type=service \
      --googledoc.credentials=/path/to/service-account.json

### OAuth 2.0 (interactive, with refresh token)

    dita --input=mymap.ditamap --format=googledoc \
      --googledoc.auth.type=oauth \
      --googledoc.credentials=/path/to/client_secret.json

Opens a browser on first run. Stores a refresh token in `~/.dita-googledoc/tokens/` for subsequent runs.

## Parameters

| Parameter | Required | Default | Description |
|---|---|---|---|
| `googledoc.credentials` | No | — | Path to Google credentials JSON. If omitted, uses gcloud/ADC. |
| `googledoc.auth.type` | No | `auto` | `auto`, `service`, or `oauth`. `auto` tries gcloud, ADC, then interactive login. |
| `googledoc.doc.id` | No | — | Existing doc ID to update |
| `googledoc.folder.id` | No | — | Drive folder for new docs |
| `googledoc.token.dir` | No | `~/.dita-googledoc/tokens` | OAuth token storage |
| `googledoc.image.max.width` | No | `468` | Max image width in points |

## DITAVAL Filtering

The plugin supports DITAVAL filtering via the standard DITA-OT `--filter` parameter:

    dita --input=mymap.ditamap --format=googledoc \
      --filter=path/to/conditions.ditaval

Filtering (include/exclude) is handled by DITA-OT's preprocessing pipeline before
the Google Doc rendering stage. All standard DITAVAL filtering attributes
(audience, platform, product, etc.) are supported.

Note: DITAVAL flagging (visual styling of content based on conditions) is not
currently supported. Only include/exclude filtering is applied.

## Supported DITA Elements

- Topics (topic, concept, task, reference) with nested hierarchy
- Abstract and short description
- Sections and examples with titles
- Paragraphs, inline formatting (bold, italic, underline, monospace)
- Ordered and unordered lists with nesting support
- Definition lists
- Tables (CALS and simpletable models)
- Choice tables
- Code blocks and screen output
- Long quotes
- Images
- Cross-references (external links)
- Footnotes (inline rendering)
- Notes (note, warning, caution, danger, tip, important)
- Hazard statements (danger, warning, caution, notice)
- Task elements: prerequisites, context, steps, substeps, choices, result, post-requisites
- Related links

## Not Supported / Known Limitations

The renderer is permissive: unrecognized block elements still emit their text and
unrecognized inline elements pass their text through. However, the following are
**not** handled and either produce no output or lose their structure/formatting.

### Dropped entirely (no output)

- Index markup: `indexterm`, `index-see`, `index-see-also`, `index-sort-as`
- Metadata: `prolog`, `metadata`, `keywords`, `prodinfo`, `prodname`, `vrmlist`,
  `vrm`, `bookmeta`, `data`, `data-about`
- Titling alternates: `titlealts`, `navtitle`, `searchtitle`
- `desc`, `linkpool`, and `link`/`linktext` outside `related-links`

### Inline elements rendered as plain (unstyled) text

- `sup` / `sub` — no superscript or subscript
- `q` — no quotation marks added
- `ph`, `keyword`, `tt`, `menucascade` (the `>` separators are lost), `shortcut`,
  `wintitle`, `xmlelement`, `xmlatt`, and most other phrase/domain inlines

### Block elements flattened to run-on text

- `sl` / `sli` (simple lists) — no bullets or line breaks
- `parml` / `plentry` / `pt` / `pd` (parameter lists) — term/definition structure lost
- `lines` — line breaks not preserved
- Multimedia and foreign content: `object`, `video`, `audio`, `svg-container`,
  `mathml`, `foreign`, `unknown`
- `draft-comment` and `required-cleanup` are **not** filtered out and will leak
  into the output

### Table limitations

- Cell spanning (`@morerows`, `@spanspec`, `namest`/`nameend`) is ignored; merged
  cells are not supported
- Block content inside cells (lists, code blocks, inline formatting) is flattened
  to plain text
- `colspec` column widths are ignored

### Other

- Internal cross-references are rendered as text without a navigable link; only
  external (`scope="external"` or `http(s)`) links become clickable
- Footnotes render inline as `[n: text]` rather than as real Google Docs footnotes
- DITAVAL flagging (visual styling from conditions) is not supported; only
  include/exclude filtering is applied

## Development

Run tests:

    ./gradlew test

Build:

    ./gradlew bundlePlugin

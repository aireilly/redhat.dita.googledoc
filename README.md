# redhat.dita.googledoc

A DITA Open Toolkit plugin that renders a DITA map or topic as a Google Doc.

It runs the standard DITA-OT HTML5 build, merges the pages into one document in map order, converts that to `.docx` with [pandoc](https://pandoc.org), and lets Google Drive import the `.docx` as a Google Doc.
Lists, nesting, tables, code blocks, and inline formatting all come through, even for maps with hundreds of pages.

Bug reports and contributions are welcome.

## Prerequisites

- `podman`
- The [Google Cloud CLI](https://cloud.google.com/sdk/docs/install) (`gcloud`)

## Getting started

1. Log in to Google with Drive access:

       gcloud auth login --enable-gdrive-access

2. Pull the image:

       podman pull quay.io/rhn_support_aireilly/redhat.dita.googledoc

3. From the directory that holds your DITA content, render a map or topic:

       podman run --rm -v "$PWD:/work:z" \
         -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
         quay.io/rhn_support_aireilly/redhat.dita.googledoc guide.ditamap

   The Google Doc URL prints at the end of the build.
   That's it!

Extra arguments pass straight through to `dita`, for example:

    podman run --rm -v "$PWD:/work:z" \
      -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
      quay.io/rhn_support_aireilly/redhat.dita.googledoc guide.ditamap \
      --googledoc.doc.id=<doc_id> --filter=prod.ditaval

## Wrapper script

`scripts/dita-googledoc` does all three steps for you, so you don't have to remember the `podman run` line.

1. Install it somewhere on your `PATH`, for example:

       curl -fsSL -o ~/bin/dita-googledoc https://raw.githubusercontent.com/aireilly/redhat.dita.googledoc/main/scripts/dita-googledoc
       chmod +x ~/bin/dita-googledoc

2. From the directory that holds your DITA content, render a map or topic:

       dita-googledoc guide.ditamap

Extra arguments pass straight through to `dita`, the same as with `podman run`, for example:

    dita-googledoc guide.ditamap --googledoc.doc.id=<doc_id> --args.draft=no

The script:

- Reuses your `gcloud` session, and runs `gcloud auth login --enable-gdrive-access` only when it can't get an access token.
- Pulls the image on the first run, and again whenever quay.io has a newer one (`--pull=newer`).
- Stops early if `podman` or `gcloud` is missing, the input file doesn't exist, or the path is absolute or contains `..`.

Run `dita-googledoc --help` for usage.

*Heads-up:* if your `gcloud` session was created without Drive access, the script still uses it, and the upload fails inside the container.
Run `gcloud auth login --enable-gdrive-access` once to fix it.

## Draft comments

Each `<draft-comment>` renders where it sits as a yellow, italic block that starts with **Draft comment:** and the author.
`<required-cleanup>` content gets the same highlight.

The container shows draft content by default.
To hide it, add `--args.draft=no`, for example:

    podman run --rm -v "$PWD:/work:z" \
      -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
      quay.io/rhn_support_aireilly/redhat.dita.googledoc guide.ditamap --args.draft=no

## Notes

- The container only sees the current directory, so every file your map references must sit at or below it.
- The access token lasts about 60 minutes. Each run fetches a fresh one.
- `:z` relabels the mounted directory for SELinux so the container can read it.
- To build the image yourself, run `podman build -t quay.io/rhn_support_aireilly/redhat.dita.googledoc .`.

## Parameters

| Parameter | Default | Description |
| --- | --- | --- |
| `googledoc.doc.id` |  | Replace the content of this existing doc instead of creating a new one. The URL stays the same. |
| `googledoc.folder.id` |  | Drive folder for new docs. |
| `googledoc.image.max.width` | `468` | Max image width in points. Wider images are scaled down. `468` is the full width of a page. |
| `googledoc.pandoc` | `pandoc` | The pandoc executable. The container includes pandoc 3.8. |
| `googledoc.credentials` |  | Service account or OAuth client JSON. Optional. |
| `googledoc.auth.type` | `auto` | `auto`, `service`, or `oauth`. |
| `googledoc.token.dir` | `~/.dita-googledoc/tokens` | OAuth refresh token storage. |

DITAVAL include and exclude filtering works through the standard `--filter` option.
Other HTML5 options, such as `--args.rellinks`, pass through too.
The plugin sets `--args.rellinks=none` and `--nav-toc=none` by default, because one merged document doesn't need per-page link lists.

Draft content follows the standard `--args.draft` option.
It defaults to `yes` in the container and `no` everywhere else, the same as the other DITA-OT formats.

## Running without the container

You need DITA-OT 4.2 or later, Java 17 or later, and pandoc 3 or later.

    ./gradlew bundlePlugin
    dita install build/distributions/redhat.dita.googledoc-1.0.0.zip
    dita --input=guide.ditamap --format=googledoc

Authentication tries these in order: the `GOOGLE_OAUTH_ACCESS_TOKEN` variable, your `gcloud` session, Application Default Credentials, and finally an interactive `gcloud auth login`.
For CI, pass a service account with `--googledoc.auth.type=service --googledoc.credentials=<path>`.

## What renders

Anything the DITA-OT HTML5 build produces, as pandoc understands it.
The plugin keeps the topics' nesting by shifting each page's headings down by its depth in the map.
Topic heads with a navigation title become headings.

The look comes from the Word styles in `src/main/resources/org/dita/googledoc/reference.docx`:

- Body text is Arial 11 pt.
- Code blocks are gray boxes in Roboto Mono, including inside numbered steps. Inline code is Roboto Mono too.
- Notes are pale blue blocks with a bold label.
- Definition list terms are bold, with the description indented below.
- Tables have grid lines.

To change a style, edit `scripts/make-reference-docx.py`, run it, and commit the new `reference.docx`.

Local images are embedded in the document, so nothing is uploaded or shared separately.

## Known limitations

- DITA-OT's CSS doesn't travel with the HTML. Anything without a Word style in `reference.docx` gets pandoc's default look.
- Code blocks lose syntax coloring and any bold or italic text inside them.
- SVG and other images that Google Docs can't display become `[image: <path>]` or `[SVG image]` placeholders. Hazard statement icons are dropped.
- Links to topics inside the map jump to that topic in the doc. Links to files outside the map become plain text.
- Updating an existing doc with `googledoc.doc.id` replaces its whole content, so reviewers' comments on the old text lose their anchors.

## Development

    ./gradlew test
    ./gradlew bundlePlugin

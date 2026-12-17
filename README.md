# redhat.dita.googledoc

A DITA Open Toolkit plugin that renders a DITA map or topic as a Google Doc.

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

## Draft comments

Each `<draft-comment>` becomes a real Google Docs comment.
The body text gets a yellow, bold marker where the comment sat, for example `[Draft comment 1: reviewer]`.
The comment itself lands in the comments panel with its author, disposition, and time, and quotes the marker so you can match the two up.

The Drive API can't attach a comment to a range of text in a Google Doc, so the comments show up unanchored.
*That's why the markers exist.*

`<required-cleanup>` content renders inline after a yellow `[Required cleanup]` marker.

The container shows draft content by default.
To hide it, add `--args.draft=no`, for example:

    podman run --rm -v "$PWD:/work:z" \
      -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
      quay.io/rhn_support_aireilly/redhat.dita.googledoc guide.ditamap --args.draft=no

When you update an existing doc with `--googledoc.doc.id`, the plugin first deletes the draft comments it posted last time, so they don't pile up.
It only touches your own comments that start with `Draft comment <n>`.

## Notes

- The container only sees the current directory, so every file your map references must sit at or below it.
- The access token lasts about 60 minutes. Each run fetches a fresh one.
- `:z` relabels the mounted directory for SELinux so the container can read it.
- To build the image yourself, run `podman build -t quay.io/rhn_support_aireilly/redhat.dita.googledoc .`.

## Parameters

| Parameter | Default | Description |
| --- | --- | --- |
| `googledoc.doc.id` |  | Update this existing doc instead of creating a new one. |
| `googledoc.folder.id` |  | Drive folder for new docs. |
| `googledoc.image.max.width` | `468` | Max image width in points. |
| `googledoc.credentials` |  | Service account or OAuth client JSON. Optional. |
| `googledoc.auth.type` | `auto` | `auto`, `service`, or `oauth`. |
| `googledoc.token.dir` | `~/.dita-googledoc/tokens` | OAuth refresh token storage. |

DITAVAL include and exclude filtering works through the standard `--filter` option.
Flagging doesn't.

Draft content follows the standard `--args.draft` option.
It defaults to `yes` in the container and `no` everywhere else, the same as the other DITA-OT formats.

## Running without the container

You need DITA-OT 4.2 or later and Java 17 or later.

    ./gradlew bundlePlugin
    dita install build/distributions/redhat.dita.googledoc-1.0.0.zip
    dita --input=guide.ditamap --format=googledoc

Authentication tries these in order: the `GOOGLE_OAUTH_ACCESS_TOKEN` variable, your `gcloud` session, Application Default Credentials, and finally an interactive `gcloud auth login`.
For CI, pass a service account with `--googledoc.auth.type=service --googledoc.credentials=<path>`.

## What renders

Topics (concept, task, reference) with nested hierarchy, short descriptions, sections, paragraphs, bold, italic, underline, and monospace, lists, definition lists, CALS and simple tables, choice tables, code blocks, notes, hazard statements, images, external links, footnotes, task steps, related links, and draft comments.

## Known limitations

- Index terms, prolog metadata, `titlealts`, `desc`, and `linkpool` are dropped.
- `sup`, `sub`, `q`, `ph`, `keyword`, `menucascade`, and most domain inlines render as plain text.
- `sl`, `parml`, and `lines` flatten to run-on text. `object`, `video`, `svg-container`, and `mathml` lose their structure.
- Table cell spans and `colspec` widths are ignored, and block content in cells flattens to plain text.
- Internal cross-references render as text, not links.
- Footnotes render inline as `[n: text]`.

## Development

    ./gradlew test
    ./gradlew bundlePlugin

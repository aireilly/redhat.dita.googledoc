# redhat.dita.googledoc

[![Docker Repository on Quay](https://quay.io/repository/rhn_support_aireilly/redhat.dita.googledoc/status "Docker Repository on Quay")](https://quay.io/repository/rhn_support_aireilly/redhat.dita.googledoc)

A DITA Open Toolkit plugin that renders a DITA map or topic as a Google Doc.

It runs the standard DITA-OT HTML5 build, merges the pages into one document in map order, converts that to `.docx` with [pandoc](https://pandoc.org), and lets Google Drive import the `.docx` as a Google Doc.
Lists, nesting, tables, code blocks, and inline formatting all come through, even for maps with hundreds of pages.
Code blocks get syntax colors, SVG images become PNGs, and a build banner plus a source link under every topic tell reviewers exactly what they're reading and where to fix it.

Bug reports and contributions are welcome.

## Prerequisites for running the container build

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

## Installing locally

Already have DITA-OT and pandoc?
Install the latest release straight into your toolkit and skip the container:

    dita install "$(curl -fsSL https://api.github.com/repos/aireilly/redhat.dita.googledoc/releases/latest | grep -o 'https://[^"]*\.zip')"
    dita --input=guide.ditamap --format=googledoc

See "Running without the container" for the full list of requirements.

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

Each `<draft-comment>` becomes a real Google Docs comment in the margin, attached to the text it's about:

- **Inside a paragraph or a task step**: the comment marks that paragraph or step text.
- **On its own between blocks**: the comment marks the block before it, for example the whole list above it. If it comes first, it marks the block after it. With no text nearby, it marks the topic heading.

The comment shows the DITA `author` as its author, or **Draft comment** if there's none.
Its date comes from the `time` attribute, for example `2026-12-01` or `2026-12-01T09:30:00Z`, or the build time if `time` is missing or isn't a date.

*Re-rendering into the same doc* with `googledoc.doc.id` brings in the draft comments again.
Google Docs doesn't let anyone delete imported comments, not even the doc's owner, so the plugin resolves the previous build's comments with a reply such as "Replaced by a newer build from commit e99dfd3."
They stay in the doc's resolved comments.
Comments that reviewers add in Google Docs are never touched.

To get the old inline yellow blocks instead of comments, add `--googledoc.draft.style=inline`.
`<required-cleanup>` content always renders inline as a yellow, italic block, because it's content and not a remark.

The container shows draft content by default.
To hide it, add `--args.draft=no`, for example:

    podman run --rm -v "$PWD:/work:z" \
      -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
      quay.io/rhn_support_aireilly/redhat.dita.googledoc guide.ditamap --args.draft=no

## Build banner and source links

The doc opens with a small gray banner that says what was built:

- **Input**: the map or topic, relative to the Git repository root.
- **Commit**: the short commit SHA and branch, linked to the commit on GitHub or GitLab. If tracked files have uncommitted changes, the banner says so. Untracked files don't count.
- **DITAVAL**: the files you passed with `--filter`, or `none`.
- **Built**: the build time in UTC, for example `2026-12-18 14:31 UTC`.

Under every topic heading, a line such as **Source: docs/topics/install.dita @ e99dfd3** links to that file at that commit.
Reviewers can click straight through to the file they're commenting on.
A topic whose file has uncommitted changes, or isn't committed yet, gets `(uncommitted changes)` after the SHA.

The links come from the `origin` remote (or the first remote if there's no `origin`).
SSH and HTTPS remotes both work, and any user name or token in an HTTPS remote is dropped.
GitHub gets `/blob/` links, and every other host gets GitLab-style `/-/blob/` links.
For a different host, set a URL template with `{commit}` and `{path}` placeholders, for example:

    --googledoc.source.url='https://git.example.com/docs/src/{commit}/{path}'

*Run from your repository root* to get the commit and links, for example:

    cd ~/src/my-docs-repo
    dita-googledoc docs/guide.ditamap

The container only sees the directory you run it from.
If that's a subdirectory, the container can't see `.git`, so the banner shows `none (not in a Git repository)` and source paths have no links.

To leave either one out, add `--googledoc.banner=no` or `--googledoc.source.links=no`.

## Code and images

A `<codeblock>` with a language in its `outputclass`, for example `outputclass="language-yaml"`, gets syntax colors in its gray box.
Content converted from AsciiDoc often uses `language-terminal`, which gets `bash` colors, the same as `shell`, `sh`, and `console`.
Code blocks without a language stay plain.
Run `pandoc --list-highlight-languages` to see the languages that get colors.
To pick another color scheme, set `--googledoc.highlight.style`, for example `tango` or `kate`.
To turn colors off, set it to `none`.

SVG images, both `<image href="diagram.svg">` and inline `<svg-container>` content, become PNGs through `rsvg-convert`.
The PNG renders at twice the SVG's size, so it stays sharp, and shows at the SVG's own size, scaled down to `googledoc.image.max.width`.
A `width` on the `<image>` element wins over the SVG's own size.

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
| `googledoc.draft.style` | `comments` | `comments` turns draft comments into Google Docs comments. `inline` shows them as yellow blocks in the text. |
| `googledoc.highlight.style` | `pygments` | pandoc color scheme for code blocks with a language, or `none`. |
| `googledoc.rsvg` | `rsvg-convert` | The `rsvg-convert` executable that turns SVG images into PNGs. The container includes it. |
| `googledoc.banner` | `yes` | Add the build banner at the top of the doc. |
| `googledoc.source.links` | `yes` | Add a source file line under each topic heading. |
| `googledoc.source.url` |  | Source file URL template with `{commit}` and `{path}` placeholders. Overrides the GitHub or GitLab URL from the remote. |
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
For SVG images, you also need `rsvg-convert` (the `librsvg2-bin` package on Debian and Ubuntu, `librsvg2-tools` on Fedora).
For the commit in the banner and the source links, you need `git`.
Without them, the build still works: SVG images become placeholders, and the banner says there's no Git repository.

Install the plugin from a [release](https://github.com/aireilly/redhat.dita.googledoc/releases), for example:

    dita install https://github.com/aireilly/redhat.dita.googledoc/releases/download/0.0.1/redhat.dita.googledoc-0.0.1.zip

Then run the build:

    dita --input=guide.ditamap --format=googledoc

To install from source instead, bundle the plugin yourself:

    ./gradlew bundlePlugin
    dita install build/distributions/redhat.dita.googledoc-*.zip

Authentication tries these in order: the `GOOGLE_OAUTH_ACCESS_TOKEN` variable, your `gcloud` session, Application Default Credentials, and finally an interactive `gcloud auth login`.
For CI, pass a service account with `--googledoc.auth.type=service --googledoc.credentials=<path>`.

## What renders

Anything the DITA-OT HTML5 build produces, as pandoc understands it.
The plugin keeps the topics' nesting by shifting each page's headings down by its depth in the map.
Topic heads with a navigation title become headings.

The look comes from the Word styles in `src/main/resources/org/dita/googledoc/reference.docx`:

- Body text is Arial 11 pt.
- Code blocks are gray boxes in Roboto Mono, including inside numbered steps, with syntax colors when they have a language. Inline code is Roboto Mono too.
- Notes are pale blue blocks with a bold label.
- Definition list terms are bold, with the description indented below.
- Tables have grid lines.

To change a style, edit `scripts/make-reference-docx.py`, run it, and commit the new `reference.docx`.

Local images are embedded in the document, so nothing is uploaded or shared separately.
SVG images are embedded as PNGs.

## Known limitations

- DITA-OT's CSS doesn't travel with the HTML. Anything without a Word style in `reference.docx` gets pandoc's default look.
- Code blocks lose any bold or italic text inside them.
- Images that Google Docs can't display and that aren't SVG, such as TIFF, become `[image: <path>]` placeholders. SVG becomes a placeholder too if `rsvg-convert` is missing or fails. Hazard statement icons are dropped.
- Source and commit links point at the commit you built from. Until you push it, they return a 404.
- Links to topics inside the map jump to that topic in the doc. Links to files outside the map become plain text.
- Updating an existing doc with `googledoc.doc.id` replaces its whole content, so reviewers' comments on the old text lose their anchors.
- Imported draft comments are posted under the DITA author's name, not a Google account, so their authors don't get notifications and can't edit them.

## Development

    ./gradlew test
    ./gradlew bundlePlugin

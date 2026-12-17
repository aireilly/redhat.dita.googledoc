#!/bin/sh
# Render a DITA map or topic to a Google Doc.
# Usage: <input.ditamap|input.dita> [extra dita options]
set -eu

if [ $# -eq 0 ] || [ "$1" = "-h" ] || [ "$1" = "--help" ]; then
  cat <<'USAGE'
Usage: dita-googledoc <map-or-topic> [dita options]

Renders a DITA map or topic as a Google Doc and prints the URL.
Paths are relative to the directory mounted at /work.

Examples:
  dita-googledoc guide.ditamap
  dita-googledoc topics/intro.dita --googledoc.doc.id=<doc_id>
  dita-googledoc guide.ditamap --filter=prod.ditaval
USAGE
  exit 2
fi

input=$1
shift

if [ ! -f "$input" ]; then
  echo "Hmm...I can't find '$input' in /work. Run the container from the directory that holds your DITA content." >&2
  exit 1
fi

case " $* " in *googledoc.credentials=*) has_creds_arg=1 ;; *) has_creds_arg= ;; esac
if [ -z "${GOOGLE_OAUTH_ACCESS_TOKEN:-}" ] && [ -z "${GOOGLE_APPLICATION_CREDENTIALS:-}" ] && [ -z "$has_creds_arg" ]; then
  echo "No credentials. Pass -e GOOGLE_OAUTH_ACCESS_TOKEN=\"\$(gcloud auth print-access-token)\"." >&2
  exit 1
fi

# Draft comments render by default. Pass --args.draft=no to hide them.
export DITA_GOOGLEDOC_CONTAINER=1
dita --input="$input" --format=googledoc --output=/tmp/out --args.draft=yes "$@"

cat <<BANNER

==============================================================
 Google Doc ready:
 $(cat /tmp/out/googledoc-url.txt)
==============================================================
BANNER

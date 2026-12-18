# Renders DITA maps and topics as Google Docs.
#
# Build:
#   podman build -t quay.io/rhn_support_aireilly/redhat.dita.googledoc .
#
# Run from the directory that holds your DITA content:
#   podman run --rm -v "$PWD:/work:z" \
#     -e GOOGLE_OAUTH_ACCESS_TOKEN="$(gcloud auth print-access-token)" \
#     quay.io/rhn_support_aireilly/redhat.dita.googledoc guide.ditamap

ARG DITA_OT_VERSION=4.4.2

FROM docker.io/library/eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew --no-daemon --quiet dependencies > /dev/null
COPY plugin.xml build.xml params.xml ./
COPY xsl xsl
COPY src src
RUN ./gradlew --no-daemon --quiet bundlePlugin

FROM ghcr.io/dita-ot/dita-ot:${DITA_OT_VERSION}
# rsvg-convert turns SVG images into PNG. git reads the commit for the banner and source links.
USER root
RUN apt-get update \
    && apt-get install -y --no-install-recommends librsvg2-bin git \
    && rm -rf /var/lib/apt/lists/*
USER dita-ot
# pandoc converts the merged HTML to .docx. The pandoc/minimal image holds a static binary.
COPY --from=docker.io/pandoc/minimal:3.8 /usr/local/bin/pandoc /usr/local/bin/pandoc
COPY --from=build --chown=dita-ot:dita-ot /src/build/distributions/redhat.dita.googledoc-*.zip /tmp/plugin.zip
RUN dita install /tmp/plugin.zip && rm /tmp/plugin.zip
COPY container/entrypoint.sh /usr/local/bin/dita-googledoc
WORKDIR /work
ENTRYPOINT ["/usr/local/bin/dita-googledoc"]

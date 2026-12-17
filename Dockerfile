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
COPY plugin.xml build.xml ./
COPY src src
RUN ./gradlew --no-daemon --quiet bundlePlugin

FROM ghcr.io/dita-ot/dita-ot:${DITA_OT_VERSION}
COPY --from=build --chown=dita-ot:dita-ot /src/build/distributions/redhat.dita.googledoc-*.zip /tmp/plugin.zip
RUN dita install /tmp/plugin.zip && rm /tmp/plugin.zip
COPY --chmod=0755 container/entrypoint.sh /usr/local/bin/dita-googledoc
WORKDIR /work
ENTRYPOINT ["/usr/local/bin/dita-googledoc"]

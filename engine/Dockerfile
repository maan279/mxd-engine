# Root filesystem of the engine VM: the official Docker image plus a small init.
# Docker, containerd, runc, Buildx and Compose are the unmodified official builds.
ARG DOCKER_IMAGE=docker:29-dind
FROM tonistiigi/binfmt:latest AS binfmt

FROM ${DOCKER_IMAGE}
# The optional secret is an extra certificate authority for building behind a proxy; it is not kept.
ARG ALPINE_MIRROR=
RUN --mount=type=secret,id=ca \
    if [ -s /run/secrets/ca ]; then export SSL_CERT_FILE=/run/secrets/ca; fi; \
    cp /etc/apk/repositories /tmp/repos; \
    if [ -n "$ALPINE_MIRROR" ]; then sed -i "s#https*://[^/]*#$ALPINE_MIRROR#" /tmp/repos; fi; \
    apk add --no-cache --repositories-file /tmp/repos bash bash-completion ca-certificates curl \
      e2fsprogs e2fsprogs-extra iproute2 jq nano ncurses-terminfo-base openssh-client tar && rm /tmp/repos
COPY --from=binfmt /usr/bin/qemu-x86_64 /usr/bin/qemu-i386 /usr/bin/qemu-arm /usr/lib/berth/emulators/
COPY rootfs/ /
ARG BERTH_VERSION=dev
COPY build/berth-agent /usr/lib/berth/berth-agent
RUN echo "$BERTH_VERSION" > /etc/berth-version && chmod 755 /usr/lib/berth/* && mkdir -p /data /lower /run /root \
 && rm -rf /var/lib/docker && ln -s /data/docker /var/lib/docker

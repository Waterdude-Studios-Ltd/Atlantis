# Image for the headless join checks: Temurin 21, Xvfb and Mesa llvmpipe, with no game files.
FROM eclipse-temurin:21-jdk-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        xvfb \
        libgl1 \
        libglx-mesa0 \
        libgl1-mesa-dri \
        libegl-mesa0 \
        mesa-utils \
        libx11-6 \
        libxext6 \
        libxrender1 \
        libxrandr2 \
        libxcursor1 \
        libxi6 \
        libxinerama1 \
        libxxf86vm1 \
        libxtst6 \
        procps \
        rsync \
    && rm -rf /var/lib/apt/lists/*

COPY entrypoint.sh /usr/local/bin/headless-entrypoint
RUN chmod 0755 /usr/local/bin/headless-entrypoint

ENV GRADLE_USER_HOME=/gradle \
    DISPLAY=:99 \
    LIBGL_ALWAYS_SOFTWARE=1

WORKDIR /src
ENTRYPOINT ["/usr/local/bin/headless-entrypoint"]
CMD ["bash"]

# Postgres and a Java runtime in one image, both able to run on a clock we set (story-clock.c).
# Only for the throwaway stack of `pnpm help:pictures`.
FROM postgres:17 AS build
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev
COPY story-clock.c /
RUN gcc -O2 -Wall -Werror -shared -fPIC -o /story-clock.so /story-clock.c

FROM postgres:17
RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-21-jre-headless openssl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /story-clock.so /usr/local/lib/story-clock.so

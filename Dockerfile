# syntax=docker/dockerfile:1
# One image (docker/build.sh builds it) for both of jmush's processes:
#   jmush server [<netmush.conf>]   a server under the Supervisor, listening for the relay on 6251,
#                                   GET /health on 6252
#   jmush relay <RelayMain args>    the always-up front door, players connecting to its port 6250
#                                   (--health=0.0.0.0:6253 for probes)
# See docker/README.md for running them.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
# tests run in CI, not here
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q install -DskipTests -pl jmush-core,jmush-comsys,jmush-mail,jmush-http,jmush-sql,jmush-lua -am \
 && mvn -B -q dependency:copy-dependencies -pl jmush-core -DincludeScope=runtime \
      -DoutputDirectory=/out/lib \
 && find jmush-core/target -maxdepth 1 -name 'jmush-core-*.jar' ! -name '*-tests.jar' \
      -exec cp {} /out/lib/ \; \
 && mkdir -p /out/modules \
 && cp -r game/modules/. /out/modules/ \
 && mvn -B -q dependency:copy-dependencies -pl jmush-core,jmush-sql,jmush-lua -DincludeScope=runtime \
      -Dclassifier=sources -DexcludeArtifactIds=sqlite-jdbc -DoutputDirectory=/out/licenses/sources

# every third-party jar the image ships needs its entry (and licence) in licenses/THIRD-PARTY.txt
RUN for jar in /out/lib/*.jar /out/modules/lib/*.jar; do \
      name=$(basename "$jar"); \
      case "$name" in jmush-*) continue ;; esac; \
      grep -qF -- "$name" licenses/THIRD-PARTY.txt \
        || { echo "licenses/THIRD-PARTY.txt has no entry for $name" >&2; exit 1; }; \
    done \
 && cp LICENSE NOTICE licenses/* /out/licenses/

# a Java runtime of just the modules the jars use, plus those found through service loaders, which
# jdeps can't see: jdk.random (the database's RandomGenerator) and jdk.crypto.ec (the elliptic-curve
# ciphers TLS needs, e.g. to MySQL 8: without it the handshake fails)
RUN modules=$(jdeps --print-module-deps --ignore-missing-deps --multi-release 21 \
      /out/lib/*.jar /out/modules/*.jar /out/modules/lib/*.jar | tail -n 1) \
 && echo "modules: $modules" \
 && jlink --add-modules "$modules,jdk.random,jdk.crypto.ec" --strip-debug --no-man-pages --no-header-files \
      --compress=zip-6 --output /out/java

FROM debian:bookworm-slim
COPY --from=build /out/java /opt/java
ENV PATH=/opt/java/bin:$PATH
RUN useradd --system --uid 10001 --no-create-home --home-dir /opt/jmush jmush
WORKDIR /opt/jmush

COPY --from=build /out/lib /opt/jmush/lib
COPY --from=build /out/modules /opt/jmush/game/modules
COPY --from=build /out/licenses /opt/jmush/licenses
COPY game/text /opt/jmush/game/text
COPY docker/netmush.conf docker/alias.conf docker/compat.conf docker/logback.xml /opt/jmush/game/
COPY docker/jmush /opt/jmush/bin/jmush
RUN mkdir /opt/jmush/game/data && chown 10001 /opt/jmush/game/data
VOLUME /opt/jmush/game/data
USER 10001
EXPOSE 6250 6251 6252 6253
ENTRYPOINT ["/opt/jmush/bin/jmush"]
CMD ["server"]

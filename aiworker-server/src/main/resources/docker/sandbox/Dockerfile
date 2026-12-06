FROM eclipse-temurin:21-jre

RUN groupadd --gid 10001 aiworker \
    && useradd --create-home --uid 10001 --gid 10001 aiworker
USER 10001:10001
WORKDIR /workspace
CMD ["sleep", "infinity"]

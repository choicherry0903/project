FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /build
COPY pom.xml ./
COPY src/main/ src/main/
RUN mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-noble
RUN apt-get update \
    && apt-get install -y --no-install-recommends python3-venv fontconfig fonts-nanum \
    && rm -rf /var/lib/apt/lists/* \
    && python3 -m venv /opt/ai \
    && useradd --system --create-home --user-group cms
WORKDIR /app
COPY ai-service/requirements.txt /app/ai-service/
RUN /opt/ai/bin/python -m pip install --no-cache-dir --disable-pip-version-check -r ai-service/requirements.txt
COPY ai-service/main.py /app/ai-service/
COPY --from=build /build/target/interior-cms-*.jar /app/cms.jar
COPY scripts/start-render.sh /app/
USER cms
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
EXPOSE 10000
ENTRYPOINT ["/bin/bash", "/app/start-render.sh"]

# W9-2 镜像瘦身：模型权重外挂卷 + Spring Boot 分层 jar
# 1) slim：从 fat jar 解出 BGE 权重到 /out/models，并从 jar 中删除模型依赖 jar
FROM alpine:latest AS slim
RUN apk add --no-cache zip unzip
WORKDIR /build
COPY worknexus-api/target/worknexus-api-0.1.0-SNAPSHOT.jar /build/app.jar
RUN set -eux; \
    mkdir -p /out/models/bge-small-zh; \
    MODEL_LIB="$(unzip -Z1 /build/app.jar | grep -i '^BOOT-INF/lib/.*bge.*\.jar$' | head -n 1)"; \
    test -n "$MODEL_LIB"; \
    unzip -p /build/app.jar "$MODEL_LIB" > /tmp/bge-model.jar; \
    unzip -j -o /tmp/bge-model.jar bge-small-zh.onnx bge-small-zh-tokenizer.json -d /out/models/bge-small-zh; \
    cp /build/app.jar /out/app-slim.jar; \
    zip -d /out/app-slim.jar "$MODEL_LIB"

# 2) extract：按层拆分依赖层与代码层（Spring Boot 4.2 使用 tools jarmode，layertools 已移除）
FROM eclipse-temurin:25-jre AS extract
COPY --from=slim /out/app-slim.jar /out/app-slim.jar
RUN java -Djarmode=tools -jar /out/app-slim.jar extract \
    --destination /app/extracted \
    --launcher \
    --layers dependencies,spring-boot-loader,snapshot-dependencies,application

# 3) 运行镜像：按层 COPY，权重放 /app/models-baked，运行时按需复制到外挂卷
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=extract /app/extracted/dependencies/ ./
COPY --from=extract /app/extracted/spring-boot-loader/ ./
COPY --from=extract /app/extracted/snapshot-dependencies/ ./
COPY --from=extract /app/extracted/application/ ./
COPY --from=slim /out/models/bge-small-zh/ /app/models-baked/
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "mkdir -p /app/models/bge-small-zh && for f in bge-small-zh.onnx bge-small-zh-tokenizer.json; do if [ ! -f \"/app/models/bge-small-zh/$f\" ]; then cp \"/app/models-baked/$f\" \"/app/models/bge-small-zh/$f\"; fi; done && exec java org.springframework.boot.loader.launch.JarLauncher"]

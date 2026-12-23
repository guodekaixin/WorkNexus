package com.worknexus.infra.vector;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzh.BgeSmallZhEmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;

/**
 * 本地 BGE-small-zh 向量生成封装（512 维，忽略/空文本返回固定维度零向量）。
 *
 * <p>模型权重与 tokenizer 随 Maven 依赖打入 classpath（Apache-2.0），运行时不访问外网。
 * 模型初始化失败时抛 {@link IllegalStateException}，由调用方降级。
 */
public class EmbeddingService {

    public static final int DIMENSION = 512;

    private final Object modelLock = new Object();
    private volatile EmbeddingModel model;

    @Value("${worknexus.vector.model-path:}")
    private String modelPath = "";

    public int dimension() {
        return DIMENSION;
    }

    /**
     * 生成文本向量；文本为空/空白时返回固定维度零向量。
     *
     * @throws IllegalStateException 模型初始化或推理失败
     */
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            return new float[DIMENSION];
        }
        EmbeddingModel current = model();
        try {
            Response<Embedding> response = current.embed(text);
            Embedding embedding = response == null ? null : response.content();
            float[] vector = embedding == null ? null : embedding.vector();
            if (vector == null || vector.length != DIMENSION) {
                throw new IllegalStateException(
                        "unexpected embedding dimension: "
                                + (vector == null ? "null" : String.valueOf(vector.length)));
            }
            return vector;
        } catch (IllegalStateException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException("embedding failed: " + e.getMessage(), e);
        }
    }

    private EmbeddingModel model() {
        EmbeddingModel current = model;
        if (current == null) {
            synchronized (modelLock) {
                current = model;
                if (current == null) {
                    try {
                        current = createModel();
                    } catch (Throwable t) {
                        throw new IllegalStateException(
                                "failed to initialize BgeSmallZhEmbeddingModel", t);
                    }
                    model = current;
                }
            }
        }
        return current;
    }

    private EmbeddingModel createModel() {
        String configured = modelPath;
        if (configured != null && !configured.isBlank()) {
            Path dir = Path.of(configured.trim());
            Path onnx = dir.resolve("bge-small-zh.onnx");
            Path tokenizer = dir.resolve("bge-small-zh-tokenizer.json");
            if (Files.isRegularFile(onnx) && Files.isRegularFile(tokenizer)) {
                return new ExternalBgeSmallZhEmbeddingModel(onnx, tokenizer);
            }
        }
        return new BgeSmallZhEmbeddingModel();
    }
}

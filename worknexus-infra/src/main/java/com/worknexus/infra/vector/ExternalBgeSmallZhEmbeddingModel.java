package com.worknexus.infra.vector;

import dev.langchain4j.model.embedding.onnx.AbstractInProcessEmbeddingModel;
import dev.langchain4j.model.embedding.onnx.OnnxBertBiEncoder;
import dev.langchain4j.model.embedding.onnx.PoolingMode;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 外挂权重版 BGE-small-zh 向量模型：从文件系统读取 onnx 与 tokenizer。
 *
 * <p>与内置 {@code BgeSmallZhEmbeddingModel} 保持一致的 CLS 池化与 512 维输出，
 * 仅在 {@code worknexus.vector.model-path} 指向已解出权重时使用。
 */
public class ExternalBgeSmallZhEmbeddingModel extends AbstractInProcessEmbeddingModel {

    private static final int DIMENSION = 512;

    private final Path onnxPath;
    private final Path tokenizerPath;
    private volatile OnnxBertBiEncoder encoder;

    public ExternalBgeSmallZhEmbeddingModel(Path onnxPath, Path tokenizerPath) {
        super(null);
        this.onnxPath = Objects.requireNonNull(onnxPath, "onnxPath");
        this.tokenizerPath = Objects.requireNonNull(tokenizerPath, "tokenizerPath");
    }

    @Override
    protected OnnxBertBiEncoder model() {
        OnnxBertBiEncoder current = encoder;
        if (current == null) {
            synchronized (this) {
                current = encoder;
                if (current == null) {
                    current = new OnnxBertBiEncoder(onnxPath, tokenizerPath, PoolingMode.CLS);
                    encoder = current;
                }
            }
        }
        return current;
    }

    @Override
    protected Integer knownDimension() {
        return DIMENSION;
    }
}

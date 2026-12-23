package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.infra.vector.EmbeddingService;
import com.worknexus.infra.vector.ExternalBgeSmallZhEmbeddingModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzh.BgeSmallZhEmbeddingModel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * W9-2 外挂权重模型冒烟：model-path 指向解出的权重时，外挂模型输出 512 维且与内置模型一致。
 * 权重未解出到本机时，从 classpath 资源流临时解出到测试目录，保证离线测试可运行。
 */
class ExternalEmbeddingModelTest {

    private static final String ONNX_FILE = "bge-small-zh.onnx";
    private static final String TOKENIZER_FILE = "bge-small-zh-tokenizer.json";

    @TempDir
    Path tempDir;

    @Test
    void externalModelProducesSame512DimensionVectorAsBuiltIn() throws IOException {
        Path modelDir = resolveModelDir();
        Path onnx = modelDir.resolve(ONNX_FILE);
        Path tokenizer = modelDir.resolve(TOKENIZER_FILE);

        String text = "周报表 金额合计校验不一致 AMOUNT_MISMATCH";

        EmbeddingModel external = new ExternalBgeSmallZhEmbeddingModel(onnx, tokenizer);
        EmbeddingModel builtIn = new BgeSmallZhEmbeddingModel();

        assertEquals(512, external.dimension());
        float[] externalVector = external.embed(text).content().vector();
        float[] builtInVector = builtIn.embed(text).content().vector();

        assertEquals(512, externalVector.length);
        assertEquals(512, builtInVector.length);
        assertArrayEquals(builtInVector, externalVector, 1e-4f);

        EmbeddingService service = new EmbeddingService();
        ReflectionTestUtils.setField(service, "modelPath", modelDir.toString());
        float[] serviceVector = service.embed(text);
        assertEquals(512, serviceVector.length);
        assertArrayEquals(externalVector, serviceVector, 1e-4f);
    }

    private Path resolveModelDir() throws IOException {
        String configured = System.getProperty("worknexus.vector.model-path");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("VECTOR_MODEL_PATH");
        }
        if (configured != null && !configured.isBlank()) {
            Path dir = Path.of(configured.trim());
            if (Files.isRegularFile(dir.resolve(ONNX_FILE))
                    && Files.isRegularFile(dir.resolve(TOKENIZER_FILE))) {
                return dir;
            }
        }

        Path extracted = tempDir.resolve("bge-small-zh");
        Files.createDirectories(extracted);
        copyResource(ONNX_FILE, extracted.resolve(ONNX_FILE));
        copyResource(TOKENIZER_FILE, extracted.resolve(TOKENIZER_FILE));
        assertTrue(Files.isRegularFile(extracted.resolve(ONNX_FILE)));
        return extracted;
    }

    private static void copyResource(String name, Path target) throws IOException {
        ClassLoader classLoader = ExternalEmbeddingModelTest.class.getClassLoader();
        try (InputStream in = classLoader.getResourceAsStream(name)) {
            assertNotNull(in, "missing classpath resource: " + name);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

package com.worknexus.domain.imports;

/**
 * 导入来源类型（阶段 1）。
 *
 * <ul>
 *   <li>{@link #UPLOAD_DOC}：上传文档类文件，需建 document。</li>
 *   <li>{@link #IMPORT_STRUCT}：直接导入 CSV/Excel/JSON 等结构化文件，不建 document。</li>
 * </ul>
 */
public enum SourceType {
    UPLOAD_DOC,
    IMPORT_STRUCT
}

package io.github.datagenplorix.commonbase.market.delivery;

/**
 * Buffered CSV produced by a FILE product export, together with the product
 * code / published version used for the download filename and the engine row
 * cap exposed in {@code X-Export-Max-Rows}.
 */
public record ExportedCsv(String productCode, int versionNo, byte[] content, int maxRows) {
}

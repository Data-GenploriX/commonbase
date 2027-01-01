package io.github.datagenplorix.commonbase.governance.classification;

import java.util.List;

/**
 * Classification list/assignment response body.
 */
public record ClassificationListResponse(List<ClassificationView> items) {
}

package io.github.datagenplorix.commonbase.market.product;

/**
 * {@code POST /api/v1/market/products/{id}/review} request body.
 *
 * @param decision {@code APPROVE} or {@code REJECT} (case-insensitive)
 * @param comment  optional review comment, at most 1024 characters
 */
public record ReviewProductRequest(String decision, String comment) {

    public ReviewDecision requireDecision() {
        return ReviewDecision.parse(decision);
    }
}

package io.github.datagenplorix.commonbase.system.security;

import java.util.List;

/**
 * Non-paginated list response body for small catalogs such as roles.
 */
public record ListResult<T>(List<T> items, long total) {
}

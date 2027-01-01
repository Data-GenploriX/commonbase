package io.github.datagenplorix.commonbase.system.security;

import java.util.List;

/**
 * Standard paginated response body shared by the system management endpoints.
 */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    public static void requireValidPage(int page, int size) {
        if (page < 1) {
            throw new BadRequestException("page must be greater than or equal to 1");
        }
        if (size < 1 || size > 200) {
            throw new BadRequestException("size must be between 1 and 200");
        }
    }
}

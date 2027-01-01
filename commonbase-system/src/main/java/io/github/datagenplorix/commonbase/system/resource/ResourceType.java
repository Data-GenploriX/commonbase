package io.github.datagenplorix.commonbase.system.resource;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Allowed {@code sys_resource.type} values.
 */
public enum ResourceType {

    MENU,
    BUTTON,
    API;

    public static ResourceType parse(String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("type must be one of MENU, BUTTON, API");
        }
        try {
            return ResourceType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("type must be one of MENU, BUTTON, API");
        }
    }
}

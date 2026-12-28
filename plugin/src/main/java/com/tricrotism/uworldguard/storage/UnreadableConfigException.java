package com.tricrotism.uworldguard.storage;

import org.jspecify.annotations.NullMarked;

import java.io.IOException;

/**
 * Nobody can say where the regions are, because {@code config.yml} cannot be read.
 */
@NullMarked
final class UnreadableConfigException extends IOException {

    UnreadableConfigException(final String problem) {
        super("config.yml cannot be read: " + problem);
    }
}

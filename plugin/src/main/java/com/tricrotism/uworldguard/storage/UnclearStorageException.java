package com.tricrotism.uworldguard.storage;

import org.jspecify.annotations.NullMarked;

import java.io.IOException;

/**
 * Nobody can say where the regions are, because {@code config.yml} cannot be read or has a wrong word where
 * it selects the storage.
 */
@NullMarked
final class UnclearStorageException extends IOException {

    private final String repair;

    private UnclearStorageException(final String reason, final String repair) {
        super(reason);
        this.repair = repair;
    }

    static UnclearStorageException unreadable(final String problem) {
        return new UnclearStorageException("config.yml cannot be read: " + problem,
            "repair that line in config.yml, then run /uwg reload. Every other setting is at its default until then.");
    }

    static UnclearStorageException wrongWord(final String problem) {
        return new UnclearStorageException(problem, "correct it in config.yml, then run /uwg reload.");
    }

    /**
     * What an admin has to do, as whole sentences.
     */
    String repair() {
        return repair;
    }
}

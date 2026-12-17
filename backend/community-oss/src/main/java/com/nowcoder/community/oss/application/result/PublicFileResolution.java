package com.nowcoder.community.oss.application.result;

import java.util.Objects;

public record PublicFileResolution(
        PublicFileMetadata metadata,
        String storageBucket,
        String storageKey
) {
    public PublicFileResolution {
        Objects.requireNonNull(metadata, "metadata must not be null");
        Objects.requireNonNull(storageBucket, "storageBucket must not be null");
        Objects.requireNonNull(storageKey, "storageKey must not be null");
    }
}

package com.nowcoder.community.oss.application.result;

public record PublicFileMetadata(
        String contentType,
        long contentLength,
        String etag,
        String cacheControl,
        String fileName
) {

    public PublicFileMetadata {
        contentType = contentType == null || contentType.isBlank()
                ? "application/octet-stream"
                : contentType.trim();
        contentLength = Math.max(0, contentLength);
        etag = etag == null ? "" : etag.trim();
        cacheControl = cacheControl == null ? "" : cacheControl.trim();
        fileName = fileName == null ? "" : fileName.trim();
    }
}

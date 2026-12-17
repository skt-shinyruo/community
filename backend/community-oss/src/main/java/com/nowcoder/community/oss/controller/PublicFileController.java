package com.nowcoder.community.oss.controller;

import com.nowcoder.community.oss.application.ObjectQueryApplicationService;
import com.nowcoder.community.oss.application.result.ObjectDownloadResult;
import com.nowcoder.community.oss.application.result.PublicFileMetadata;
import com.nowcoder.community.oss.application.result.PublicFileResolution;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

@RestController
public class PublicFileController {

    private final ObjectQueryApplicationService queryApplicationService;

    public PublicFileController(ObjectQueryApplicationService queryApplicationService) {
        this.queryApplicationService = queryApplicationService;
    }

    @GetMapping("/files/**")
    public ResponseEntity<Resource> get(HttpServletRequest request) {
        String filePath = resolveFilePath(request);
        PublicFileResolution resolution = queryApplicationService.resolvePublicFileResolution(filePath);
        if (resolution == null) {
            return ResponseEntity.notFound().build();
        }
        PublicFileMetadata metadata = resolution.metadata();
        String etag = StringUtils.hasText(metadata.etag()) ? quoteEtag(metadata.etag()) : "";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        if (StringUtils.hasText(metadata.cacheControl())) {
            headers.setCacheControl(metadata.cacheControl());
        }
        if (StringUtils.hasText(etag)) {
            headers.setETag(etag);
        }
        if (etagMatches(request.getHeader(HttpHeaders.IF_NONE_MATCH), etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).headers(headers).build();
        }
        RangeSelection range = resolveRange(
                request.getHeader(HttpHeaders.RANGE),
                request.getHeader(HttpHeaders.IF_RANGE),
                etag,
                metadata.contentLength()
        );
        if (range.unsatisfiable()) {
            headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + metadata.contentLength());
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE).headers(headers).build();
        }
        ObjectDownloadResult download = range.partial()
                ? queryApplicationService.openPublicFile(resolution, range.start(), range.length())
                : queryApplicationService.openPublicFile(resolution);
        if (download == null) {
            return ResponseEntity.notFound().build();
        }
        headers.setContentType(MediaType.parseMediaType(download.contentType()));
        if (StringUtils.hasText(download.fileName())) {
            headers.setContentDisposition(ContentDisposition.inline().filename(download.fileName()).build());
        }
        ResponseEntity.BodyBuilder builder;
        if (range.partial()) {
            long end = range.start() + range.length() - 1;
            headers.set(
                    HttpHeaders.CONTENT_RANGE,
                    "bytes " + range.start() + "-" + end + "/" + metadata.contentLength()
            );
            builder = ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).headers(headers);
        } else {
            builder = ResponseEntity.ok().headers(headers);
        }
        if (download.contentLength() >= 0) {
            builder.contentLength(download.contentLength());
        }
        return builder.body(new InputStreamResource(download.content()));
    }

    private String resolveFilePath(HttpServletRequest request) {
        String uri = request == null ? "" : request.getRequestURI();
        String prefix = "/files/";
        int index = uri.indexOf(prefix);
        if (index < 0) {
            return "";
        }
        return URLDecoder.decode(uri.substring(index + prefix.length()), StandardCharsets.UTF_8);
    }

    private String quoteEtag(String etag) {
        String normalized = etag.trim();
        if (normalized.startsWith("\"") || normalized.startsWith("W/\"")) {
            return normalized;
        }
        return "\"" + normalized + "\"";
    }

    private static boolean etagMatches(String ifNoneMatch, String etag) {
        if (!StringUtils.hasText(ifNoneMatch) || !StringUtils.hasText(etag)) {
            return false;
        }
        String target = stripWeakPrefix(etag);
        for (String candidate : ifNoneMatch.split(",")) {
            String normalized = candidate.trim();
            if ("*".equals(normalized) || stripWeakPrefix(normalized).equals(target)) {
                return true;
            }
        }
        return false;
    }

    private static RangeSelection resolveRange(
            String rangeHeader,
            String ifRangeHeader,
            String etag,
            long contentLength
    ) {
        if (!StringUtils.hasText(rangeHeader) || contentLength < 0) {
            return RangeSelection.fullRange();
        }
        if (StringUtils.hasText(ifRangeHeader) && !ifRangeHeader.trim().equals(etag)) {
            return RangeSelection.fullRange();
        }
        String header = rangeHeader.trim();
        if (!header.startsWith("bytes=")) {
            return RangeSelection.fullRange();
        }
        String spec = header.substring("bytes=".length()).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return RangeSelection.fullRange();
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return RangeSelection.fullRange();
        }
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (startPart.isEmpty()) {
                if (endPart.isEmpty()) {
                    return RangeSelection.fullRange();
                }
                long suffix = Long.parseLong(endPart);
                if (suffix <= 0 || contentLength == 0) {
                    return RangeSelection.unsatisfiableRange();
                }
                start = Math.max(0, contentLength - suffix);
                end = contentLength - 1;
            } else {
                start = Long.parseLong(startPart);
                if (start < 0) {
                    return RangeSelection.fullRange();
                }
                if (start >= contentLength) {
                    return RangeSelection.unsatisfiableRange();
                }
                if (endPart.isEmpty()) {
                    end = contentLength - 1;
                } else {
                    end = Long.parseLong(endPart);
                    if (end < start) {
                        return RangeSelection.unsatisfiableRange();
                    }
                    end = Math.min(end, contentLength - 1);
                }
            }
            if (end < start) {
                return RangeSelection.unsatisfiableRange();
            }
            return new RangeSelection(true, false, start, end - start + 1);
        } catch (NumberFormatException exception) {
            return RangeSelection.fullRange();
        }
    }

    private static String stripWeakPrefix(String value) {
        String normalized = value.trim();
        return normalized.startsWith("W/") ? normalized.substring(2).trim() : normalized;
    }

    private record RangeSelection(boolean partial, boolean unsatisfiable, long start, long length) {
        private static RangeSelection fullRange() {
            return new RangeSelection(false, false, 0L, 0L);
        }

        private static RangeSelection unsatisfiableRange() {
            return new RangeSelection(false, true, 0L, 0L);
        }
    }
}

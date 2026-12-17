package com.nowcoder.community.oss.application;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.common.exception.CommonErrorCode;
import com.nowcoder.community.oss.application.result.ObjectDownloadResult;
import com.nowcoder.community.oss.application.result.ObjectMetadataResult;
import com.nowcoder.community.oss.application.result.PublicFileMetadata;
import com.nowcoder.community.oss.application.result.PublicFileResolution;
import com.nowcoder.community.oss.domain.model.OssAccessGrant;
import com.nowcoder.community.oss.domain.model.OssObject;
import com.nowcoder.community.oss.domain.model.OssObjectStatus;
import com.nowcoder.community.oss.domain.model.OssObjectVersion;
import com.nowcoder.community.oss.domain.model.OssObjectVersionStatus;
import com.nowcoder.community.oss.domain.model.OssVisibility;
import com.nowcoder.community.oss.domain.repository.OssAccessGrantRepository;
import com.nowcoder.community.oss.domain.repository.OssObjectRepository;
import com.nowcoder.community.oss.domain.repository.OssObjectVersionRepository;
import com.nowcoder.community.oss.domain.service.OssObjectAccessPolicy;
import com.nowcoder.community.oss.application.port.ObjectStore;
import com.nowcoder.community.oss.application.port.ObjectStoreObject;
import com.nowcoder.community.oss.application.port.ObjectStorageSettings;
import com.nowcoder.community.oss.application.port.StoredObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ObjectQueryApplicationService {

    private final OssObjectRepository objectRepository;
    private final OssObjectVersionRepository versionRepository;
    private final OssAccessGrantRepository grantRepository;
    private final ObjectStore objectStore;
    private final String publicBaseUrl;
    private final Clock clock;
    private final OssObjectAccessPolicy accessPolicy;

    @Autowired
    public ObjectQueryApplicationService(
            OssObjectRepository objectRepository,
            OssObjectVersionRepository versionRepository,
            OssAccessGrantRepository grantRepository,
            ObjectStore objectStore,
            ObjectStorageSettings settings,
            Clock clock,
            OssObjectAccessPolicy accessPolicy
    ) {
        this.objectRepository = objectRepository;
        this.versionRepository = versionRepository;
        this.grantRepository = grantRepository;
        this.objectStore = objectStore;
        this.publicBaseUrl = ObjectStorageSettings.normalizePublicBaseUrl(settings.publicBaseUrl());
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.accessPolicy = accessPolicy;
    }

    public ObjectQueryApplicationService(
            OssObjectRepository objectRepository,
            OssObjectVersionRepository versionRepository,
            OssAccessGrantRepository grantRepository,
            ObjectStore objectStore,
            ObjectStorageSettings settings,
            Clock clock
    ) {
        this(objectRepository, versionRepository, grantRepository, objectStore, settings, clock,
                new OssObjectAccessPolicy());
    }

    public ObjectMetadataResult getMetadata(UUID objectId, String actorId) {
        OssObject object = objectRepository.findById(objectId).orElseThrow(this::objectNotFound);
        UUID versionId = object.currentVersionId();
        List<OssAccessGrant> grants = accessPolicy.isOwner(object, actorId)
                ? List.of()
                : grantRepository.findReadGrants(object.objectId(), versionId, actorId);
        if (!accessPolicy.canRead(
                object,
                versionId,
                actorId,
                grants,
                clock.instant()
        )) {
            throw objectNotFound();
        }
        OssObjectVersion version = versionId == null ? null : versionRepository.findById(versionId)
                .orElseThrow(this::objectNotFound);
        if (version != null && !object.objectId().equals(version.objectId())) {
            throw objectNotFound();
        }
        return toMetadataResult(object, version);
    }

    public ObjectMetadataResult getInternalMetadata(UUID objectId, String serviceSubject) {
        OssObject object = objectRepository.findById(objectId).orElseThrow(this::objectNotFound);
        if (serviceSubject == null || serviceSubject.isBlank()
                || !object.ownerService().equals(serviceSubject.trim())
                || "USER".equalsIgnoreCase(object.ownerType())) {
            throw objectNotFound();
        }
        UUID versionId = object.currentVersionId();
        OssObjectVersion version = versionId == null ? null : versionRepository.findById(versionId)
                .orElseThrow(this::objectNotFound);
        if (version != null && !object.objectId().equals(version.objectId())) {
            throw objectNotFound();
        }
        return toMetadataResult(object, version);
    }

    public PublicFileResolution resolvePublicFileResolution(String filePath) {
        ResolvedVersion resolved = resolveVersion(filePath);
        if (resolved == null) {
            return null;
        }
        OssObjectVersion version = resolved.version();
        return new PublicFileResolution(
                new PublicFileMetadata(
                        version.contentType(),
                        version.contentLength(),
                        version.etag(),
                        cacheControl(version),
                        version.fileName()
                ),
                version.storageBucket(),
                version.storageKey()
        );
    }

    public PublicFileMetadata resolvePublicFileMetadata(String filePath) {
        PublicFileResolution resolution = resolvePublicFileResolution(filePath);
        return resolution == null ? null : resolution.metadata();
    }

    public ObjectDownloadResult resolvePublicFile(String filePath) {
        PublicFileResolution resolution = resolvePublicFileResolution(filePath);
        return resolution == null ? null : openPublicFile(resolution);
    }

    public ObjectDownloadResult openPublicFile(PublicFileResolution resolution) {
        if (resolution == null) {
            return null;
        }
        StoredObject stored = objectStore.get(resolution.storageBucket(), resolution.storageKey());
        return downloadResult(resolution.metadata(), stored, stored.contentLength());
    }

    public ObjectDownloadResult openPublicFile(PublicFileResolution resolution, long offset, long length) {
        if (resolution == null) {
            return null;
        }
        if (offset < 0 || length <= 0) {
            throw new IllegalArgumentException("invalid byte range");
        }
        StoredObject stored = objectStore.getRange(
                resolution.storageBucket(),
                resolution.storageKey(),
                offset,
                length
        );
        return downloadResult(resolution.metadata(), stored, length);
    }

    private static ObjectDownloadResult downloadResult(
            PublicFileMetadata metadata,
            StoredObject stored,
            long contentLength
    ) {
        String contentType = StringUtils.hasText(stored.contentType())
                ? stored.contentType()
                : metadata.contentType();
        return new ObjectDownloadResult(
                stored.content(),
                contentType,
                contentLength,
                metadata.etag(),
                metadata.cacheControl(),
                metadata.fileName()
        );
    }

    private static String cacheControl(OssObjectVersion version) {
        return StringUtils.hasText(version.cacheControl())
                ? version.cacheControl()
                : "public, max-age=31536000, immutable";
    }

    private ResolvedVersion resolveVersion(String filePath) {
        String normalized = filePath == null ? "" : filePath.trim();
        String[] parts = normalized.split("/", 3);
        if (parts.length >= 2) {
            try {
                UUID objectId = UUID.fromString(parts[0]);
                UUID versionId = UUID.fromString(parts[1]);
                OssObject object = objectRepository.findById(objectId).orElse(null);
                OssObjectVersion version = versionRepository.findById(versionId).orElse(null);
                return availablePublicVersion(object, version) ? new ResolvedVersion(object, version) : null;
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }

    private boolean availablePublicVersion(OssObject object, OssObjectVersion version) {
        return object != null
                && version != null
                && object.objectId().equals(version.objectId())
                && object.visibility() == OssVisibility.PUBLIC
                && object.status() == OssObjectStatus.ACTIVE
                && version.status() == OssObjectVersionStatus.ACTIVE;
    }

    private ObjectMetadataResult toMetadataResult(OssObject object, OssObjectVersion version) {
        return new ObjectMetadataResult(
                object.objectId(),
                object.currentVersionId(),
                object.usage(),
                object.ownerService(),
                object.ownerDomain(),
                object.ownerType(),
                object.ownerId(),
                object.visibility().name(),
                object.status().name(),
                version == null ? object.latestFileName() : version.fileName(),
                version == null ? object.latestContentType() : version.contentType(),
                version == null ? object.latestContentLength() : version.contentLength(),
                version == null ? object.latestChecksumSha256() : version.checksumSha256(),
                version == null ? "" : publicBaseUrl + "/files/" + object.objectId() + "/" + version.versionId() + "/" + version.fileName()
        );
    }

    private BusinessException objectNotFound() {
        return new BusinessException(CommonErrorCode.NOT_FOUND, "OSS object not found");
    }

    private record ResolvedVersion(OssObject object, OssObjectVersion version) {
    }
}

package com.nowcoder.community.drive.domain.repository;

import com.nowcoder.community.drive.domain.model.DriveEntry;
import com.nowcoder.community.drive.domain.model.DriveEntryStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DriveEntryRepository {

    enum CreateStatus {
        CREATED,
        ALREADY_EXISTS,
        ACTIVE_NAME_CONFLICT,
        CONFLICT
    }

    record CreateResult(CreateStatus status, DriveEntry entry) {
    }

    Optional<DriveEntry> findById(UUID spaceId, UUID entryId);

    List<DriveEntry> findByIds(UUID spaceId, List<UUID> entryIds);

    Optional<DriveEntry> findActiveChildByName(UUID spaceId, UUID parentId, String name);

    List<DriveEntry> listActiveChildren(UUID spaceId, UUID parentId);

    List<DriveEntry> listTrash(UUID spaceId);

    List<DriveEntry> searchActive(UUID spaceId, String keyword, int limit);

    List<UUID> listDescendantIds(UUID spaceId, UUID folderId);

    default List<DriveEntry> findDescendants(UUID spaceId, UUID folderId) {
        List<UUID> descendantIds = listDescendantIds(spaceId, folderId);
        if (descendantIds == null || descendantIds.isEmpty()) {
            return List.of();
        }
        return findByIds(spaceId, descendantIds);
    }

    default void trashActive(UUID spaceId,
                             UUID trashRootId,
                             List<UUID> entryIds,
                             Instant trashedAt,
                             Instant deleteAfter) {
        if (entryIds == null) {
            return;
        }
        for (UUID entryId : entryIds) {
            findById(spaceId, entryId)
                    .filter(entry -> entry.status() == DriveEntryStatus.ACTIVE)
                    .map(entry -> entry.trash(trashRootId, trashedAt, deleteAfter))
                    .ifPresent(this::save);
        }
    }

    default void restoreTrashedDescendants(UUID spaceId, UUID trashRootId, Instant updatedAt) {
        for (UUID descendantId : listDescendantIds(spaceId, trashRootId)) {
            findById(spaceId, descendantId)
                    .filter(entry -> entry.status() == DriveEntryStatus.TRASHED)
                    .filter(entry -> trashRootId.equals(entry.trashRootId()))
                    .map(entry -> entry.restore(entry.parentId(), updatedAt))
                    .ifPresent(this::save);
        }
    }

    CreateResult create(DriveEntry entry);

    boolean markDeletedIfTrashed(DriveEntry deletedEntry);

    void save(DriveEntry entry);
}

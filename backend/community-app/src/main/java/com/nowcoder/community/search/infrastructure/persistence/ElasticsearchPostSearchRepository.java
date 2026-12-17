package com.nowcoder.community.search.infrastructure.persistence;

// ES 实现：基于 alias 写入/查询，并支持指定索引写入。
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import com.nowcoder.community.search.domain.model.PostSearchDocument;
import com.nowcoder.community.search.domain.model.PostSearchHit;
import com.nowcoder.community.search.domain.model.PostSearchQuery;
import com.nowcoder.community.search.domain.repository.PostSearchRepository;
import com.nowcoder.community.search.infrastructure.persistence.dataobject.EsPostDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.elasticsearch.ResourceNotFoundException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.document.Document;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.data.elasticsearch.core.query.HighlightQuery;
import org.springframework.data.elasticsearch.core.query.UpdateQuery;
import org.springframework.data.elasticsearch.core.query.highlight.Highlight;
import org.springframework.data.elasticsearch.core.query.highlight.HighlightField;
import org.springframework.data.elasticsearch.core.query.highlight.HighlightFieldParameters;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ElasticsearchPostSearchRepository implements PostSearchRepository {

    private static final int DELETED_STATUS = 2;
    private static final int VERSION_CONFLICT_RETRIES = 5;
    private static final String MONOTONIC_PROJECTION_SCRIPT = """
            if (ctx.op == 'create') {
                ctx._source.clear();
                ctx._source.putAll(params.document);
            } else if (ctx._source.aggregateVersion == null
                    || params.aggregateVersion > ctx._source.aggregateVersion) {
                ctx._source.clear();
                ctx._source.putAll(params.document);
            } else if (params.aggregateVersion == ctx._source.aggregateVersion
                    && (ctx._source.scoreVersion == null
                        || params.scoreVersion > ctx._source.scoreVersion)) {
                ctx._source.score = params.document.score;
                ctx._source.scoreVersion = params.scoreVersion;
            } else {
                ctx.op = 'noop';
            }
            """;
    private static final String MONOTONIC_SCORE_SCRIPT = """
            if (ctx._source.aggregateVersion != null
                    && params.aggregateVersion == ctx._source.aggregateVersion
                    && (ctx._source.scoreVersion == null
                        || params.scoreVersion > ctx._source.scoreVersion)) {
                ctx._source.score = params.score;
                ctx._source.scoreVersion = params.scoreVersion;
            } else {
                ctx.op = 'noop';
            }
            """;

    private final ElasticsearchOperations operations;
    private final SearchReindexTargetRegistry reindexTargetRegistry;

    public ElasticsearchPostSearchRepository(ElasticsearchOperations operations) {
        this(operations, null);
    }

    @Autowired
    public ElasticsearchPostSearchRepository(
            ElasticsearchOperations operations,
            SearchReindexTargetRegistry reindexTargetRegistry
    ) {
        this.operations = operations;
        this.reindexTargetRegistry = reindexTargetRegistry;
    }

    @Override
    public void save(PostSearchDocument post) {
        // Resolve before the alias write: if publication races this write, either the captured
        // rebuild target or the already-switched alias receives the projection.
        Optional<String> rebuildTarget = reindexTargetRegistry == null
                ? Optional.empty()
                : reindexTargetRegistry.currentIndex();
        saveMonotonically(post, IndexCoordinates.of(EsPostDocument.INDEX_ALIAS));
        rebuildTarget
                .filter(StringUtils::hasText)
                .filter(indexName -> !EsPostDocument.INDEX_ALIAS.equals(indexName))
                .ifPresent(indexName -> saveMonotonically(post, IndexCoordinates.of(indexName)));
    }

    void saveAllToIndex(List<PostSearchDocument> posts, String indexName) {
        if (!StringUtils.hasText(indexName)) {
            throw new IllegalArgumentException("target index name must not be blank");
        }
        List<UpdateQuery> updates = Objects.requireNonNull(posts, "posts must not be null").stream()
                .map(post -> Objects.requireNonNull(
                        monotonicUpdate(Objects.requireNonNull(post, "post must not be null")),
                        "postId must not be null"
                ))
                .toList();
        if (!updates.isEmpty()) {
            operations.bulkUpdate(updates, IndexCoordinates.of(indexName));
        }
    }

    @Override
    public void tombstone(UUID postId, long aggregateVersion) {
        if (postId == null) {
            return;
        }
        save(PostSearchDocument.tombstone(postId, aggregateVersion));
    }

    @Override
    public void updateScore(UUID postId, long aggregateVersion, long scoreVersion, double score) {
        if (postId == null) {
            return;
        }
        // Resolve before the alias write: if publication races this write, either the captured
        // rebuild target or the already-switched alias receives the projection.
        Optional<String> rebuildTarget = reindexTargetRegistry == null
                ? Optional.empty()
                : reindexTargetRegistry.currentIndex();
        UpdateQuery update = scoreUpdate(postId, aggregateVersion, scoreVersion, score);
        updateScoreInIndex(update, IndexCoordinates.of(EsPostDocument.INDEX_ALIAS));
        rebuildTarget
                .filter(StringUtils::hasText)
                .filter(indexName -> !EsPostDocument.INDEX_ALIAS.equals(indexName))
                .ifPresent(indexName -> updateScoreInIndex(update, IndexCoordinates.of(indexName)));
    }

    @Override
    public List<PostSearchHit> search(PostSearchQuery query) {
        int p = Math.max(0, query.page());
        int s = Math.min(50, Math.max(1, query.size()));

        String k = StringUtils.hasText(query.keyword()) ? query.keyword().trim() : "";
        String safeTag = normalizeTag(query.tag());

        var builder = NativeQuery.builder()
                .withQuery(keywordQuery(k))
                .withFilter(searchFilter(query.categoryId(), safeTag))
                .withPageable(PageRequest.of(p, s))
                .withSort(Sort.by(Sort.Order.desc("score"), Sort.Order.desc("createTime")));
        if (StringUtils.hasText(k)) {
            builder.withHighlightQuery(keywordHighlight());
        }

        SearchHits<EsPostDocument> hits = operations.search(builder.build(), EsPostDocument.class);
        return hits.getSearchHits().stream().map(hit -> toItem(hit, k)).toList();
    }

    private static Query keywordQuery(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return Query.of(q -> q.matchAll(matchAll -> matchAll));
        }
        return Query.of(q -> q.multiMatch(match -> match
                .query(keyword)
                .fields("title", "content")
                .type(TextQueryType.BestFields)
        ));
    }

    private static Query searchFilter(UUID categoryId, String tag) {
        return Query.of(q -> q.bool(bool -> {
            bool.mustNot(mustNot -> mustNot.term(term -> term.field("status").value(DELETED_STATUS)));
            if (categoryId != null) {
                String category = categoryId.toString();
                bool.filter(filter -> filter.term(term -> term.field("categoryId").value(category)));
            }
            if (StringUtils.hasText(tag)) {
                bool.filter(filter -> filter.term(term -> term.field("tags").value(tag)));
            }
            return bool;
        }));
    }

    private static String normalizeTag(String tag) {
        String safeTag = StringUtils.hasText(tag) ? tag.trim() : "";
        if (safeTag.startsWith("#")) {
            safeTag = safeTag.substring(1).trim();
        }
        return safeTag;
    }

    private static HighlightQuery keywordHighlight() {
        HighlightFieldParameters highlightParameters = HighlightFieldParameters.builder()
                .withPreTags("<em>")
                .withPostTags("</em>")
                .withNumberOfFragments(0)
                .build();
        return new HighlightQuery(
                new Highlight(List.of(
                        new HighlightField("title", highlightParameters),
                        new HighlightField("content", highlightParameters)
                )),
                EsPostDocument.class
        );
    }

    private PostSearchHit toItem(SearchHit<EsPostDocument> hit, String keyword) {
        EsPostDocument doc = hit.getContent();
        if (doc == null) {
            return new PostSearchHit(null, null, null, List.of(), null, null, null, null, null);
        }
        String highlightedTitle = null;
        String highlightedContent = null;
        if (StringUtils.hasText(keyword)) {
            highlightedTitle = highlighted(hit.getHighlightField("title"), doc.getTitle());
            highlightedContent = highlighted(hit.getHighlightField("content"), doc.getContent());
        }
        return new PostSearchHit(
                parseUuid(doc.getPostId()),
                parseUuid(doc.getUserId()),
                parseUuid(doc.getCategoryId()),
                doc.getTags() == null ? List.of() : doc.getTags(),
                doc.getTitle(),
                highlightedTitle,
                highlightedContent,
                doc.getCreateTime() == null ? null : Instant.ofEpochMilli(doc.getCreateTime()),
                doc.getScore()
        );
    }

    private static String highlighted(List<String> fragments, String fallback) {
        return fragments == null || fragments.isEmpty() ? fallback : String.join(" ", fragments);
    }

    private EsPostDocument toDocument(PostSearchDocument post) {
        if (post == null || post.postId() == null) {
            return null;
        }
        EsPostDocument doc = new EsPostDocument();
        doc.setPostId(post.postId().toString());
        doc.setUserId(post.userId() == null ? null : post.userId().toString());
        doc.setCategoryId(post.categoryId() == null ? null : post.categoryId().toString());
        doc.setTags(post.tags() == null ? List.of() : post.tags());
        doc.setTitle(post.title());
        doc.setContent(post.content());
        doc.setType(post.type());
        doc.setStatus(post.status());
        doc.setAggregateVersion(post.aggregateVersion());
        doc.setScoreVersion(post.scoreVersion());
        doc.setCreateTime(post.createTime() == null ? null : post.createTime().toEpochMilli());
        doc.setScore(post.score());
        return doc;
    }

    private void saveMonotonically(PostSearchDocument post, IndexCoordinates index) {
        UpdateQuery update = monotonicUpdate(post);
        if (update != null) {
            operations.update(update, index);
        }
    }

    private void updateScoreInIndex(UpdateQuery update, IndexCoordinates index) {
        try {
            operations.update(update, index);
        } catch (ResourceNotFoundException missingDocument) {
            // A score event must never create a partial document; missing means the post is not indexed.
        }
    }

    private UpdateQuery scoreUpdate(UUID postId, long aggregateVersion, long scoreVersion, double score) {
        return UpdateQuery.builder(postId.toString())
                .withScript(MONOTONIC_SCORE_SCRIPT)
                .withLang("painless")
                .withParams(Map.of(
                        "aggregateVersion", aggregateVersion,
                        "scoreVersion", scoreVersion,
                        "score", score
                ))
                .withRetryOnConflict(VERSION_CONFLICT_RETRIES)
                .build();
    }

    private UpdateQuery monotonicUpdate(PostSearchDocument post) {
        EsPostDocument doc = toDocument(post);
        if (doc == null) {
            return null;
        }
        Document source = toSource(doc);
        return UpdateQuery.builder(doc.getPostId())
                .withScript(MONOTONIC_PROJECTION_SCRIPT)
                .withLang("painless")
                .withParams(Map.of(
                        "aggregateVersion", post.aggregateVersion(),
                        "scoreVersion", post.scoreVersion(),
                        "document", source
                ))
                .withUpsert(source)
                .withScriptedUpsert(true)
                .withRetryOnConflict(VERSION_CONFLICT_RETRIES)
                .build();
    }

    private Document toSource(EsPostDocument doc) {
        Document source = Document.create();
        source.put("postId", doc.getPostId());
        source.put("userId", doc.getUserId());
        source.put("categoryId", doc.getCategoryId());
        source.put("tags", doc.getTags());
        source.put("title", doc.getTitle());
        source.put("content", doc.getContent());
        source.put("type", doc.getType());
        source.put("status", doc.getStatus());
        source.put("aggregateVersion", doc.getAggregateVersion());
        source.put("scoreVersion", doc.getScoreVersion());
        source.put("createTime", doc.getCreateTime());
        source.put("score", doc.getScore());
        return source;
    }

    private UUID parseUuid(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}

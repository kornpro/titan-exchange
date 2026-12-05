package dev.starterkit.integration;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.query.Query;

/** Index searchable projections and return hit metadata such as scores and document IDs. */
public class SearchIndex {
    private final ElasticsearchOperations search;

    public SearchIndex(ElasticsearchOperations search) {
        this.search = search;
    }

    public <T> T save(T document) {
        return search.save(document);
    }

    public <T> Optional<T> findById(String id, Class<T> type) {
        return Optional.ofNullable(search.get(id, type));
    }

    public <T> List<SearchHit<T>> firstPage(Query query, Class<T> type, int size) {
        if (size < 1 || size > 100) {
            throw new IllegalArgumentException("Search page size must be 1–100");
        }
        query.setPageable(PageRequest.of(0, size));
        return search.search(query, type).getSearchHits();
    }
}
